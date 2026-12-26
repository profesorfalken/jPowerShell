/*
 * Copyright 2016-2019 Javier Garcia Alonso.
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

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A reusable PowerShell session created with {@link #openSession()}.
 * Commands are serialized because the session owns one input/output stream pair.
 * Always close the session, preferably with try-with-resources, to release the process,
 * threads and temporary files.
 *
 * @author Javier Garcia Alonso
 */
public class PowerShell implements AutoCloseable {

    private static final Logger logger = Logger.getLogger(PowerShell.class.getName());

    private Process process;
    private File driverFile;
    private long processId = -1;
    // Writer and reader shared by all commands in this session
    private BufferedWriter commandWriter;
    private BufferedReader commandReader;

    // Threaded session variables
    private volatile boolean closed = false;
    // A session that timed out cannot be trusted: the pending output would be read by the
    // next command
    private volatile boolean broken = false;
    private final AtomicBoolean terminationStarted = new AtomicBoolean();
    private final Object closeLock = new Object();
    private final Set<File> temporaryScripts = ConcurrentHashMap.newKeySet();
    private ExecutorService executor;

    //Default PowerShell executable path
    private static final String DEFAULT_WIN_EXECUTABLE = "powershell.exe";
    private static final String DEFAULT_UNIX_EXECUTABLE = "pwsh";

    // Immutable settings are replaced only after every value has been validated.
    private volatile PowerShellSettings settings = new PowerShellSettings(5, 10000, null);

    // Visible for callers that still use the legacy isLastCommandInError() method.
    private volatile PowerShellCommandStatus lastCommandStatus = PowerShellCommandStatus.UNKNOWN;

    /** @deprecated The protocol no longer appends markers to temporary scripts. */
    @Deprecated
    public static final String END_SCRIPT_STRING = "--END-JPOWERSHELL-SCRIPT--";

    // Private constructor. Instance using openSession method
    private PowerShell() {
    }

    /**
     * Replaces the session settings after validating all values. Unspecified keys use
     * {@code jpowershell.properties} or the built-in defaults. Invalid values leave the
     * previous settings untouched.
     *
     * @param config map with waitPause (ms, &gt; 0), maxWait (ms, &gt; 0) and tempFolder
     * @return instance to chain
     * @throws IllegalArgumentException if a value is invalid
     */
    public synchronized PowerShell configuration(Map<String, String> config) {
        int newWaitPause = positiveInt(setting(config, "waitPause"), "waitPause");
        long newMaxWait = positiveLong(setting(config, "maxWait"), "maxWait");
        File newTempFolder = tempFolder(setting(config, "tempFolder"));
        this.settings = new PowerShellSettings(newWaitPause, newMaxWait, newTempFolder);
        return this;
    }

    PowerShellSettings currentSettings() {
        return settings;
    }

    static Charset consoleCharset(boolean windows) {
        return windows ? Charset.defaultCharset() : StandardCharsets.UTF_8;
    }

    private static String setting(Map<String, String> config, String key) {
        String value = config != null ? config.get(key) : null;
        return value != null ? value : PowerShellConfig.getProperty(key);
    }

    private static int positiveInt(String text, String key) {
        try {
            int value = Integer.parseInt(text);
            if (value <= 0) {
                throw new IllegalArgumentException(key + " must be greater than zero: " + text);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " must be a positive integer: " + text, ex);
        }
    }

    private static long positiveLong(String text, String key) {
        try {
            long value = Long.parseLong(text);
            if (value <= 0) {
                throw new IllegalArgumentException(key + " must be greater than zero: " + text);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " must be a positive integer: " + text, ex);
        }
    }

    private static File tempFolder(String path) {
        if (path == null || path.trim().isEmpty()) {
            return null;
        }
        File folder = new File(path);
        if (!folder.isDirectory() || !folder.canWrite()) {
            throw new IllegalArgumentException("tempFolder must be an existing writable directory: " + path);
        }
        return folder;
    }

