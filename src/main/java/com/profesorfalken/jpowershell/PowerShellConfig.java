/*
 * Copyright 2016-2019 Javier Garcia Alonso.
 *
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
import java.io.UncheckedIOException;
import java.util.Properties;

/** Loads optional classpath configuration once, with built-in fallbacks. */
final class PowerShellConfig {

    private static final String CONFIG_FILENAME = "jpowershell.properties";
    private static final Properties CONFIG = load();

    private PowerShellConfig() {
    }

    static String getProperty(String key) {
        String value = CONFIG.getProperty(key);
        if (value != null) {
            return value;
        }
        if ("waitPause".equals(key)) {
            return "5";
        }
        if ("maxWait".equals(key)) {
            return "10000";
        }
        return null;
    }

    private static Properties load() {
        Properties properties = new Properties();
        try (InputStream input = PowerShellConfig.class.getClassLoader()
                .getResourceAsStream(CONFIG_FILENAME)) {
            if (input != null) {
                properties.load(input);
            }
            return properties;
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read " + CONFIG_FILENAME, ex);
        }
    }
}
