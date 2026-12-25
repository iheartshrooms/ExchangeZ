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
import java.io.File;
import java.io.IOException;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: opens ExchangeZ Practice from inside the installed app. Windows and the Linux
 * packages also have their own shortcut for it, but a macOS app or an AppImage can start only
 * one program from its icon.
 */
@Slf4j
public class PracticeLauncher {

    @Nullable
    private final File launcher;

    public PracticeLauncher(Config config) {
        this.launcher = config.practice ? null : AutoStart.findLauncher();
    }

    /**
     * Whether practice mode can be opened from here: this is the installed app, not practice
     * mode itself.
     */
    public boolean isSupported() {
        return launcher != null && launcher.isFile();
    }

    /**
     * Starts practice mode beside this app, and returns whether it started.
     */
    public boolean open() {
        if (!isSupported()) return false;
        try {
            new ProcessBuilder(launcher.getPath(), "--" + Config.PRACTICE + "=true")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return true;
        } catch (IOException e) {
            log.warn("Could not open practice mode: {}", e.getMessage());
            return false;
        }
    }
}
