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
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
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
    private ExecutorService threadpool;

    //Default PowerShell executable path
    private static final String DEFAULT_WIN_EXECUTABLE = "powershell.exe";
    private static final String DEFAULT_UNIX_EXECUTABLE = "pwsh";

    // Config values
    private int waitPause = 5;
    private long maxWait = 10000;
    private File tempFolder = null;

    // Visible for callers that still use the legacy isLastCommandInError() method.
    private volatile PowerShellCommandStatus lastCommandStatus = PowerShellCommandStatus.UNKNOWN;

    /** @deprecated The protocol no longer appends markers to temporary scripts. */
    @Deprecated
    public static final String END_SCRIPT_STRING = "--END-JPOWERSHELL-SCRIPT--";

    // Private constructor. Instance using openSession method
    private PowerShell() {
    }

    /**
     * Allows to override jPowerShell configuration using a map of key/value <br>
     * Default values are taken from file <i>jpowershell.properties</i>, which can
     * be replaced just setting it on project classpath
     * <p>
     * The values that can be overridden are:
     * <ul>
     * <li>waitPause: the pause in ms between each loop pooling for a response.
     * Default value is 10</li>
     * <li>maxWait: the maximum wait in ms for the command to execute. Default value
     * is 10000</li>
     * </ul>
     *
     * @param config map with the configuration in key/value format
     * @return instance to chain
     */
    public PowerShell configuration(Map<String, String> config) {
        try {
            this.waitPause = Integer
                    .valueOf((config != null && config.get("waitPause") != null) ? config.get("waitPause")
                            : PowerShellConfig.getConfig().getProperty("waitPause"));
            this.maxWait = Long.valueOf((config != null && config.get("maxWait") != null) ? config.get("maxWait")
                    : PowerShellConfig.getConfig().getProperty("maxWait"));
            this.tempFolder = (config != null && config.get("tempFolder") != null) ? getTempFolder(config.get("tempFolder"))
                    : getTempFolder(PowerShellConfig.getConfig().getProperty("tempFolder"));
        } catch (NumberFormatException nfe) {
            logger.log(Level.SEVERE,
                    "Could not read configuration. Using default values.", nfe);
        }
        return this;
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
        String codePage = PowerShellCodepage.getIdentifierByCodePageName(Charset.defaultCharset().name());
        ProcessBuilder pb;

        //Start powershell executable in process
        if (OSDetector.isWindows()) {
            pb = new ProcessBuilder("cmd.exe", "/c", "chcp", codePage, ">", "NUL", "&", powerShellExecutablePath,
                    "-ExecutionPolicy", "Bypass", "-NoExit", "-NoProfile", "-Command", "-");
        } else {
            pb = new ProcessBuilder(powerShellExecutablePath, "-nologo", "-noexit", "-noninteractive",
                    "-noprofile", "-Command", "-");
        }

        //Merge standard and error streams
        pb.redirectErrorStream(true);

        try {
            //Launch process
            p = pb.start();

            // A short wait detects an executable that exits immediately (wrong path, missing
            // runtime). Waiting longer is pointless: a healthy PowerShell never exits, so the
            // old 5 second wait was paid in full on every single session.
            if (p.waitFor(500, TimeUnit.MILLISECONDS)) {
                throw new PowerShellNotAvailableException(
                        "Cannot execute PowerShell. Process exited with code " + p.exitValue());
            }
        } catch (IOException ex) {
            throw new PowerShellNotAvailableException(
                    "Cannot execute PowerShell. Please make sure that it is installed in your system", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PowerShellNotAvailableException(
                    "Interrupted while starting PowerShell", ex);
        }

        Charset charset = Charset.defaultCharset();
        this.commandWriter = new BufferedWriter(new OutputStreamWriter(
                new BufferedOutputStream(p.getOutputStream()), charset));
        this.commandReader = new BufferedReader(new InputStreamReader(p.getInputStream(), charset));

        // Init thread pool. 2 threads are needed: one to write and read console and the other to close it
        this.threadpool = Executors.newFixedThreadPool(2);

        // Get and store the PID of the process and verify that the console answered.
        this.pid = getPID();
        checkState();

        return this;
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
        this.lastCommandStatus = PowerShellCommandStatus.UNKNOWN;

        String id = UUID.randomUUID().toString().replace("-", "");
        String marker = "JPWS-" + id;
        PowerShellCommandProcessor commandProcessor = new PowerShellCommandProcessor(
                commandReader, p, waitPause, marker);
        Future<PowerShellResponse> result = threadpool.submit(commandProcessor);

        // Writing in another thread keeps the timeout effective even when a large
        // command blocks because the operating system pipe is full.
        String commandToWrite = createDriverCommand(command, id, marker);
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

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWait);
        PowerShellResponse response;
        try {
            response = result.get(maxWait, TimeUnit.MILLISECONDS);
            if (!response.isError()) {
                long remaining = deadline - System.nanoTime();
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
     * Builds one self-contained PowerShell line. The inner finally captures $? before
     * Out-Default formats the output inside the driver, so no formatted output can arrive
     * after the trailer. Dot-sourcing still preserves the interactive session state.
     */
    private static String createDriverCommand(String command, String id, String marker) {
        String statusName = "__jpwsStatus" + id;
        String commandName = "__jpwsCommand" + id;
        String capturedName = "__jpwsCaptured" + id;
        String statusVariable = "$" + statusName;
        String commandVariable = "$" + commandName;
        String capturedVariable = "$" + capturedName;
        String wrappedCommand = "try {\n" + command + "\n} finally {\n"
                + capturedVariable + " = $?\n}";
        String encoded = Base64.getEncoder().encodeToString(
                wrappedCommand.getBytes(StandardCharsets.UTF_8));

        return statusVariable + " = 'UNKNOWN'; " + capturedVariable + " = 'UNKNOWN'; try { "
                + commandVariable + " = [System.Management.Automation.ScriptBlock]::Create("
                + "[System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('"
                + encoded + "'))); . " + commandVariable
                + " | Microsoft.PowerShell.Core\\Out-Default; "
                + statusVariable + " = " + capturedVariable + "; "
                + "} catch { [System.Console]::Error.WriteLine($_.ToString()); "
                + statusVariable + " = $false } finally { "
                + "[System.Console]::Out.WriteLine(); "
                + "[System.Console]::Out.WriteLine('" + marker + ":' + " + statusVariable + "); "
                + "$ExecutionContext.SessionState.PSVariable.Remove('" + statusName + "'); "
                + "$ExecutionContext.SessionState.PSVariable.Remove('" + capturedName + "'); "
                + "$ExecutionContext.SessionState.PSVariable.Remove('" + commandName + "') }";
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
     * Executed the provided PowerShell script in PowerShell console and gets
     * result.
     *
     * @param scriptPath the full path of the script
     * @return response with the output of the command
     */
    public PowerShellResponse executeScript(String scriptPath) {
        return executeScript(scriptPath, "");
    }

    /**
     * Executed the provided PowerShell script in PowerShell console and gets
     * result.
     *
     * @param scriptPath the full path of the script
     * @param params     the parameters of the script
     * @return response with the output of the command
     */
    @SuppressWarnings("WeakerAccess")
    public PowerShellResponse executeScript(String scriptPath, String params) {
        try (BufferedReader srcReader = new BufferedReader(new FileReader(new File(scriptPath)))) {
            return executeScript(srcReader, params);
        } catch (FileNotFoundException fnfex) {
            logger.log(Level.SEVERE,
                    "Unexpected error when processing PowerShell script: file not found", fnfex);
            return PowerShellResponse.error("Wrong script path: " + scriptPath, false);
        } catch (IOException ioe) {
            logger.log(Level.SEVERE,
                    "Unexpected error when processing PowerShell script", ioe);
            return PowerShellResponse.error("IO error reading: " + scriptPath, false);
        }
    }

    /**
     * Execute the provided PowerShell script in PowerShell console and gets
     * result.
     *
     * @param srcReader the script as BufferedReader (when loading File from jar)
     * @return response with the output of the command
     */
    public PowerShellResponse executeScript(BufferedReader srcReader) {
        return executeScript(srcReader, "");
    }

    /**
     * Execute the provided PowerShell script in PowerShell console and gets
     * result.
     *
     * @param srcReader the script as BufferedReader (when loading File from jar)
     * @param params    the parameters of the script
     * @return response with the output of the command
     */
    public PowerShellResponse executeScript(BufferedReader srcReader, String params) {
        PowerShellResponse response;
        if (srcReader != null) {
            File tmpFile = createWriteTempFile(srcReader);
            if (tmpFile != null) {
                try {
                    // The call operator is required: a quoted path at the beginning of a
                    // line is an expression, not a command, and an unquoted one breaks as
                    // soon as the path contains a space (#23, #58)
                    response = executeCommand("& \"" + tmpFile.getAbsolutePath() + "\" " + params);
                } finally {
                    // The session may be broken after a timeout: the temporary script has
                    // to be removed even then
                    if (!tmpFile.delete()) {
                        logger.log(Level.FINE, "Cannot delete temporary script " + tmpFile);
                    }
                }
            } else {
                response = PowerShellResponse.error("Cannot create temp script file!", false);
            }
        } else {
            logger.log(Level.SEVERE, "Script buffered reader is null!");
            response = PowerShellResponse.error("Script buffered reader is null!", false);
        }

        return response;
    }

    // Writes a temp powershell script file based on the srcReader
    private File createWriteTempFile(BufferedReader srcReader) {

        BufferedWriter tmpWriter = null;
        File tmpFile = null;

        try {
            tmpFile = File.createTempFile("psscript_" + new Date().getTime(), ".ps1", this.tempFolder);
            if (!tmpFile.exists()) {
                return null;
            }

            tmpWriter = new BufferedWriter(new FileWriter(tmpFile));
            String line;
            while (srcReader != null && (line = srcReader.readLine()) != null) {
                tmpWriter.write(line);
                tmpWriter.newLine();
            }

            tmpWriter.flush();
        } catch (IOException ioex) {
            logger.log(Level.SEVERE,
                    "Unexpected error while writing temporary PowerShell script", ioex);
        } finally {
            try {
                if (tmpWriter != null) {
                    tmpWriter.close();
                }
            } catch (IOException ex) {
                logger.log(Level.SEVERE,
                        "Unexpected error when processing temporary PowerShell script", ex);
            }
        }

        return tmpFile;
    }

    /**
     * Closes all the resources used to maintain the PowerShell context
     */
    @Override
    public synchronized void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;

        try {
            if (p != null && p.isAlive() && !this.broken && commandWriter != null) {
                commandWriter.write("exit");
                commandWriter.newLine();
                commandWriter.flush();
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    // A process that does not answer to "exit" is killed directly: the old
                    // implementation shelled out to taskkill.exe, which does not exist
                    // outside Windows
                    logger.log(Level.INFO, "Forcing PowerShell to close. PID: " + this.pid);
                    p.destroyForcibly();
                }
            }
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Unexpected error when closing PowerShell", ex);
            if (p != null) {
                p.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (p != null) {
                p.destroyForcibly();
            }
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
                    logger.log(Level.SEVERE, "Unexpected error when closing streams", ex);
                }
            }
            if (this.threadpool != null) {
                this.threadpool.shutdownNow();
                try {
                    this.threadpool.awaitTermination(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    logger.log(Level.SEVERE, "Unexpected error when shutting down thread pool", ex);
                }
            }
        }
    }

    // Marks the session as unusable and kills the process behind it
    private void markBroken() {
        this.broken = true;
        logger.log(Level.WARNING, "The PowerShell session is no longer usable and has been invalidated."
                + " Close it and open a new session to keep working.");
        if (p != null && p.isAlive()) {
            p.destroyForcibly();
        }
        // The two threads of the pool are not daemons: without this an abandoned session
        // keeps the JVM alive even though the process is gone
        if (this.threadpool != null) {
            this.threadpool.shutdownNow();
        }
    }

    //Checks if PowerShell have been already closed
    private void checkState() {
        if (this.closed) {
            throw new IllegalStateException("PowerShell is already closed. Please open a new session.");
        }

        // The process can be gone because a script called exit or because it crashed: from
        // here on every command would return an empty response as if it had run
        if (!this.broken && (p == null || !p.isAlive())) {
            this.broken = true;
            logger.log(Level.WARNING, "The PowerShell process is no longer running. Open a new session.");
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

    //Return the temp folder File object or null if the path does not exist
    private File getTempFolder(String tempPath) {
        if (tempPath != null) {
            File folder = new File(tempPath);
            if (folder.exists()) {
                return folder;
            }
        }
        return null;
    }
}
