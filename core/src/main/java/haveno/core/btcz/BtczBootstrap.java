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

import haveno.core.locale.Res;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the community's copy of the BitcoinZ chain (a bootstrap.dat file), for a node's
 * first start.
 *
 * Syncing the whole chain from BitcoinZ's few peers is slow; downloading the same blocks from
 * GitHub in one go is much faster. The file is downloaded in its parts, each checked against the
 * SHA-256 hash written below before the next is fetched, and joined into one file as it arrives,
 * so it never needs twice its size on disk. It is then put in the node's data folder as
 * bootstrap.dat, which bitcoinzd imports by itself at startup (src/init.cpp of btcz/bitcoinz),
 * checking every block as it does blocks from peers, so a bad file cannot slip in invalid
 * blocks. bitcoinzd first copies all the file's blocks into its own block files, then renames the
 * file bootstrap.dat.old (which is then deleted) and checks and adds the blocks to its chain; with
 * pruning on, old blocks are deleted only in that second stage, so the import needs room for the
 * file twice over whether or not the node is pruned.
 *
 * A download cut off is carried on at the next try, from where it stopped.
 */
@Slf4j
public class BtczBootstrap {

    // the April 2026 release of github.com/DADzCore/bitcoinz-bootstrap-march-2026: a raw bootstrap.dat cut into parts
    static final String DADZ_URL = "https://github.com/DADzCore/bitcoinz-bootstrap-march-2026/releases/download/April-2026/";

    // ExchangeZ's own additions, made with the chain copy maker (BtczChainCopyMaker): the blocks after the copy above,
    // each addition in a release of this repository; a bootstrap.dat is just blocks one after another, so the parts join
    static final String EXCHANGEZ_URL = "https://github.com/iheartshrooms/ExchangeZ/releases/download/";

    // each part's address, the height of the first whole block in it, its size and SHA-256 hash; a changed part is refused
    static final List<Part> PARTS = List.of(
            // from the DADzCore release's SHA256SUMS.txt; the heights read from each part's first block
            new Part("bootstrap.dat.001", DADZ_URL + "bootstrap.dat.001", 0L, 1073741824L, "4e88247cd731191e534951252fc2ae200a5244aaebea638365be0dbe3eb9a831"),
            new Part("bootstrap.dat.002", DADZ_URL + "bootstrap.dat.002", 111809L, 1073741824L, "62becb1aaa7921b71f9fa74c399986d39d39ed3c1c76562f69e1ea2a7dafe761"),
            new Part("bootstrap.dat.003", DADZ_URL + "bootstrap.dat.003", 254424L, 1073741824L, "9a6739d7e033277adfd0e0ac5a02a331b2bffb1eb45dc4c5ef1fa611dcdb5835"),
            new Part("bootstrap.dat.004", DADZ_URL + "bootstrap.dat.004", 532235L, 1073741824L, "866366a9b5561bad8b97f541b9f0e416b1fcca09f141aee2b16ab2d3ce59babf"),
            new Part("bootstrap.dat.005", DADZ_URL + "bootstrap.dat.005", 890188L, 1073741824L, "2072d1cb3aba6e09e855dcaa1c87e1b30d7f5701773a8cfaa0c0aca1a101a309"),
            new Part("bootstrap.dat.006", DADZ_URL + "bootstrap.dat.006", 1346447L, 831711553L, "5d8cc540363deb9865580171c78520f4047342caa63d62c7c5df04420d2c4cf2"),
            // ExchangeZ additions, as the chain copy maker writes them: blocks 1744881 to 1899867, made 31 December 2026
            new Part("exchangez-chain-1744881-1899867.dat.001", EXCHANGEZ_URL + "chain-1899867/exchangez-chain-1744881-1899867.dat.001", 1744881L, 317736492L,
                    "876bf636f1b1db8610bb7f410abd4daa73a0d1e7101f52b2ebf32521d34806f7"));
            // further additions go at the end of the list above

    // the hash of the copy's last block (the first ExchangeZ addition ends with the block of 31 December 2026; the DADzCore
    // copy ended at block 1744880, 2 April 2026); the chain copy maker writes the new value with the new parts
    public static final String LAST_BLOCK_HASH = "0000039d43db2146c950553935afb224e95aaaf8f0234d67b1e7dfb501ae6293";
    // and its height
    public static final long LAST_HEIGHT = 1899867;

