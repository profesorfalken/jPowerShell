/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.profesorfalken.jpowershell;

import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Functional tests against a real PowerShell on every supported operating system.
 * The executable is resolved by {@link TestShell}; CI checks it before running Maven.
 */
public class PowerShellIntegrationTest {

    private static final long MAX_WAIT = 10000L;

    @BeforeClass
    public static void silenceExpectedProtocolErrors() {
        java.util.logging.Logger.getLogger(PowerShell.class.getName())
                .setLevel(java.util.logging.Level.OFF);
    }

    private static PowerShell openSession() {
        Map<String, String> config = new HashMap<>();
        config.put("maxWait", String.valueOf(MAX_WAIT));
        return TestShell.open().configuration(config);
    }

    @Test
    public void testLargeCommandAndOutput() {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < 1000000; i++) {
            value.append('x');
        }

        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("Write-Output '" + value + "'");
            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals(value + System.lineSeparator(), response.getCommandOutput());
        }
    }

    @Test
    public void testConcurrentCallsAreSerialized() throws Exception {
        try (PowerShell powerShell = openSession()) {
            ExecutorService callers = Executors.newFixedThreadPool(4);
            List<Future<?>> results = new ArrayList<>();
            try {
                for (int thread = 0; thread < 4; thread++) {
                    final int threadId = thread;
                    results.add(callers.submit(() -> {
                        for (int i = 0; i < 5; i++) {
                            String expected = "thread-" + threadId + "-" + i;
                            PowerShellResponse response = powerShell.executeCommand(
                                    "Write-Output '" + expected + "'");
                            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
                            Assert.assertEquals(expected + System.lineSeparator(), response.getCommandOutput());
                        }
                    }));
                }
                for (Future<?> result : results) {
                    result.get();
                }
            } finally {
                callers.shutdownNow();
            }
        }
    }

    @Test
    public void testCallerInterruptIsPreservedAndInvalidatesSession() throws Exception {
        PowerShell powerShell = openSession();
        Thread caller = Thread.currentThread();
        Thread interrupter = new Thread(() -> {
            try {
                Thread.sleep(200);
                caller.interrupt();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        interrupter.setDaemon(true);
        interrupter.start();

        try {
            PowerShellResponse response = powerShell.executeCommand("Start-Sleep -Seconds 30");
            Assert.assertTrue(response.isError());
            Assert.assertFalse(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            Assert.assertTrue("Interrupt flag was not restored", Thread.currentThread().isInterrupted());
            assertSessionBroken(powerShell);
        } finally {
            Thread.interrupted();
            powerShell.close();
            interrupter.join();
        }
    }

    /**
     * A simple command returns its output.
     */
    @Test
    public void testSimpleCommand() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("Get-Date -Format 'yyyy-MM-dd'");

            Assert.assertFalse("Should not time out", response.isTimeout());
            Assert.assertFalse("Should not be in error", response.isError());
            Assert.assertTrue("Unexpected format: " + response.getCommandOutput(),
                    response.getCommandOutput().trim().matches("\\d{4}-\\d{2}-\\d{2}"));
        }
    }

    /**
     * Multi line output is returned in full.
     */
    @Test
    public void testMultilineOutput() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("1..5 | ForEach-Object { \"line $_\" }");

            Assert.assertFalse("Should not time out", response.isTimeout());
            Assert.assertEquals("Unexpected number of lines: " + response.getCommandOutput(),
                    5, response.getCommandOutput().split("\n").length);
        }
    }

    /**
     * Non ASCII characters survive the round trip.
     */
    @Test
    public void testUtf8Output() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("Write-Output 'accents: áéíóú ñ'");

            Assert.assertTrue("Corrupted output: " + response.getCommandOutput(),
                    response.getCommandOutput().contains("áéíóú ñ"));
        }
    }

    /**
     * Long output is neither truncated nor causes a timeout.
     */
    @Test
    public void testLongOutput() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("1..300 | ForEach-Object { \"l$_\" }");

            Assert.assertFalse("Should not time out", response.isTimeout());
            Assert.assertEquals("Missing lines", 300, response.getCommandOutput().split("\n").length);
        }
    }

    /**
     * Several commands can be chained in the same session without losing sync.
     */
    @Test
    public void testSequentialCommands() {
        try (PowerShell powerShell = openSession()) {
            for (int i = 0; i < 10; i++) {
                String expected = "value" + i;
                PowerShellResponse response = powerShell.executeCommand("Write-Output '" + expected + "'");

                Assert.assertEquals("Crossed response on iteration " + i,
                        expected, response.getCommandOutput().trim());
            }
        }
    }

    /**
     * executeScript runs a .ps1 file and returns its output.
     */
    @Test
    public void testScriptFile() throws IOException {
        File script = File.createTempFile("jpowershell_test_", ".ps1");
        try {
            Files.write(script.toPath(), "Write-Output 'hello from script'".getBytes(StandardCharsets.UTF_8));

            try (PowerShell powerShell = openSession()) {
                PowerShellResponse response = powerShell.executeScript(script.getAbsolutePath());

                Assert.assertFalse("Should not time out", response.isTimeout());
                Assert.assertTrue("Unexpected output: " + response.getCommandOutput(),
                        response.getCommandOutput().contains("hello from script"));
            }
        } finally {
            Assert.assertTrue("Cannot delete the temporary script", script.delete());
        }
    }

    /**
     * isLastCommandInError reflects the outcome of the last executed command.
     */
    @Test
    public void testLastCommandInError() {
        try (PowerShell powerShell = openSession()) {
            powerShell.executeCommand("Get-Date");
            Assert.assertFalse("Get-Date should not report an error", powerShell.isLastCommandInError());

            powerShell.executeCommand("throw 'boom'");
            Assert.assertTrue("throw should report an error", powerShell.isLastCommandInError());
        }
    }

    /** executeSingleCommand opens, executes and closes in a single call. */
    @Test
    public void testExecuteSingleCommand() {
        PowerShellResponse response = PowerShell.executeSingleCommand("Write-Output 'single'");

        Assert.assertNotNull("Null response", response);
        Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
        Assert.assertEquals("single" + System.lineSeparator(), response.getCommandOutput());
    }

    @Test
    public void testExecuteSingleCommandWithCustomExecutable() {
        PowerShellResponse response = PowerShell.executeSingleCommand(
                "Write-Output 'custom'", TestShell.executable());

        Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
        Assert.assertEquals("custom" + System.lineSeparator(), response.getCommandOutput());
    }

    @Test(expected = PowerShellNotAvailableException.class)
    public void testExecuteSingleCommandPropagatesStartFailure() {
        PowerShell.executeSingleCommand("Write-Output 'unreachable'",
                new File("target/missing-pwsh-executable").getAbsolutePath());
    }

    /**
     * Known bug (issue #84): opening a session takes ~5 s because
     * {@code initalize()} calls {@code p.waitFor(5, TimeUnit.SECONDS)}
     * and PowerShell, being alive, always waits the whole timeout.
     */
    @Test
    public void testOpenSessionIsFast() {
        long start = System.currentTimeMillis();
        try (PowerShell powerShell = openSession()) {
            Assert.assertNotNull(powerShell);
        }
        long elapsed = System.currentTimeMillis() - start;

        Assert.assertTrue("openSession took " + elapsed + " ms", elapsed < 4500L);
    }

    @Test
    public void testCommandWithoutOutput() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("$null = 1");

            Assert.assertFalse("A command without output should not time out", response.isTimeout());
            Assert.assertEquals("", response.getCommandOutput());
        }
    }

    @Test
    public void testNonTerminatingAndNativeErrorsAreFailures() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("Write-Error 'bad'");
            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
            Assert.assertTrue(response.getCommandOutput().contains("bad"));
            Assert.assertFalse(response.getCommandOutput().contains("CLIXML"));

            response = powerShell.executeCommand(nativeExitCommand(7));
            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());

            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'alive'").getCommandStatus());
        }
    }

    @Test
    public void testStreamsAreCapturedInsideResponse() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "Write-Host 'host'; Write-Warning 'warn'; "
                            + "Write-Verbose 'verbose' -Verbose; Write-Debug 'debug' -Debug");

            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertTrue(response.getCommandOutput().contains("host"));
            Assert.assertTrue(response.getCommandOutput().contains("warn"));
            Assert.assertTrue(response.getCommandOutput().contains("verbose"));
            Assert.assertTrue(response.getCommandOutput().contains("debug"));
            Assert.assertFalse(response.getCommandOutput().contains("CLIXML"));

            response = powerShell.executeCommand("Write-Output 'next'");
            Assert.assertEquals("next" + System.lineSeparator(), response.getCommandOutput());
        }
    }

    @Test
    public void testUserVariablesCannotCollideWithDriver() {
        try (PowerShell powerShell = openSession()) {
            powerShell.executeCommand("$__jpwsId = 'collided'; $__jpwsStatus = $true");
            PowerShellResponse response = powerShell.executeCommand("Write-Output 'after-collision'");

            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("after-collision" + System.lineSeparator(), response.getCommandOutput());
        }
    }

    @Test
    public void testParseErrorIsReportedAndSessionRecovers() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("Write-Output )");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
            Assert.assertTrue(response.getCommandOutput().contains("Unexpected token"));

            response = powerShell.executeCommand("Write-Output 'recovered'");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("recovered" + System.lineSeparator(), response.getCommandOutput());
        }
    }

    @Test
    public void testExitStatementUsesSdkRunspaceSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "Write-Output 'before'; $__jpwsStatus = $true; exit 7");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("before" + System.lineSeparator(), response.getCommandOutput());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
        }
    }

    @Test
    public void testProcessTerminationIsAnIncompleteResponse() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("[System.Environment]::Exit(7)");

            Assert.assertTrue(response.isError());
            Assert.assertFalse(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            assertSessionBroken(powerShell);
        }
    }

    @Test
    public void testConsoleInputIsNotSupported() {
        Map<String, String> config = new HashMap<>();
        config.put("maxWait", "500");
        try (PowerShell powerShell = TestShell.open().configuration(config)) {
            PowerShellResponse response = powerShell.executeCommand("[Console]::In.ReadLine()");

            Assert.assertTrue(response.isError());
            Assert.assertTrue(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            assertSessionBroken(powerShell);
        }
    }

    @Test
    public void testTrailingBlankLinesArePreserved() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "Write-Output 'a'; Write-Output ''; Write-Output ''");

            String newLine = System.lineSeparator();
            Assert.assertEquals("a" + newLine + newLine + newLine, response.getCommandOutput());
        }
    }

    @Test
    public void testTrailingCarriageReturnIsPreserved() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "[System.Console]::Out.Write('abc' + [char]13)");

            Assert.assertFalse(response.isError());
            Assert.assertEquals("abc\r", response.getCommandOutput());
        }
    }

    @Test
    public void testSessionStateSurvivesCommandDriver() {
        try (PowerShell powerShell = openSession()) {
            powerShell.executeCommand("$jpwsTestValue = 41; function jpwsTestFunction { 'function-ok' }");
            PowerShellResponse response = powerShell.executeCommand(
                    "$jpwsTestValue++; Write-Output $jpwsTestValue; jpwsTestFunction");

            String newLine = System.lineSeparator();
            Assert.assertEquals("42" + newLine + "function-ok" + newLine, response.getCommandOutput());
        }
    }

    @Test
    public void testChainKeepsOriginalFirstHandlerBehavior() {
        try (PowerShell powerShell = openSession()) {
            java.util.List<String> calls = new java.util.ArrayList<>();
            powerShell.executeCommandAndChain("Write-Output 'chain'",
                    response -> calls.add("first"),
                    response -> calls.add("second"));

            Assert.assertEquals(java.util.Collections.singletonList("first"), calls);
        }
    }

    @Test
    public void testReturnCompletesNormallyAndSessionRecovers() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "Write-Output 'before-return'; return; Write-Output 'after'");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("before-return" + System.lineSeparator(), response.getCommandOutput());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'next'").getCommandStatus());
        }
    }

    @Test
    public void testBreakAndContinueInsideLoopsKeepTheirSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "for ($i = 0; $i -lt 3; $i++) { if ($i -eq 1) { continue }; Write-Output $i }");
            String newLine = System.lineSeparator();
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("0" + newLine + "2" + newLine, response.getCommandOutput());

            response = powerShell.executeCommand(
                    "1..3 | ForEach-Object { if ($_ -eq 2) { break }; Write-Output $_ }");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("1" + newLine, response.getCommandOutput());
        }
    }

    @Test
    public void testExitInsideFunctionUsesSdkRunspaceSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "function f { exit 7 }; if ($false) { exit 7 }; Write-Output 'safe'");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("safe" + System.lineSeparator(), response.getCommandOutput());

            response = powerShell.executeCommand("f");
            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
        }
    }

    @Test
    public void testExitInsideTryUsesSdkRunspaceSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "try { exit 7 } catch { Write-Output 'caught' }");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("", response.getCommandOutput());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
        }
    }

    @Test
    public void testExitWithPipelineUsesSdkRunspaceSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "try { exit 7 | Out-Null } catch { Write-Output 'caught' }");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("", response.getCommandOutput());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
        }
    }

    @Test
    public void testNestedExitUsesSdkRunspaceSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "try { exit $(exit 7) } catch { Write-Output 'caught' }");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
        }
    }

    @Test
    public void testExternalScriptExitUsesSdkRunspaceSemantics() throws Exception {
        File script = File.createTempFile("jpws-exit-semantics", ".ps1");
        try {
            Files.write(script.toPath(), "Write-Output 'script-before'; exit 7\n"
                    .getBytes(StandardCharsets.UTF_8));
            try (PowerShell powerShell = openSession()) {
                PowerShellResponse response = powerShell.executeScript(script.getAbsolutePath());

                Assert.assertFalse(response.isError());
                Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
                Assert.assertEquals("script-before" + System.lineSeparator(), response.getCommandOutput());
                Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                        powerShell.executeCommand("Write-Output 'after'").getCommandStatus());
            }
        } finally {
            Files.deleteIfExists(script.toPath());
        }
    }

    @Test
    public void testExitMarkerTextHasNoSpecialMeaning() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand("throw '__JPOWERSHELL_EXIT__'");

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'alive'").getCommandStatus());
        }
    }

    @Test
    public void testUsingAndParamKeepTheirPowerShellSemantics() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "using namespace System.IO; [System.IO.Path]::GetRandomFileName()");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertFalse(response.getCommandOutput().trim().isEmpty());

            response = powerShell.executeCommand("param($x) Write-Output $x");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
        }
    }

    @Test
    public void testDriverVariablesAreIsolatedFromUser() {
        try (PowerShell powerShell = openSession()) {
            for (int i = 0; i < 5; i++) {
                PowerShellResponse response = powerShell.executeCommand(
                        "@('__jpwsRequest','__jpwsSeparator','__jpwsId','__jpwsText','__jpwsStatus','__jpwsCommand').Where({ $null -ne $ExecutionContext.SessionState.PSVariable.GetValue($_) }).Count");

                Assert.assertEquals("Iteration " + i + ", output: " + response.getCommandOutput(),
                        PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
                Assert.assertEquals("0" + System.lineSeparator(), response.getCommandOutput());
            }
        }
    }

    @Test
    public void testProtocolCannotBeHijackedByUserFunctions() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "function Write-Output { throw 'hijacked output' }; "
                            + "function Remove-Variable { throw 'hijacked remove' }; "
                            + "function Out-Default { throw 'hijacked default' }");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());

            response = powerShell.executeCommand("[System.Console]::Out.WriteLine('safe')");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("safe" + System.lineSeparator(), response.getCommandOutput());

            response = powerShell.executeCommand("[System.Console]::Out.WriteLine('third')");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertEquals("third" + System.lineSeparator(), response.getCommandOutput());
        }
    }

    @Test
    public void testWriteFailureIsReportedImmediately() throws Exception {
        try (PowerShell powerShell = openSession()) {
            java.io.OutputStream failing = new java.io.OutputStream() {
                @Override
                public void write(int value) throws java.io.IOException {
                    throw new java.io.IOException("write failure");
                }
            };

            PowerShellResponse response = executeWithWriter(powerShell, failing);

            Assert.assertTrue(response.isError());
            Assert.assertFalse(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            assertSessionBroken(powerShell);
        }
    }

    @Test
    public void testFlushFailureIsReportedImmediately() throws Exception {
        try (PowerShell powerShell = openSession()) {
            java.io.OutputStream failing = new java.io.ByteArrayOutputStream() {
                @Override
                public void flush() throws java.io.IOException {
                    throw new java.io.IOException("flush failure");
                }
            };

            PowerShellResponse response = executeWithWriter(powerShell, failing);

            Assert.assertTrue(response.isError());
            Assert.assertFalse(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            assertSessionBroken(powerShell);
        }
    }

    @Test
    public void testWriterFailureAfterValidResponseIsPropagated() throws Exception {
        try (PowerShell powerShell = openSession()) {
            java.lang.reflect.Field field = PowerShell.class.getDeclaredField("commandWriter");
            field.setAccessible(true);
            java.io.BufferedWriter original = (java.io.BufferedWriter) field.get(powerShell);
            java.io.BufferedWriter failing = new java.io.BufferedWriter(original) {
                @Override
                public void flush() throws IOException {
                    super.flush();
                    throw new IOException("failure after write");
                }
            };

            PowerShellResponse response = executeWithWriterInstance(powerShell, failing);

            Assert.assertTrue(response.isError());
            Assert.assertFalse(response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            assertSessionBroken(powerShell);
        }
    }

    @Test
    public void testFormattedOutputDoesNotLeakIntoNextResponse() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse formatted = powerShell.executeCommand(
                    "Get-Process | Select-Object -First 10");

            Assert.assertFalse(formatted.isError());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, formatted.getCommandStatus());
            Assert.assertFalse(formatted.getCommandOutput().trim().isEmpty());
            Assert.assertFalse(formatted.getCommandOutput().contains("JPWS-"));

            PowerShellResponse next = powerShell.executeCommand("Write-Output 'after-format'");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, next.getCommandStatus());
            Assert.assertEquals("after-format" + System.lineSeparator(), next.getCommandOutput());
        }
    }

    @Test
    public void testScriptKeepsItsLocationAndSupportsQuotedPathsAndParams() throws Exception {
        File directory = Files.createTempDirectory("jpws script ' ").toFile();
        File otherTemp = Files.createTempDirectory("jpws-unused-temp").toFile();
        File script = new File(directory, "script ' quoted.ps1");
        File data = new File(directory, "data.txt");
        try {
            Files.write(data.toPath(), "relative-data".getBytes(StandardCharsets.UTF_8));
            String content = "param([string]$Name)\n"
                    + "Write-Output (Get-Content -Raw (Join-Path $PSScriptRoot 'data.txt'))\n"
                    + "Write-Output $Name\n";
            Files.write(script.toPath(), content.getBytes(StandardCharsets.UTF_8));

            Map<String, String> config = new HashMap<>();
            config.put("maxWait", "10000");
            config.put("tempFolder", otherTemp.getAbsolutePath());
            try (PowerShell powerShell = TestShell.open().configuration(config)) {
                PowerShellResponse location = powerShell.executeCommand("Set-Location '"
                        + directory.getAbsolutePath().replace("'", "''") + "'");
                Assert.assertEquals(location.getCommandOutput(),
                        PowerShellCommandStatus.SUCCESS, location.getCommandStatus());
                PowerShellResponse response = powerShell.executeScript(
                        script.getName(), "-Name 'value with spaces'");

                String newLine = System.lineSeparator();
                Assert.assertEquals(response.getCommandOutput(),
                        PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
                Assert.assertEquals("relative-data" + newLine + "value with spaces" + newLine,
                        response.getCommandOutput());
            }
            assertDirectoryEmpty(otherTemp);
        } finally {
            Files.deleteIfExists(script.toPath());
            Files.deleteIfExists(data.toPath());
            Files.deleteIfExists(directory.toPath());
            Files.deleteIfExists(otherTemp.toPath());
        }
    }

    @Test
    public void testBufferedReaderScriptUsesUtf8AndDeletesTempFile() throws Exception {
        File tempFolder = Files.createTempDirectory("jpws-reader-temp").toFile();
        try {
            Map<String, String> config = new HashMap<>();
            config.put("maxWait", "10000");
            config.put("tempFolder", tempFolder.getAbsolutePath());
            try (PowerShell powerShell = TestShell.open().configuration(config)) {
                PowerShellResponse response = powerShell.executeScript(
                        new BufferedReader(new StringReader("\uFEFFWrite-Output 'áéíóú ñ'")));

                Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
                Assert.assertEquals("áéíóú ñ" + System.lineSeparator(), response.getCommandOutput());
            }
            assertDirectoryEmpty(tempFolder);
        } finally {
            Files.deleteIfExists(tempFolder.toPath());
        }
    }

    @Test
    public void testReaderFailureDeletesPartialScriptAndSessionSurvives() throws Exception {
        File tempFolder = Files.createTempDirectory("jpws-failing-reader").toFile();
        try {
            Map<String, String> config = new HashMap<>();
            config.put("maxWait", "10000");
            config.put("tempFolder", tempFolder.getAbsolutePath());
            try (PowerShell powerShell = TestShell.open().configuration(config)) {
                BufferedReader failingReader = new BufferedReader(new java.io.Reader() {
                    @Override
                    public int read(char[] buffer, int offset, int length) throws IOException {
                        throw new IOException("read failure");
                    }

                    @Override
                    public void close() {
                        // Nothing to close.
                    }
                });

                PowerShellResponse response = powerShell.executeScript(failingReader);

                Assert.assertTrue(response.isError());
                Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
                assertDirectoryEmpty(tempFolder);
                Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                        powerShell.executeCommand("Write-Output 'alive'").getCommandStatus());
            }
        } finally {
            Files.deleteIfExists(tempFolder.toPath());
        }
    }

    @Test
    public void testMissingScriptFailsWithoutBreakingSession() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeScript(
                    new File("target/definitely-missing-script.ps1").getAbsolutePath());

            Assert.assertFalse(response.isError());
            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'alive'").getCommandStatus());
        }
    }

    private static void assertDirectoryEmpty(File directory) {
        File[] files = directory.listFiles();
        Assert.assertNotNull("Cannot list " + directory, files);
        Assert.assertEquals("Temporary files were not deleted", 0, files.length);
    }

    private static PowerShellResponse executeWithWriter(PowerShell powerShell,
                                                         java.io.OutputStream output) throws Exception {
        return executeWithWriterInstance(powerShell,
                new java.io.BufferedWriter(new java.io.OutputStreamWriter(output)));
    }

    private static PowerShellResponse executeWithWriterInstance(PowerShell powerShell,
                                                                 java.io.BufferedWriter writer) throws Exception {
        java.lang.reflect.Field field = PowerShell.class.getDeclaredField("commandWriter");
        field.setAccessible(true);
        java.io.BufferedWriter original = (java.io.BufferedWriter) field.get(powerShell);
        field.set(powerShell, writer);
        try {
            return powerShell.executeCommand("Write-Output 'unreachable'");
        } finally {
            field.set(powerShell, original);
        }
    }

    private static String nativeExitCommand(int exitCode) {
        return OSDetector.isWindows() ? "cmd.exe /c exit " + exitCode
                : "/bin/sh -c 'exit " + exitCode + "'";
    }

    private static void assertSessionBroken(PowerShell powerShell) {
        try {
            powerShell.executeCommand("Write-Output 'after'");
            Assert.fail("A broken session must not execute more commands");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("no longer usable"));
        }
    }

    /**
     * A terminating error used to drop the objects produced before it: Invoke() throws
     * without returning them, so only the wrapper message came back.
     */
    @Test
    public void testTerminatingErrorKeepsTheOutputProducedBefore() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "Write-Output 'before'; throw 'boom'");

            Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
            Assert.assertTrue("The output written before the error is lost: "
                            + response.getCommandOutput(),
                    response.getCommandOutput().contains("before"));
            Assert.assertTrue("The error message is missing: " + response.getCommandOutput(),
                    response.getCommandOutput().contains("boom"));
        }
    }

    /**
     * Console.Out is global and mutable. A command that replaces it used to make the
     * trailer disappear, so a finished command ended as a timeout.
     */
    @Test
    public void testProtocolSurvivesConsoleOutReplacement() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "[Console]::SetOut([System.IO.TextWriter]::Null); Write-Output 'still here'");

            Assert.assertFalse("The trailer was lost", response.isTimeout());
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertTrue(response.getCommandOutput().contains("still here"));

            PowerShellResponse next = powerShell.executeCommand("Write-Output 'next'");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, next.getCommandStatus());
            Assert.assertTrue(next.getCommandOutput().contains("next"));
        }
    }

    /**
     * [Console]::In is global and mutable: a command replacing it used to make the
     * driver read something else and end the session.
     */
    @Test
    public void testProtocolSurvivesConsoleInReplacement() {
        try (PowerShell powerShell = openSession()) {
            PowerShellResponse response = powerShell.executeCommand(
                    "[Console]::SetIn([System.IO.StringReader]::new('x')); Write-Output 'still here'");

            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
            Assert.assertTrue(response.getCommandOutput().contains("still here"));

            PowerShellResponse next = powerShell.executeCommand("Write-Output 'next'");
            Assert.assertEquals(PowerShellCommandStatus.SUCCESS, next.getCommandStatus());
            Assert.assertTrue(next.getCommandOutput().contains("next"));
        }
    }
}
