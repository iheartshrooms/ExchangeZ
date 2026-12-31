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

import haveno.common.config.Config;
import haveno.core.locale.Res;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the BitcoinZ node the app runs for the user, so nobody has to set one up by hand.
 *
 * The node is the bitcoinzd program installed with the app (or given with btczNodeBinary). It
 * keeps its blocks and wallet in a folder of the app's data folder, has its own settings file
 * there with a random RPC password, and answers RPC on its own port, so it never meets a
 * BitcoinZ node or wallet the user runs as well. Before its first start it needs BitcoinZ's
 * zk-SNARK parameter files (about 770 MB, shared with other Zcash-family wallets): they are
 * downloaded from the address BitcoinZ's own fetch-params script uses, and each is checked
 * against its published SHA-256 hash before it is used.
 *
 * The node starts on a background thread, since the first download takes a while, and is asked
 * to stop when the app shuts down.
 */
@Slf4j
public class BtczManagedNode {

    public static final String RPC_USER = "exchangez";
    public static final int MAINNET_RPC_PORT = 21979; // not BitcoinZ's 1979, so it never meets a node the user runs too
    public static final int TESTNET_RPC_PORT = 31979;
    public static final int REGTEST_RPC_PORT = 41979; // practice mode's, so it can run beside a test network's app
    public static final String CONF_FILE_NAME = "bitcoinz.conf";
    static final String PARAMS_URL = "https://download.z.cash/downloads/";

    // the parameter files bitcoinzd loads at startup, with their sizes and SHA-256 hashes from zcutil/fetch-params.sh in btcz/bitcoinz
    static final List<ParamsFile> PARAMS_FILES = List.of(
            new ParamsFile("sapling-spend.params", 47958396L, "8e48ffd23abb3a5fd9c5589204f32d9c31285a04b78096ba40a79b75677efc13"),
            new ParamsFile("sapling-output.params", 3592860L, "2f0ebbcbb9bb0bcffe95a397e7eba89c29eb4dde6191c339db88570e3f3fb0e4"),
            new ParamsFile("sprout-groth16.params", 725523612L, "b685d700c60328498fbde589c8c7c484c722b788b265b72af448a5bf0ee55b50"));

    @Value
    static class ParamsFile {
        String name;
        long size;
        String sha256;
    }

    private final File binary;
    private final File dataDir;
    private final File paramsDir;
    private final String network;
    // how long the app waits for the node to stop when the app closes: within the app's own 4 minute shut-down limit
    static final int DB_CACHE_MB = 200;
    public static final Duration STOP_WAIT = Duration.ofSeconds(150);
    // how long a start waits for a node that is still stopping
    static final Duration LOCK_WAIT = Duration.ofMinutes(10);
    private final int prune;
    private final List<String> extraArgs;
    private final int rpcPort; // 0 for the network's usual port of the app's node
    private static final Object PARAMS_LOCK = new Object(); // two nodes starting at once (practice mode) download the files once
    private volatile String preparing; // what the node is waiting for before it can start, null once it has started
    private volatile String error;     // why the node could not be started, null if it could
    @Nullable
    private Process process;
    @Nullable
    private BtczRpcConfig rpcConfig;
    private Thread starter;
    private volatile boolean stopping;
    private boolean reindex; // a node that was pruned must rebuild its block index to keep all blocks again
    @Nullable
    private BtczBootstrap bootstrap; // the chain copy the node gets for its first start, if it should get one
    private volatile boolean holdPruning;
    private boolean stopRequested; // the stop request was sent // no pruning until the first sync from the chain copy is done

