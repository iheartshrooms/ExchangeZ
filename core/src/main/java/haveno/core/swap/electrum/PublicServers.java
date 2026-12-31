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

package haveno.core.swap.electrum;

import haveno.common.config.Config;
import haveno.core.swap.SwapCoin;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: a trader's Bitcoin or Litecoin reached through public Electrum servers instead of a
 * node: the servers to use, and the stand-in for the node that the swap code talks to.
 */
@Slf4j
public final class PublicServers {

    private static final String SERVERS_RESOURCE = "/electrum-servers.txt";

    private PublicServers() {
    }

    /**
     * The chain the servers are for: the real one, or a test network of the trader's own
     * (regtest); BitcoinZ's testnet has no public servers for the swap coins.
     */
    @Nullable
    private static String chain(String btczNetwork) {
        if (Config.BTCZ_MAINNET.equals(btczNetwork)) return "main";
        if (Config.BTCZ_REGTEST.equals(btczNetwork)) return "regtest";
        return null;
    }

    /**
     * Whether public servers can be used for the coin on this network: there must be a checkpoint
     * for its block headers to start from.
     */
    public static boolean isAvailable(SwapCoin coin, String btczNetwork) {
        String chain = chain(btczNetwork);
        return chain != null && ElectrumChainParams.of(coin, chain).isPresent();
    }

    /**
     * The servers that come with ExchangeZ for the coin.
     */
    public static List<ElectrumServer> getBuiltIn(SwapCoin coin) {
        List<ElectrumServer> servers = new ArrayList<>();
        try (InputStream in = PublicServers.class.getResourceAsStream(SERVERS_RESOURCE)) {
            if (in == null) return servers;
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+");
                if (parts.length == 2 && parts[0].equalsIgnoreCase(coin.name())) servers.add(ElectrumServer.parse(parts[1]));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the built-in {} servers: {}", coin.getDisplayName(), e.getMessage());
        }
        return servers;
    }

    /**
     * The servers in a list the trader typed (host:port:s, separated by commas or spaces).
     *
     * @throws IllegalArgumentException naming the first entry that isn't a server address
     */
    public static List<ElectrumServer> parse(String list) {
        List<ElectrumServer> servers = new ArrayList<>();
        for (String entry : list.split("[,\\s]+")) if (!entry.isBlank()) servers.add(ElectrumServer.parse(entry));
        return servers;
    }

    /**
     * A new receiving address of the wallet that public servers would use, made from its seed
     * without connecting to anything (the wallet is created if there is none yet), so coins can be
     * sent to it before switching.
     */
    public static String newAddressOffline(SwapCoin coin, String btczNetwork, File dir) throws IOException {
        String chain = chain(btczNetwork);
        Optional<ElectrumChainParams> params = chain == null ? Optional.empty() : ElectrumChainParams.of(coin, chain);
        if (params.isEmpty()) throw new IOException("Public servers can't be used for " + coin.getDisplayName() + " on this network");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not make " + dir);
        ElectrumNetwork network = new ElectrumNetwork(params.get(), List.of(), () -> null, new File(dir, coin.name() + ".headers"));
        return ElectrumWallet.openOrCreate(network, new File(dir, coin.name() + "-wallet.json")).newAddress();
    }

    /**
     * The stand-in for the coin's node, not started yet, or empty if public servers can't be used
     * for the coin on this network.
     *
     * @param serverList the trader's servers, or empty for the built-in ones (a test network has none built in)
     * @param dir        the folder for the wallet and the checked block headers
     * @param tor        Tor's SOCKS proxy once it's running; on the real network nothing connects without it
     */
    public static Optional<ElectrumSwapNode> create(SwapCoin coin, String btczNetwork, String serverList, File dir,
                                                    Supplier<InetSocketAddress> tor) throws IOException {
        String chain = chain(btczNetwork);
        if (chain == null) return Optional.empty();
        Optional<ElectrumChainParams> params = ElectrumChainParams.of(coin, chain);
        if (params.isEmpty()) return Optional.empty();
        List<ElectrumServer> servers;
        try {
            servers = serverList.isBlank() ? getBuiltIn(coin) : parse(serverList);
        } catch (IllegalArgumentException e) {
            throw new IOException("The " + coin.getDisplayName() + " server list has a mistake: " + e.getMessage(), e);
        }
        if (servers.isEmpty()) throw new IOException("There are no " + coin.getDisplayName() + " servers to use");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not make " + dir);
        ElectrumNetwork network = new ElectrumNetwork(params.get(), servers, tor, new File(dir, coin.name() + ".headers"));
        network.setTorOnly("main".equals(chain));
        ElectrumWallet wallet = ElectrumWallet.openOrCreate(network, new File(dir, coin.name() + "-wallet.json"));
        return Optional.of(new ElectrumSwapNode(network, wallet, new File(dir, coin.name() + "-wallets.json")));
    }
}
