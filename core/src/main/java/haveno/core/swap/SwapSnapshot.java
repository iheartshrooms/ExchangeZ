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

import com.google.gson.JsonObject;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.locale.Res;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Optional;
import javax.annotation.Nullable;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: starting the Bitcoin node the app runs from a snapshot of Bitcoin's coins
 * ("assumeutxo"), so it is usable in hours instead of days.
 *
 * Bitcoin Core accepts only the snapshots whose hash is written into it (Bitcoin Core 31 knows the
 * one at block 935,000), so the file can come from anywhere: a wrong or changed file is refused by
 * the node itself. The node then syncs from the snapshot's block to today, and checks the older
 * history in the background over the following days, as if it had synced it.
 *
 * While the node fetches its block headers, the snapshot is downloaded (carrying on where it
 * stopped after a restart). Once the headers reach the snapshot's block, the node loads it, and the
 * file is deleted. Without the room for it, or if the node refuses it, the node simply syncs from
 * the start, as before.
 */
@Slf4j
public class SwapSnapshot {

    @Value
    public static class Source {
        long height;
        String blockHash;
        String url;
        long size;
        long chainstateBytes; // the room the node's own copy of these coins takes; it keeps two copies while it checks the older history
    }

    // the snapshot Bitcoin Core 31 knows, as published by one of its maintainers (doc/design/assumeutxo.md: any source will do)
    static final Source BITCOIN_MAINNET = new Source(935_000, "0000000000000000000147034958af1652b2b91bba607beacc5e72a56f0fb5ee",
            "https://achow101.com/files/utxo-snapshots/mainnet-935000-utxos.dat", 9_387_990_306L, 12_000_000_000L);

    private static final long MARGIN = 2_000_000_000L;
    private static final Duration LOAD_TIMEOUT = Duration.ofHours(4);
    private static final int TRIES = 5;

    static final String DONE_NAME = "snapshot.done";       // the node loaded it
    static final String SKIPPED_NAME = "snapshot.skipped"; // not used, and why (no room, refused, the node was past it)

    private final Source source;
    private final File dataDir;
    private final BtczRpcConfig rpcConfig;
    private volatile String progress;
    private volatile Thread worker;
    private volatile boolean downloaded;
    private volatile boolean loading;

    public SwapSnapshot(Source source, File dataDir, BtczRpcConfig rpcConfig) {
        this.source = source;
        this.dataDir = dataDir;
        this.rpcConfig = rpcConfig;
        this.downloaded = getFile().isFile() && getFile().length() == source.getSize();
    }

    /**
     * The snapshot for a node the app runs: Bitcoin on its real network only.
     */
    public static Optional<SwapSnapshot> forNode(SwapManagedNode node, BtczRpcConfig rpcConfig) {
        if (node.getCoin() != SwapCoin.BTC || !"main".equals(node.getChain())) return Optional.empty();
        return Optional.of(new SwapSnapshot(BITCOIN_MAINNET, node.getDataDir(), rpcConfig));
    }

    File getFile() {
        return new File(dataDir, "utxo-" + source.getHeight() + ".dat");
    }

    private File getPartialFile() {
        return new File(dataDir, "utxo-" + source.getHeight() + ".dat.download");
    }

    /**
     * Whether the node is loading the snapshot now: it may not answer other questions for a while.
     */
    public boolean isLoading() {
        return loading;
    }

    /**
     * What the snapshot is doing, for the status bar, or null when nothing is happening.
     */
    @Nullable
    public String getProgress() {
        return progress;
    }

    /**
     * Moves things along, given the node's chain as it answered just now: starts the download, or
     * loading once the download is done and the node has the snapshot's block header. Returns at once.
     */
    public synchronized void check(BtczChainInfo info) {
        if (isFinished() || worker != null && worker.isAlive()) return;
        if (info.getBlocks() >= source.getHeight()) {
            skip("the node had synced past block " + source.getHeight() + " already");
            return;
        }
        if (!downloaded) {
            long have = getPartialFile().isFile() ? getPartialFile().length() : 0;
            // the file and the coins loaded from it, then (the file deleted) those and the coins the older history builds up
            long needed = Math.max(source.getSize() - have + source.getChainstateBytes(), 2 * source.getChainstateBytes()) + MARGIN;
            long free = dataDir.getUsableSpace();
            if (free < needed) {
                skip("not enough disk space (" + free / 1_000_000_000 + " GB free, " + needed / 1_000_000_000 + " GB needed)");
                return;
            }
            start(this::download);
        } else if (info.getHeaders() >= source.getHeight()) {
            start(this::load);
        } else {
            progress = Res.get("swapNode.snapshot.waiting", String.format("%,d", source.getHeight()));
        }
    }