    /**
     * The node the app runs, if the app should run one: only when no node password is set, the
     * btczRunNode option is on and a bitcoinzd program is found.
     */
    public static Optional<BtczManagedNode> create(Config config) {
        if (!config.btczRunNode || !config.btczNodePassword.isEmpty()) return Optional.empty();
        Optional<File> binary = findBinary(config);
        if (binary.isEmpty()) {
            if (!config.btczNodeBinary.isEmpty()) log.warn("No bitcoinzd program at {}", config.btczNodeBinary);
            return Optional.empty();
        }
        List<String> extraArgs = new ArrayList<>();
        // in practice mode the node joins only the practice network on this computer
        if (config.practice) extraArgs.add("connect=127.0.0.1:" + Config.PRACTICE_NETWORK_P2P_PORT);
        for (String arg : config.btczNodeArgs.split(",")) if (!arg.isBlank()) extraArgs.add(arg.trim());
        BtczManagedNode node = new BtczManagedNode(binary.get(), new File(config.storageDir.getParentFile(), "bitcoinz"), getDefaultParamsDir(),
                config.btczNetwork, config.btczNodePrune, extraArgs, 0);
        // the chain copy is of mainnet; test networks and practice mode sync their short chains from peers
        if (config.btczNodeBootstrap && !config.practice && Config.BTCZ_MAINNET.equals(config.btczNetwork)) {
            node.bootstrap = new BtczBootstrap(node.dataDir);
        }
        return Optional.of(node);
    }

    /**
     * The bitcoinzd program the app runs: the one given with btczNodeBinary, or the one installed
     * with the app.
     */
    public static Optional<File> findBinary(Config config) {
        Optional<File> binary = config.btczNodeBinary.isEmpty() ? findInstalledBinary() : Optional.of(new File(config.btczNodeBinary));
        return binary.filter(File::isFile);
    }

    public BtczManagedNode(File binary, File dataDir, File paramsDir, String network, int prune, List<String> extraArgs, int rpcPort) {
        this.binary = binary;
        this.dataDir = dataDir;
        this.paramsDir = paramsDir;
        this.network = network;
        this.prune = prune;
        this.extraArgs = List.copyOf(extraArgs);
        this.rpcPort = rpcPort;
    }

