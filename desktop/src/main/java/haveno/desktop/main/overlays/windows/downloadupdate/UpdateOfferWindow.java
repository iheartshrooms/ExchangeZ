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

package haveno.desktop.main.overlays.windows.downloadupdate;

import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.core.locale.Res;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.util.GUIUtil;
import java.util.concurrent.TimeUnit;

/**
 * ExchangeZ: offers a newer release, found by the daily check or by Check now: its notes, then
 * Download (signed installer, checked) or Later.
 */
public class UpdateOfferWindow {

    private UpdateOfferWindow() {
    }

    public static void show(ReleaseCheck.Release release, Config config, ReleaseCheck releaseCheck) {
        String notes = release.getNotes().length() > 1500 ? release.getNotes().substring(0, 1500) + "…" : release.getNotes();
        String message = Res.get("update.available", release.getVersion(), Version.VERSION) + (notes.isEmpty() ? "" : "\n\n" + notes);
        new Popup().headLine(Res.get("update.available.headline", release.getVersion()))
                .information(message)
                .width(800)
                .actionButtonText(Res.get("update.download"))
                .onAction(() -> {
                    if (new HavenoInstaller().isSupportedOS()) {
                        // once this message has closed, as with other windows opened from a message
                        UserThread.runAfter(() -> new DisplayUpdateDownloadWindow(release.getVersion(),
                                Res.get("update.available", release.getVersion(), Version.VERSION), config, releaseCheck.createHttpClient())
                                .actionButtonText(Res.get("displayUpdateDownloadWindow.button.downloadLater"))
                                .closeButtonText(Res.get("shared.cancel"))
                                .show(), 500, TimeUnit.MILLISECONDS);
                    } else {
                        GUIUtil.openWebPage(release.getPageUrl()); // no ExchangeZ installer for this system in the app yet
                    }
                })
                .closeButtonText(Res.get("update.later"))
                .show();
    }
}