    static final String FILE_NAME = "bootstrap.dat";            // the name bitcoinzd imports
    static final String IMPORTED_NAME = "bootstrap.dat.old";    // the name bitcoinzd gives it once imported
    static final String PARTIAL_NAME = "bootstrap.dat.download"; // the joined parts while downloading
    static final String CHECKED_NAME = "bootstrap.dat.checked"; // how many parts of the partial file were checked
    static final String DONE_NAME = "bootstrap.done";           // written once the file was handed to the node
    static final String SYNCED_NAME = "bootstrap.synced";       // written once the node had synced after importing it
    static final String HEIGHT_NAME = "exchangez-height";       // the node's height when the app last saw it
    static final String FROM_NAME = "bootstrap.dat.from";       // the first part of a catch-up download, which the partial file starts with

    // a node at least this far behind the copy downloads the rest of it instead of syncing from peers (about five weeks of blocks)
    static final long CATCH_UP_MIN_BLOCKS = 20_000;
    // how often the node's height is noted, in blocks
    private static final long HEIGHT_NOTE_EVERY = 500;
    private static final long MARGIN = 2_000_000_000L;          // room left for the node and the rest of the computer
    private static final int TRIES = 5;

    @Value
    public static class Part {
        String name;
        String url;
        long firstHeight; // the height of the first whole block in the part (it may start inside the block before)
        long size;
        String sha256;
    }

    private final File dataDir;
    private final List<Part> parts;
    private final long lastHeight;
    private long notedHeight = -1;

    public BtczBootstrap(File dataDir) {
        this(dataDir, PARTS, LAST_HEIGHT);
    }

    BtczBootstrap(File dataDir, List<Part> parts, long lastHeight) {
        this.dataDir = dataDir;
        this.parts = List.copyOf(parts);
        this.lastHeight = lastHeight;
    }

    long getTotalSize() {
        long total = 0;
        for (Part part : parts) total += part.getSize();
        return total;
    }

    /**
     * Whether the node should get the file: only before its first start (no blocks yet), once.
     */
    public boolean isWanted() {
        if (new File(dataDir, DONE_NAME).exists() || new File(dataDir, FILE_NAME).exists()) return false;
        File blocks = new File(dataDir, "blocks");
        String[] inBlocks = blocks.list();
        return inBlocks == null || inBlocks.length == 0;
    }

    /**
     * Notes the node's height, so that at a later start the app can tell whether the node is far
     * behind the copy (after months without ExchangeZ, say).
     */
    public void noteHeight(long height) {
        if (height < 0 || notedHeight >= 0 && Math.abs(height - notedHeight) < HEIGHT_NOTE_EVERY) return;
        try {
            Files.writeString(new File(dataDir, HEIGHT_NAME).toPath(), Long.toString(height), StandardCharsets.UTF_8);
            notedHeight = height;
        } catch (IOException e) {
            log.debug("Could not note the BitcoinZ node's height: {}", e.getMessage());
        }
    }

