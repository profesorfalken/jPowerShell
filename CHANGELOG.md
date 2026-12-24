# Changelog

## 4.0.0 (unreleased)

### Migration from 3.3.1

This is a major release because it changes public response and execution semantics:

- `PowerShellResponse` adds `getCommandStatus()` and distinguishes command failures from incomplete transport responses. `isLastCommandInError()` is deprecated and fails closed for `UNKNOWN`.
- Invalid configuration values throw `IllegalArgumentException` and leave previous settings unchanged instead of being logged and partially applied.
- A missing script normally returns `FAILURE` while keeping the session usable, instead of the previous local error response.
- Hosting, formatting, buffering, stream ordering and `exit` follow the dedicated runspace semantics documented in README.

Compatibility clarifications:

- `PowerShellNotAvailableException` was already an unchecked `RuntimeException` in 3.3.1. Only its Javadoc was corrected; it did not change from checked to unchecked.
- `executeCommandAndChain` retains the original 3.3.1 behavior: only the first callback is used and callback exceptions are logged.

### Added

- `PowerShellCommandStatus` and `PowerShellResponse.getCommandStatus()` with `SUCCESS`, `FAILURE` and `UNKNOWN`.
- `executeSingleCommand(command, executable)` for one-shot commands with a custom executable.
- Immutable, atomically validated session settings, preventing partially applied configurations.
- A packaged PowerShell driver with a dedicated user runspace, isolated protocol variables and captured streams.
- Cross-platform functional tests, lifecycle tests, JaCoCo checks and CI for JDK 8/11/17/21 on Ubuntu, Windows and macOS, plus pwsh on Windows.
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

### Behavior changes and documented limits

- Command output preserves user line breaks, including trailing blank lines.
- Output is formatted with `Out-String` and buffered by `Invoke()`; incremental public streaming is not provided.
- Normal output is rendered before Error, Warning, Verbose, Debug and Information records; original stream interleaving and Progress records are not preserved.
- `FAILURE` uses `HadErrors`, so any captured error can fail a command even if a later statement succeeds.
- The `exit` keyword is not rewritten. Direct commands can complete with `SUCCESS` and leave the session reusable; an external `.ps1` can produce `FAILURE` according to `HadErrors`. Exit codes are not exposed uniformly by the SDK and are not changed by the library.
- Actual process termination, such as `[System.Environment]::Exit(7)` or a crash, produces `UNKNOWN` and invalidates the session.
- Interactive console input is unsupported because stdin is reserved for the protocol. `ReadLine`, `Read-Host`, `ReadKey` and similar commands can time out, return `UNKNOWN` and invalidate the session.
- Invalid configuration values throw `IllegalArgumentException` and leave previous settings unchanged.
- A missing script normally returns `FAILURE` while keeping the session usable.
- `isLastCommandInError()` is deprecated and fails closed for `UNKNOWN`; use `getCommandStatus()` instead.
- `close()` can cancel an ongoing command without leaking `RejectedExecutionException` or `CancellationException`, and retries temporary-file deletion on later calls. Temporary scripts are registered immediately after creation, including partial scripts. It cannot interrupt an arbitrary user-supplied `BufferedReader`.
- Windows process-tree cleanup with `taskkill /T /F` is best effort and can be incomplete if the PID is unavailable, the command fails or cleanup is interrupted again. Java 8 cannot guarantee termination of detached child processes on Unix.

### Validation performed locally

- `mvn clean verify`: 79 tests, 0 failures, 0 errors, 0 skipped.
- JaCoCo: 83.49% line coverage (526/630) and 70.31% branch coverage (180/256).
- The automated real-`pwsh` suite includes 1 MB commands/output, concurrent calls, caller interruption, unsupported console input, and direct, nested, function and external-script `exit` semantics.

### Additional manual checks (not automated in this repository)

- Startup interruption was checked on Linux with a temporary harness that verified process termination, interrupt preservation and temporary-file cleanup. The harness and its log are not included in the repository.
- UTF-8 output was also verified manually with JVMs forced to `US-ASCII` and `UTF-16`; those temporary harnesses are not included in the repository.
- Windows and macOS jobs are defined in CI, but were not executed in the local Linux environment.