    /**
     * Creates a session in PowerShell console an returns an instance which allows
     * to execute commands in PowerShell context.<br>
     * It uses the default PowerShell installation in the system.
     *
     * @return an instance of the class
     * @throws PowerShellNotAvailableException if PowerShell is not installed in the system
     */
    public static PowerShell openSession() throws PowerShellNotAvailableException {
        return openSession(null);
    }

    /**
     * Creates a session in PowerShell console an returns an instance which allows
     * to execute commands in PowerShell context.<br>
     * This method allows to define a PowersShell executable path different from default
     *
     * @param customPowerShellExecutablePath the path of powershell executable. If you are using
     *                                       the default installation path, call {@link #openSession()} method instead
     * @return an instance of the class
     * @throws PowerShellNotAvailableException if PowerShell is not installed in the system
     */
    public static PowerShell openSession(String customPowerShellExecutablePath) throws PowerShellNotAvailableException {
        PowerShell powerShell = new PowerShell();

        // Start with default configuration
        powerShell.configuration(null);

        if (customPowerShellExecutablePath != null && customPowerShellExecutablePath.trim().isEmpty()) {
            throw new IllegalArgumentException("PowerShell executable path cannot be blank");
        }
        String powerShellExecutablePath = customPowerShellExecutablePath == null
                ? (OSDetector.isWindows() ? DEFAULT_WIN_EXECUTABLE : DEFAULT_UNIX_EXECUTABLE)
                : customPowerShellExecutablePath;

        return powerShell.initialize(powerShellExecutablePath);
    }

