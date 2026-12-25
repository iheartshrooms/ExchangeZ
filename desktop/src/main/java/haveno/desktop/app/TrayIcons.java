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

import haveno.common.util.Utilities;
import haveno.core.locale.Res;
import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.io.InputStream;
import javafx.application.Platform;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the app's icon in the system tray (the notification area on Windows, the menu bar on
 * macOS), so the app can keep running with its window closed and trade alerts keep coming. The
 * icon opens the window again, and its menu opens or quits the app.
 *
 * The tray is AWT's, the only one Java offers: it is set up on AWT's thread, and its actions run
 * on the JavaFX thread. Some Linux desktops have no tray; there the app does not offer it.
 */
@Slf4j
public class TrayIcons {

    @Nullable
    private TrayIcon icon;
    private boolean toldStillRunning;

    /**
     * Whether this computer has a system tray the app can use.
     */
    public static boolean isSupported() {
        try {
            return !GraphicsEnvironment.isHeadless() && SystemTray.isSupported();
        } catch (Throwable e) {
            log.info("No system tray: {}", e.toString());
            return false;
        }
    }

    /**
     * Puts the app's icon in the tray, if it is not there yet.
     *
     * @param open runs on the JavaFX thread when the trader clicks the icon or chooses Open
     * @param quit runs on the JavaFX thread when the trader chooses Quit
     */
    public synchronized void show(String appName, Runnable open, Runnable quit) {
        if (icon != null || !isSupported()) return;
        EventQueue.invokeLater(() -> {
            try {
                PopupMenu menu = new PopupMenu();
                MenuItem openItem = new MenuItem(Res.get("tray.open", appName));
                openItem.addActionListener(e -> Platform.runLater(open));
                MenuItem quitItem = new MenuItem(Res.get("tray.quit", appName));
                quitItem.addActionListener(e -> Platform.runLater(quit));
                menu.add(openItem);
                menu.addSeparator();
                menu.add(quitItem);
                TrayIcon trayIcon = new TrayIcon(loadImage(), appName, menu);
                trayIcon.setImageAutoSize(true);
                trayIcon.addActionListener(e -> Platform.runLater(open)); // a double click on Windows and Linux
                SystemTray.getSystemTray().add(trayIcon);
                synchronized (this) {
                    icon = trayIcon;
                }
            } catch (AWTException | IOException | RuntimeException e) {
                log.warn("Could not put the app in the system tray: {}", e.toString());
            }
        });
    }

    /**
     * Tells the trader once, with a notice from the tray icon, that the app still runs after its
     * window was closed.
     */
    public synchronized void tellStillRunning(String appName) {
        if (icon == null || toldStillRunning) return;
        toldStillRunning = true;
        TrayIcon trayIcon = icon;
        EventQueue.invokeLater(() -> trayIcon.displayMessage(Res.get("tray.stillRunning.title", appName),
                Res.get("tray.stillRunning", appName), TrayIcon.MessageType.INFO));
    }

    /**
     * ExchangeZ: a notification from the tray icon (trade alerts), if the icon is in the tray. A
     * notification asked for while the icon is still being added comes once it is there.
     */
    public void notify(String title, String message) {
        EventQueue.invokeLater(() -> { // after show()'s own invokeLater, so the icon is there if it could be added
            TrayIcon trayIcon;
            synchronized (this) {
                trayIcon = icon;
            }
            if (trayIcon != null) trayIcon.displayMessage(title, message, TrayIcon.MessageType.INFO);
            else log.info("No tray icon for the alert: {}", title);
        });
    }

    public synchronized boolean isShown() {
        return icon != null;
    }

    public synchronized void remove() {
        if (icon == null) return;
        TrayIcon trayIcon = icon;
        icon = null;
        EventQueue.invokeLater(() -> SystemTray.getSystemTray().remove(trayIcon));
    }

    private static Image loadImage() throws IOException {
        String path = Utilities.isWindows() ? "/images/task_bar_icon_windows.png" : Utilities.isOSX() ? "/images/window_icon.png" : "/images/task_bar_icon_linux.png";
        try (InputStream in = TrayIcons.class.getResourceAsStream(path)) {
            if (in == null) throw new IOException("No tray image at " + path);
            return ImageIO.read(in);
        }
    }
}
