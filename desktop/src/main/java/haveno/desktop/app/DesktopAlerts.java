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

import haveno.common.UserThread;
import haveno.common.util.Utilities;
import haveno.core.locale.Res;
import haveno.core.notifications.tradealerts.TradeAlertEvent;
import haveno.core.user.Preferences;
import java.awt.Taskbar;
import java.awt.Toolkit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javafx.stage.Stage;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: trade alerts on this computer. A system notification (Windows' notification area, the
 * macOS notification centre, or the Linux desktop's notifications), with the system's sound unless
 * notification sounds are off, and the app's taskbar or dock icon asking for attention.
 *
 * On Windows and macOS the notification comes from the app's tray icon, which is put in the tray
 * for it; on Linux it comes from notify-send, with the tray icon as the fallback.
 */
@Slf4j
public class DesktopAlerts {

    private final Stage stage;
    private final TrayIcons tray;
    private final Preferences preferences;
    private final Runnable openWindow;
    private final Runnable quit;

    public DesktopAlerts(Stage stage, TrayIcons tray, Preferences preferences, Runnable openWindow, Runnable quit) {
        this.stage = stage;
        this.tray = tray;
        this.preferences = preferences;
        this.openWindow = openWindow;
        this.quit = quit;
    }

    /**
     * Whether the trader is away from the app: its window is hidden, minimized or behind another.
     */
    public boolean isUserAway() {
        return !stage.isShowing() || stage.isIconified() || !stage.isFocused();
    }

    /**
     * Shows an alert for a trade step (any thread).
     */
    public void show(TradeAlertEvent event, String shortTradeId) {
        String title = event == TradeAlertEvent.TEST ? Res.get("tradeAlerts.desktop.testTitle")
                : Res.get("tradeAlerts.desktop.title", shortTradeId);
        String message = Res.get("tradeAlerts.event." + event.name() + ".message");
        UserThread.execute(() -> {
            String appName = stage.getTitle() != null ? stage.getTitle() : "ExchangeZ";
            if (!Utilities.isLinux() || !notifySend(appName, title, message)) {
                tray.show(appName, openWindow, quit);
                tray.notify(title, message);
            }
            if (preferences.isUseSoundForNotifications() && Utilities.isOSX()) Toolkit.getDefaultToolkit().beep();
            askForAttention();
        });
    }

    private boolean notifySend(String appName, String title, String message) {
        List<String> command = new ArrayList<>(List.of("notify-send", "--app-name=" + appName, "--urgency=critical"));
        if (!preferences.isUseSoundForNotifications()) command.add("--hint=int:suppress-sound:1");
        command.addAll(List.of("--", title, message));
        try {
            new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return true;
        } catch (IOException e) {
            log.info("No notify-send for trade alerts: {}", e.getMessage());
            return false;
        }
    }

    // the dock icon bounces on macOS; on Windows, asking for focus while another app is in front only flashes the taskbar button.
    // not on Linux, where some desktops hand the window the focus, which would hold back the next alerts
    private void askForAttention() {
        if (!stage.isShowing()) return; // hidden in the tray: the notification is the alert
        try {
            if (Utilities.isOSX() && Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.USER_ATTENTION)) {
                Taskbar.getTaskbar().requestUserAttention(true, false);
            } else if (Utilities.isWindows() && !stage.isFocused()) {
                stage.requestFocus();
            }
        } catch (RuntimeException e) {
            log.debug("Could not ask for attention: {}", e.getMessage());
        }
    }
}
