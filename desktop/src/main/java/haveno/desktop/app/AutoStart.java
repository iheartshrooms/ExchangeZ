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

package haveno.desktop.app;

import haveno.common.config.Config;
import haveno.common.util.Utilities;
import haveno.core.app.HavenoExecutable;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: starting the installed app when the user logs in to the computer, minimized, so trade
 * alerts keep coming without opening it by hand. It is set the way each system expects for a
 * program of the user's own, with no administrator rights: on Windows a value under the user's
 * Run key in the registry, on Linux a file in ~/.config/autostart, on macOS a launch agent in
 * ~/Library/LaunchAgents. Each starts the app with --startMinimized=true.
 *
 * It needs the installed app's launcher (jpackage.app-path), so it is not offered when the app
 * runs from a build, or in practice mode, which has its own shortcut.
 */
@Slf4j
public class AutoStart {

    static final String START_MINIMIZED_ARG = "--" + Config.START_MINIMIZED + "=true";
    private static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";

    @Nullable
    private final File launcher;
    private final String name; // the app name: ExchangeZ for the real app, so test networks get their own entry
    private final File home;

    public AutoStart(Config config) {
        // the entry starts the launcher with no other options, so it's offered only in the app as it normally runs
        boolean normalApp = config.baseCurrencyNetwork.isMainnet() && HavenoExecutable.DEFAULT_APP_NAME.equals(config.appName);
        this.launcher = config.practice || !normalApp ? null : findLauncher();
        this.name = config.appName;
        this.home = new File(System.getProperty("user.home"));
    }

    /**
     * The installed app's own launcher, or null when the app runs from a build. An AppImage runs
     * from a folder that only exists while it runs, so there it is the AppImage file itself.
     */
    @Nullable
    public static File findLauncher() {
        String appImage = System.getenv("APPIMAGE");
        if (appImage != null && new File(appImage).isFile()) return new File(appImage).getAbsoluteFile();
        String appPath = System.getProperty("jpackage.app-path");
        return appPath == null ? null : new File(appPath).getAbsoluteFile();
    }

    /**
     * Whether the app can start itself at login here: it is the installed app, on Windows, macOS
     * or Linux.
     */
    public boolean isSupported() {
        return launcher != null && (Utilities.isWindows() || Utilities.isOSX() || Utilities.isLinux());
    }

    public boolean isEnabled() {
        if (!isSupported()) return false;
        if (Utilities.isWindows()) return run("reg", "query", RUN_KEY, "/v", name) == 0;
        return getEntryFile().isFile();
    }

    /**
     * Turns starting at login on or off, and returns whether that worked.
     */
    public boolean setEnabled(boolean enabled) {
        if (!isSupported()) return false;
        try {
            if (Utilities.isWindows()) {
                if (!enabled) return run("reg", "delete", RUN_KEY, "/v", name, "/f") == 0;
                // through a .reg file, since the value holds quotes that a command line would mangle
                File regFile = File.createTempFile("exchangez-autostart", ".reg");
                try {
                    Files.writeString(regFile.toPath(), buildRegFile(), StandardCharsets.UTF_16LE);
                    return run("reg", "import", regFile.getAbsolutePath()) == 0;
                } finally {
                    Files.deleteIfExists(regFile.toPath());
                }
            }
            File entry = getEntryFile();
            if (!enabled) {
                Files.deleteIfExists(entry.toPath());
                return true;
            }
            Files.createDirectories(entry.getParentFile().toPath());
            Files.writeString(entry.toPath(), Utilities.isOSX() ? buildLaunchAgent() : buildDesktopEntry(), StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            log.warn("Could not change starting {} at login: {}", name, e.getMessage());
            return false;
        }
    }

    File getEntryFile() {
        if (Utilities.isOSX()) return new File(home, "Library/LaunchAgents/org.exchangez." + fileName() + ".plist");
        return new File(home, ".config/autostart/" + fileName() + ".desktop");
    }

    private String fileName() {
        return name.replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    // the registry value that starts the app at login: "<launcher>" --startMinimized=true, as a .reg file
    String buildRegFile() {
        String value = "\"" + launcher.getPath() + "\" " + START_MINIMIZED_ARG;
        return "\uFEFFWindows Registry Editor Version 5.00\r\n\r\n"
                + "[" + RUN_KEY.replace("HKCU", "HKEY_CURRENT_USER") + "]\r\n"
                + "\"" + regEscape(name) + "\"=\"" + regEscape(value) + "\"\r\n";
    }

    private static String regEscape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // a freedesktop.org autostart entry, which Linux desktops start at login
    String buildDesktopEntry() {
        return "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=" + name + "\n"
                + "Comment=Started by " + name + " at login, minimized\n"
                + "Exec=\"" + launcher.getPath().replace("\"", "\\\"") + "\" " + START_MINIMIZED_ARG + "\n"
                + "Terminal=false\n"
                + "X-GNOME-Autostart-enabled=true\n";
    }

    // a launch agent, which macOS starts at login
    String buildLaunchAgent() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "  <key>Label</key>\n  <string>org.exchangez." + fileName() + "</string>\n"
                + "  <key>ProgramArguments</key>\n  <array>\n"
                + "    <string>" + escapeXml(launcher.getPath()) + "</string>\n"
                + "    <string>" + START_MINIMIZED_ARG + "</string>\n"
                + "  </array>\n"
                + "  <key>RunAtLoad</key>\n  <true/>\n"
                + "</dict>\n</plist>\n";
    }

    private static String escapeXml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static int run(String... command) {
        try {
            Process process = new ProcessBuilder(new ArrayList<>(List.of(command))).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroy();
                return -1;
            }
            return process.exitValue();
        } catch (IOException e) {
            log.warn("Could not run {}: {}", command[0], e.getMessage());
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }
}
