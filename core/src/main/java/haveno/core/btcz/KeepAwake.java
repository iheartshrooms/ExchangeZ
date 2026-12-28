/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.btcz;

import haveno.common.util.Utilities;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: keeps the computer from going to sleep (the screen may still turn off) while a
 * node the app runs is syncing, since a sleeping computer stops the sync.
 *
 * It runs the system's own tool for this as a small helper process, which ends when the sync is
 * done or the app closes: on Windows a hidden PowerShell that calls SetThreadExecutionState
 * (ES_CONTINUOUS | ES_SYSTEM_REQUIRED, 0x80000001, written in decimal since PowerShell reads the hex as a negative number), which lasts while that process runs; on macOS
 * caffeinate -i; on Linux systemd-inhibit. Each also ends by itself if the app ends without
 * stopping it: the helper watches the app's process.
 */
@Slf4j
public class KeepAwake {

    @Nullable
    private Process helper;

    /**
     * Keeps the computer awake (on) or lets it sleep again (off).
     */
    public synchronized void set(boolean on) {
        if (on == (helper != null && helper.isAlive())) return;
        if (on) start();
        else stop();
    }

    public synchronized boolean isOn() {
        return helper != null && helper.isAlive();
    }

    private void start() {
        List<String> command = command(ProcessHandle.current().pid());
        if (command == null) return;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            helper = builder.start();
            log.info("Keeping the computer awake while a node syncs");
        } catch (Exception e) {
            log.info("Could not keep the computer awake while a node syncs: {}", e.toString());
            helper = null;
        }
    }

    private void stop() {
        if (helper == null) return;
        helper.destroy();
        helper = null;
        log.info("The nodes are synced: the computer may sleep again");
    }

    @Nullable
    static List<String> command(long appPid) {
        if (Utilities.isWindows()) {
            String script = "Add-Type -Name P -Namespace W -MemberDefinition '[DllImport(\"kernel32.dll\")] public static extern uint SetThreadExecutionState(uint f);';"
                    + "[W.P]::SetThreadExecutionState(2147483649) | Out-Null;"
                    + "Wait-Process -Id " + appPid + " -ErrorAction SilentlyContinue";
            // passed encoded (UTF-16LE, base64), so the quotes inside survive Windows' command line rules
            String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
            return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded);
        }
        if (Utilities.isOSX()) return List.of("/usr/bin/caffeinate", "-i", "-w", Long.toString(appPid));
        if (new File("/usr/bin/systemd-inhibit").canExecute() || new File("/bin/systemd-inhibit").canExecute()) {
            return List.of("systemd-inhibit", "--what=sleep:idle", "--who=ExchangeZ", "--why=A node is syncing", "--mode=block",
                    "sh", "-c", "while kill -0 " + appPid + " 2>/dev/null; do sleep 30; done");
        }
        return null;
    }
}
