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
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.swap.electrum.PublicServers;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * ExchangeZ: moving a trader's Bitcoin or Litecoin to the wallet they are switching to, between
 * public servers and their own node, so the coins don't stay behind in a wallet the app stops
 * showing.
 */
public final class SwapFundsMove {

    private SwapFundsMove() {
    }

    /**
     * Whether the coins can be moved for this switch: both wallets must be reachable now, which
     * leaves out a node the app hasn't run yet.
     */
    public static boolean canMove(SwapNodeMode from, SwapNodeMode to) {
        return from == SwapNodeMode.PUBLIC && to == SwapNodeMode.OWN || from == SwapNodeMode.OWN && to == SwapNodeMode.PUBLIC;
    }

    /**
     * A new address of the wallet the app will use after switching to {@code to}.
     *
     * @param node   the trader's node as typed in the settings (used when switching to it)
     * @param wallet the node wallet typed in the settings, or null for the app's own
     * @throws IOException if the wallet can't be reached, saying why
     */
    public static String getNewWalletAddress(Config config, SwapCoin coin, SwapNodeMode to, BtczRpcConfig node, @Nullable String wallet) throws IOException {
        if (to == SwapNodeMode.PUBLIC) return PublicServers.newAddressOffline(coin, config.btczNetwork, new File(config.storageDir.getParentFile(), "electrum"));
        if (to != SwapNodeMode.OWN) throw new IOException("The coins can only be moved between public servers and your own node");
        // the node checked once, making the app's wallet on it the first time, as the app does when it starts
        SwapNodeService target = new SwapNodeService(coin, node, config.btczNetwork, Duration.ofSeconds(10), wallet);
        BtczNodeStatus status;
        try {
            status = target.poll();
        } catch (RuntimeException e) {
            throw new IOException("Couldn't reach your " + coin.getDisplayName() + " node: " + e.getMessage(), e);
        }
        if (!target.isReady()) {
            String why = status.getMessage() != null ? status.getMessage() : status.getState().name().toLowerCase(Locale.ROOT);
            throw new IOException("Your " + coin.getDisplayName() + " node isn't ready (" + why + "): move the coins once it is synced");
        }
        return target.getNewAddress();
    }
}
