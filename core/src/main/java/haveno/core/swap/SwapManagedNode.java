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
import haveno.core.btcz.BtczManagedNode;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.locale.Res;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: a pruned Bitcoin or Litecoin node the app runs for the user, so atomic swaps need
 * no node set up by hand.
 *
 * The node program (bitcoind or litecoind) is not installed with the app, which keeps the
 * download small for traders who never swap. The first time it is needed, the app downloads the
 * official release for this system (see SwapNodeRelease), checks it against the SHA-256 hash
 * built into the app, and keeps only the node program, in the app's data folder. The node keeps
 * its blocks and wallet in a folder of the network's data folder, with its own settings file and
 * a random RPC password, answers RPC on its own port (so it never meets a node the user runs
 * too), makes no incoming connections, and is pruned: it keeps only about 2 GB of old blocks,
 * which swaps do not need, since the app watches its addresses from the time it starts using
 * them.
 */
@Slf4j
public class SwapManagedNode {

    public static final String RPC_USER = "exchangez";
    public static final int PRUNE_MB = 2000;
    private static final Object DOWNLOAD_LOCK = new Object();

    private final SwapNodeRelease.Release release;
    @Nullable
    private final File givenBinary;   // a program given with btcNodeBinary or ltcNodeBinary, used instead of downloading one
    private final File programDir;    // where the downloaded node program is kept
    private final File dataDir;
    private final String chain;       // main, test or regtest
    private final List<String> extraArgs;
    private volatile String preparing; // what the node is waiting for before it can start, null once it has started
    private volatile String error;     // why the node could not be started, null if it could
    @Nullable
    private Process process;
    @Nullable
    private BtczRpcConfig rpcConfig;
    private Thread starter;
    private volatile boolean stopping;
    private boolean stopRequested; // the stop request was sent

    /**
     * The node the app runs for a swap coin, if it should run one: only when the coin's run
     * option is on and no node password is set for it.
     */
    public static Optional<SwapManagedNode> create(Config config, SwapCoin coin) {
        boolean btc = coin == SwapCoin.BTC;
        boolean run = btc ? config.btcRunNode : config.ltcRunNode;
        String password = btc ? config.btcNodePassword : config.ltcNodePassword;
        if (!run || !password.isEmpty()) return Optional.empty();
        String binary = btc ? config.btcNodeBinary : config.ltcNodeBinary;
        List<String> extraArgs = new ArrayList<>();
        for (String arg : (btc ? config.btcNodeArgs : config.ltcNodeArgs).split(",")) if (!arg.isBlank()) extraArgs.add(arg.trim());
        SwapNodeRelease.Release release = SwapNodeRelease.of(coin);
        String folder = btc ? "bitcoin" : "litecoin";
        return Optional.of(new SwapManagedNode(release, binary.isEmpty() ? null : new File(binary),
                new File(new File(config.appDataDir, "nodes"), folder + "-" + release.getVersion()),
                new File(config.storageDir.getParentFile(), folder), coin.getExpectedChain(config.btczNetwork), extraArgs));
    }

    public SwapManagedNode(SwapNodeRelease.Release release, @Nullable File givenBinary, File programDir, File dataDir, String chain, List<String> extraArgs) {
        this.release = release;
        this.givenBinary = givenBinary;
        this.programDir = programDir;
        this.dataDir = dataDir;
        this.chain = chain;
        this.extraArgs = List.copyOf(extraArgs);
    }

    public SwapCoin getCoin() {
        return release.getCoin();
    }

    /**
     * The chain the node is on: main, test or regtest.
     */
    public String getChain() {
        return chain;
    }

    public File getDataDir() {
        return dataDir;
    }

    /**
     * The node's RPC port: not the coin's usual one, so it never meets a node the user runs.
     */
    public int getRpcPort() {
        int base = getCoin() == SwapCoin.BTC ? 28332 : 29332;
        return "main".equals(chain) ? base : "test".equals(chain) ? base + 100 : base + 200;
    }

