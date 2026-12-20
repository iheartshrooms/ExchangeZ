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

package haveno.core.practice;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.config.Config;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.BtczManagedNode;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.Res;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the private BitcoinZ network of practice mode, all on this computer.
 *
 * Practice mode (the --practice option) runs:
 * - the practice network's own BitcoinZ node (regtest), which mines a block every 15 seconds and
 *   holds the pretend coins it hands out, with the practice float fund's key;
 * - a seed node, so the app finds its practice trading network without Tor;
 * - a price server with fixed practice prices.
 * The app's own BitcoinZ node (BtczManagedNode) connects only to the practice network's node.
 * Nothing here runs outside practice mode, and nothing reaches the real network.
 */
@Slf4j
@Singleton
public class PracticeNetwork {

    // the practice chain mines about 3.5 million BTCZ in all (its block reward halves every 150 blocks), so coins are handed out sparingly
    public static final BigDecimal STARTING_COINS = new BigDecimal("1000000");
    public static final BigDecimal MORE_COINS = new BigDecimal("250000");
    static final int CONSOLIDATE_BLOCKS = 40;
    static final int BLOCK_SECONDS = 15;
    static final int START_HEIGHT = 400; // past BitcoinZ's network upgrades (Canopy at 300 on regtest), with coins old enough to spend
    // the practice float fund's private key, for Config.PRACTICE_FLOAT_FUND_ADDRESS: pretend coins only, so it can be public
    static final String FLOAT_FUND_KEY = "cMc617xzFGiGhc6nGTPXX19mB3tsU3Daj8RYkfsAK9ohj8JaPMbL";
    static final String START_OVER_SUFFIX = ".start-over";
    private static final String STARTING_COINS_SENT_FILE = "starting-coins-sent";
    private static final long WAIT_FOR_NODE_MS = TimeUnit.MINUTES.toMillis(20); // the first start downloads BitcoinZ's files

    private final Config config;
    private final BtczWalletService walletService;
    private final BtczConnectionService connectionService;
    private final ReadOnlyStringWrapper problem = new ReadOnlyStringWrapper(); // why practice mode could not start, or null
    private final PracticePriceServer priceServer = new PracticePriceServer(Config.PRACTICE_PRICE_PORT);
    @Nullable
    private BtczManagedNode networkNode;
    @Nullable
    private BtczRpcClient networkRpc;
    @Nullable
    private Process seedNode;
    @Nullable
    private ScheduledExecutorService executor;
    private volatile boolean started;
    private long blocksMined;
    @Nullable
    private String consolidationAddress;

    @Inject
    public PracticeNetwork(Config config, BtczWalletService walletService, BtczConnectionService connectionService) {
        this.config = config;
        this.walletService = walletService;
        this.connectionService = connectionService;
    }

    public boolean isPractice() {
        return config.practice;
    }

    /**
     * Why the practice network could not start, for the practice banner; empty while all is well.
     */
    public ReadOnlyStringProperty problemProperty() {
        return problem.getReadOnlyProperty();
    }

    File getDir() {
        return new File(config.storageDir.getParentFile(), "practice-network");
    }

