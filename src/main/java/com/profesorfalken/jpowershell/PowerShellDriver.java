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

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Encodes the PowerShell loop and the requests sent to it. */
final class PowerShellDriver {

    private static final String RESOURCE = "jpowershell-driver.ps1";
    private static final String ENCODED_LOOP = encodeLoop(readLoop());

    private PowerShellDriver() {
    }

    static String encodedLoop() {
        return ENCODED_LOOP;
    }

    static String request(String id, String command) {
        String encoded = Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
        return id + " " + encoded;
    }

    private static String encodeLoop(String loop) {
        return Base64.getEncoder().encodeToString(loop.getBytes(StandardCharsets.UTF_16LE));
    }

    private static String readLoop() {
        InputStream resource = PowerShellDriver.class.getClassLoader().getResourceAsStream(RESOURCE);
        if (resource == null) {
            throw new IllegalStateException("Missing PowerShell driver resource: " + RESOURCE);
        }

        try (InputStream input = resource;
             Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            StringBuilder loop = new StringBuilder();
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer, 0, buffer.length)) >= 0) {
                loop.append(buffer, 0, read);
            }
            return loop.toString();
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read PowerShell driver resource", ex);
        }
    }
}
