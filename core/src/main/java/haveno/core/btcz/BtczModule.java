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

package haveno.core.btcz;

import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.runjva.sourceforge.jsocks.protocol.Socks5Proxy;
import haveno.common.app.AppModule;
import haveno.common.config.Config;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapManagedNode;
import haveno.core.swap.SwapNodeMode;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.core.swap.electrum.ElectrumSwapNode;
import haveno.core.swap.electrum.PublicServers;
import haveno.network.Socks5ProxyProvider;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

import static com.google.inject.name.Names.named;

/**
 * Provides the BitcoinZ node settings, wallet service and connection service to the rest of
 * the app, as XmrModule and XmrConnectionModule do for Monero.
 *
 * The services are created the first time something asks for them, so installing this
 * module does not contact the node or change startup. The BitcoinZ classes are built here
 * with @Provides methods rather than @Inject constructors, so they stay free of Guice and
 * can be used on their own, e.g. in regtest test programs.
 */
@Slf4j
public class BtczModule extends AppModule {

    public BtczModule(Config config) {
        super(config);
    }

    @Override
    protected void configure() {
        bindConstant().annotatedWith(named(Config.BTCZ_NODE_HOST)).to(config.btczNodeHost);
        bindConstant().annotatedWith(named(Config.BTCZ_NODE_PORT)).to(config.btczNodePort);
        bindConstant().annotatedWith(named(Config.BTCZ_NODE_USERNAME)).to(config.btczNodeUsername);
        bindConstant().annotatedWith(named(Config.BTCZ_NODE_PASSWORD)).to(config.btczNodePassword);
        bindConstant().annotatedWith(named(Config.BTCZ_NETWORK)).to(config.btczNetwork);
        bind(BtczReservedFundsList.class).in(Singleton.class);
    }

    @Provides
    @Singleton
    BtczManagedNodeHolder provideBtczManagedNodeHolder() {
        return new BtczManagedNodeHolder(BtczManagedNode.create(config).orElse(null));
    }

    @Provides
    @Singleton
    BtczRpcConfig provideBtczRpcConfig(BtczManagedNodeHolder managedNode) {
        // the node the app runs for the user, when no node of the user's own is set up
        if (managedNode.get() != null) {
            try {
                return managedNode.get().prepareConfig();
            } catch (IOException e) {
                throw new IllegalStateException("Could not write the settings of the BitcoinZ node in " + managedNode.get().getDataDir(), e);
            }
        }
        return new BtczRpcConfig(config.btczNodeHost, config.btczNodePort, config.btczNodeUsername, config.btczNodePassword);
    }

    @Provides
    @Singleton
    BtczRpcClient provideBtczRpcClient(BtczRpcConfig rpcConfig) {
        return new BtczRpcClient(rpcConfig);
    }

    @Provides
    @Singleton
    BtczWalletService provideBtczWalletService(BtczRpcClient rpcClient) {
        return new BtczWalletService(rpcClient, toChain(config.btczNetwork));
    }

    @Provides
    @Singleton
    BtczConnectionService provideBtczConnectionService(BtczWalletService walletService, BtczRpcConfig rpcConfig, BtczManagedNodeHolder managedNode) {
        // BitcoinZ mines a block every 2.5 minutes, so checking every 10 seconds is plenty; regtest blocks come on demand
        Duration pollInterval = Config.BTCZ_REGTEST.equals(config.btczNetwork) ? Duration.ofSeconds(2) : Duration.ofSeconds(10);
        return new BtczConnectionService(walletService, rpcConfig, pollInterval, managedNode.get());
    }

    @Provides
    @Singleton
    SwapNodes provideSwapNodes(Socks5ProxyProvider socks5ProxyProvider) {
        // as for the BitcoinZ node; Bitcoin and Litecoin blocks come less often
        Duration pollInterval = Config.BTCZ_REGTEST.equals(config.btczNetwork) ? Duration.ofSeconds(2) : Duration.ofSeconds(10);
        Supplier<InetSocketAddress> tor = () -> torProxy(socks5ProxyProvider);
        return new SwapNodes(List.of(
                swapNodeService(SwapCoin.BTC, new BtczRpcConfig(config.btcNodeHost, config.btcNodePort, config.btcNodeUsername, config.btcNodePassword),
                        pollInterval, config.btcNodeWallet, config.btcElectrumServers, tor),
                swapNodeService(SwapCoin.LTC, new BtczRpcConfig(config.ltcNodeHost, config.ltcNodePort, config.ltcNodeUsername, config.ltcNodePassword),
                        pollInterval, config.ltcNodeWallet, config.ltcElectrumServers, tor)));
    }

