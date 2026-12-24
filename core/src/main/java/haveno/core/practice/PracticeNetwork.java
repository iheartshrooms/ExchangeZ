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

import com.google.gson.JsonElement;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.app.DevEnv;
import haveno.common.config.Config;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.BtczManagedNode;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapTradeService;
import haveno.proto.grpc.DisputeAgentsGrpc;
import haveno.proto.grpc.RegisterDisputeAgentRequest;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the private BitcoinZ network of practice mode, all on this computer.
 *
 * Practice mode (the --practice option) runs:
 * - the practice network's own BitcoinZ node (regtest), which mines a block every 15 seconds and
 *   holds the pretend coins it hands out, with the practice float fund's key;
 * - a seed node, so the app finds its practice trading network without Tor;
 * - a price server with fixed practice prices;
 * - a robot arbitrator and a robot trader (PracticeRobot), each an ExchangeZ daemon with its own
 *   BitcoinZ node;
 * - pretend Bitcoin and Litecoin chains (PracticeSwapChain), with a stand-in node for each app
 *   (PracticeSwapNode), so atomic swaps work without those networks.
 * The app's own BitcoinZ node (BtczManagedNode) connects only to the practice network's node.
 * Nothing here runs outside practice mode, and nothing reaches the real network.
 */
@Slf4j
@Singleton
public class PracticeNetwork {

    // the practice chain mines about 3.5 million BTCZ in all (its block reward halves every 150 blocks), so coins are handed out sparingly
    public static final BigDecimal STARTING_COINS = new BigDecimal("1000000");
    public static final BigDecimal MORE_COINS = new BigDecimal("250000");
    static final BigDecimal PIECE = new BigDecimal("250000");
    static final int CONSOLIDATE_BLOCKS = 40;
    static final BigDecimal ROBOT_COINS = new BigDecimal("1000000");
    static final BigDecimal ROBOT_MORE_COINS = new BigDecimal("500000");
    static final BigDecimal ROBOT_LOW_BALANCE = new BigDecimal("300000"); // enough for two more offers