    // done or given up, for good
    boolean isFinished() {
        return new File(dataDir, DONE_NAME).exists() || new File(dataDir, SKIPPED_NAME).exists();
    }

    private void start(Runnable task) {
        worker = new Thread(task, "SwapSnapshot");
        worker.setDaemon(true);
        worker.start();
    }

    private void download() {
        IOException lastError = null;
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            try {
                fetch();
                Files.move(getPartialFile().toPath(), getFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
                downloaded = true;
                progress = null;
                log.info("Downloaded the Bitcoin snapshot of block {}", source.getHeight());
                return;
            } catch (IOException e) {
                lastError = e;
                log.info("Download of the Bitcoin snapshot stopped (try {} of {}): {}", attempt, TRIES, e.toString());
                try {
                    Thread.sleep(5_000L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        // the part already downloaded stays for the next start
        progress = null;
        log.warn("Could not download the Bitcoin snapshot, the node syncs from the start meanwhile: {}", lastError.toString());
    }

    private void fetch() throws IOException {
        File partial = getPartialFile();
        long have = partial.isFile() ? partial.length() : 0;
        if (have > source.getSize()) {
            Files.delete(partial.toPath());
            have = 0;
        }
        if (have < source.getSize()) {
            HttpURLConnection connection = (HttpURLConnection) new URL(source.getUrl()).openConnection();
            connection.setConnectTimeout((int) Duration.ofSeconds(30).toMillis());
            connection.setReadTimeout((int) Duration.ofSeconds(60).toMillis());
            if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
            try {
                int code = connection.getResponseCode();
                if (have > 0 && code == HttpURLConnection.HTTP_OK) {
                    // the server sends the whole file: start again
                    Files.delete(partial.toPath());
                    have = 0;
                } else if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    throw new IOException("HTTP " + code + " for the Bitcoin snapshot");
                }
                try (InputStream in = connection.getInputStream();
                     OutputStream out = Files.newOutputStream(partial.toPath(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    byte[] buffer = new byte[1 << 16];
                    long done = have;
                    long lastShown = -1;
                    int read;
                    while (done < source.getSize() && (read = in.read(buffer, 0, (int) Math.min(buffer.length, source.getSize() - done))) > 0) {
                        out.write(buffer, 0, read);
                        done += read;
                        if (done - lastShown >= 10_000_000) {
                            progress = Res.get("swapNode.snapshot.downloading", done / 1_000_000, source.getSize() / 1_000_000);
                            lastShown = done;
                        }
                    }
                }
            } finally {
                connection.disconnect();
            }
        }
        if (partial.length() != source.getSize()) throw new IOException("the snapshot ended early");
    }

    private void load() {
        loading = true;
        progress = Res.get("swapNode.snapshot.loading");
        BtczRpcClient client = new BtczRpcClient(new BtczRpcConfig(rpcConfig.getHost(), rpcConfig.getPort(), rpcConfig.getUsername(),
                rpcConfig.getPassword(), BtczRpcConfig.DEFAULT_CONNECT_TIMEOUT, LOAD_TIMEOUT).withNodeName(rpcConfig.getNodeName()));
        try {
            client.call("getblockheader", source.getBlockHash()); // the node has the snapshot's block among its headers
            JsonObject result = client.call("loadtxoutset", getFile().getAbsolutePath()).getAsJsonObject();
            Files.writeString(new File(dataDir, DONE_NAME).toPath(), "loaded the snapshot of block " + source.getHeight() + ": " + result + "\n",
                    StandardCharsets.UTF_8);
            log.info("The Bitcoin node loaded the snapshot of block {}: {}", source.getHeight(), result);
            deleteFile();
        } catch (RuntimeException | IOException e) {
            log.warn("The Bitcoin node didn't load the snapshot, it syncs from the start instead: {}", e.getMessage());
            skip("the node refused it: " + e.getMessage());
        } finally {
            loading = false;
            progress = null;
        }
    }

    private void skip(String why) {
        try {
            Files.writeString(new File(dataDir, SKIPPED_NAME).toPath(), why + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.debug("Could not note that the snapshot isn't used: {}", e.getMessage());
        }
        log.info("Not starting the Bitcoin node from a snapshot: {}", why);
        progress = null;
        deleteFile();
    }

    private void deleteFile() {
        try {
            Files.deleteIfExists(getFile().toPath());
            Files.deleteIfExists(getPartialFile().toPath());
        } catch (IOException e) {
            log.debug("Could not delete the snapshot file: {}", e.getMessage());
        }
    }
}
