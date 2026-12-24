# Changelog

## 3.4.0 (unreleased)

### Added

- `PowerShellCommandStatus` and `PowerShellResponse.getCommandStatus()` with `SUCCESS`, `FAILURE` and `UNKNOWN`.
- `executeSingleCommand(command, executable)` for one-shot commands with a custom executable.
- Immutable, atomically validated session settings.
- A packaged PowerShell driver with a dedicated user runspace, isolated protocol variables and captured streams.
- Cross-platform functional tests, lifecycle tests, JaCoCo checks and CI for JDK 8/11/17/21 on Ubuntu, Windows and macOS, plus pwsh on Windows.

### Fixed

- Incomplete responses, EOF, process termination, malformed trailers, split CRLF and read/write/interruption failures can no longer look like successful commands.
- Unix console I/O is always UTF-8, independent of the JVM default charset. Trailer-aware framing preserves a user `CR` or `LF` immediately before the protocol separator.
- Invalid script calls now reject closed or invalidated sessions like every other operation.
- Parsing errors, non-terminating errors and native non-zero exit codes are reported as `FAILURE`.
- Formatted output and CLIXML cannot leak into the following response.
- Driver variables are isolated from user variables and functions.
- `pwsh` is the default executable outside Windows; one-shot commands no longer return `null` when PowerShell is unavailable.
- Script paths execute in their original location, preserving `$PSScriptRoot` and relative references. Reader-based scripts use UTF-8 with exactly one BOM and are deleted after success or failure.
- Configuration defaults and documentation agree; invalid values no longer apply partial settings.
- Darwin is recognized as macOS rather than Windows.
- Initialization, timeout and close clean up processes, streams, executors and temporary files. Windows forced cleanup targets the PowerShell process tree.

### Behavior changes and documented limits

- Command output preserves user line breaks, including trailing blank lines.
- Output is formatted with `Out-String` and buffered by `Invoke()`; incremental public streaming is not provided.
- Normal output is rendered before Error, Warning, Verbose, Debug and Information records; original stream interleaving and Progress records are not preserved.
- `FAILURE` uses `HadErrors`, so any captured error can fail a command even if a later statement succeeds.
- Direct `exit` statements are rewritten to `[System.Environment]::Exit(0)` and produce `UNKNOWN` only when executed; user code cannot catch them, and the original exit expression/code is not preserved. Indirect `exit` calls and `exit` inside external `.ps1` files follow SDK runspace semantics and are not rewritten; see README.
- Callbacks are now all invoked in order instead of only the first. A callback exception propagates and skips later callbacks; previously callback exceptions were logged and hidden.
- Invalid configuration values throw `IllegalArgumentException` and leave previous settings unchanged.
- A missing script normally returns `FAILURE` while keeping the session usable.
- `isLastCommandInError()` is deprecated and fails closed for `UNKNOWN`; use `getCommandStatus()` instead.
- `close()` can cancel an ongoing command without leaking `RejectedExecutionException` or `CancellationException`, and retries temporary-file deletion on later calls. Temporary scripts are registered immediately after creation, including partial scripts. It cannot interrupt an arbitrary user-supplied `BufferedReader`.
- Nested `exit` statements are rewritten only at their outermost extent, avoiding overlapping replacements.
- Windows process-tree cleanup with `taskkill /T /F` is best effort and can be incomplete if the PID is unavailable, the command fails or cleanup is interrupted again. Java 8 cannot guarantee termination of detached child processes on Unix.

### Validation performed locally

- `mvn clean verify`: 78 tests, 0 failures, 0 errors, 0 skipped.
- JaCoCo: 83.60% line coverage (525/628) and 70.38% branch coverage (183/260).
- The automated real-`pwsh` suite includes 1 MB commands/output, concurrent calls and caller interruption.

### Additional manual checks (not automated in this repository)

- Startup interruption was checked on Linux with a temporary harness that verified process termination, interrupt preservation and temporary-file cleanup. The harness and its log are not included in the repository.
- UTF-8 output was also verified manually with JVMs forced to `US-ASCII` and `UTF-16`; those temporary harnesses are not included in the repository.
- Windows and macOS jobs are defined in CI, but were not executed in the local Linux environment.
