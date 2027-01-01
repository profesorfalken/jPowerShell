![](https://img.shields.io/maven-central/v/com.profesorfalken/jPowerShell.svg)
[![CI](https://github.com/profesorfalken/jPowerShell/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/profesorfalken/jPowerShell/actions/workflows/ci.yml)
[![Javadoc](https://javadoc.io/badge2/com.profesorfalken/jPowerShell/javadoc.svg)](https://javadoc.io/doc/com.profesorfalken/jPowerShell)
![](https://img.shields.io/badge/Java-8%2B-orange)
![](https://img.shields.io/github/license/profesorfalken/jPowerShell.svg)

# jPowerShell

Run PowerShell commands and scripts from Java on Windows, Linux and macOS. It supports one-shot commands and reusable sessions with persistent variables, functions, location and preferences.

## Status

Actively maintained. Latest release: 4.0.0 (December 2026). Java 8+; Windows
(Windows PowerShell 5.1 by default, or `pwsh`), Linux and macOS (`pwsh`). See
[Releases](https://github.com/profesorfalken/jPowerShell/releases) and
[CHANGELOG.md](CHANGELOG.md).

## Guides

- [Run PowerShell commands and scripts from Java](https://profesorfalken.github.io/guides/run-powershell-from-java/)
  — runnable example in [`examples/run-powershell-from-java`](examples/run-powershell-from-java).

## Requirements

- Java 8 or newer.
- PowerShell available on the machine:
  - Windows: `powershell.exe` (Windows PowerShell 5.1) by default; `pwsh` can be selected explicitly.
  - Linux and macOS: `pwsh` by default.

## Installation

```xml
<dependency>
  <groupId>com.profesorfalken</groupId>
  <artifactId>jPowerShell</artifactId>
  <version>4.0.0</version>
</dependency>
```

The JAR can also be downloaded directly from Maven Central:

```text
https://repo1.maven.org/maven2/com/profesorfalken/jPowerShell/4.0.0/jPowerShell-4.0.0.jar
```

## Quick start

```java
import com.profesorfalken.jpowershell.PowerShell;
import com.profesorfalken.jpowershell.PowerShellCommandStatus;
import com.profesorfalken.jpowershell.PowerShellResponse;

try (PowerShell powerShell = PowerShell.openSession()) {
    PowerShellResponse response = powerShell.executeCommand(
            "Get-Process | Select-Object -First 5");

    if (response.getCommandStatus() == PowerShellCommandStatus.SUCCESS) {
        System.out.print(response.getCommandOutput());
    } else {
        System.err.println(response.getCommandOutput());
    }
}
```

Always close a session. Try-with-resources releases the process, worker threads and temporary driver file.

## Responses and errors

`PowerShellResponse` separates command results from communication failures:

| Method | Meaning |
| --- | --- |
| `getCommandStatus()` | `SUCCESS`, `FAILURE` or `UNKNOWN` for the command itself. |
| `isError()` | The response is incomplete or unreliable because of a local, transport or protocol error. |
| `isTimeout()` | The configured `maxWait` elapsed. |
| `getCommandOutput()` | Formatted output and captured streams; never `null`. |

- `SUCCESS`: the command completed without errors in the captured error stream.
- `FAILURE`: PowerShell reported a parsing, execution, non-terminating or native-command error. The session can normally be reused.
- `UNKNOWN`: no trustworthy result was received. Timeout, EOF, broken pipes, interruption and actual process termination use this state and invalidate the session.

A local error, such as a blank script path or a temporary-file write failure, also returns `isError() == true` and `UNKNOWN`, but does not invalidate an otherwise healthy session.

`isLastCommandInError()` is deprecated. Use `response.getCommandStatus()` instead; the old session-wide method cannot represent `UNKNOWN` and fails closed for compatibility.

## Single command

```java
PowerShellResponse response = PowerShell.executeSingleCommand("Write-Output 'hello'");

PowerShellResponse custom = PowerShell.executeSingleCommand(
        "Write-Output 'hello'", "/usr/bin/pwsh");
```

These methods open and close a session automatically. They throw `PowerShellNotAvailableException` when PowerShell cannot start; they never return `null` for that failure.

## Reusing a session and chaining callbacks

```java
try (PowerShell powerShell = PowerShell.openSession()) {
    powerShell.executeCommandAndChain(
            "Write-Output 'first'",
            response -> System.out.print(response.getCommandOutput()));
}
```

For compatibility with 3.3.1, only the first supplied callback is used. Callback exceptions are logged by the library, as in the original API.

## Configuration

Configuration can be supplied in a classpath `jpowershell.properties` file or with a `Map`. Map values take precedence; unspecified keys use the properties file or built-in defaults.

| Key | Default | Meaning |
| --- | --- | --- |
| `waitPause` | `5` | Milliseconds between polls while waiting for output; must be greater than zero. |
| `maxWait` | `10000` | Maximum milliseconds for a command; must be greater than zero. |
| `tempFolder` | empty | Existing writable directory for scripts created from a `BufferedReader`. Empty uses `java.io.tmpdir`. |

```java
Map<String, String> config = new HashMap<>();
config.put("maxWait", "30000");
config.put("waitPause", "5");

try (PowerShell powerShell = PowerShell.openSession()) {
    powerShell.configuration(config);
    // Use the session.
}
```

Invalid values throw `IllegalArgumentException`. Settings are validated and published together, so a failed call leaves the previous configuration untouched.

## Timeouts and broken sessions

A timeout invalidates the session because pending output could otherwise be read by the next command. EOF, process termination, read/write failures and caller interruption also invalidate it.

```java
PowerShellResponse response = powerShell.executeCommand("Start-Sleep -Seconds 60");
if (response.isTimeout()) {
    powerShell.close();
    PowerShell newSession = PowerShell.openSession();
    // Use newSession and close it when finished.
}
```

After invalidation, further commands throw `IllegalStateException`. Close the old session before opening another one.

### Closing and temporary files

`close()` uses an independent lock, so it can cancel an ongoing command instead of waiting for `maxWait`. Temporary driver and script deletion is retried on later `close()` calls. The method cannot interrupt an arbitrary user-supplied `BufferedReader`; after closing, any subsequent command or script call is rejected with `IllegalStateException`.

## Selecting the executable

```java
try (PowerShell powerShell = PowerShell.openSession("/usr/bin/pwsh")) {
    // Use a custom executable name or path.
}
```

A blank path throws `IllegalArgumentException`.

## Executing scripts

### Script path

```java
PowerShellResponse response = powerShell.executeScript(
        "./scripts/example.ps1", "-Name 'value with spaces'");
```

The original file is executed directly, preserving `$PSScriptRoot` and relative references. Relative paths are resolved in the PowerShell session's current location. A bare filename automatically receives the current-directory prefix required by PowerShell.

Paths are single-quoted and embedded single quotes are escaped. The `params` argument is raw PowerShell text; quote and escape parameter values appropriately. PowerShell determines the encoding of direct script files. For non-ASCII scripts on Windows PowerShell 5.1, use UTF-8 with BOM.

A missing or invalid script normally produces `FAILURE`, not a transport error, and the session remains usable.

### Script from a `BufferedReader`

```java
try (BufferedReader reader = new BufferedReader(new InputStreamReader(
        getClass().getResourceAsStream("/scripts/example.ps1"), StandardCharsets.UTF_8))) {
    PowerShellResponse response = powerShell.executeScript(reader, "-Name 'value'");
}
```

This variant is intended for resources packaged in a JAR. The content is copied to a temporary UTF-8 file with exactly one BOM and deleted after success or failure. The caller retains ownership of the reader. `$PSScriptRoot` points to the temporary directory and sibling resources are not copied automatically.

## Output and hosting semantics

Version 4.0.0 uses a dedicated PowerShell runspace for user commands, isolated from the protocol driver. User variables and functions do not collide with driver variables.

The following behavior is intentional and important for compatibility:

- Objects are formatted with `Out-String` in the driver runspace. Formatting can differ from an interactive console or from custom format settings in the user runspace.
- `Invoke()` buffers output until the command completes. The API does not expose incremental streaming, and memory usage grows with the output size. Java still enforces `maxWait` and terminates the PowerShell process on timeout (on Windows its process tree, best effort; child processes started on Unix may survive).
- Normal output is rendered first, followed by Error, Warning, Verbose, Debug and Information records. Their original interleaving is not preserved. Progress records are not rendered.
- `FAILURE` is based on `HadErrors`, so any captured error can fail a command even if a later statement succeeds.
- Line breaks belonging to command output, including trailing blank lines, are preserved. Only the protocol separator is removed.
- The `exit` keyword is not rewritten. It follows the dedicated runspace SDK semantics: a direct command can complete with `SUCCESS` and leave the session reusable, while an external `.ps1` can produce `FAILURE` according to `HadErrors`. Exit codes are not exposed uniformly by the SDK; use `throw` when a command must report failure.
- Indirect `exit` calls created at runtime with `[scriptblock]::Create` or `Invoke-Expression` follow the same SDK semantics. No exit statement is rewritten and no exit code is changed by the library.
- `break` and `continue` keep their normal SDK behavior inside loops.
- Actual process termination, such as `[System.Environment]::Exit(7)` or a crash, produces an incomplete response with `UNKNOWN` and invalidates the session.

### Interactive console input

Standard input is reserved for the protocol between Java and the driver. Interactive console input is **not supported**:

- A command that reads stdin, such as `[Console]::In.ReadLine()`, consumes the next protocol request: it ends in `timeout=true`, `error=true`, `UNKNOWN` and an invalidated session.
- `Read-Host` and `ReadKey` return `FAILURE` quickly and leave the session usable.
- `[Console]::SetIn(...)` does not affect the protocol, which reads the standard input through its own reader.

Pass input through command parameters, script arguments, files or environment variables instead.

On Windows, forced cleanup attempts `taskkill.exe /T /F` for the PowerShell process tree, even if the `cmd.exe` wrapper has exited, and then terminates the wrapper. This is best effort: if the PID is unavailable, `taskkill` fails or cleanup is interrupted again, child processes can survive. Java 8 has no portable process-tree API on Unix; only the direct process is guaranteed to be terminated there, so detached child processes can survive.

Windows sessions currently start with `-ExecutionPolicy Bypass` for compatibility. Execute only trusted commands and scripts.

## Upgrading from 3.3.1

Version 4.0.0 is a major release because it changes response and execution semantics:

- `PowerShellResponse` adds `getCommandStatus()` (`SUCCESS`, `FAILURE`, `UNKNOWN`). `isError()` still means an incomplete or unreliable response; it is now also true when the process dies, and `getCommandStatus()` tells a command failure from a transport problem. `isLastCommandInError()` is deprecated and reports true for `UNKNOWN`.
- Invalid configuration values throw `IllegalArgumentException` instead of being logged and partially applied.
- A missing script normally returns `FAILURE` while keeping the session usable, instead of the previous local error response.
- Hosting, formatting, buffering, stream ordering and `exit` follow the dedicated runspace semantics described below.

Other changes a 3.3.1 user can notice:

- `executeCommand(null)` throws `IllegalArgumentException` (3.3.1 sent the text `null` to PowerShell) and `executeScript(null)` returns an `UNKNOWN` response (3.3.1 threw `NullPointerException`).
- A native command that writes to stderr and exits with 0 now yields `FAILURE`; 3.3.1 reported no error.
- The text of an error in the output keeps the PowerShell message; the `At line:...` position prefix is no longer included.

## Used by

- [Cisco Crosswork](https://www.cisco.com/c/dam/en_us/about/doing_business/open_source/docs/CrossworkPlatformInfrastructure-topo-infra-700-dockerimages-1724447158.pdf)
  — its open-source attribution lists jPowerShell 3.0.
- [Keysight BreakingPoint](https://downloads.ixiacom.com/library/user_guides/breakingpoint/9.35/Keysight_KCOS_3rdPartyLicenses.pdf)
  — its third-party licenses list jPowerShell 1.9.
- [ferrumx-windows](https://github.com/eggy03/ferrumx-windows)
  — a Windows system information wrapper built on jPowerShell.
- [WMI4Java](https://github.com/profesorfalken/WMI4Java),
  [jProcesses](https://github.com/profesorfalken/jProcesses) and
  [jHardware](https://github.com/profesorfalken/jHardware) — depend on it
  (directly or transitively).

This list only includes projects with public evidence; it is not exhaustive.

## Alternatives

- [JPSE](https://github.com/frimtec/jpse) — API to execute PowerShell commands
  and scripts from Java (JDK 17+).
- Invoking `powershell` or `pwsh` directly with `ProcessBuilder` — no session
  reuse, output framing or timeout handling out of the box.

## Contributing

Issues and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) for the build,
test and release commands.

## License

Apache License 2.0. See [LICENSE](LICENSE) and [CHANGELOG](CHANGELOG.md).
