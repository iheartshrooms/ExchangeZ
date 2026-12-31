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

package haveno.desktop.main.settings.network;

import haveno.common.config.Config;
import haveno.common.config.ConfigFileEditor;
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeMode;
import haveno.core.swap.SwapNodeRelease;
import haveno.desktop.main.overlays.popups.Popup;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: asking ExchangeZ to run a pruned Bitcoin or Litecoin node, or to use public servers,
 * for atomic swaps, from the swap account screen or the network settings. What it costs (download, first sync, disk space)
 * is said before anything is changed.
 */
@Slf4j
public final class RunSwapNode {

    private RunSwapNode() {
    }

    /**
     * What running the coin's node means: the program download, the first sync and the disk
     * space it keeps.
     */
    public static String explain(SwapCoin coin) {
        SwapNodeRelease.Release release = SwapNodeRelease.of(coin);
        boolean btc = coin == SwapCoin.BTC;
        return Res.get("swapNode.explain", coin.getDisplayName(), (btc ? "Bitcoin Core " : "Litecoin Core ") + release.getVersion(),
                btc ? "60 to 90" : "35", release.getHost(), btc ? "15" : "5");
    }

    /**
     * Explains running the coin's node and, if the trader agrees, saves the choice for the next
     * start.
     */
    public static void offer(Config config, SwapCoin coin) {
        new Popup().headLine(Res.get("swapNode.offer.headline", coin.getDisplayName()))
                .information(explain(coin))
                .actionButtonText(Res.get("swapNode.offer.yes", coin.getDisplayName()))
                .onAction(() -> save(config, coin))
                .closeButtonText(Res.get("shared.cancel"))
                .show();
    }

    /**
     * Explains public servers and, if the trader agrees, saves the choice for the next start.
     */
    public static void offerPublicServers(Config config, SwapCoin coin) {
        new Popup().headLine(Res.get("swapNode.public.headline", coin.getDisplayName()))
                .information(Res.get("settings.nodes.swap.public.help", coin.getDisplayName()))
                .actionButtonText(Res.get("swapNode.public.yes", coin.getDisplayName()))
                .onAction(() -> savePublicServers(config, coin))
                .closeButtonText(Res.get("shared.cancel"))
                .show();
    }

    private static void savePublicServers(Config config, SwapCoin coin) {
        try {
            ConfigFileEditor editor = new ConfigFileEditor(config.configFile);
            boolean btc = coin == SwapCoin.BTC;
            editor.setOption(btc ? Config.BTC_SWAP_NODE : Config.LTC_SWAP_NODE, SwapNodeMode.PUBLIC.getOption());
            editor.setOption(btc ? Config.BTC_PUBLIC_SERVERS : Config.LTC_PUBLIC_SERVERS, "true");
            editor.clearOption(btc ? Config.BTC_RUN_NODE : Config.LTC_RUN_NODE);
            new Popup().feedback(Res.get("swapNode.public.saved", coin.getDisplayName())).show();
        } catch (RuntimeException e) {
            log.warn("Could not save the {} public servers choice to {}", coin.getDisplayName(), config.configFile, e);
            new Popup().warning(Res.get("settings.nodes.notSaved", String.valueOf(e.getMessage()))).show();
        }
    }

    private static void save(Config config, SwapCoin coin) {
        try {
            ConfigFileEditor editor = new ConfigFileEditor(config.configFile);
            editor.setOption(coin == SwapCoin.BTC ? Config.BTC_SWAP_NODE : Config.LTC_SWAP_NODE, SwapNodeMode.RUN.getOption());
            editor.setOption(coin == SwapCoin.BTC ? Config.BTC_RUN_NODE : Config.LTC_RUN_NODE, "true");
            editor.clearOption(coin == SwapCoin.BTC ? Config.BTC_PUBLIC_SERVERS : Config.LTC_PUBLIC_SERVERS);
            new Popup().feedback(Res.get("swapNode.offer.saved", coin.getDisplayName())).show();
        } catch (RuntimeException e) {
            log.warn("Could not save the {} node choice to {}", coin.getDisplayName(), config.configFile, e);
            new Popup().warning(Res.get("settings.nodes.notSaved", String.valueOf(e.getMessage()))).show();
        }
    }
}