    /**
     * Starts the practice network on a background thread, in practice mode only. The app's own
     * BitcoinZ node may start at the same time; it keeps trying to connect until this node is up.
     */
    public synchronized void start() {
        if (!config.practice || executor != null) return;
        executor = Executors.newScheduledThreadPool(1, runnable -> {
            Thread thread = new Thread(runnable, "PracticeNetwork");
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(() -> {
            try {
                priceServer.start();
                startNetworkNode();
                startSeedNode();
                started = true;
                executor.scheduleWithFixedDelay(this::mineBlock, BLOCK_SECONDS, BLOCK_SECONDS, TimeUnit.SECONDS);
                executor.scheduleWithFixedDelay(this::sendStartingCoinsOnce, 5, 5, TimeUnit.SECONDS);
            } catch (Exception e) {
                log.warn("Practice mode could not start: {}", e.toString());
                problem.set(e.getMessage() != null ? e.getMessage() : e.toString());
            }
        });
    }

    private void startNetworkNode() throws IOException, InterruptedException {
        File binary = BtczManagedNode.findBinary(config)
                .orElseThrow(() -> new IOException("Practice mode needs the BitcoinZ node that comes with ExchangeZ, which was not found"));
        List<String> args = List.of("listen=1", "bind=127.0.0.1", "port=" + Config.PRACTICE_NETWORK_P2P_PORT, "discover=0", "connect=0");
        networkNode = new BtczManagedNode(binary, getDir(), BtczManagedNode.getDefaultParamsDir(), Config.BTCZ_REGTEST, 0, args,
                Config.PRACTICE_NETWORK_RPC_PORT);
        BtczRpcConfig rpcConfig = networkNode.prepareConfig().withNodeName("practice network BitcoinZ");
        networkRpc = new BtczRpcClient(rpcConfig);
        networkNode.startInBackground();
        long deadline = System.currentTimeMillis() + WAIT_FOR_NODE_MS;
        while (true) {
            if (networkNode.getError() != null) throw new IOException(networkNode.getError());
            try {
                networkRpc.call("getblockcount");
                break;
            } catch (RuntimeException e) {
                if (System.currentTimeMillis() > deadline) throw new IOException("The practice network's BitcoinZ node did not start", e);
                Thread.sleep(1000);
            }
        }

        // the practice float fund's coins are kept by this node, without searching old blocks for them
        if (!networkRpc.call("validateaddress", Config.PRACTICE_FLOAT_FUND_ADDRESS).getAsJsonObject().get("ismine").getAsBoolean()) {
            networkRpc.call("importprivkey", FLOAT_FUND_KEY, "float fund", false);
        }
        long height = networkRpc.call("getblockcount").getAsLong();
        if (height < START_HEIGHT) {
            networkRpc.call("generate", START_HEIGHT - height);
            consolidate();
            networkRpc.call("generate", 1);
        }
        log.info("Practice network's BitcoinZ node is up at height {}", networkRpc.call("getblockcount").getAsLong());
    }

    // the seed node, run as its own program from the app's own files, like the app's other parts
    private void startSeedNode() throws IOException {
        File dir = new File(config.storageDir.getParentFile(), "practice-seed");
        Files.createDirectories(dir.toPath());
        List<String> command = new ArrayList<>();
        command.add(new File(new File(System.getProperty("java.home"), "bin"), isWindows() ? "java.exe" : "java").getAbsolutePath());
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.startsWith("-Djpackage") || arg.startsWith("-agentlib") || arg.startsWith("-javaagent") || arg.startsWith("-Xdebug")) continue;
            command.add(arg);
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("haveno.seednode.SeedNodeMain");
        command.add("--baseCurrencyNetwork=" + Config.baseCurrencyNetwork().name());
        command.add("--useLocalhostForP2P=true");
        command.add("--nodePort=" + Config.PRACTICE_SEED_NODE_PORT);
        command.add("--seedNodes=localhost:" + Config.PRACTICE_SEED_NODE_PORT);
        command.add("--appDataDir=" + dir.getAbsolutePath());
        command.add("--btczRunNode=false");
        command.add("--btczNodePort=" + Config.PRACTICE_NETWORK_RPC_PORT);
        command.add("--btczNodeUsername=" + BtczManagedNode.RPC_USER);
        command.add("--btczNodePassword=" + networkRpc.getConfig().getPassword());
        command.add("--btczFloatFundAddress=" + Config.PRACTICE_FLOAT_FUND_ADDRESS);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(dir, "seed-output.log")));
        seedNode = builder.start();
        log.info("Started the practice seed node on port {}", Config.PRACTICE_SEED_NODE_PORT);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    // one block at a time: the node refuses a block mined alongside another
    private synchronized void mineBlock() {
        try {
            if (networkRpc == null) return;
            networkRpc.call("generate", 1);
            if (++blocksMined % CONSOLIDATE_BLOCKS == 0) consolidate();
        } catch (RuntimeException e) {
            log.info("Practice network could not mine a block: {}", e.getMessage());
        }
    }