    // Tor's SOCKS proxy, once the app's Tor is running
    @Nullable
    private static InetSocketAddress torProxy(Socks5ProxyProvider provider) {
        try {
            Socks5Proxy proxy = provider.getSocks5Proxy();
            return proxy == null ? null : new InetSocketAddress(proxy.getInetAddress(), proxy.getPort());
        } catch (RuntimeException e) {
            return null; // not started yet
        }
    }

    // the public servers, the pruned node the app runs (in the app's own wallet) or the trader's own node, as they chose
    private SwapNodeService swapNodeService(SwapCoin coin, BtczRpcConfig rpcConfig, Duration pollInterval, String wallet,
                                            String serverList, Supplier<InetSocketAddress> tor) {
        SwapNodeMode mode = SwapNodeMode.of(config, coin);
        // the node fields stay saved while another choice is used, but only the trader's own node uses them
        BtczRpcConfig notSetUp = new BtczRpcConfig(rpcConfig.getHost(), rpcConfig.getPort(), rpcConfig.getUsername(), "");
        if (mode == SwapNodeMode.PUBLIC) {
            try {
                Optional<ElectrumSwapNode> node = PublicServers.create(coin, config.btczNetwork, serverList, new File(config.storageDir.getParentFile(), "electrum"), tor);
                if (node.isPresent()) {
                    node.get().start();
                    return new SwapNodeService(coin, node.get().getRpcConfig(), config.btczNetwork, pollInterval, null).withPublicServers(node.get());
                }
                log.warn("Public {} servers can't be used on this network yet", coin.getDisplayName());
            } catch (IOException e) {
                log.error("Could not use public {} servers: {}", coin.getDisplayName(), e.getMessage());
            }
            return new SwapNodeService(coin, notSetUp, config.btczNetwork, pollInterval, wallet);
        }
        if (mode != SwapNodeMode.RUN) return new SwapNodeService(coin, mode == SwapNodeMode.OWN ? rpcConfig : notSetUp, config.btczNetwork, pollInterval, wallet);
        SwapManagedNode managedNode = SwapManagedNode.create(config, coin).orElse(null);
        if (managedNode == null) return new SwapNodeService(coin, notSetUp, config.btczNetwork, pollInterval, wallet);
        try {
            return new SwapNodeService(coin, managedNode.prepareConfig(), config.btczNetwork, pollInterval, wallet).withManagedNode(managedNode);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write the settings of the " + coin.getDisplayName() + " node in " + managedNode.getDataDir(), e);
        }
    }

    @Provides
    @Singleton
    BtczReservedFundsService provideBtczReservedFundsService(BtczWalletService walletService,
                                                             BtczReservedFundsList reservedFundsList,
                                                             BtczConnectionService connectionService,
                                                             SwapNodes swapNodes) {
        // a restarted node forgets its locks, so check as often as the node itself
        Duration checkInterval = Config.BTCZ_REGTEST.equals(config.btczNetwork) ? Duration.ofSeconds(2) : Duration.ofSeconds(10);
        return new BtczReservedFundsService(walletService, reservedFundsList, connectionService, swapNodes, checkInterval);
    }

    @Provides
    @Singleton
    BtczOfferService provideBtczOfferService(BtczWalletService walletService, BtczReservedFundsService reservedFundsService, SwapNodes swapNodes) {
        return new BtczOfferService(walletService, reservedFundsService, config.btczFloatFundAddress, swapNodes,
                Map.of(SwapCoin.BTC.name(), config.btcFloatFundAddress, SwapCoin.LTC.name(), config.ltcFloatFundAddress));
    }

    @Provides
    @Singleton
    BtczTradeService provideBtczTradeService(BtczWalletService walletService, BtczOfferService offerService) {
        return new BtczTradeService(walletService, offerService);
    }

    /**
     * Converts a btczNetwork option value to the chain name bitcoinzd reports in getblockchaininfo.
     */
    static String toChain(String btczNetwork) {
        switch (btczNetwork) {
            case Config.BTCZ_MAINNET:
                return BtczWalletService.CHAIN_MAINNET;
            case Config.BTCZ_TESTNET:
                return BtczWalletService.CHAIN_TESTNET;
            case Config.BTCZ_REGTEST:
                return BtczWalletService.CHAIN_REGTEST;
            default:
                throw new IllegalArgumentException("Unknown BitcoinZ network: " + btczNetwork);
        }
    }
}
