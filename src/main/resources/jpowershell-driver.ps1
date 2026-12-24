# Input: one "<id> <base64-command>" request per line.
# Output: command output, a separator and "JPWS-<id>:True|False|UNKNOWN".
# The loop owns formatting so the host cannot emit late output after a trailer.
while (($__jpwsRequest = [System.Console]::In.ReadLine()) -ne $null) {
    $__jpwsSeparator = $__jpwsRequest.IndexOf(' ')
    $__jpwsId = $__jpwsRequest.Substring(0, $__jpwsSeparator)
    $__jpwsText = [System.Text.Encoding]::UTF8.GetString(
        [System.Convert]::FromBase64String($__jpwsRequest.Substring($__jpwsSeparator + 1)))
    $__jpwsStatus = 'UNKNOWN'

    try {
        $__jpwsCommand = [System.Management.Automation.ScriptBlock]::Create($__jpwsText)
        # Dot-sourcing preserves the session. The wrapper captures $? before formatting.
        . { . $__jpwsCommand; $__jpwsStatus = $? } | Microsoft.PowerShell.Core\Out-Default
    } catch {
        [System.Console]::Error.WriteLine($_.ToString())
        [System.Console]::Error.Flush()
        $__jpwsStatus = $false
    } finally {
        [System.Console]::Out.WriteLine()
        [System.Console]::Out.WriteLine('JPWS-' + $__jpwsId + ':' + $__jpwsStatus)
        [System.Console]::Out.Flush()

        # Remove only our variables; user variables and functions remain in the session.
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsStatus')
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsCommand')
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsText')
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsId')
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsSeparator')
        $ExecutionContext.SessionState.PSVariable.Remove('__jpwsRequest')
    }
}
