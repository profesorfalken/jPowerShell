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

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * This API allows to open a session into PowerShell console and launch different commands.<br>
 * This class cannot be instantiated directly. Please use instead the method
 * PowerShell.openSession() and call the commands using the returned instance.
 * <p>
 * Once the session is finished it should be closed in order to free resources.
 * For doing that, you can either call manually close() or implement a try with resources as
 * it implements {@link AutoCloseable}.
 *
 * @author Javier Garcia Alonso
 */
public class PowerShell implements AutoCloseable {

    //Declare logger
    private static final Logger logger = Logger.getLogger(PowerShell.class.getName());

    // Process to store PowerShell session
    private Process p;
    private File driverFile;
    //PID of the process
    private long pid = -1;
    // Writer and reader shared by all commands in this session
    private BufferedWriter commandWriter;
    private BufferedReader commandReader;

    // Threaded session variables
    private volatile boolean closed = false;
    // A session that timed out cannot be trusted: the pending output would be read by the
    // next command
    private volatile boolean broken = false;
    private final AtomicBoolean terminationStarted = new AtomicBoolean();
    private ExecutorService threadpool;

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
            String codePage = PowerShellCodepage.getIdentifierByCodePageName(Charset.defaultCharset().name());
            ProcessBuilder pb;
            if (OSDetector.isWindows()) {
                pb = new ProcessBuilder("cmd.exe", "/c", "chcp", codePage, ">", "NUL", "&",
                        powerShellExecutablePath, "-ExecutionPolicy", "Bypass", "-NoLogo", "-NonInteractive",
                        "-NoProfile", "-File", driverFile.getAbsolutePath());
            } else {
                pb = new ProcessBuilder(powerShellExecutablePath, "-NoLogo", "-NonInteractive", "-NoProfile",
                        "-File", driverFile.getAbsolutePath());
            }
            pb.redirectErrorStream(true);
            this.p = pb.start();

            if (p.waitFor(500, TimeUnit.MILLISECONDS)) {
                throw new PowerShellNotAvailableException(
                        "Cannot execute PowerShell. Process exited with code " + p.exitValue());
            }

            Charset charset = Charset.defaultCharset();
            this.commandWriter = new BufferedWriter(new OutputStreamWriter(
                    new BufferedOutputStream(p.getOutputStream()), charset));
            this.commandReader = new BufferedReader(new InputStreamReader(p.getInputStream(), charset));
            this.threadpool = Executors.newFixedThreadPool(2);

            this.pid = getPID();
            if (OSDetector.isWindows() && this.pid <= 0) {
                throw new PowerShellNotAvailableException("Cannot determine the PowerShell process ID");
            }
            checkState();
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


    /**
     * Execute a PowerShell command.
     * <p>
     * This method launch a thread which will be executed in the already created
     * PowerShell console context
     *
     * <p>
     * The response is delimited by a marker printed by PowerShell after the command, so
     * the output is returned complete even when it arrives in several chunks. Line breaks
     * belonging to the command output, including trailing blank lines, are preserved.
     * <p>
     * Calls are serialized: the session owns a single stdin/stdout pair, so two commands
     * running at the same time would interleave their output and markers.
     * <p>
     * When the command does not finish within the configured {@code maxWait}, the session
     * is left out of sync with the console: the response has {@code isTimeout()} set and
     * the session is invalidated, so any later call throws {@link IllegalStateException}.
     * Call {@code close()} to release its resources and open a new session to continue.
     *
     * @param command the command to call. Ex: dir
     * @return PowerShellResponse the information returned by powerShell
     */
    public synchronized PowerShellResponse executeCommand(String command) {
        checkState();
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
                commandReader, p, currentSettings.waitPause, marker);
        Future<PowerShellResponse> result = threadpool.submit(commandProcessor);

        // Writing in another thread keeps the timeout effective even when a large
        // command blocks because the operating system pipe is full.
        String commandToWrite = PowerShellDriver.request(id, command);
        Future<?> writerResult = threadpool.submit(() -> {
            try {
                commandWriter.write(commandToWrite);
                commandWriter.newLine();
                commandWriter.flush();
            } catch (IOException ex) {
                logger.log(Level.SEVERE, "Cannot write command to PowerShell", ex);
                markBroken();
                throw new UncheckedIOException(ex);
            }
        });

        PowerShellResponse response;
        try {
            response = result.get(currentSettings.maxWait, TimeUnit.MILLISECONDS);
            if (!response.isError()) {
                long remaining = timeoutNanos - (System.nanoTime() - started);
                if (remaining <= 0) {
                    throw new TimeoutException("Timed out waiting for the command writer");
                }
                writerResult.get(remaining, TimeUnit.NANOSECONDS);
            }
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
            if (!result.isDone()) {
                result.cancel(true);
            }
            if (!writerResult.isDone()) {
                writerResult.cancel(true);
            }
        }

