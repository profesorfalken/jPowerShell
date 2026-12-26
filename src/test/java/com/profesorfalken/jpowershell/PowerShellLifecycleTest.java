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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

public class PowerShellLifecycleTest {

    @BeforeClass
    public static void silenceExpectedProtocolErrors() {
        java.util.logging.Logger.getLogger(PowerShell.class.getName())
                .setLevel(java.util.logging.Level.OFF);
    }

    @Test
    public void closeIsIdempotentAndDeletesDriver() throws Exception {
        PowerShell powerShell = TestShell.open();
        File driver = driverFile(powerShell);
        Assert.assertTrue(driver.isFile());

        powerShell.close();
        powerShell.close();

        Assert.assertFalse(driver.exists());
        try {
            powerShell.executeCommand("Write-Output 'closed'");
            Assert.fail("A closed session must reject commands");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("already closed"));
        }
    }

    @Test
    public void closeAfterTimeoutReleasesResources() throws Exception {
        Map<String, String> config = new HashMap<>();
        config.put("maxWait", "200");
        PowerShell powerShell = TestShell.open().configuration(config);
        File driver = driverFile(powerShell);

        PowerShellResponse response = powerShell.executeCommand("Start-Sleep -Seconds 5");
        Assert.assertTrue(response.isError());
        Assert.assertTrue(response.isTimeout());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());

        powerShell.close();
        powerShell.close();
        Assert.assertFalse(driver.exists());
    }

    @Test
    public void immediateExecutableExitIsReportedWithoutTempLeaks() throws Exception {
        Set<String> before = driverFiles();
        File script = File.createTempFile("jpws-immediate-exit", OSDetector.isWindows() ? ".cmd" : ".sh");
        try {
            if (OSDetector.isWindows()) {
                Files.write(script.toPath(), "@echo off\r\nexit 1\r\n".getBytes(StandardCharsets.UTF_8));
            } else {
                Files.write(script.toPath(), "#!/bin/sh\nexit 1\n".getBytes(StandardCharsets.UTF_8));
                Assert.assertTrue(script.setExecutable(true));
            }

            try {
                PowerShell.openSession(script.getAbsolutePath());
                Assert.fail("An executable that exits immediately must not open a session");
            } catch (PowerShellNotAvailableException expected) {
                Assert.assertNotNull(expected.getMessage());
            }
            Assert.assertEquals(before, driverFiles());
        } finally {
            Files.deleteIfExists(script.toPath());
        }
    }

    @Test
    public void closeCancelsAnOngoingCommand() throws Exception {
        Map<String, String> config = new HashMap<>();
        config.put("maxWait", "10000");
        PowerShell powerShell = TestShell.open().configuration(config);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        Future<PowerShellResponse> pending = caller.submit(() -> {
            started.countDown();
            return powerShell.executeCommand("Start-Sleep -Seconds 30");
        });

        try {
            Assert.assertTrue(started.await(1, TimeUnit.SECONDS));
            Thread.sleep(500);
            long start = System.nanoTime();
            powerShell.close();
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            Assert.assertTrue("close() blocked for " + elapsedMillis + " ms", elapsedMillis < 5000);

            try {
                PowerShellResponse response = pending.get(5, TimeUnit.SECONDS);
                Assert.assertTrue(response.isError());
                Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
            } catch (ExecutionException ex) {
                Assert.assertTrue(ex.getCause() instanceof IllegalStateException);
            }
        } finally {
            powerShell.close();
            caller.shutdownNow();
        }
    }

    @Test
    public void invalidScriptCallsRejectClosedSession() {
        PowerShell powerShell = TestShell.open();
        powerShell.close();

        assertClosed(() -> powerShell.executeScript(" "));
        assertClosed(() -> powerShell.executeScript((BufferedReader) null));
    }

    @Test
    public void closeRaceDoesNotEscapeExecutorExceptions() throws Exception {
        for (int iteration = 0; iteration < 8; iteration++) {
            PowerShell powerShell = TestShell.open();
            ExecutorService caller = Executors.newSingleThreadExecutor();
            char[] chars = new char[1000000];
            Arrays.fill(chars, 'x');
            String command = "Write-Output '" + new String(chars) + "'";
            Future<PowerShellResponse> pending = caller.submit(() -> powerShell.executeCommand(command));
            try {
                Thread.sleep(1);
                powerShell.close();
                try {
                    PowerShellResponse response = pending.get(10, TimeUnit.SECONDS);
                    Assert.assertTrue(response.isError()
                            || response.getCommandStatus() == PowerShellCommandStatus.SUCCESS);
                } catch (ExecutionException ex) {
                    Assert.assertFalse(ex.getCause() instanceof CancellationException);
                    Assert.assertFalse(ex.getCause() instanceof RejectedExecutionException);
                    Assert.assertTrue("Unexpected exception: " + ex.getCause(),
                            ex.getCause() instanceof IllegalStateException);
                }
            } finally {
                powerShell.close();
                caller.shutdownNow();
            }
        }
    }

    @Test
    public void temporaryScriptIsRegisteredWhileReaderIsBlocked() throws Exception {
        File tempFolder = Files.createTempDirectory("jpws-blocked-reader").toFile();
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BufferedReader reader = new BufferedReader(new java.io.Reader() {
            private boolean first = true;

            @Override
            public int read(char[] buffer, int offset, int length) throws java.io.IOException {
                if (first) {
                    first = false;
                    reading.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(ex);
                    }
                }
                throw new java.io.IOException("stop");
            }

            @Override
            public void close() {
                // Nothing to close.
            }
        });

        Map<String, String> config = new HashMap<>();
        config.put("tempFolder", tempFolder.getAbsolutePath());
        PowerShell powerShell = TestShell.open().configuration(config);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        Future<PowerShellResponse> pending = caller.submit(() -> powerShell.executeScript(reader));
        try {
            Assert.assertTrue(reading.await(5, TimeUnit.SECONDS));
            Set<File> files = temporaryScripts(powerShell);
            Assert.assertEquals(1, files.size());
            Assert.assertTrue(files.iterator().next().isFile());

            release.countDown();
            PowerShellResponse response = pending.get(5, TimeUnit.SECONDS);
            Assert.assertTrue(response.isError());
            Assert.assertTrue(temporaryScripts(powerShell).isEmpty());
            File[] remaining = tempFolder.listFiles();
            Assert.assertNotNull(remaining);
            Assert.assertEquals(0, remaining.length);
        } finally {
            release.countDown();
            powerShell.close();
            caller.shutdownNow();
            Files.deleteIfExists(tempFolder.toPath());
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<File> temporaryScripts(PowerShell powerShell) throws Exception {
        java.lang.reflect.Field field = PowerShell.class.getDeclaredField("temporaryScripts");
        field.setAccessible(true);
        return (Set<File>) field.get(powerShell);
    }

    private static void assertClosed(Runnable action) {
        try {
            action.run();
            Assert.fail("A closed session must reject script calls");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("already closed"));
        }
    }

    private static File driverFile(PowerShell powerShell) throws Exception {
        java.lang.reflect.Field field = PowerShell.class.getDeclaredField("driverFile");
        field.setAccessible(true);
        return (File) field.get(powerShell);
    }

    private static Set<String> driverFiles() {
        File folder = new File(System.getProperty("java.io.tmpdir"));
        File[] files = folder.listFiles((directory, name) ->
                name.startsWith("jpowershell-driver-") && name.endsWith(".ps1"));
        Assert.assertNotNull("Cannot list temporary folder", files);
        Set<String> names = new TreeSet<>();
        for (File file : files) {
            names.add(file.getName());
        }
        return names;
    }

    /**
     * "Process exited with code 1" said nothing about why the console could not start.
     */
    @Test
    public void startupFailureIncludesTheProcessOutput() throws Exception {
        boolean windows = OSDetector.isWindows();
        File script = File.createTempFile("jpowershell-fail", windows ? ".cmd" : ".sh");
        try {
            String content = windows
                    ? "@echo off\r\necho boom\r\nexit /b 1\r\n"
                    : "#!/bin/sh\necho boom\nexit 1\n";
            Files.write(script.toPath(), content.getBytes(StandardCharsets.UTF_8));
            Assert.assertTrue(script.setExecutable(true));

            try {
                PowerShell.openSession(script.getAbsolutePath());
                Assert.fail("The session should not start");
            } catch (PowerShellNotAvailableException expected) {
                Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("exited with code 1"));
                Assert.assertTrue("The output of the process is missing: " + expected.getMessage(),
                        expected.getMessage().contains("boom"));
            }
        } finally {
            Assert.assertTrue("Cannot delete the fake executable", script.delete());
        }
    }
}
