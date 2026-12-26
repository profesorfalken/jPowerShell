# Changelog

## 4.0.0 (2026-12-26)

### Migration from 3.3.1

This is a major release because it changes public response and execution semantics:

- `PowerShellResponse` adds `getCommandStatus()` (`SUCCESS`, `FAILURE`, `UNKNOWN`). `isError()` still means an incomplete or unreliable response and is now also true when the process dies; `getCommandStatus()` distinguishes a command failure from a transport problem. `isLastCommandInError()` is deprecated and reports true for `UNKNOWN`.
- Invalid configuration values throw `IllegalArgumentException` and leave previous settings unchanged instead of being logged and partially applied.
- A missing script normally returns `FAILURE` while keeping the session usable, instead of the previous local error response.
- Hosting, formatting, buffering, stream ordering and `exit` follow the dedicated runspace semantics documented in README.

Compatibility clarifications:

- `PowerShellNotAvailableException` was already an unchecked `RuntimeException` in 3.3.1. Its Javadoc was corrected and a `serialVersionUID` was added; its hierarchy did not change.
- `executeCommandAndChain` retains the original 3.3.1 behavior: only the first callback is used and callback exceptions are logged.
- `executeCommand(null)` throws `IllegalArgumentException` (3.3.1 sent the text `null`); `executeScript(null)` returns an `UNKNOWN` response (3.3.1 threw `NullPointerException`).
- A native command that writes to stderr and exits with 0 now yields `FAILURE`; 3.3.1 reported no error.
- The text of an error in the output keeps the PowerShell message; the `At line:...` position prefix is no longer included.

### Added

- `PowerShellCommandStatus` and `PowerShellResponse.getCommandStatus()` with `SUCCESS`, `FAILURE` and `UNKNOWN`.
- `executeSingleCommand(command, executable)` for one-shot commands with a custom executable.
- Immutable, atomically validated session settings, preventing partially applied configurations.
- A packaged PowerShell driver with a dedicated user runspace, isolated protocol variables and captured streams.
- Cross-platform functional tests, lifecycle tests, JaCoCo checks and CI for JDK 8/11/17/21 on Ubuntu and Windows, plus pwsh on Windows. macOS is supported at runtime with `pwsh` but is not in the CI matrix.
- Documentation and a regression test for the unsupported interactive console input channel.

### Fixed

- Incomplete responses, EOF, actual process termination, malformed trailers, split CRLF and read/write/interruption failures can no longer look like successful commands.
- Unix console I/O is always UTF-8, independent of the JVM default charset, preventing silent non-ASCII corruption. Trailer-aware framing preserves a user `CR` or `LF` immediately before the protocol separator.
- Invalid script calls reject closed or invalidated sessions like every other operation.
- Parsing errors, non-terminating errors and native non-zero exit codes are reported as `FAILURE`.
- Formatted output and CLIXML cannot leak into the following response.
- Driver variables are isolated from user variables and functions.
- `pwsh` is the default executable outside Windows; one-shot commands no longer return `null` when PowerShell is unavailable.
- Script paths execute in their original location, preserving `$PSScriptRoot` and relative references. Reader-based scripts use UTF-8 with exactly one BOM and are deleted after success or failure.
- Configuration defaults and documentation agree; invalid values no longer apply partial settings.
- Darwin is recognized as macOS rather than Windows, which is required for the documented macOS support.
- Initialization, timeout and close clean up processes, streams, executors and temporary files. Windows forced cleanup targets the PowerShell process tree on a best-effort basis.
- A terminating error keeps the output produced before it. `Invoke()` used to throw without returning the collected objects, so `Write-Output 'before'; throw 'boom'` lost `before`.
- The driver writes its response with its own writer. A command calling `[Console]::SetOut` or changing `OutputEncoding` used to make the trailer disappear and turn a finished command into a timeout.
- `isLastCommandInError()` reports `UNKNOWN` after the session is invalidated or closed instead of keeping the previous `SUCCESS`.

### Behavior changes and documented limits

- Command output preserves user line breaks, including trailing blank lines.
- Output is formatted with `Out-String` and buffered by `Invoke()`; incremental public streaming is not provided.
- Normal output is rendered before Error, Warning, Verbose, Debug and Information records; original stream interleaving and Progress records are not preserved.
- `FAILURE` uses `HadErrors`, so any captured error can fail a command even if a later statement succeeds.
- The `exit` keyword is not rewritten. Direct commands can complete with `SUCCESS` and leave the session reusable; an external `.ps1` can produce `FAILURE` according to `HadErrors`. Exit codes are not exposed uniformly by the SDK and are not changed by the library.
- Actual process termination, such as `[System.Environment]::Exit(7)` or a crash, produces `UNKNOWN` and invalidates the session.
- Interactive console input is unsupported because stdin is reserved for the protocol. A command that reads stdin (`[Console]::In.ReadLine()`) consumes a protocol request, ends in `timeout`, `error` and `UNKNOWN`, and invalidates the session. `Read-Host` and `ReadKey` return `FAILURE` quickly and leave the session usable. `[Console]::SetIn(...)` does not affect the protocol.
- Invalid configuration values throw `IllegalArgumentException` and leave previous settings unchanged.
- A missing script normally returns `FAILURE` while keeping the session usable.
- `isLastCommandInError()` is deprecated and fails closed for `UNKNOWN`; use `getCommandStatus()` instead.
- `close()` can cancel an ongoing command without leaking `RejectedExecutionException` or `CancellationException`, and retries temporary-file deletion on later calls. Temporary scripts are registered immediately after creation, including partial scripts. It cannot interrupt an arbitrary user-supplied `BufferedReader`.
- Windows process-tree cleanup with `taskkill /T /F` is best effort and can be incomplete if the PID is unavailable, the command fails or cleanup is interrupted again. Java 8 cannot guarantee termination of detached child processes on Unix: on timeout and `close()`, only the PowerShell process itself is guaranteed to be terminated.
- The Windows code page aliases reported by the JVM for Japanese, Korean, Thai and Traditional Chinese (`windows-31j`, `x-windows-949`, `x-windows-874`, `x-windows-950`) are mapped so the console and Java use the same encoding.
- `maxWait` also bounds the initial `$PID` handshake, so a very small value can make `openSession` fail with a timeout.
- Only the first handler passed to `executeCommandAndChain` is used, and its exceptions are logged rather than propagated.

### Validation performed locally

- `mvn clean verify`: 84 tests, 0 failures, 0 errors, 0 skipped.
- JaCoCo: 83.23% line coverage (551/662) and 70.59% branch coverage (192/272).
- The automated real-`pwsh` suite includes 1 MB commands/output, concurrent calls, caller interruption, unsupported console input, and direct, nested, function and external-script `exit` semantics.

