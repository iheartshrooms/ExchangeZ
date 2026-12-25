import haveno.common.config.Config;
import haveno.core.app.HavenoExecutable;
import haveno.desktop.app.AutoStart;
import java.io.File;
import java.nio.file.Files;

/**
 * ExchangeZ: run by the Windows build against the installed app. Turns starting at login on and off
 * with the app's own code and checks the registry value it leaves, so a Windows-only path is
 * tested on Windows. Takes the installed ExchangeZ.exe as its argument.
 */
public class AutoStartCheck {

    public static void main(String[] args) throws Exception {
        System.setProperty("jpackage.app-path", args[0]);
        File dataDir = Files.createTempDirectory("exchangez-check").toFile();
        // the app's own name: starting at login is offered only to the app as it normally runs (the build machine is thrown away after)
        String name = HavenoExecutable.DEFAULT_APP_NAME;
        AutoStart autoStart = new AutoStart(new Config(name, dataDir));
        check(autoStart.isSupported(), "supported for the installed app");
        check(!autoStart.isEnabled(), "off at first");
        check(autoStart.setEnabled(true), "turned on");
        check(autoStart.isEnabled(), "on after turning it on");
        Process query = new ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", "/v", name)
                .redirectErrorStream(true).start();
        String value = new String(query.getInputStream().readAllBytes());
        query.waitFor();
        System.out.println(value.trim());
        check(value.contains("\"" + args[0] + "\" --startMinimized=true"), "registry value starts the installed app minimized");
        check(autoStart.setEnabled(false), "turned off");
        check(!autoStart.isEnabled(), "off after turning it off");
        System.out.println("Starting at login works");
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "ok: " : "FAILED: ") + what);
        if (!ok) System.exit(1);
    }
}
