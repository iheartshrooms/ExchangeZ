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

package haveno.core.swap;

import haveno.common.config.Config;
import java.util.Locale;

/**
 * ExchangeZ: how the app reaches Bitcoin or Litecoin for atomic swaps: through public servers, a
 * pruned node it runs, the trader's own node, or not at all.
 */
public enum SwapNodeMode {
    PUBLIC("public"),
    RUN("run"),
    OWN("own"),
    NONE("");

    private final String option;

    SwapNodeMode(String option) {
        this.option = option;
    }

    /**
     * The value saved for the btcSwapNode and ltcSwapNode options.
     */
    public String getOption() {
        return option;
    }

    /**
     * The mode the settings give. The saved choice decides, so a node's RPC password can stay
     * filled in while public servers or the app's node are used; without one (settings saved by
     * 0.2), a password means the trader's own node, as it always did. Practice mode always uses
     * its own stand-in nodes.
     */
    public static SwapNodeMode of(Config config, SwapCoin coin) {
        boolean btc = coin == SwapCoin.BTC;
        boolean hasPassword = !(btc ? config.btcNodePassword : config.ltcNodePassword).isEmpty();
        if (config.practice) return hasPassword ? OWN : NONE;
        String chosen = (btc ? config.btcSwapNode : config.ltcSwapNode).trim().toLowerCase(Locale.ROOT);
        if (PUBLIC.option.equals(chosen)) return PUBLIC;
        if (RUN.option.equals(chosen)) return RUN;
        if (OWN.option.equals(chosen)) return hasPassword ? OWN : NONE;
        if (hasPassword) return OWN;
        if (btc ? config.btcPublicServers : config.ltcPublicServers) return PUBLIC;
        if (btc ? config.btcRunNode : config.ltcRunNode) return RUN;
        return NONE;
    }
}
