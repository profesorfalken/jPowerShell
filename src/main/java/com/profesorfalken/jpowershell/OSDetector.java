/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.profesorfalken.jpowershell;

import java.util.Locale;

/** Detects the operating system using stable, locale-independent names. */
class OSDetector {

    private static final String OS = normalize(System.getProperty("os.name", ""));

    private OSDetector() {
    }

    public static boolean isWindows() {
        return isWindows(OS);
    }

    static boolean isWindows(String osName) {
        return normalize(osName).startsWith("windows");
    }

    public static boolean isMac() {
        return isMac(OS);
    }

    static boolean isMac(String osName) {
        String normalized = normalize(osName);
        return normalized.contains("mac") || normalized.contains("darwin");
    }

    public static boolean isUnix() {
        String normalized = normalize(OS);
        return normalized.contains("nix") || normalized.contains("nux") || normalized.contains("aix");
    }

    public static boolean isSolaris() {
        return normalize(OS).contains("sunos");
    }

    private static String normalize(String osName) {
        return osName == null ? "" : osName.toLowerCase(Locale.ROOT);
    }
}