    // the mined coins come in many small pieces; joining them now and then keeps a payment of a
    // million coins from needing more pieces than a transaction can hold
    private synchronized void consolidate() {
        BigDecimal balance = networkRpc.call("getbalance").getAsBigDecimal();
        if (balance.signum() <= 0) return;
        if (consolidationAddress == null) consolidationAddress = networkRpc.call("getnewaddress").getAsString();
        networkRpc.call("sendtoaddress", consolidationAddress, balance, "", "", true);
    }

    // once per practice folder: the trader's starting coins, as soon as the app's own node is synced
    private void sendStartingCoinsOnce() {
        File sent = new File(getDir(), STARTING_COINS_SENT_FILE);
        if (sent.exists() || connectionService.getStatus().getState() != BtczNodeStatus.State.SYNCED) return;
        try {
            giveCoins(STARTING_COINS);
            Files.writeString(sent.toPath(), "sent");
        } catch (Exception e) {
            log.info("Practice network could not send the starting coins yet: {}", e.toString());
        }
    }

    /**
     * Sends practice coins to a new address of the trader's wallet. They arrive with the next
     * practice block.
     */
    public String giveCoins(BigDecimal amount) {
        if (!started || networkRpc == null) throw new IllegalStateException("The practice network is still starting");
        return sendCoins(walletService.getUnusedReceiveAddress(), amount);
    }

    private synchronized String sendCoins(String address, BigDecimal amount) {
        if (networkRpc.call("getbalance").getAsBigDecimal().compareTo(amount.add(BigDecimal.ONE)) < 0) {
            throw new IllegalStateException(Res.get("practice.noMoreCoins"));
        }
        String txid = networkRpc.call("sendtoaddress", address, amount).getAsString();
        log.info("Practice network sent {} practice BTCZ to {}", amount.toPlainString(), address);
        return txid;
    }

    /**
     * Asks for a fresh practice folder at the next start of practice mode. The app must close
     * after this, since its data is in use while it runs.
     */
    public void requestStartOver() throws IOException {
        Files.writeString(getStartOverFile(config).toPath(), "start over");
    }

    static File getStartOverFile(Config config) {
        return new File(config.appDataDir.getParentFile(), config.appName + START_OVER_SUFFIX);
    }

    /**
     * At the start of practice mode, before anything is read from the practice folder: empties it
     * if starting over was asked for, keeping only the app's settings file.
     *
     * @return true if the folder was emptied, so the configuration must be read again to make its folders
     */
    public static boolean startOverIfRequested(Config config) throws IOException {
        File request = getStartOverFile(config);
        if (!config.practice || !request.exists()) return false;
        Path keep = config.configFile == null ? null : config.configFile.toPath().toAbsolutePath();
        File[] files = config.appDataDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (keep != null && file.toPath().toAbsolutePath().equals(keep)) continue;
                deleteRecursively(file.toPath());
            }
        }
        Files.delete(request.toPath());
        log.info("Practice mode starts over in {}", config.appDataDir);
        return true;
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (Stream<Path> paths = Files.walk(path)) {
            for (Path each : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(each);
        }
    }

    /**
     * Stops all of the practice network, at shutdown.
     */
    public synchronized void shutDown() {
        if (executor == null) return;
        executor.shutdownNow();
        executor = null;
        priceServer.stop();
        if (seedNode != null) {
            seedNode.destroy();
            try {
                if (!seedNode.waitFor(20, TimeUnit.SECONDS)) seedNode.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            seedNode = null;
        }
        if (networkNode != null) networkNode.stop();
    }
}