    // Initializes PowerShell console in which we will enter the commands
    private PowerShell initialize(String powerShellExecutablePath) throws PowerShellNotAvailableException {
        boolean initialized = false;
        try {
            this.driverFile = PowerShellDriver.createTempFile();
            Charset charset = consoleCharset(OSDetector.isWindows());
            ProcessBuilder pb;
            if (OSDetector.isWindows()) {
                String codePage = PowerShellCodepage.getIdentifierByCodePageName(charset.name());
                pb = new ProcessBuilder("cmd.exe", "/c", "chcp", codePage, ">", "NUL", "&",
                        powerShellExecutablePath, "-ExecutionPolicy", "Bypass", "-NoLogo", "-NonInteractive",
                        "-NoProfile", "-File", driverFile.getAbsolutePath());
            } else {
                pb = new ProcessBuilder(powerShellExecutablePath, "-NoLogo", "-NonInteractive", "-NoProfile",
                        "-File", driverFile.getAbsolutePath());
            }
            pb.redirectErrorStream(true);
            this.process = pb.start();

            if (process.waitFor(500, TimeUnit.MILLISECONDS)) {
                // Without the output, "Process exited with code 1" hides the reason: a
                // parse error in the driver, a missing executable or a policy problem
                throw new PowerShellNotAvailableException(
                        "Cannot execute PowerShell. Process exited with code " + process.exitValue()
                                + readProcessOutput(process, charset));
            }

            this.commandWriter = new BufferedWriter(new OutputStreamWriter(
                    new BufferedOutputStream(process.getOutputStream()), charset));
            this.commandReader = new BufferedReader(new InputStreamReader(process.getInputStream(), charset));
            this.executor = Executors.newFixedThreadPool(2);

            this.processId = readProcessId();
            if (OSDetector.isWindows() && this.processId <= 0) {
                throw new PowerShellNotAvailableException("Cannot determine the PowerShell process ID");
            }
            checkSessionState();
            initialized = true;
            return this;
        } catch (IOException ex) {
            throw new PowerShellNotAvailableException(
                    "Cannot execute PowerShell. Please make sure that it is installed in your system", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PowerShellNotAvailableException("Interrupted while starting PowerShell", ex);
        } catch (PowerShellNotAvailableException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new PowerShellNotAvailableException("Cannot initialize PowerShell console", ex);
        } finally {
            if (!initialized) {
                this.broken = true;
                close();
            }
        }
    }

    private void deleteDriverFile() {
        if (driverFile != null) {
            try {
                Files.deleteIfExists(driverFile.toPath());
                driverFile = null;
            } catch (IOException ex) {
                logger.log(Level.WARNING, "Cannot delete PowerShell driver " + driverFile, ex);
            }
        }
    }

    private void deleteTemporaryScript(File file) {
        try {
            Files.deleteIfExists(file.toPath());
            temporaryScripts.remove(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Cannot delete temporary script " + file, ex);
        }
    }

    private void deleteTemporaryScripts() {
        for (File file : temporaryScripts) {
            deleteTemporaryScript(file);
        }
    }


    /**
     * Executes a command in this session and waits up to the configured {@code maxWait}.
     * Calls are serialized because the session owns one input/output stream pair.
     * User line breaks, including trailing blank lines, are preserved.
     * <p>
     * The response distinguishes command status from transport failures. A timeout, EOF,
     * broken pipe or interruption invalidates the session; close it before opening another.
     *
     * @param command PowerShell command text
     * @return output and status of the command
     * @throws IllegalStateException if the session is closed or invalidated
     */
    public synchronized PowerShellResponse executeCommand(String command) {
        checkSessionState();
        if (command == null) {
            throw new IllegalArgumentException("Command cannot be null");
        }
        PowerShellSettings currentSettings = currentSettings();
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(currentSettings.maxWait);
        long started = System.nanoTime();
        this.lastCommandStatus = PowerShellCommandStatus.UNKNOWN;

        String id = UUID.randomUUID().toString().replace("-", "");
        String marker = "JPWS-" + id;
        PowerShellCommandProcessor commandProcessor = new PowerShellCommandProcessor(
                commandReader, process, currentSettings.waitPause, marker);
        Future<PowerShellResponse> result = null;
        Future<?> writerResult = null;
        PowerShellResponse response;
        try {
            result = executor.submit(commandProcessor);

            // Writing in another thread keeps the timeout effective even when a large
            // command blocks because the operating system pipe is full.
            String commandToWrite = PowerShellDriver.request(id, command);
            writerResult = executor.submit(() -> {
                try {
                    commandWriter.write(commandToWrite);
                    commandWriter.newLine();
                    commandWriter.flush();
                } catch (IOException ex) {
                    logger.log(Level.SEVERE, "Cannot write command to PowerShell", ex);
                    invalidateSession();
                    throw new UncheckedIOException(ex);
                }
            });

            response = result.get(currentSettings.maxWait, TimeUnit.MILLISECONDS);
            if (!response.isError()) {
                long remaining = timeoutNanos - (System.nanoTime() - started);
                if (remaining <= 0) {
                    throw new TimeoutException("Timed out waiting for the command writer");
                }
                writerResult.get(remaining, TimeUnit.NANOSECONDS);
            }
        } catch (CancellationException | RejectedExecutionException ex) {
            // close() may shut down the executor between submission and completion.
            response = PowerShellResponse.error("", false);
        } catch (TimeoutException ex) {
            response = PowerShellResponse.error("", true);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            response = PowerShellResponse.error("", false);
        } catch (ExecutionException ex) {
            logger.log(Level.SEVERE, "Unexpected error when processing PowerShell command", ex);
            response = PowerShellResponse.error("", false);
        } finally {
            commandProcessor.close();
            if (result != null && !result.isDone()) {
                result.cancel(true);
            }
            if (writerResult != null && !writerResult.isDone()) {
                writerResult.cancel(true);
            }
        }

        if (response.isError()) {
            invalidateSession();
        }
        // Under closeLock so close() cannot be overwritten by a command that was already
        // running: after close() the status is UNKNOWN, not the result of that command
        synchronized (closeLock) {
            if (!this.closed && !this.broken) {
                this.lastCommandStatus = response.getCommandStatus();
            }
        }
        return response;
    }

    /**
     * Executes one command in a new session using the default PowerShell executable.
     *
     * @param command the command to execute
     * @return response with the output and status of the command
     * @throws PowerShellNotAvailableException if PowerShell cannot be started
     */
    public static PowerShellResponse executeSingleCommand(String command) {
        return executeSingleCommand(command, null);
    }

    /**
     * Executes one command in a new session using a custom PowerShell executable.
     *
     * @param command the command to execute
     * @param customPowerShellExecutablePath executable name or path, or {@code null} for the default
     * @return response with the output and status of the command
     * @throws PowerShellNotAvailableException if PowerShell cannot be started
     */
    public static PowerShellResponse executeSingleCommand(String command,
                                                           String customPowerShellExecutablePath) {
        if (command == null) {
            throw new IllegalArgumentException("Command cannot be null");
        }
        try (PowerShell session = PowerShell.openSession(customPowerShellExecutablePath)) {
            return session.executeCommand(command);
        }
    }

    /**
     * Allows to chain command executions providing a more fluent API.<p>
     * <p>
     * This method allows also to optionally handle the response in a closure.
     * <p>
     * Only the first handler is used, and its exceptions are logged instead of
     * propagating; this keeps the behaviour of 3.3.1.
     *
     * @param command   the command to execute
     * @param response  optionally, the response can be handled in a closure
     * @return The {@link PowerShell} instance
     */
    public PowerShell executeCommandAndChain(String command, PowerShellResponseHandler... response) {
        PowerShellResponse powerShellResponse = executeCommand(command);

        if (response.length > 0) {
            handleResponse(response[0], powerShellResponse);
        }

        return this;
    }

    // Handle response in callback way
    private void handleResponse(PowerShellResponseHandler response, PowerShellResponse powerShellResponse) {
        try {
            response.handle(powerShellResponse);
        } catch (Exception ex) {
            logger.log(Level.SEVERE, "PowerShell not available", ex);
        }
    }

    /**
     * Indicates whether the last command reported a failure.
     *
     * @return true when PowerShell reported FAILURE or when the result is UNKNOWN
     * @deprecated Use {@link PowerShellResponse#getCommandStatus()} from each response.
     *             This session-wide method cannot represent UNKNOWN and can become stale
     *             when several threads share a session.
     */
    @Deprecated
    public boolean isLastCommandInError() {
        return this.lastCommandStatus != PowerShellCommandStatus.SUCCESS;
    }

    /**
     * Executes a script directly from its original path, preserving {@code $PSScriptRoot}
     * and relative references.
     *
     * @param scriptPath absolute path or a path relative to the PowerShell current location
     * @return response with the output and status of the script
     */
    public PowerShellResponse executeScript(String scriptPath) {
        return executeScript(scriptPath, "");
    }

    /**
     * Executes a script directly from its original path.
     *
     * @param scriptPath absolute path or a path relative to the PowerShell current location
     * @param params raw PowerShell arguments appended to the invocation
     * @return response with the output and status of the script
     */
    public synchronized PowerShellResponse executeScript(String scriptPath, String params) {
        checkSessionState();
        if (scriptPath == null || scriptPath.trim().isEmpty()) {
            return localError("Script path cannot be blank");
        }

        // Keep the original path so PowerShell resolves relative paths in its own
        // current location. A bare script name needs an explicit current-directory prefix.
        String commandPath = scriptPath;
        if (!new File(scriptPath).isAbsolute() && !scriptPath.contains("/") && !scriptPath.contains("\\")) {
            commandPath = "." + File.separator + scriptPath;
        }

        // Single quotes prevent expansion; embedded quotes are doubled.
        // Params remain intentionally raw PowerShell.
        StringBuilder command = new StringBuilder("& '")
                .append(commandPath.replace("'", "''"))
                .append("'");
        if (params != null && !params.trim().isEmpty()) {
            command.append(' ').append(params);
        }
        return executeCommand(command.toString());
    }

    /**
     * Executes a script read from a resource through a temporary UTF-8 file with BOM.
     * The temporary file is deleted after execution; the caller retains ownership of the reader.
     *
     * @param srcReader source of the script, for example a resource packaged in a JAR
     * @return response with the output and status of the script
     */
    public PowerShellResponse executeScript(BufferedReader srcReader) {
        return executeScript(srcReader, "");
    }

    /**
     * Executes a script read from a resource through a temporary UTF-8 file with BOM.
     * The temporary file is deleted after execution; the caller retains ownership of the reader.
     *
     * @param srcReader source of the script, for example a resource packaged in a JAR
     * @param params raw PowerShell arguments appended to the invocation
     * @return response with the output and status of the script
     */
    public synchronized PowerShellResponse executeScript(BufferedReader srcReader, String params) {
        checkSessionState();
        if (srcReader == null) {
            return localError("Script buffered reader cannot be null");
        }

        File tmpFile = null;
        try {
            tmpFile = writeTempScript(srcReader);
            return executeScript(tmpFile.getAbsolutePath(), params);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Unexpected error while writing temporary PowerShell script", ex);
            return localError("IO error writing temporary script: " + ex.getMessage());
        } finally {
            if (tmpFile != null) {
                deleteTemporaryScript(tmpFile);
            }
        }
    }

    /** Writes a reader as UTF-8 with BOM so Windows PowerShell 5.1 also detects it. */
    private File writeTempScript(BufferedReader srcReader) throws IOException {
        File tmpFile = File.createTempFile("jpowershell_", ".ps1", currentSettings().tempFolder);
        temporaryScripts.add(tmpFile);
        try (BufferedWriter writer = Files.newBufferedWriter(tmpFile.toPath(), StandardCharsets.UTF_8)) {
            writer.write('\uFEFF');
            int first = srcReader.read();
            if (first >= 0 && first != '\uFEFF') {
                writer.write(first);
            }
            char[] buffer = new char[8192];
            int read;
            while ((read = srcReader.read(buffer, 0, buffer.length)) >= 0) {
                writer.write(buffer, 0, read);
            }
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(tmpFile.toPath());
                temporaryScripts.remove(tmpFile);
            } catch (IOException cleanupError) {
                ex.addSuppressed(cleanupError);
            }
            throw ex;
        }
        return tmpFile;
    }

    private PowerShellResponse localError(String message) {
        this.lastCommandStatus = PowerShellCommandStatus.UNKNOWN;
        return PowerShellResponse.error(message, false);
    }

    /**
     * Closes all the resources used to maintain the PowerShell context.
     * This method is idempotent, can cancel an ongoing command and also works after
     * a timeout or a partial initialization. Temporary deletion is retried on later calls.
     */
    @Override
    public void close() {
        synchronized (closeLock) {
            if (this.closed) {
                deleteDriverFile();
                deleteTemporaryScripts();
                return;
            }
            this.closed = true;
            this.lastCommandStatus = PowerShellCommandStatus.UNKNOWN;

            try {
                if (process != null && process.isAlive() && !this.broken && commandWriter != null) {
                    // Closing stdin ends the driver loop without another command round trip.
                    commandWriter.close();
                    if (!process.waitFor(2, TimeUnit.SECONDS)) {
                        terminateProcess();
                    }
                } else {
                    terminateProcess();
                }
            } catch (IOException ex) {
                logger.log(Level.WARNING, "Unexpected error when closing PowerShell", ex);
                terminateProcess();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                terminateProcess();
            } finally {
                if (commandWriter != null) {
                    try {
                        commandWriter.close();
                    } catch (IOException ex) {
                        logger.log(Level.FINE, "Cannot close PowerShell input", ex);
                    }
                }
                if (commandReader != null) {
                    try {
                        commandReader.close();
                    } catch (IOException ex) {
                        logger.log(Level.FINE, "Cannot close PowerShell output", ex);
                    }
                }
                if (this.executor != null) {
                    this.executor.shutdownNow();
                    if (!Thread.currentThread().isInterrupted()) {
                        try {
                            this.executor.awaitTermination(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            logger.log(Level.FINE, "Interrupted while shutting down thread pool", ex);
                        }
                    }
                }
                deleteDriverFile();
                deleteTemporaryScripts();
            }
        }
    }

    private void invalidateSession() {
        if (!this.broken) {
            logger.log(Level.WARNING, "The PowerShell session is no longer usable and has been invalidated."
                    + " Close it and open a new session to keep working.");
        }
        this.broken = true;
        this.lastCommandStatus = PowerShellCommandStatus.UNKNOWN;
        terminateProcess();
        if (this.executor != null) {
            this.executor.shutdownNow();
        }
    }

    private void terminateProcess() {
        if (process == null || !terminationStarted.compareAndSet(false, true)) {
            return;
        }

        boolean restoreInterrupt = Thread.interrupted();
        try {
            // Even if cmd.exe is gone, its PowerShell child and descendants may still live.
            if (!process.isAlive() && !(OSDetector.isWindows() && this.processId > 0)) {
                return;
            }

            logger.log(Level.INFO, "Forcing PowerShell to close. PID: " + this.processId);
            if (OSDetector.isWindows() && this.processId > 0) {
                restoreInterrupt |= killWindowsProcessTree();
            }
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            try {
                if (process.isAlive() && !process.waitFor(500, TimeUnit.MILLISECONDS)) {
                    logger.log(Level.FINE, "PowerShell process did not exit after destroyForcibly()");
                }
            } catch (InterruptedException ex) {
                restoreInterrupt = true;
            }
        } finally {
            if (restoreInterrupt) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean killWindowsProcessTree() {
        Process killer = null;
        boolean interrupted = false;
        try {
            killer = new ProcessBuilder("taskkill.exe", "/PID", Long.toString(this.processId), "/T", "/F")
                    .redirectErrorStream(true)
                    .start();
            if (!killer.waitFor(2, TimeUnit.SECONDS)) {
                killer.destroyForcibly();
                logger.log(Level.WARNING, "taskkill timed out for PowerShell PID " + this.processId);
            } else if (killer.exitValue() != 0) {
                logger.log(Level.WARNING, "taskkill failed for PowerShell PID " + this.processId
                        + " with code " + killer.exitValue());
            }
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Cannot kill the PowerShell process tree for PID " + this.processId, ex);
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            if (killer != null) {
                if (killer.isAlive()) {
                    killer.destroyForcibly();
                }
                try {
                    killer.getInputStream().close();
                } catch (IOException ex) {
                    logger.log(Level.FINE, "Cannot close taskkill output", ex);
                }
            }
        }
        return interrupted;
    }

    private static String readProcessOutput(Process process, Charset charset) {
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), charset))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (output.length() > 0) {
                    output.append(' ');
                }
                output.append(line);
                if (output.length() > 4000) {
                    break;
                }
            }
        } catch (IOException ex) {
            return "";
        }
        return output.length() == 0 ? "" : ": " + output.toString().trim();
    }

    private void checkSessionState() {
        if (this.closed) {
            throw new IllegalStateException("PowerShell is already closed. Please open a new session.");
        }
        if (!this.broken && (process == null || !process.isAlive())) {
            invalidateSession();
        }
        if (this.broken) {
            throw new IllegalStateException("The PowerShell session is no longer usable."
                    + " Please open a new session.");
        }
    }

    // Use PowerShell's $PID to recover the process identifier without mixing it
    // with digits that may appear in warnings or error messages.
    private long readProcessId() {
        PowerShellResponse response = executeCommand("$PID");
        String commandOutput = response.getCommandOutput().trim();
        if (!response.isError() && commandOutput.matches("[0-9]+")) {
            try {
                return Long.valueOf(commandOutput);
            } catch (NumberFormatException ex) {
                logger.log(Level.FINE, "Invalid PowerShell PID: " + commandOutput, ex);
            }
        }
        throw new PowerShellNotAvailableException("Cannot determine the PowerShell process ID: status="
                + response.getCommandStatus() + ", error=" + response.isError()
                + ", output=" + abbreviate(commandOutput));
    }

    private static String abbreviate(String text) {
        return text.length() <= 400 ? text : text.substring(0, 400) + "...";
    }

}
