# Copyright 2016-2026 Javier Garcia Alonso.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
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
                [System.Console]::Out.WriteLine($__jpwsError.Message)
            }
            $__jpwsStatus = $false
        } else {
            # Replace exit statements from the end so AST offsets remain valid. Environment.Exit
            # cannot be caught by user code; only an executed branch terminates the process.
            $__jpwsAllExits = @($__jpwsAst.FindAll({
                param($__jpwsNode)
                $__jpwsNode -is [System.Management.Automation.Language.ExitStatementAst]
            }, $true))
            # Keep only outermost exits; nested extents would otherwise overlap after replacement.
            $__jpwsExits = @()
            foreach ($__jpwsExit in $__jpwsAllExits) {
                $__jpwsContained = $false
                foreach ($__jpwsOther in $__jpwsAllExits) {
                    if ($__jpwsOther.Extent.StartOffset -lt $__jpwsExit.Extent.StartOffset -and
                        $__jpwsOther.Extent.EndOffset -ge $__jpwsExit.Extent.EndOffset) {
                        $__jpwsContained = $true
                        break
                    }
                }
                if (-not $__jpwsContained) { $__jpwsExits += $__jpwsExit }
            }
            for ($__jpwsIndex = $__jpwsExits.Count - 1; $__jpwsIndex -ge 0; $__jpwsIndex--) {
                $__jpwsStart = $__jpwsExits[$__jpwsIndex].Extent.StartOffset
                $__jpwsLength = $__jpwsExits[$__jpwsIndex].Extent.EndOffset - $__jpwsStart
                # The original expression and exit code are intentionally not preserved:
                # Java exposes UNKNOWN and invalidates the session instead of a process code.
                $__jpwsText = $__jpwsText.Remove($__jpwsStart, $__jpwsLength).Insert(
                    $__jpwsStart, '[System.Environment]::Exit(0)')
            }

            $__jpwsPs = [System.Management.Automation.PowerShell]::Create()
            $__jpwsPs.Runspace = $__jpwsRunspace
            [void]$__jpwsPs.AddScript($__jpwsText)
            $__jpwsOutput = $__jpwsPs.Invoke()
            if ($__jpwsPs.HadErrors) { $__jpwsStatus = $false } else { $__jpwsStatus = $true }

            # Format and render every stream inside this response, never as late CLIXML.
            $__jpwsOutput | Microsoft.PowerShell.Utility\Out-String | ForEach-Object {
                [System.Console]::Out.Write($_)
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Error) {
                [System.Console]::Out.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Warning) {
                [System.Console]::Out.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Verbose) {
                [System.Console]::Out.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Debug) {
                [System.Console]::Out.WriteLine($__jpwsRecord.ToString())
            }
            foreach ($__jpwsRecord in $__jpwsPs.Streams.Information) {
                [System.Console]::Out.WriteLine($__jpwsRecord.ToString())
            }
        }
    } catch {
        [System.Console]::Out.WriteLine($_.ToString())
        $__jpwsStatus = $false
    } finally {
        if ($__jpwsRunspace.RunspaceAvailability -ne 'Available') {
            $__jpwsStatus = 'UNKNOWN'
        }
        if ($null -ne $__jpwsPs) { $__jpwsPs.Dispose() }
        [System.Console]::Out.WriteLine()
        [System.Console]::Out.WriteLine('JPWS-' + $__jpwsId + ':' + $__jpwsStatus)
        [System.Console]::Out.Flush()
    }
}

$__jpwsRunspace.Dispose()
