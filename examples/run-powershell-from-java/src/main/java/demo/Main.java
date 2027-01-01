package demo;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import com.profesorfalken.jpowershell.PowerShell;
import com.profesorfalken.jpowershell.PowerShellCommandStatus;
import com.profesorfalken.jpowershell.PowerShellResponse;

public class Main {
    public static void main(String[] args) throws Exception {
        Map<String, String> config = new HashMap<String, String>();
        config.put("maxWait", "15000");

        try (PowerShell powerShell = PowerShell.openSession()) {
            powerShell.configuration(config);

            PowerShellResponse response = powerShell.executeCommand(
                    "Get-Process | Select-Object -First 3 | Out-String");
            if (response.getCommandStatus() == PowerShellCommandStatus.SUCCESS) {
                System.out.print(response.getCommandOutput());
            } else {
                System.err.println("Command failed: " + response.getCommandOutput());
            }

            powerShell.executeCommand("$counter = 41");
            PowerShellResponse counter = powerShell.executeCommand("$counter + 1");
            System.out.println("Counter: " + counter.getCommandOutput().trim());

            InputStream script = Main.class.getResourceAsStream("/hello.ps1");
            if (script != null) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(script, StandardCharsets.UTF_8))) {
                    PowerShellResponse scriptResponse =
                            powerShell.executeScript(reader, "-Name 'Java'");
                    System.out.print(scriptResponse.getCommandOutput());
                }
            }
        }
    }
}