        if (response.isError()) {
            markBroken();
        }
        this.lastCommandStatus = response.getCommandStatus();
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
     * This method allows also to optionally handle the response in a closure
     *
     * @param command         the command to execute
     * @param responseHandlers optional callbacks; every callback receives the same response
     * @return The {@link PowerShell} instance
     */
    public PowerShell executeCommandAndChain(String command, PowerShellResponseHandler... responseHandlers) {
        PowerShellResponse powerShellResponse = executeCommand(command);

        if (responseHandlers != null) {
            for (PowerShellResponseHandler handler : responseHandlers) {
                if (handler == null) {
                    throw new IllegalArgumentException("Response handler cannot be null");
                }
                handler.handle(powerShellResponse);
            }
        }

        return this;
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
                try {
                    Files.deleteIfExists(tmpFile.toPath());
                } catch (IOException ex) {
                    logger.log(Level.WARNING, "Cannot delete temporary script " + tmpFile, ex);
                }
            }
        }
    }

    /** Writes a reader as UTF-8 with BOM so Windows PowerShell 5.1 also detects it. */
    private File writeTempScript(BufferedReader srcReader) throws IOException {
        File tmpFile = File.createTempFile("jpowershell_", ".ps1", currentSettings().tempFolder);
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
     * This method is idempotent and also works after a timeout or a partial initialization.
     */
    @Override
    public synchronized void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;

        try {
            if (p != null && p.isAlive() && !this.broken && commandWriter != null) {
                // Closing stdin ends the driver loop without another command round trip.
                commandWriter.close();
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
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
            if (this.threadpool != null) {
                this.threadpool.shutdownNow();
                if (!Thread.currentThread().isInterrupted()) {
                    try {
                        this.threadpool.awaitTermination(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        logger.log(Level.FINE, "Interrupted while shutting down thread pool", ex);
                    }
                }
            }
            deleteDriverFile();
        }
    }

    private void markBroken() {
        if (!this.broken) {
            logger.log(Level.WARNING, "The PowerShell session is no longer usable and has been invalidated."
                    + " Close it and open a new session to keep working.");
        }
        this.broken = true;
        terminateProcess();
        if (this.threadpool != null) {
            this.threadpool.shutdownNow();
        }
    }

    private void terminateProcess() {
        if (p == null || !p.isAlive() || !terminationStarted.compareAndSet(false, true)) {
            return;
        }

        logger.log(Level.INFO, "Forcing PowerShell to close. PID: " + this.pid);
        if (OSDetector.isWindows() && this.pid > 0) {
            killWindowsProcessTree();
        }
        if (p.isAlive()) {
            p.destroyForcibly();
        }
        try {
            if (p.isAlive() && !p.waitFor(500, TimeUnit.MILLISECONDS)) {
                logger.log(Level.FINE, "PowerShell process did not exit after destroyForcibly()");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void killWindowsProcessTree() {
        Process killer = null;
        try {
            killer = new ProcessBuilder("taskkill.exe", "/PID", Long.toString(this.pid), "/T", "/F")
                    .redirectErrorStream(true)
                    .start();
            if (!killer.waitFor(2, TimeUnit.SECONDS)) {
                killer.destroyForcibly();
                logger.log(Level.WARNING, "taskkill timed out for PowerShell PID " + this.pid);
            } else if (killer.exitValue() != 0) {
                logger.log(Level.WARNING, "taskkill failed for PowerShell PID " + this.pid
                        + " with code " + killer.exitValue());
            }
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Cannot kill the PowerShell process tree for PID " + this.pid, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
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
    }

    private void checkState() {
        if (this.closed) {
            throw new IllegalStateException("PowerShell is already closed. Please open a new session.");
        }
        if (!this.broken && (p == null || !p.isAlive())) {
            markBroken();
        }
        if (this.broken) {
            throw new IllegalStateException("The PowerShell session is no longer usable."
                    + " Please open a new session.");
        }
    }

    // Use PowerShell's $PID to recover the process identifier without mixing it
    // with digits that may appear in warnings or error messages.
    private long getPID() {
        PowerShellResponse response = executeCommand("$PID");
        String commandOutput = response.getCommandOutput().trim();
        if (!response.isError() && commandOutput.matches("[0-9]+")) {
            try {
                return Long.valueOf(commandOutput);
            } catch (NumberFormatException ex) {
                logger.log(Level.FINE, "Invalid PowerShell PID: " + commandOutput, ex);
            }
        }
        return -1;
    }

}
