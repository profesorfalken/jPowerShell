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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Base64;

/** Extracts the PowerShell driver and encodes requests sent to it. */
final class PowerShellDriver {

    private static final String RESOURCE = "jpowershell-driver.ps1";

    private PowerShellDriver() {
    }

    static File createTempFile() throws IOException {
        File driverFile = File.createTempFile("jpowershell-driver-", ".ps1");
        try (InputStream input = PowerShellDriver.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new IOException("Missing PowerShell driver resource: " + RESOURCE);
            }
            Files.copy(input, driverFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return driverFile;
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(driverFile.toPath());
            } catch (IOException cleanupError) {
                ex.addSuppressed(cleanupError);
            }
            throw ex;
        }
    }

    static String request(String id, String command) {
        String encoded = Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
        return id + " " + encoded;
    }
}
