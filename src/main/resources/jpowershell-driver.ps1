# Copyright 2016-2026 Javier Garcia Alonso.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Executes user commands in a dedicated runspace, isolated from this driver.
# Input: one "<id> <base64-command>" request per line.
# Output: command output and streams, a separator and "JPWS-<id>:True|False|UNKNOWN".
$__jpwsRunspace = [System.Management.Automation.Runspaces.RunspaceFactory]::CreateRunspace()
$__jpwsRunspace.Open()

# The protocol owns its writer. Console.Out is global and mutable: a command that calls
# [Console]::SetOut or changes OutputEncoding used to make the trailer disappear and turn
# a finished command into a timeout.
$__jpwsStdout = New-Object System.IO.StreamWriter(
    [System.Console]::OpenStandardOutput(), [System.Console]::OutputEncoding)
$__jpwsStdout.NewLine = [System.Console]::Out.NewLine
$__jpwsStdout.AutoFlush = $true

while (($__jpwsRequest = [System.Console]::In.ReadLine()) -ne $null) {
    $__jpwsSeparator = $__jpwsRequest.IndexOf(' ')
    $__jpwsId = $__jpwsRequest.Substring(0, $__jpwsSeparator)
    $__jpwsText = [System.Text.Encoding]::UTF8.GetString(
        [System.Convert]::FromBase64String($__jpwsRequest.Substring($__jpwsSeparator + 1)))
    $__jpwsStatus = 'UNKNOWN'
    $__jpwsPs = $null

    try {
        $__jpwsTokens = $null
        $__jpwsParseErrors = $null
        $__jpwsAst = [System.Management.Automation.Language.Parser]::ParseInput(
            $__jpwsText, [ref]$__jpwsTokens, [ref]$__jpwsParseErrors)

        if ($__jpwsParseErrors.Count -gt 0) {
            foreach ($__jpwsError in $__jpwsParseErrors) {
                $__jpwsStdout.WriteLine($__jpwsError.Message)
            }
            $__jpwsStatus = $false
        } else {
            $__jpwsPs = [System.Management.Automation.PowerShell]::Create()
            $__jpwsPs.Runspace = $__jpwsRunspace
            [void]$__jpwsPs.AddScript($__jpwsText)

            # Invoke() drops the objects collected so far when the script throws a
            # terminating error; the overload that fills a list keeps them
            $__jpwsCollected = New-Object 'System.Collections.Generic.List[object]'
            $__jpwsInvokeError = $null
            try {
                [void]$__jpwsPs.Invoke[object]($null, $__jpwsCollected)
            } catch {
                $__jpwsInvokeError = $_
            }

            if ($__jpwsPs.HadErrors -or $null -ne $__jpwsInvokeError) {
                $__jpwsStatus = $false
            } else {
                $__jpwsStatus = $true
            }

            # Format and render every stream inside this response, never as late CLIXML.
            $__jpwsCollected | Microsoft.PowerShell.Utility\Out-String | ForEach-Object {
                $__jpwsStdout.Write($_)
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Error) {
                $__jpwsStdout.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Warning) {
                $__jpwsStdout.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Verbose) {
                $__jpwsStdout.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Debug) {
                $__jpwsStdout.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Information) {
                $__jpwsStdout.WriteLine($__jpwsRecord.ToString())
            }
            if ($null -ne $__jpwsInvokeError) {
                $__jpwsStdout.WriteLine($__jpwsInvokeError.ToString())
            }
        }
    } catch {
        $__jpwsStdout.WriteLine($_.ToString())
        $__jpwsStatus = $false
    } finally {
        if ($__jpwsRunspace.RunspaceAvailability -ne 'Available') {
            $__jpwsStatus = 'UNKNOWN'
        }
        if ($null -ne $__jpwsPs) { $__jpwsPs.Dispose() }
        $__jpwsStdout.WriteLine()
        $__jpwsStdout.WriteLine('JPWS-' + $__jpwsId + ':' + $__jpwsStatus)
        $__jpwsStdout.Flush()
    }
}

$__jpwsStdout.Flush()
$__jpwsStdout.Dispose()
$__jpwsRunspace.Dispose()
