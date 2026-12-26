/*
 * Copyright 2016-2018 Javier Garcia Alonso.
 *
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

import java.io.BufferedReader;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Reads one response until its unique marker arrives.
 * <p>
 * The driver writes a separator line and then {@code <marker>:True} or
 * {@code <marker>:False}. Receiving EOF or a malformed marker is an error:
 * partial output must never be mistaken for a successful command.
 */
class PowerShellCommandProcessor implements Callable<PowerShellResponse> {

    private static final Pattern ANSI_ESCAPES = Pattern.compile(
            "\u001B\\[[0-9;?]*[A-Za-z]"
                    + "|\u001B\\][^\u0007]*\u0007"
                    + "|\u001B[()][A-Za-z0-9]");

    private final BufferedReader reader;
    private final Process process;
    private final int waitPause;
    private final String marker;
    private volatile boolean closed;

    PowerShellCommandProcessor(BufferedReader reader, Process process, int waitPause, String marker) {
        this.reader = reader;
        this.process = process;
        this.waitPause = waitPause;
        this.marker = marker;
    }

    @Override
    public PowerShellResponse call() throws InterruptedException {
        StringBuilder rawOutput = new StringBuilder();
        int searchOffset = 0;
        boolean trailerComplete = false;

        try {
            while (!closed) {
                if (!reader.ready() && process.isAlive()) {
                    Thread.sleep(waitPause);
                    continue;
                }

                // Read only one character from the shared buffer. A bulk read can consume
                // bytes belonging to the next response even when the marker already arrived.
                int read = reader.read();
                if (read < 0) {
                    break;
                }
                rawOutput.append((char) read);

                int markerIndex = rawOutput.indexOf(marker, searchOffset);
                if (markerIndex >= 0) {
                    if (hasCompleteTrailerLine(rawOutput, markerIndex + marker.length())) {
                        // The status is after the marker: wait for its complete line too.
                        trailerComplete = true;
                        break;
                    }
                    searchOffset = markerIndex;
                } else {
                    // Keep only the overlap that could contain the beginning of a marker.
                    searchOffset = Math.max(0, rawOutput.length() - marker.length() + 1);
                }
            }
        } catch (IOException ex) {
            Logger.getLogger(PowerShell.class.getName()).log(Level.SEVERE,
                    "Unexpected error reading PowerShell output", ex);
            return PowerShellResponse.error(clean(rawOutput.toString()), false);
        }

        String output = clean(rawOutput.toString());
        int markerIndex = output.indexOf(marker);
        String commandOutput = output;
        if (markerIndex >= 0) {
            int separatorLength = trailerLineEndingLength(output, markerIndex);
            if (separatorLength > 0) {
                commandOutput = removeProtocolSeparator(
                        output.substring(0, markerIndex), separatorLength);
                if (commandOutput == null) {
                    return PowerShellResponse.error(output.substring(0, markerIndex), false);
                }
            } else {
                // Best effort for a malformed trailer; valid trailers never use this path.
                commandOutput = removeLastLineBreak(output.substring(0, markerIndex));
            }
        }
        if (!trailerComplete || markerIndex < 0) {
            return PowerShellResponse.error(commandOutput, false);
        }

        PowerShellCommandStatus status = readStatus(output, markerIndex);
        if (status == PowerShellCommandStatus.UNKNOWN) {
            return PowerShellResponse.error(commandOutput, false);
        }
        return new PowerShellResponse(false, commandOutput, false, status);
    }

    private static boolean hasCompleteTrailerLine(StringBuilder output, int offset) {
        for (int i = offset; i < output.length(); i++) {
            char current = output.charAt(i);
            if (current == '\n') {
                return true;
            }
            if (current == '\r') {
                // Do not leave the LF of a split CRLF for the next response.
                return i + 1 < output.length();
            }
        }
        return false;
    }

    private static int trailerLineEndingLength(String output, int markerIndex) {
        for (int i = markerIndex; i < output.length(); i++) {
            char current = output.charAt(i);
            if (current == '\n') {
                return 1;
            }
            if (current == '\r') {
                return i + 1 < output.length() && output.charAt(i + 1) == '\n' ? 2 : -1;
            }
        }
        return -1;
    }

    private PowerShellCommandStatus readStatus(String output, int markerIndex) {
        int statusStart = markerIndex + marker.length();
        if (statusStart >= output.length() || output.charAt(statusStart) != ':') {
            return PowerShellCommandStatus.UNKNOWN;
        }

        int statusEnd = statusStart + 1;
        while (statusEnd < output.length()
                && output.charAt(statusEnd) != '\r' && output.charAt(statusEnd) != '\n') {
            statusEnd++;
        }

        if (statusEnd >= output.length()) {
            return PowerShellCommandStatus.UNKNOWN;
        }
        if (output.charAt(statusEnd) == '\r'
                && (statusEnd + 1 >= output.length() || output.charAt(statusEnd + 1) != '\n')) {
            return PowerShellCommandStatus.UNKNOWN;
        }

        String value = output.substring(statusStart + 1, statusEnd);
        if ("True".equalsIgnoreCase(value)) {
            return PowerShellCommandStatus.SUCCESS;
        }
        if ("False".equalsIgnoreCase(value)) {
            return PowerShellCommandStatus.FAILURE;
        }
        return PowerShellCommandStatus.UNKNOWN;
    }

    private static String clean(String output) {
        return ANSI_ESCAPES.matcher(output).replaceAll("");
    }

    private static String removeProtocolSeparator(String output, int separatorLength) {
        String separator = separatorLength == 2 ? "\r\n" : "\n";
        if (!output.endsWith(separator)) {
            return null;
        }
        return output.substring(0, output.length() - separatorLength);
    }

    private static String removeLastLineBreak(String output) {
        if (output.endsWith("\r\n")) {
            return output.substring(0, output.length() - 2);
        }
        if (output.endsWith("\n") || output.endsWith("\r")) {
            return output.substring(0, output.length() - 1);
        }
        return output;
    }

    void close() {
        closed = true;
    }
}
