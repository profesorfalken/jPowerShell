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

/**
 * Immutable result of a PowerShell command.
 */
public class PowerShellResponse {

    private final boolean error;
    private final String commandOutput;
    private final boolean timeout;
    private final PowerShellCommandStatus commandStatus;

    PowerShellResponse(boolean error, String commandOutput, boolean timeout,
                       PowerShellCommandStatus commandStatus) {
        this.error = error;
        this.commandOutput = commandOutput;
        this.timeout = timeout;
        this.commandStatus = commandStatus;
    }

    static PowerShellResponse error(String commandOutput, boolean timeout) {
        return new PowerShellResponse(true, commandOutput, timeout, PowerShellCommandStatus.UNKNOWN);
    }

    /**
     * Returns {@code true} when the library could not obtain a complete response,
     * for example because of a timeout, a broken pipe or a terminated process.
     * Command errors reported by PowerShell are exposed by {@link #getCommandStatus()}.
     *
     * @return true if the response is incomplete or unreliable
     */
    public boolean isError() {
        return error;
    }

    /**
     * Retrieves the content returned by the executed command.
     *
     * @return command output, never {@code null}
     */
    public String getCommandOutput() {
        return commandOutput;
    }

    /**
     * Returns whether the command exceeded the configured timeout.
     *
     * @return true if the command timed out
     */
    public boolean isTimeout() {
        return timeout;
    }

    /**
     * Returns the result reported by PowerShell. Unlike {@link #isError()}, this
     * distinguishes a command failure from a failure of the communication layer.
     *
     * @return SUCCESS, FAILURE or UNKNOWN when no trustworthy status was received
     */
    public PowerShellCommandStatus getCommandStatus() {
        return commandStatus;
    }
}