    /**
     * Writes the node's settings file, keeping the RPC password of an earlier one, and returns
     * the RPC settings for reaching the node.
     */
    public synchronized BtczRpcConfig prepareConfig() throws IOException {
        if (rpcConfig != null) return rpcConfig;
        Files.createDirectories(dataDir.toPath());
        File confFile = getConfFile();
        String password = confFile.isFile() ? readSettings(confFile).get("rpcpassword") : null;
        if (password == null || password.isEmpty()) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            password = HexFormat.of().formatHex(bytes);
        }
        Files.writeString(confFile.toPath(), buildSettings(password), StandardCharsets.UTF_8);
        rpcConfig = new BtczRpcConfig(BtczRpcConfig.DEFAULT_HOST, getRpcPort(), RPC_USER, password);
        return rpcConfig;
    }

    private File getConfFile() {
        String program = release.getProgramName();
        return new File(dataDir, program.substring(0, program.length() - 1) + ".conf"); // bitcoin.conf or litecoin.conf
    }

    // the cache for a node's first sync, in MB, or 0 for the node's default (450 MB)
    static int dbCacheMb(SwapCoin coin, long totalMemoryBytes) {
        if (coin != SwapCoin.BTC) return 0;
        long gigabytes = totalMemoryBytes / 1_000_000_000L;
        if (gigabytes >= 16) return 2000;
        if (gigabytes >= 8) return 1000;
        return 0;
    }

    private static long totalMemoryBytes() {
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean ? ((com.sun.management.OperatingSystemMXBean) os).getTotalMemorySize() : 0;
    }

    // RPC only from this computer, no incoming connections, pruned; the port and address go in the chain's own section,
    // since Bitcoin Core and Litecoin Core ignore them elsewhere for test chains
    String buildSettings(String password) {
        StringBuilder settings = new StringBuilder();
        settings.append("# written by ExchangeZ at each start; ExchangeZ runs this node for you\n");
        if ("test".equals(chain)) settings.append("testnet=1\n");
        if ("regtest".equals(chain)) settings.append("regtest=1\n");
        settings.append("server=1\n");
        settings.append("listen=0\n");
        settings.append("prune=").append(PRUNE_MB).append('\n');
        // a bigger cache makes a Bitcoin first sync much faster; since Bitcoin Core 28 a pruned node keeps it when it prunes.
        // Only on computers with room to spare, and not for Litecoin Core 0.21, which empties it at every prune anyway
        int dbCache = dbCacheMb(getCoin(), totalMemoryBytes());
        if (dbCache > 0) settings.append("dbcache=").append(dbCache).append('\n');
        // a node that has just caught up has no fee estimates for a while; without a fallback it refuses to pay anything
        settings.append("fallbackfee=").append(getCoin() == SwapCoin.BTC ? "0.0002" : "0.0001").append('\n');
        settings.append("rpcuser=").append(RPC_USER).append('\n');
        settings.append("rpcpassword=").append(password).append('\n');
        settings.append("rpcallowip=127.0.0.1\n");
        settings.append('[').append(chain).append("]\n");
        settings.append("rpcport=").append(getRpcPort()).append('\n');
        settings.append("rpcbind=127.0.0.1\n");
        return settings.toString();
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
     * What the node waits for before it can start, e.g. its download; null once it has started,
     * or if it was not started.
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
     * Whether the node this app started has stopped by itself.
     */
    public boolean hasExited() {
        Process running = process;
        return running != null && !running.isAlive() && !stopping;
    }

    public String getExitMessage() {
        return Res.get("swapNode.exited", getCoin().getDisplayName(), new File(dataDir, "node-output.log").getAbsolutePath());
    }

    /**
     * Starts the node on a background thread: downloads the node program if it has not been,
     * then runs it, unless a node already answers with this node's settings (e.g. left running
     * when the app stopped). Calling it again has no effect.
     */
    public synchronized void startInBackground() {
        if (starter != null) return;
        preparing = Res.get("btczNode.starting");
        starter = new Thread(() -> {
            try {
                BtczRpcConfig config = prepareConfig();
                if (answers(config)) {
                    log.info("The {} node of ExchangeZ is already running", getCoin().getDisplayName());
                } else {
                    launch(findOrDownloadProgram());
                }
                error = null;
            } catch (Exception e) {
                log.warn("Could not start the {} node of ExchangeZ: {}", getCoin().getDisplayName(), e.toString());
                error = e.getMessage() != null ? e.getMessage() : e.toString();
            } finally {
                preparing = null;
            }
        }, "SwapManagedNode-" + getCoin());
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
     * The node program: the one given, or the one downloaded earlier, or a new download.
     */
    File findOrDownloadProgram() throws IOException {
        if (givenBinary != null) {
            if (!givenBinary.isFile()) throw new IOException(Res.get("swapNode.noProgram", givenBinary.getAbsolutePath()));
            return givenBinary;
        }
        SwapNodeRelease.File file = release.forSystem(SwapNodeRelease.system())
                .orElseThrow(() -> new IOException(Res.get("swapNode.noRelease", getCoin().getDisplayName(), SwapNodeRelease.system())));
        String name = new File(file.getProgram()).getName();
        File program = new File(programDir, name);
        synchronized (DOWNLOAD_LOCK) {
            if (program.isFile()) return program;
            Files.createDirectories(programDir.toPath());
            File archive = new File(programDir, new File(file.getPath()).getName() + ".part");
            try {
                download(release.getBaseUrl() + file.getPath(), archive);
                if (!file.getSha256().equals(sha256(archive))) throw new IOException(Res.get("swapNode.badDownload", getCoin().getDisplayName()));
                File extracting = new File(programDir, name + ".part");
                extract(archive, file.getProgram(), extracting);
                if (!extracting.setExecutable(true)) log.info("Could not mark {} as a program", extracting);
                Files.move(extracting.toPath(), program.toPath(), StandardCopyOption.REPLACE_EXISTING);
                signForMac(program);
                log.info("Downloaded and checked {} {} into {}", release.getProgramName(), release.getVersion(), program);
            } finally {
                Files.deleteIfExists(archive.toPath());
            }
        }
        return program;
    }

    private void download(String url, File target) throws IOException {
        log.info("Downloading {}", url);
        String name = getCoin() == SwapCoin.BTC ? "Bitcoin Core " : "Litecoin Core ";
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout((int) Duration.ofSeconds(30).toMillis());
        connection.setReadTimeout((int) Duration.ofSeconds(60).toMillis());
        try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(target.toPath())) {
            long total = connection.getContentLengthLong();
            byte[] buffer = new byte[1 << 16];
            long received = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (stopping) throw new IOException("stopped");
                out.write(buffer, 0, read);
                received += read;
                preparing = Res.get("swapNode.downloading", name + release.getVersion(), received / 1_000_000, Math.max(total, received) / 1_000_000);
            }
        } finally {
            connection.disconnect();
        }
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

    /**
     * Copies one file out of a release archive (.zip, or .tar.gz in the POSIX, GNU or pax
     * format).
     */
    static void extract(File archive, String member, File target) throws IOException {
        boolean found = archive.getName().replace(".part", "").endsWith(".zip") ? extractFromZip(archive, member, target) : extractFromTarGz(archive, member, target);
        if (!found) throw new IOException(member + " is not in " + archive.getName());
    }

    private static boolean extractFromZip(File archive, String member, File target) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals(member)) {
                    Files.copy(zip, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean extractFromTarGz(File archive, String member, File target) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(archive.toPath()), 1 << 16)) {
            byte[] header = new byte[512];
            String nextName = null; // from a GNU long name or pax header, for the entry after it
            while (in.readNBytes(header, 0, 512) == 512) {
                if (header[0] == 0) return false; // the end of the archive
                long size = Long.parseLong(field(header, 124, 12).trim().isEmpty() ? "0" : field(header, 124, 12).trim(), 8);
                char type = (char) header[156];
                String name = field(header, 0, 100);
                String prefix = field(header, 345, 155);
                if (!prefix.isEmpty() && "ustar".equals(field(header, 257, 5))) name = prefix + "/" + name;
                if (nextName != null) name = nextName;
                byte[] data = null;
                if (type == 'L' || type == 'x') data = in.readNBytes((int) size);
                else if (name.equals(member) && (type == '0' || type == 0)) {
                    try (OutputStream out = Files.newOutputStream(target.toPath())) {
                        copy(in, out, size);
                    }
                    return true;
                } else {
                    in.skipNBytes(size);
                }
                in.skipNBytes((512 - size % 512) % 512);
                nextName = null;
                if (type == 'L') nextName = new String(data, StandardCharsets.UTF_8).replace("\0", "");
                if (type == 'x') nextName = paxPath(new String(data, StandardCharsets.UTF_8));
            }
        }
        return false;
    }

    private static String field(byte[] header, int offset, int length) {
        int end = offset;
        while (end < offset + length && header[end] != 0) end++;
        return new String(header, offset, end - offset, StandardCharsets.UTF_8);
    }

    // a pax header's records are "length key=value\n"; only the path matters here
    @Nullable
    private static String paxPath(String records) {
        for (String record : records.split("\n")) {
            int space = record.indexOf(' ');
            if (space > 0 && record.startsWith("path=", space + 1)) return record.substring(space + 6);
        }
        return null;
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long left = size;
        while (left > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (read < 0) throw new IOException("The archive ended early");
            out.write(buffer, 0, read);
            left -= read;
        }
    }

    // macOS runs only signed programs on Apple silicon, and Bitcoin Core's Mac programs come unsigned
    private static void signForMac(File program) {
        if (!SwapNodeRelease.system().startsWith("mac")) return;
        try {
            new ProcessBuilder("codesign", "-s", "-", "--force", program.getAbsolutePath()).inheritIO().start().waitFor(60, TimeUnit.SECONDS);
        } catch (IOException e) {
            log.warn("Could not sign {} for macOS: {}", program, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // the command that runs the node, with its data folder and settings file
    List<String> buildCommand(File program) {
        List<String> command = new ArrayList<>();
        command.add(program.getAbsolutePath());
        command.add("-datadir=" + dataDir.getAbsolutePath());
        command.add("-conf=" + getConfFile().getAbsolutePath());
        command.add("-printtoconsole=0");
        for (String arg : extraArgs) command.add(arg.startsWith("-") ? arg : "-" + arg);
        return command;
    }

    private synchronized void launch(File program) throws IOException {
        if (stopping) return;
        // a node still finishing its stop from the last run holds the data folder: wait for it rather than start a second one
        BtczManagedNode.waitWhileLocked(new File(getChainDir(), ".lock"), getCoin().getDisplayName(),
                () -> preparing = Res.get("btczNode.waitingForEarlierStop.coin", getCoin().getDisplayName()));
        if (stopping) return;
        preparing = Res.get("btczNode.starting");
        ProcessBuilder builder = new ProcessBuilder(buildCommand(program));
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(dataDir, "node-output.log")));
        process = builder.start();
        log.info("Started the {} node of ExchangeZ: {}", getCoin().getDisplayName(), String.join(" ", buildCommand(program)));
    }

    // the folder the node keeps a chain's files in: test chains have a subfolder
    private File getChainDir() {
        if ("regtest".equals(chain)) return new File(dataDir, "regtest");
        if ("test".equals(chain)) return new File(dataDir, getCoin() == SwapCoin.BTC ? "testnet3" : "testnet4");
        return dataDir;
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
            log.info("The {} node of ExchangeZ did not take the stop request: {}", getCoin().getDisplayName(), e.getMessage());
        }
        return true;
    }

    /**
     * Asks the node to stop and waits up to BtczManagedNode.STOP_WAIT for it to finish. A node
     * still not done is left to finish by itself rather than ended: the node saves its progress
     * while stopping (during a sync that can take minutes), and ending it would lose everything
     * since it last saved. A node left running by an earlier start is asked to stop too.
     */
    public void stop() {
        if (!requestStop()) return;
        Process running = process;
        if (running == null) return;
        try {
            if (!running.waitFor(BtczManagedNode.STOP_WAIT.toSeconds(), TimeUnit.SECONDS)) {
                log.warn("The {} node of ExchangeZ is still saving its progress after {} seconds; it finishes by itself",
                        getCoin().getDisplayName(), BtczManagedNode.STOP_WAIT.toSeconds());
            } else {
                log.info("The {} node of ExchangeZ stopped", getCoin().getDisplayName());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
