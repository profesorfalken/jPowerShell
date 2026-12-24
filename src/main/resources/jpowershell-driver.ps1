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
        } elseif ($null -ne $__jpwsAst.Find({
            param($__jpwsNode)
            $__jpwsNode -is [System.Management.Automation.Language.ExitStatementAst] -or
            $__jpwsNode -is [System.Management.Automation.Language.BreakStatementAst] -or
            $__jpwsNode -is [System.Management.Automation.Language.ContinueStatementAst]
        }, $true)) {
            # The SDK does not expose a reliable runtime state for these statements.
            # Fail closed instead of risking a false success.
            $__jpwsStatus = 'UNKNOWN'
        } else {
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