    /**
     * The bitcoinzd program installed with the app, in the bitcoinz folder the installer puts
     * near the app's launcher (beside it on Windows, in lib on Linux, in Contents on macOS), if
     * there is one.
     */
    public static Optional<File> findInstalledBinary() {
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath == null) return Optional.empty();
        String name = isWindows() ? "bitcoinzd.exe" : "bitcoinzd";
        File appDir = new File(appPath).getAbsoluteFile().getParentFile();
        File parentDir = appDir.getParentFile();
        File libDir = parentDir == null ? null : new File(parentDir, "lib");
        for (File dir : new File[] {appDir, new File(appDir, "app"), parentDir, libDir}) {
            if (dir == null) continue;
            File binary = new File(new File(dir, "bitcoinz"), name);
            if (binary.isFile()) return Optional.of(binary);
        }
        return Optional.empty();
    }

    /**
     * Where bitcoinzd looks for the parameter files (ZC_GetParamsDir in src/util.cpp of btcz/bitcoinz).
     */
    public static File getDefaultParamsDir() {
        String home = System.getProperty("user.home");
        if (isWindows()) {
            String appData = System.getenv("APPDATA");
            return new File(appData != null ? appData : home, "ZcashParams");
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")) {
            return new File(home, "Library/Application Support/ZcashParams");
        }
        return new File(home, ".zcash-params");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    public File getDataDir() {
        return dataDir;
    }

    public File getBackupDir() {
        return new File(dataDir, "backups");
    }

    public int getRpcPort() {
        if (rpcPort != 0) return rpcPort;
        if (Config.BTCZ_MAINNET.equals(network)) return MAINNET_RPC_PORT;
        return Config.BTCZ_REGTEST.equals(network) ? REGTEST_RPC_PORT : TESTNET_RPC_PORT;
    }

    /**
     * Writes the node's settings file, keeping the RPC password of an earlier one, and returns
     * the RPC settings for reaching the node. The settings are written again at every start, so
     * a change of pruning applies from the next start.
     */
    public synchronized BtczRpcConfig prepareConfig() throws IOException {
        if (rpcConfig != null) return rpcConfig;
        Files.createDirectories(dataDir.toPath());
        Files.createDirectories(getBackupDir().toPath());
        File confFile = new File(dataDir, CONF_FILE_NAME);
        Map<String, String> earlier = confFile.isFile() ? readSettings(confFile) : Map.of();
        String password = earlier.get("rpcpassword");
        String earlierPrune = earlier.get("prune");
        holdPruning = bootstrap != null && bootstrap.isPruningHeld();
        reindex = getPrune() == 0 && earlierPrune != null && !"0".equals(earlierPrune);
        if (password == null || password.isEmpty()) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            password = HexFormat.of().formatHex(bytes);
        }
        Files.writeString(confFile.toPath(), buildSettings(password), StandardCharsets.UTF_8);
        rpcConfig = new BtczRpcConfig(BtczRpcConfig.DEFAULT_HOST, getRpcPort(), RPC_USER, password).withNodeName("ExchangeZ BitcoinZ");
        return rpcConfig;
    }

    // the node's settings file: RPC only from this computer, no incoming connections, and the network of the app
    String buildSettings(String password) {
        StringBuilder settings = new StringBuilder();
        settings.append("# written by ExchangeZ at each start; ExchangeZ runs this node for you\n");
        if (Config.BTCZ_TESTNET.equals(network)) settings.append("testnet=1\n");
        if (Config.BTCZ_REGTEST.equals(network)) settings.append("regtest=1\n");
        settings.append("server=1\n");
        settings.append("listen=0\n");
        settings.append("rpcuser=").append(RPC_USER).append('\n');
        settings.append("rpcpassword=").append(password).append('\n');
        settings.append("rpcport=").append(getRpcPort()).append('\n');
        settings.append("rpcbind=127.0.0.1\n");
        settings.append("rpcallowip=127.0.0.1\n");
        settings.append("showmetrics=0\n");
        settings.append("exportdir=").append(getBackupDir().getAbsolutePath()).append('\n'); // where the wallet backups of Account → Backup go
        if (getPrune() > 0) settings.append("prune=").append(getPrune()).append('\n');
        // bitcoinzd saves its sync progress only when this cache fills (or once a day, or when it stops), so a crash or a
        // power cut loses everything since: a cache smaller than the default 450 MB keeps that to minutes, at a small cost in speed
        settings.append("dbcache=").append(DB_CACHE_MB).append('\n');
        return settings.toString();
    }

    // bitcoinzd 2.3.1 updates its wallet's record of the last block it has seen only now and then, and refuses to start
    // if pruning has deleted the blocks after it, which a first sync from the chain copy, adding blocks fast, can cause:
    // the node keeps all blocks until that sync is done, and pruning applies from the next start
    private int getPrune() {
        return holdPruning ? 0 : prune;
    }

    static Map<String, String> readSettings(File confFile) throws IOException {
        Map<String, String> settings = new LinkedHashMap<>();
        for (String line : Files.readAllLines(confFile.toPath(), StandardCharsets.UTF_8)) {
            int equals = line.indexOf('=');
            if (line.startsWith("#") || equals <= 0) continue;
            settings.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim());
        }
        return settings;
    }

    /**
     * What the node waits for before it can start, e.g. a download in progress; null once it
     * has started, or if it was not started.
     */
    @Nullable
    public String getPreparing() {
        return preparing;
    }

    /**
     * Why the node could not be started, or null.
     */
    @Nullable
    public String getError() {
        return error;
    }

    /**
     * Starts the node on a background thread: downloads any missing parameter files, then runs
     * bitcoinzd, unless a node already answers with this node's settings (e.g. left running when
     * the app stopped). Calling it again has no effect.
     */
    public synchronized void startInBackground() {
        if (starter != null) return;
        preparing = Res.get("btczNode.starting");
        starter = new Thread(() -> {
            try {
                BtczRpcConfig config = prepareConfig();
                if (answers(config)) {
                    log.info("The BitcoinZ node of ExchangeZ is already running");
                } else {
                    ensureParamsFiles();
                    if (bootstrap != null) {
                        bootstrap.cleanUp();
                        // the whole copy before a first start, or the rest of it for a node far behind
                        boolean imports = bootstrap.isWanted() ? bootstrap.download(message -> preparing = message)
                                : bootstrap.isCatchUpWanted() && bootstrap.downloadCatchUp(message -> preparing = message);
                        if (imports && prune > 0) {
                            holdPruning = true;
                            Files.writeString(new File(dataDir, CONF_FILE_NAME).toPath(), buildSettings(config.getPassword()), StandardCharsets.UTF_8);
                        }
                    }
                    launch();
                }
                error = null;
            } catch (Exception e) {
                log.warn("Could not start the BitcoinZ node of ExchangeZ: {}", e.toString());
                error = e.getMessage() != null ? e.getMessage() : e.toString();
            } finally {
                preparing = null;
            }
        }, "BtczManagedNode");
        starter.setDaemon(true);
        starter.start();
    }

    private static boolean answers(BtczRpcConfig config) {
        try {
            new BtczRpcClient(config).call("getblockcount");
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Downloads each parameter file that is missing or does not match its hash, checking it
     * before putting it in place.
     */
    void ensureParamsFiles() throws IOException {
        synchronized (PARAMS_LOCK) {
            Files.createDirectories(paramsDir.toPath());
            // the real app and practice mode are separate programs that may start at once: a file lock lets one
            // download while the other waits, then finds the files in place
            try (FileChannel lockChannel = FileChannel.open(new File(paramsDir, ".exchangez-download.lock").toPath(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = lockChannel.lock()) {
                downloadMissingParamsFiles();
            }
        }
    }

    private void downloadMissingParamsFiles() throws IOException {
        Files.createDirectories(paramsDir.toPath());
        long total = 0;
        for (ParamsFile file : PARAMS_FILES) if (!isValid(file)) total += file.getSize();
        long done = 0;
        for (ParamsFile file : PARAMS_FILES) {
            if (isValid(file)) continue;
            download(file, done, total);
            done += file.getSize();
        }
    }

    private boolean isValid(ParamsFile file) throws IOException {
        File target = new File(paramsDir, file.getName());
        if (!target.isFile() || target.length() != file.getSize()) return false;
        // hashing 777 MB takes a while, and practice mode starts several nodes: a file already checked, unchanged since,
        // isn't hashed again
        File checked = new File(paramsDir, file.getName() + ".exchangez-checked");
        String stamp = file.getSha256() + " " + target.length() + " " + target.lastModified();
        if (checked.isFile() && stamp.equals(Files.readString(checked.toPath()).trim())) return true;
        if (!file.getSha256().equals(sha256(target))) return false;
        try {
            Files.writeString(checked.toPath(), stamp);
        } catch (IOException e) {
            log.debug("Could not note that {} was checked: {}", file.getName(), e.getMessage());
        }
        return true;
    }

    private void download(ParamsFile file, long doneBefore, long total) throws IOException {
        File part = Files.createTempFile(paramsDir.toPath(), file.getName() + ".", ".part").toFile(); // this program's own
        log.info("Downloading {} for the BitcoinZ node", file.getName());
        HttpURLConnection connection = (HttpURLConnection) new URL(PARAMS_URL + file.getName()).openConnection();
        connection.setConnectTimeout((int) Duration.ofSeconds(30).toMillis());
        connection.setReadTimeout((int) Duration.ofSeconds(60).toMillis());
        try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(part.toPath())) {
            byte[] buffer = new byte[1 << 16];
            long received = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                received += read;
                preparing = Res.get("btczNode.downloading", (doneBefore + received) / 1_000_000, total / 1_000_000);
            }
        } catch (IOException e) {
            Files.deleteIfExists(part.toPath());
            throw e;
        } finally {
            connection.disconnect();
        }
        if (part.length() != file.getSize() || !file.getSha256().equals(sha256(part))) {
            Files.deleteIfExists(part.toPath());
            throw new IOException(Res.get("btczNode.badDownload", file.getName()));
        }
        Files.move(part.toPath(), new File(paramsDir, file.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file.toPath())) {
                byte[] buffer = new byte[1 << 16];
                int read;
                while ((read = in.read(buffer)) > 0) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // the command that runs the node, with its data folder and settings file
    List<String> buildCommand() {
        List<String> command = new ArrayList<>();
        command.add(binary.getAbsolutePath());
        command.add("-datadir=" + dataDir.getAbsolutePath());
        command.add("-conf=" + new File(dataDir, CONF_FILE_NAME).getAbsolutePath());
        command.add("-printtoconsole=0");
        if (reindex) command.add("-reindex");
        for (String arg : extraArgs) command.add(arg.startsWith("-") ? arg : "-" + arg);
        return command;
    }

    /**
     * Whether the node this app started is still running.
     */
    public boolean isRunning() {
        Process running = process;
        return running != null && running.isAlive();
    }

    /**
     * Whether the node is importing the chain copy downloaded for its first start. Once it has,
     * the copy is deleted.
     */
    public boolean isImportingBootstrap() {
        if (bootstrap == null) return false;
        if (bootstrap.isImporting()) return true;
        bootstrap.cleanUp();
        return false;
    }

    /**
     * Called once the node is synced: the first sync from the chain copy is then done, so
     * pruning, if on, applies from the next start.
     */
    public void onSynced() {
        if (bootstrap != null && !bootstrap.isImporting()) bootstrap.markSynced();
    }

    /**
     * Notes the node's height, so a later start can tell whether it fell far behind the chain copy.
     */
    public void noteHeight(long height) {
        if (bootstrap != null) bootstrap.noteHeight(height);
    }

    /**
     * Whether the node this app started has stopped by itself.
     */
    public boolean hasExited() {
        Process running = process;
        return running != null && !running.isAlive() && !stopping;
    }

    /**
     * Why the node stopped by itself, for the trader, with where its log is.
     */
    public String getExitMessage() {
        return Res.get("btczNode.exited", new File(dataDir, "node-output.log").getAbsolutePath());
    }

    private synchronized void launch() throws IOException {
        waitWhileDataDirLocked();
        preparing = Res.get("btczNode.starting");
        ProcessBuilder builder = new ProcessBuilder(buildCommand());
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(dataDir, "node-output.log")));
        process = builder.start();
        log.info("Started the BitcoinZ node of ExchangeZ: {}", String.join(" ", buildCommand()));
    }

    // a node still finishing its stop, e.g. one left saving its progress when the app closed, holds the data folder's
    // lock: a second bitcoinzd would refuse to start, so the app waits for it
    private void waitWhileDataDirLocked() throws IOException {
        // bitcoinzd keeps a test network's files in a subfolder
        File networkDir = Config.BTCZ_TESTNET.equals(network) ? new File(dataDir, "testnet3") : Config.BTCZ_REGTEST.equals(network) ? new File(dataDir, "regtest") : dataDir;
        waitWhileLocked(new File(networkDir, ".lock"), "BitcoinZ", () -> preparing = Res.get("btczNode.waitingForEarlierStop"));
    }

    /**
     * Waits, up to LOCK_WAIT, while another process (a node still finishing its stop) holds a
     * node's data folder lock. Shared with the Bitcoin and Litecoin nodes the app runs.
     */
    public static void waitWhileLocked(File lockFile, String coinName, Runnable onWaiting) throws IOException {
        long until = System.currentTimeMillis() + LOCK_WAIT.toMillis();
        while (lockFile.isFile()) {
            try (FileChannel channel = FileChannel.open(lockFile.toPath(), StandardOpenOption.WRITE)) {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    lock.release();
                    return;
                }
            } catch (OverlappingFileLockException e) {
                return; // held by this app itself, which never runs two nodes
            }
            if (System.currentTimeMillis() > until) {
                log.warn("The {} data folder is still in use by another node after {} minutes; starting anyway", coinName, LOCK_WAIT.toMinutes());
                return;
            }
            onWaiting.run();
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Asks the node to stop, without waiting: the app asks all its nodes at once when it closes,
     * so they save their progress side by side. Returns false if the app started no node.
     */
    public boolean requestStop() {
        BtczRpcConfig config;
        synchronized (this) {
            if (starter == null) return false;
            config = rpcConfig;
            if (stopRequested) return true;
            stopRequested = true;
            stopping = true;
        }
        try {
            if (config != null) new BtczRpcClient(config).call("stop");
        } catch (RuntimeException e) {
            log.info("The BitcoinZ node of ExchangeZ did not take the stop request: {}", e.getMessage());
        }
        return true;
    }

    /**
     * Asks the node to stop and waits up to STOP_WAIT for it to finish. A node still not done is
     * left to finish by itself rather than ended: bitcoinzd saves its progress while stopping
     * (during a sync that can take minutes), and ending it would lose everything since it last
     * saved, often the whole session's sync. A node left running by an earlier start is asked to
     * stop too.
     */
    public void stop() {
        if (!requestStop()) return;
        Process running = process;
        if (running == null) return;
        try {
            if (!running.waitFor(STOP_WAIT.toSeconds(), TimeUnit.SECONDS)) {
                log.warn("The BitcoinZ node of ExchangeZ is still saving its progress after {} seconds; it finishes by itself", STOP_WAIT.toSeconds());
            } else {
                log.info("The BitcoinZ node of ExchangeZ stopped");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
