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

package haveno.core.notifications.tradealerts;

import haveno.core.user.Preferences;
import javax.annotation.Nullable;

/**
 * ExchangeZ: the trader's trade alert choices, kept in the app's (password-protected) preferences:
 * alerts on or off (off at first), alerts on this computer, the personal code for Telegram or
 * Discord messages, and each event (all on until switched off).
 */
public final class TradeAlertSettings {

    static final String ENABLED = "enabled";
    static final String DESKTOP = "desktop";
    static final String CODE = "code";
    static final String EVENT_PREFIX = "event.";

    private final Preferences preferences;

    public TradeAlertSettings(Preferences preferences) {
        this.preferences = preferences;
    }

    public boolean isEnabled() {
        return "true".equals(preferences.getTradeAlertSetting(ENABLED));
    }

    public void setEnabled(boolean enabled) {
        preferences.setTradeAlertSetting(ENABLED, enabled ? "true" : null);
    }

    /**
     * Alerts as notifications on this computer; on unless switched off.
     */
    public boolean isDesktop() {
        return !"false".equals(preferences.getTradeAlertSetting(DESKTOP));
    }

    public void setDesktop(boolean desktop) {
        preferences.setTradeAlertSetting(DESKTOP, desktop ? null : "false");
    }

    /**
     * The personal alert code from the ExchangeZ alert bot on Telegram or Discord, or null.
     */
    @Nullable
    public String getCode() {
        return preferences.getTradeAlertSetting(CODE);
    }

    public void setCode(@Nullable String code) {
        preferences.setTradeAlertSetting(CODE, code == null ? null : code.trim());
    }

    public boolean isOn(TradeAlertEvent event) {
        return event == TradeAlertEvent.TEST || !"false".equals(preferences.getTradeAlertSetting(EVENT_PREFIX + event.name()));
    }

    public void setOn(TradeAlertEvent event, boolean on) {
        preferences.setTradeAlertSetting(EVENT_PREFIX + event.name(), on ? null : "false");
    }

    /**
     * A code looks like one the alert service gives out: 20 to 100 letters, digits, - and _.
     */
    public static boolean isValidCode(@Nullable String code) {
        return code != null && code.trim().matches("[A-Za-z0-9_-]{20,100}");
    }
}
