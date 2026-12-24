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
import org.junit.Test;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

public class PowerShellConfigTest {

    @Test
    public void defaultsMatchDocumentation() {
        Assert.assertEquals("5", PowerShellConfig.getProperty("waitPause"));
        Assert.assertEquals("10000", PowerShellConfig.getProperty("maxWait"));
        Assert.assertEquals("", PowerShellConfig.getProperty("tempFolder"));

        try (PowerShell powerShell = TestShell.open()) {
            PowerShellSettings settings = powerShell.currentSettings();
            Assert.assertEquals(5, settings.waitPause);
            Assert.assertEquals(10000, settings.maxWait);
            Assert.assertNull(settings.tempFolder);
        }
    }

    @Test
    public void unixConsoleEncodingIsAlwaysUtf8() {
        Assert.assertEquals(StandardCharsets.UTF_8, PowerShell.consoleCharset(false));
        Assert.assertEquals(Charset.defaultCharset(), PowerShell.consoleCharset(true));
    }

    @Test
    public void validOverridesAndBlankTempFolderAreApplied() throws Exception {
        File tempFolder = Files.createTempDirectory("jpws-config-valid").toFile();
        try (PowerShell powerShell = TestShell.open()) {
            Map<String, String> config = new HashMap<>();
            config.put("waitPause", "7");
            config.put("maxWait", "20000");
            config.put("tempFolder", tempFolder.getAbsolutePath());
            powerShell.configuration(config);

            PowerShellSettings settings = powerShell.currentSettings();
            Assert.assertEquals(7, settings.waitPause);
            Assert.assertEquals(20000, settings.maxWait);
            Assert.assertEquals(tempFolder, settings.tempFolder);

            config.put("tempFolder", "  ");
            powerShell.configuration(config);
            Assert.assertNull(powerShell.currentSettings().tempFolder);
        } finally {
            Files.deleteIfExists(tempFolder.toPath());
        }
    }

    @Test
    public void invalidValuesLeavePreviousSettingsUntouched() throws Exception {
        File validFolder = Files.createTempDirectory("jpws-config-before").toFile();
        File otherFolder = Files.createTempDirectory("jpws-config-other").toFile();
        File notDirectory = File.createTempFile("jpws-config-file", ".tmp");
        try (PowerShell powerShell = TestShell.open()) {
            Map<String, String> valid = config("7", "20000", validFolder.getAbsolutePath());
            powerShell.configuration(valid);
            PowerShellSettings before = powerShell.currentSettings();

            assertInvalid(powerShell, before, config("0", "20000", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("-1", "20000", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("abc", "20000", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("7", "0", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("7", "-2", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("7", "abc", otherFolder.getAbsolutePath()));
            assertInvalid(powerShell, before, config("7", "20000", new File(validFolder, "missing").getAbsolutePath()));
            assertInvalid(powerShell, before, config("7", "20000", notDirectory.getAbsolutePath()));

            Assert.assertEquals(PowerShellCommandStatus.SUCCESS,
                    powerShell.executeCommand("Write-Output 'alive'").getCommandStatus());
        } finally {
            Files.deleteIfExists(validFolder.toPath());
            Files.deleteIfExists(otherFolder.toPath());
            Files.deleteIfExists(notDirectory.toPath());
        }
    }

    private static Map<String, String> config(String waitPause, String maxWait, String tempFolder) {
        Map<String, String> config = new HashMap<>();
        config.put("waitPause", waitPause);
        config.put("maxWait", maxWait);
        config.put("tempFolder", tempFolder);
        return config;
    }

    private static void assertInvalid(PowerShell powerShell, PowerShellSettings before,
                                      Map<String, String> config) {
        try {
            powerShell.configuration(config);
            Assert.fail("Invalid configuration should fail: " + config);
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
        Assert.assertSame("Settings must not be partially applied", before, powerShell.currentSettings());
    }
}
