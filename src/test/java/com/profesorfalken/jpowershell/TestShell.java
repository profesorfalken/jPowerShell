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

/** Locates the real PowerShell executable used by functional tests. */
final class TestShell {

    static final String ENV_VAR = "JPOWERSHELL_EXECUTABLE";

    private static final String[] UNIX_CANDIDATES = {
            "/usr/bin/pwsh",
            "/usr/local/bin/pwsh",
            "/snap/bin/pwsh",
            "/opt/microsoft/powershell/7/pwsh"
    };

    private TestShell() {
    }

    static String executable() {
        String fromEnv = System.getenv(ENV_VAR);
        if (fromEnv != null && !fromEnv.trim().isEmpty()) {
            return fromEnv.trim();
        }
        if (OSDetector.isWindows()) {
            return "powershell.exe";
        }
        for (String candidate : UNIX_CANDIDATES) {
            if (new File(candidate).canExecute()) {
                return candidate;
            }
        }
        return "pwsh";
    }

    static PowerShell open() {
        return PowerShell.openSession(executable());
    }
}