    static final int ROBOT_SECONDS = 10;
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
    private PracticeHelperApp arbitrator;
    @Nullable
    private PracticeHelperApp robotApp;
    @Nullable
    private PracticeRobot robot;
    @Nullable
    private PracticeArbitrator robotArbitrator;
    private final Map<SwapCoin, PracticeSwapChain> swapChains = new EnumMap<>(SwapCoin.class);
    private final Map<SwapCoin, List<PracticeSwapNode>> swapNodes = new EnumMap<>(SwapCoin.class);
    private final ObjectProperty<RobotBehaviour> behaviour = new SimpleObjectProperty<>(RobotBehaviour.PERFECT);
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
        if (config.practice) loadBehaviour();
        active = config.practice;
    }

    private static volatile boolean active;

    /**
     * Whether the app runs in practice mode, for screens that only show a note about it.
     */
    public static boolean isActive() {
        return active;
    }

    public boolean isPractice() {
        return config.practice;
    }

    /**
     * How the robot traders behave, kept in the practice folder.
     */
    public ObjectProperty<RobotBehaviour> behaviourProperty() {
        return behaviour;
    }

    private File getBehaviourFile() {
        return new File(getDir(), "robot-behaviour");
    }

    private void loadBehaviour() {
        try {
            if (getBehaviourFile().isFile()) behaviour.set(RobotBehaviour.valueOf(Files.readString(getBehaviourFile().toPath()).trim()));
        } catch (IOException | IllegalArgumentException e) {
            log.info("Practice robots behave perfectly, since their saved behaviour could not be read: {}", e.getMessage());
        }
        behaviour.addListener((observable, oldValue, newValue) -> {
            try {
                Files.createDirectories(getDir().toPath());
                Files.writeString(getBehaviourFile().toPath(), newValue.name());
            } catch (IOException e) {
                log.warn("Could not save how the practice robots behave: {}", e.getMessage());
            }
        });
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
        executor = Executors.newScheduledThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "PracticeNetwork");
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(() -> {
            try {
                priceServer.start();
                startSwapNodes();
                startNetworkNode();
                startSeedNode();
                started = true;
                executor.scheduleWithFixedDelay(this::mineBlock, BLOCK_SECONDS, BLOCK_SECONDS, TimeUnit.SECONDS);
                executor.scheduleWithFixedDelay(this::sendStartingCoinsOnce, 5, 5, TimeUnit.SECONDS);
                executor.scheduleWithFixedDelay(this::giveSwapCoinsOnce, 5, 5, TimeUnit.SECONDS);
                startRobots(BtczManagedNode.findBinary(config).orElseThrow());
                executor.scheduleWithFixedDelay(this::runRobot, 0, ROBOT_SECONDS, TimeUnit.SECONDS);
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

    // what every helper app of the practice network is started with
    private List<String> commonArgs() {
        List<String> args = new ArrayList<>();
        args.add("--baseCurrencyNetwork=" + Config.baseCurrencyNetwork().name());
        args.add("--useLocalhostForP2P=true");
        args.add("--useDevPrivilegeKeys=true");
        args.add("--seedNodes=localhost:" + Config.PRACTICE_SEED_NODE_PORT);
        args.add("--providers=http://127.0.0.1:" + Config.PRACTICE_PRICE_PORT + "/");
        args.add("--btczFloatFundAddress=" + Config.PRACTICE_FLOAT_FUND_ADDRESS);
        args.add("--btcFloatFundAddress=" + Config.PRACTICE_BTC_FLOAT_FUND_ADDRESS);
        args.add("--ltcFloatFundAddress=" + Config.PRACTICE_LTC_FLOAT_FUND_ADDRESS);
        return args;
    }

    // the seed node, run as its own program from the app's own files
    private void startSeedNode() throws IOException {
        File dir = new File(config.storageDir.getParentFile(), "practice-seed");
        List<String> args = commonArgs();
        args.add("--nodePort=" + Config.PRACTICE_SEED_NODE_PORT);
        args.add("--appDataDir=" + new File(dir, "app").getAbsolutePath());
        args.add("--btczRunNode=false");
        args.add("--btczNodePort=" + Config.PRACTICE_NETWORK_RPC_PORT);
        args.add("--btczNodeUsername=" + BtczManagedNode.RPC_USER);
        args.add("--btczNodePassword=" + networkRpc.getConfig().getPassword());
        seedNode = PracticeHelperApp.startJavaProgram("haveno.seednode.SeedNodeMain", args, dir, "384m");
        log.info("Started the practice seed node on port {}", Config.PRACTICE_SEED_NODE_PORT);
    }

    // the robot arbitrator, registered once with the development key, and the robot trader with its accounts and coins
    private void startRobots(File binary) throws IOException, InterruptedException {
        File base = config.storageDir.getParentFile();
        arbitrator = new PracticeHelperApp("arbitrator", new File(base, "practice-arbitrator"), Config.PRACTICE_ARBITRATOR_PORT,
                Config.PRACTICE_ARBITRATOR_PORT + 20, Config.PRACTICE_ARBITRATOR_PORT + 10);
        arbitrator.start(binary, helperArgs(2));
        File registered = new File(arbitrator.getDir(), "registered");
        if (!registered.exists()) {
            // it registers its Bitcoin and Litecoin addresses too once its stand-in nodes have its wallets, so it can sign swap offers
            for (int i = 0; i < 120 && swapNodes.values().stream().anyMatch(nodes -> !nodes.get(2).hasWallet(SwapNodeService.WALLET)); i++) Thread.sleep(1000);
            Thread.sleep(3000); // its swap node service marks itself ready just after making the wallets
            arbitrator.withPassword(DisputeAgentsGrpc.newBlockingStub(arbitrator.getChannel())).registerDisputeAgent(RegisterDisputeAgentRequest.newBuilder()
                    .setDisputeAgentType("arbitrator").setRegistrationKey(DevEnv.DEV_PRIVILEGE_PRIV_KEY).build());
            Files.writeString(registered.toPath(), "registered");
            log.info("Practice arbitrator registered");
        }

        robotApp = new PracticeHelperApp("robot trader", new File(base, "practice-robot"), Config.PRACTICE_ROBOT_PORT,
                Config.PRACTICE_ROBOT_PORT + 20, Config.PRACTICE_ROBOT_PORT + 10);
        robotApp.start(binary, helperArgs(1));
        robot = new PracticeRobot(robotApp, behaviour::get);
        robot.setUpAccounts();
        robotArbitrator = new PracticeArbitrator(arbitrator, robot);
    }

    // ------------------------------------- swap coins -------------------------------------

    // the stand-in Bitcoin and Litecoin nodes, one each for the trader (0), the robot trader (1) and the robot arbitrator (2)
    private void startSwapNodes() throws IOException {
        for (SwapCoin coin : SwapCoin.values()) {
            PracticeSwapChain chain = new PracticeSwapChain(coin, new File(getDir(), coin.name().toLowerCase(Locale.ROOT) + "-chain.json"));
            swapChains.put(coin, chain);
            int basePort = coin == SwapCoin.BTC ? Config.PRACTICE_BTC_NODE_PORT : Config.PRACTICE_LTC_NODE_PORT;
            List<PracticeSwapNode> nodes = new ArrayList<>();
            for (int app = 0; app < 3; app++) {
                PracticeSwapNode node = new PracticeSwapNode(chain, basePort + app,
                        new File(getDir(), coin.name().toLowerCase(Locale.ROOT) + "-wallets-" + app + ".json"));
                node.start();
                nodes.add(node);
            }
            swapNodes.put(coin, nodes);
        }
    }

    // a helper app's settings: the common ones and its own stand-in Bitcoin and Litecoin nodes
    private List<String> helperArgs(int app) {
        List<String> args = commonArgs();
        args.add("--btcNodePort=" + (Config.PRACTICE_BTC_NODE_PORT + app));
        args.add("--btcNodeUsername=" + Config.PRACTICE_SWAP_NODE_PASSWORD);
        args.add("--btcNodePassword=" + Config.PRACTICE_SWAP_NODE_PASSWORD);
        args.add("--ltcNodePort=" + (Config.PRACTICE_LTC_NODE_PORT + app));
        args.add("--ltcNodeUsername=" + Config.PRACTICE_SWAP_NODE_PASSWORD);
        args.add("--ltcNodePassword=" + Config.PRACTICE_SWAP_NODE_PASSWORD);
        return args;
    }

    // the swap coins' blocks keep their real pace next to BitcoinZ's (a Litecoin block with each BitcoinZ block, a Bitcoin
    // block with every fourth), since swaps time their locks by each chain's block time
    private void mineSwapBlocks() {
        for (PracticeSwapChain chain : swapChains.values()) {
            long every = Math.max(1, chain.coin.getBlockSeconds() / SwapTradeService.BTCZ_BLOCK_SECONDS);
            if (blocksMined % every == 0) chain.mine();
        }
    }

    // once per app: practice Bitcoin and Litecoin, as soon as the app has made its wallet on its stand-in node
    private void giveSwapCoinsOnce() {
        for (Map.Entry<SwapCoin, List<PracticeSwapNode>> entry : swapNodes.entrySet()) {
            for (int app = 0; app < 2; app++) {
                PracticeSwapNode node = entry.getValue().get(app);
                File given = new File(getDir(), entry.getKey().name().toLowerCase(Locale.ROOT) + "-coins-given-" + app);
                if (given.exists() || !node.hasWallet(SwapNodeService.WALLET)) continue;
                try {
                    giveSwapCoins(node, swapStartingCoins(entry.getKey()));
                    Files.writeString(given.toPath(), "given");
                } catch (IOException | RuntimeException e) {
                    log.info("Practice network could not give {} yet: {}", entry.getKey().getDisplayName(), e.toString());
                }
            }
        }
    }

    // in two pieces, so one offer does not set aside all of them
    private void giveSwapCoins(PracticeSwapNode node, long satoshis) {
        PracticeSwapChain chain = swapChains.get(node.getCoin());
        for (int piece = 0; piece < 2; piece++) chain.mint(node.toScript(node.newAddress(SwapNodeService.WALLET)), satoshis / 2);
        log.info("Practice network gave {} practice {} to the app on port {}", SwapCoin.toCoinString(satoshis), node.getCoin().name(), node.getPort());
    }

    // 1 BTC or 50 LTC to start with, about the same worth
    static long swapStartingCoins(SwapCoin coin) {
        return coin == SwapCoin.BTC ? 100_000_000L : 5_000_000_000L;
    }

    // the robot keeps enough coins for its offers and trades
    private void fundRobot() {
        BtczRpcClient robotRpc = robotApp.getBtczRpc();
        // coins not set aside for offers count, including coins on their way, so the robot is not paid twice
        BigDecimal available = BigDecimal.ZERO;
        for (JsonElement output : robotRpc.call("listunspent", 0).getAsJsonArray()) {
            available = available.add(output.getAsJsonObject().get("amount").getAsBigDecimal());
        }
        if (available.compareTo(ROBOT_LOW_BALANCE) >= 0) return;
        List<String> addresses = new ArrayList<>();
        File funded = new File(robotApp.getDir(), "funded");
        BigDecimal amount = funded.exists() ? ROBOT_MORE_COINS : ROBOT_COINS;
        for (int i = 0; i < pieces(amount); i++) addresses.add(robotRpc.call("getnewaddress").getAsString());
        sendCoins(addresses, amount);
        try {
            Files.writeString(funded.toPath(), "funded");
        } catch (IOException e) {
            log.info("Could not note that the practice robot has its coins: {}", e.getMessage());
        }
    }

    private void runRobot() {
        try {
            fundRobot();
        } catch (RuntimeException e) {
            log.info("Practice robot could not get more coins: {}", e.getMessage());
        }
        try {
            robot.step();
        } catch (RuntimeException e) {
            log.info("Practice robot could not finish its round: {}", e.getMessage());
        }
        try {
            robotArbitrator.step();
        } catch (RuntimeException e) {
            log.info("Practice arbitrator could not finish its round: {}", e.getMessage());
        }
    }

    // one block at a time: the node refuses a block mined alongside another
    private synchronized void mineBlock() {
        try {
            if (networkRpc == null) return;
            networkRpc.call("generate", 1);
            blocksMined++;
            mineSwapBlocks();
            if (blocksMined % CONSOLIDATE_BLOCKS == 0) consolidate();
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
     * Sends practice coins to new addresses of the trader's wallet, in pieces of 250,000 BTCZ:
     * an offer sets aside whole pieces, so one big piece would tie up all the coins in one offer.
     * They arrive with the next practice block.
     */
    public String giveCoins(BigDecimal amount) {
        if (!started || networkRpc == null) throw new IllegalStateException("The practice network is still starting");
        // a quarter of the starting Bitcoin and Litecoin too, which the practice chains never run out of
        for (List<PracticeSwapNode> nodes : swapNodes.values()) {
            if (nodes.get(0).hasWallet(SwapNodeService.WALLET)) giveSwapCoins(nodes.get(0), swapStartingCoins(nodes.get(0).getCoin()) / 4);
        }
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < pieces(amount); i++) addresses.add(walletService.getNewAddress());
        return sendCoins(addresses, amount);
    }

    static int pieces(BigDecimal amount) {
        return Math.max(1, amount.divide(PIECE, 0, RoundingMode.DOWN).intValueExact());
    }

    // the amount, split evenly between the addresses
    private synchronized String sendCoins(List<String> addresses, BigDecimal amount) {
        if (networkRpc.call("getbalance").getAsBigDecimal().compareTo(amount.add(BigDecimal.ONE)) < 0) {
            throw new IllegalStateException(Res.get("practice.noMoreCoins"));
        }
        BigDecimal each = amount.divide(BigDecimal.valueOf(addresses.size()), 8, RoundingMode.DOWN);
        Map<String, BigDecimal> payments = new LinkedHashMap<>();
        for (String address : addresses) payments.put(address, each);
        String txid = networkRpc.call("sendmany", "", payments).getAsString();
        log.info("Practice network sent {} practice BTCZ to {}", amount.toPlainString(), addresses);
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
        for (List<PracticeSwapNode> nodes : swapNodes.values()) nodes.forEach(PracticeSwapNode::stop);
        // the helper apps stop side by side, so closing the app does not wait for each in turn
        List<Thread> stopping = new ArrayList<>();
        for (PracticeHelperApp app : new PracticeHelperApp[] {robotApp, arbitrator}) {
            if (app == null) continue;
            Thread thread = new Thread(app::stop, "PracticeStop");
            thread.start();
            stopping.add(thread);
        }
        for (Thread thread : stopping) {
            try {
                thread.join(TimeUnit.SECONDS.toMillis(60));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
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