    // the node's height when the app last noted it, or -1 if it never did
    long readNotedHeight() {
        try {
            File file = new File(dataDir, HEIGHT_NAME);
            return file.isFile() ? Long.parseLong(Files.readString(file.toPath(), StandardCharsets.UTF_8).trim()) : -1;
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Whether a node that already has blocks should get the rest of the copy: it was last seen at
     * least CATCH_UP_MIN_BLOCKS behind the copy's end. Importing those blocks from one download is
     * much faster than fetching them from BitcoinZ's few peers.
     */
    public boolean isCatchUpWanted() {
        if (isWanted() || isImporting()) return false;
        long height = readNotedHeight();
        return height >= 0 && lastHeight - height >= CATCH_UP_MIN_BLOCKS;
    }

    // the parts a node with blocks up to `height` still needs: from the one holding the block after it, to the end
    static List<Part> partsAfter(List<Part> parts, long height) {
        int first = 0;
        for (int i = 0; i < parts.size(); i++) if (parts.get(i).getFirstHeight() <= height + 1) first = i;
        return parts.subList(first, parts.size());
    }

    /**
     * Downloads only the parts after the node's noted height and puts them where the node imports
     * them at its start. The node skips the blocks it already has, finds the first whole block
     * where the download starts inside one, and checks every block as usual. Returns false,
     * leaving the node to sync from peers, as download() does.
     */
    public boolean downloadCatchUp(Consumer<String> progress) {
        List<Part> needed = partsAfter(parts, readNotedHeight());
        try {
            // a download left from another catch-up, starting at another part, is started over
            File from = new File(dataDir, FROM_NAME);
            String first = needed.get(0).getName();
            if (!from.isFile() || !first.equals(Files.readString(from.toPath(), StandardCharsets.UTF_8).trim())) {
                Files.deleteIfExists(new File(dataDir, PARTIAL_NAME).toPath());
                Files.deleteIfExists(new File(dataDir, CHECKED_NAME).toPath());
                Files.createDirectories(dataDir.toPath());
                Files.writeString(from.toPath(), first, StandardCharsets.UTF_8);
            }
            log.info("The BitcoinZ node is far behind the chain copy (at block {}, the copy ends at {}): downloading {} of its {} parts",
                    readNotedHeight(), lastHeight, needed.size(), parts.size());
            if (!new BtczBootstrap(dataDir, needed, lastHeight).download(progress)) return false;
            Files.deleteIfExists(from.toPath());
            // pruning waits until the node has synced again, as after a first import
            Files.deleteIfExists(new File(dataDir, SYNCED_NAME).toPath());
            return true;
        } catch (IOException e) {
            log.warn("Could not download the rest of the BitcoinZ chain copy, the node syncs from peers instead: {}", e.toString());
            return false;
        }
    }

    /**
     * Whether the node is importing the file now (bitcoinzd renames it when done).
     */
    public boolean isImporting() {
        return new File(dataDir, FILE_NAME).isFile();
    }

    /**
     * Whether the node should keep all its blocks for now: it got the file and has not yet
     * synced since.
     */
    public boolean isPruningHeld() {
        return new File(dataDir, DONE_NAME).exists() && !new File(dataDir, SYNCED_NAME).exists();
    }

    /**
     * Notes that the node synced after importing the file.
     */
    public void markSynced() {
        File synced = new File(dataDir, SYNCED_NAME);
        if (!new File(dataDir, DONE_NAME).exists() || synced.exists()) return;
        try {
            Files.writeString(synced.toPath(), "synced\n", StandardCharsets.UTF_8);
            log.info("The BitcoinZ node synced after importing the chain copy; pruning, if on, applies from the next start");
        } catch (IOException e) {
            log.warn("Could not note that the BitcoinZ node synced: {}", e.getMessage());
        }
    }

    /**
     * Deletes the file once the node has imported it, and any download left over.
     */
    public void cleanUp() {
        for (String name : new String[] {IMPORTED_NAME, PARTIAL_NAME, CHECKED_NAME}) {
            if (PARTIAL_NAME.equals(name) && (isWanted() || isCatchUpWanted())) continue; // a download to carry on later
            File file = new File(dataDir, name);
            try {
                if (Files.deleteIfExists(file.toPath())) log.info("Deleted {}", file);
            } catch (IOException e) {
                log.debug("Could not delete {}: {}", file, e.getMessage());
            }
        }
    }

    /**
     * Downloads the file and puts it where the node imports it. Returns false, leaving the node
     * to sync from peers, if there is not enough disk space or the download keeps failing; what
     * was downloaded is kept for the next try unless it failed its check.
     *
     * @param progress told what is being done, for the status bar
     */
    public boolean download(Consumer<String> progress) {
        try {
            Files.createDirectories(dataDir.toPath());
            File partial = new File(dataDir, PARTIAL_NAME);
            long have = partial.isFile() ? partial.length() : 0;
            // the file, plus the node's copy of its blocks (pruning starts only once they are all copied)
            long needed = getTotalSize() - have + getTotalSize() + MARGIN;
            long free = dataDir.getUsableSpace();
            if (free < needed) {
                log.warn("Not downloading the BitcoinZ chain copy: {} MB free, {} MB needed", free / 1_000_000, needed / 1_000_000);
                Files.deleteIfExists(partial.toPath());
                return false;
            }
            for (int index = readChecked(); index < parts.size(); index = readChecked()) {
                downloadPart(index, progress);
            }
            Files.move(partial.toPath(), new File(dataDir, FILE_NAME).toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(new File(dataDir, CHECKED_NAME).toPath());
            Files.writeString(new File(dataDir, DONE_NAME).toPath(), "chain copy up to block " + LAST_BLOCK_HASH + "\n", StandardCharsets.UTF_8);
            log.info("Downloaded the BitcoinZ chain copy; the node imports it at its start");
            return true;
        } catch (IOException e) {
            log.warn("Could not download the BitcoinZ chain copy, the node syncs from peers instead: {}", e.toString());
            return false;
        }
    }

    // fetches one part onto the end of the partial file, carrying on a part begun before, then checks it
    private void downloadPart(int index, Consumer<String> progress) throws IOException {
        Part part = parts.get(index);
        File partial = new File(dataDir, PARTIAL_NAME);
        long checkedBytes = 0;
        for (int i = 0; i < index; i++) checkedBytes += parts.get(i).getSize();
        if ((partial.isFile() ? partial.length() : 0) < checkedBytes) {
            // the checked parts are gone: start again
            Files.deleteIfExists(partial.toPath());
            writeChecked(0);
            return;
        }
        IOException lastError = null;
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            try {
                fetch(part, partial, checkedBytes, progress);
                lastError = null;
                break;
            } catch (IOException e) {
                lastError = e;
                log.info("Download of {} stopped (try {} of {}): {}", part.getName(), attempt, TRIES, e.toString());
                sleep(Duration.ofSeconds(5L * attempt));
            }
        }
        if (lastError != null) throw lastError;
        if (!part.getSha256().equals(hashFrom(partial, checkedBytes, part.getSize()))) {
            truncate(partial, checkedBytes);
            throw new IOException(part.getName() + " did not match its published SHA-256 hash");
        }
        writeChecked(index + 1);
    }

    private void fetch(Part part, File partial, long checkedBytes, Consumer<String> progress) throws IOException {
        long have = partial.length() - checkedBytes; // bytes of this part already there
        if (have > part.getSize()) {
            truncate(partial, checkedBytes);
            have = 0;
        }
        if (have == part.getSize()) return;
        HttpURLConnection connection = (HttpURLConnection) new URL(part.getUrl()).openConnection();
        connection.setConnectTimeout((int) Duration.ofSeconds(30).toMillis());
        connection.setReadTimeout((int) Duration.ofSeconds(60).toMillis());
        if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
        try {
            int code = connection.getResponseCode();
            if (have > 0 && code == HttpURLConnection.HTTP_OK) {
                // the server sends the whole part: start the part again
                truncate(partial, checkedBytes);
                have = 0;
            } else if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException("HTTP " + code + " for " + part.getName());
            }
            long total = getTotalSize();
            try (InputStream in = connection.getInputStream();
                 OutputStream out = Files.newOutputStream(partial.toPath(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                byte[] buffer = new byte[1 << 16];
                long done = checkedBytes + have;
                long limit = checkedBytes + part.getSize();
                long lastShown = 0;
                int read;
                while (done < limit && (read = in.read(buffer, 0, (int) Math.min(buffer.length, limit - done))) > 0) {
                    out.write(buffer, 0, read);
                    done += read;
                    if (done - lastShown >= 1_000_000) {
                        progress.accept(Res.get("btczNode.downloadingBootstrap", done / 1_000_000, total / 1_000_000));
                        lastShown = done;
                    }
                }
            }
        } finally {
            connection.disconnect();
        }
        if (partial.length() - checkedBytes < part.getSize()) throw new IOException(part.getName() + " ended early");
    }

    private int readChecked() throws IOException {
        File checked = new File(dataDir, CHECKED_NAME);
        if (!checked.isFile()) return 0;
        try {
            int count = Integer.parseInt(Files.readString(checked.toPath(), StandardCharsets.UTF_8).trim());
            return Math.max(0, Math.min(count, parts.size()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void writeChecked(int count) throws IOException {
        Files.writeString(new File(dataDir, CHECKED_NAME).toPath(), Integer.toString(count), StandardCharsets.UTF_8);
    }

    private static void truncate(File file, long length) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.setLength(length);
        }
    }

    static String hashFrom(File file, long offset, long length) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(offset);
                byte[] buffer = new byte[1 << 16];
                long left = length;
                while (left > 0) {
                    int read = raf.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (read < 0) break;
                    digest.update(buffer, 0, read);
                    left -= read;
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
