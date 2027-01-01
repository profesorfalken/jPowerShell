# Run PowerShell from Java

Runnable example for the guide
<https://profesorfalken.github.io/guides/run-powershell-from-java/>.

```bash
mvn -q compile exec:java
```

It uses the published `com.profesorfalken:jPowerShell:4.0.0` artifact and
requires PowerShell (`powershell.exe` on Windows or `pwsh` on Linux and macOS).
