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

import com.google.gson.JsonObject;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: makes an addition to the app's copy of the BitcoinZ chain (BtczBootstrap), for a
 * release of this repository: the blocks after the copy's last block, from the node the app
 * uses.
 *
 * The node writes the blocks with its dumpbootstrap command, the same format as bootstrap.dat,
 * so the addition joins onto the end of the parts already published. The newest 100 blocks are
 * left out, so a reorganisation of the chain's tip can't put a block in that the network later
 * drops. The file is checked (every block in order, the last one the node's block at that
 * height), cut into parts GitHub accepts (at most 1 GiB each) and hashed. The maker writes
 * SHA256SUMS.txt and chain-copy-info.txt, which holds the lines to add to BtczBootstrap.
 *
 * Anyone with a BitcoinZ node can check an addition: dumpbootstrap with the same heights writes
 * the same blocks, so the same hashes.
 *
 * The node needs the blocks after the copy's last block: an unpruned node, or a pruned one
 * that still keeps them (the app's pruned node keeps about 2 GB of the newest blocks).
 */
@Slf4j
public class BtczChainCopyMaker {

    static final long PART_SIZE = 1L << 30;      // 1 GiB, as the DADzCore parts; GitHub takes files up to 2 GiB
    static final int SAFETY_BLOCKS = 100;        // the newest blocks left out
    static final int MIN_BLOCKS = 1000;          // fewer new blocks than this aren't worth a release
    static final String SUMS_NAME = "SHA256SUMS.txt";
    static final String INFO_NAME = "chain-copy-info.txt";
    private static final Duration DUMP_TIMEOUT = Duration.ofHours(3);

    @Value
    public static class Result {
        int startHeight;
        int endHeight;
        String lastBlockHash;
        String releaseTag;
        List<BtczBootstrap.Part> parts;
        File folder;
    }

    /**
     * What an addition would hold now, without making it.
     */
    @Value
    public static class Plan {
        int startHeight;            // the first block after the copy
        int endHeight;              // the last block it would hold (the node's height less the newest blocks)
        int pruneHeight;            // the node's lowest block kept, 0 if it keeps them all

        public int getBlockCount() {
            return Math.max(0, endHeight - startHeight + 1);
        }

        public boolean isWorthMaking() {
            return getBlockCount() >= MIN_BLOCKS;
        }

        public boolean nodeHasTheBlocks() {
            return pruneHeight <= startHeight;
        }
    }

    private final BtczRpcClient rpc;
    private final String copyLastBlockHash;

    public BtczChainCopyMaker(BtczRpcConfig rpcConfig) {
        this(new BtczRpcClient(new BtczRpcConfig(rpcConfig.getHost(), rpcConfig.getPort(), rpcConfig.getUsername(), rpcConfig.getPassword(),
                rpcConfig.getConnectTimeout(), DUMP_TIMEOUT).withNodeName(rpcConfig.getNodeName())), BtczBootstrap.LAST_BLOCK_HASH);
    }

    BtczChainCopyMaker(BtczRpcClient rpc, String copyLastBlockHash) {
        this.rpc = rpc;
        this.copyLastBlockHash = copyLastBlockHash;
    }

    /**
     * Looks up, with the node, which blocks an addition would hold. Calls the node, so not on the
     * UI thread.
     *
     * @throws IllegalStateException if the node doesn't know the copy's last block (still syncing,
     *         or another network)
     */
    public Plan plan() {
        int copyHeight;
        try {
            copyHeight = rpc.call("getblockheader", copyLastBlockHash).getAsJsonObject().get("height").getAsInt();
        } catch (RuntimeException e) {
            throw new IllegalStateException("The node doesn't have the chain copy's last block yet. Let it finish syncing, then try again.", e);
        }
        if (!copyLastBlockHash.equals(rpc.call("getblockhash", copyHeight).getAsString())) {
            throw new IllegalStateException("The chain copy's last block isn't in the node's chain.");
        }
        JsonObject info = rpc.call("getblockchaininfo").getAsJsonObject();
        int blocks = info.get("blocks").getAsInt();
        boolean pruned = info.has("pruned") && info.get("pruned").getAsBoolean();
        int pruneHeight = pruned && info.has("pruneheight") ? info.get("pruneheight").getAsInt() : 0;
        return new Plan(copyHeight + 1, blocks - SAFETY_BLOCKS, pruneHeight);
    }

    /**
     * Makes the addition in the given folder, which must be on the node's computer. Calls the
     * node and takes a while, so not on the UI thread.
     *
     * @param progress told what is being done
     */
    public Result make(File folder, Consumer<String> progress) throws IOException {
        if (!rpc.getConfig().isLocal()) throw new IllegalStateException("The node must be on this computer, since it writes the file itself.");
        Plan plan = plan();
        if (!plan.isWorthMaking()) {
            throw new IllegalStateException("Only " + plan.getBlockCount() + " new blocks since the chain copy; an addition needs at least " + MIN_BLOCKS + ".");
        }
        if (!plan.nodeHasTheBlocks()) {
            throw new IllegalStateException("The node has already deleted blocks the addition needs (it keeps blocks from " + plan.getPruneHeight()
                    + "; the addition starts at " + plan.getStartHeight() + "). Use a node that keeps all its blocks.");
        }
        Files.createDirectories(folder.toPath());
        String lastBlockHash = rpc.call("getblockhash", plan.getEndHeight()).getAsString();
        String baseName = "exchangez-chain-" + plan.getStartHeight() + "-" + plan.getEndHeight() + ".dat";
        File dump = new File(folder, baseName);
        Files.deleteIfExists(dump.toPath());

        progress.accept("The node is writing blocks " + plan.getStartHeight() + " to " + plan.getEndHeight() + " (" + plan.getBlockCount() + " blocks)...");
        log.info("Making a chain copy addition: blocks {} to {} into {}", plan.getStartHeight(), plan.getEndHeight(), dump);
        rpc.call("dumpbootstrap", dump.getAbsolutePath(), plan.getEndHeight(), plan.getStartHeight());
        if (!dump.isFile()) throw new IOException("The node didn't write " + dump);

        progress.accept("Checking the blocks...");
        Checked checked = check(dump);
        if (checked.getCount() != plan.getBlockCount() || !lastBlockHash.equals(checked.getLastBlockHash())) {
            throw new IOException("The file the node wrote doesn't hold the expected blocks (" + checked.getCount() + " blocks, last "
                    + checked.getLastBlockHash() + "; expected " + plan.getBlockCount() + ", last " + lastBlockHash + ")");
        }

        progress.accept("Cutting it into parts and hashing them...");
        String releaseTag = "chain-" + plan.getEndHeight();
        List<BtczBootstrap.Part> parts = split(dump, releaseTag, PART_SIZE, plan.getStartHeight(), checked.getBlockOffsets());

        writeSums(folder, parts);
        writeInfo(folder, plan, lastBlockHash, releaseTag, parts);
        log.info("Made the chain copy addition {} in {}: {} parts", releaseTag, folder, parts.size());
        return new Result(plan.getStartHeight(), plan.getEndHeight(), lastBlockHash, releaseTag, parts, folder);
    }

    @Value
    static class Checked {
        int count;
        String lastBlockHash;
        List<Long> blockOffsets; // where each block's marker starts in the file
    }

    /**
     * Reads a bootstrap file's blocks: each a 4-byte network marker (the same for all), a 4-byte
     * little-endian size and the block, whose hash is that of its header (up to the end of its
     * Equihash solution).
     */
    static Checked check(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            long position = 0;
            int count = 0;
            byte[] marker = null;
            long lastBlock = -1;
            int lastSize = 0;
            byte[] head = new byte[8];
            List<Long> offsets = new ArrayList<>();
            while (position < length) {
                raf.seek(position);
                raf.readFully(head);
                byte[] thisMarker = new byte[] {head[0], head[1], head[2], head[3]};
                if (marker == null) marker = thisMarker;
                else if (!Arrays.equals(marker, thisMarker)) throw new IOException("Block " + count + " has another network marker");
                int size = (head[4] & 0xff) | (head[5] & 0xff) << 8 | (head[6] & 0xff) << 16 | (head[7] & 0xff) << 24;
                if (size <= 0 || position + 8 + size > length) throw new IOException("Block " + count + " is cut off");
                offsets.add(position);
                lastBlock = position + 8;
                lastSize = size;
                position += 8L + size;
                count++;
            }
            if (count == 0) return new Checked(0, null, offsets);
            byte[] block = new byte[Math.min(lastSize, 4096)];
            raf.seek(lastBlock);
            raf.readFully(block);
            return new Checked(count, blockHash(block), offsets);
        }
    }

    // a Zcash-style header: 140 bytes, then the solution's size (a compact size) and the solution
    static String blockHash(byte[] block) throws IOException {
        int offset = 140;
        int first = block[offset] & 0xff;
        long solutionSize;
        int sizeBytes;
        if (first < 253) {
            solutionSize = first;
            sizeBytes = 1;
        } else if (first == 253) {
            solutionSize = (block[offset + 1] & 0xff) | (block[offset + 2] & 0xff) << 8;
            sizeBytes = 3;
        } else {
            throw new IOException("Unexpected Equihash solution size");
        }
        int headerSize = offset + sizeBytes + (int) solutionSize;
        if (headerSize > block.length) throw new IOException("The block header is cut off");
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(block, 0, headerSize);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sha.digest());
            for (int i = 0; i < hash.length / 2; i++) {
                byte swap = hash[i];
                hash[i] = hash[hash.length - 1 - i];
                hash[hash.length - 1 - i] = swap;
            }
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // cuts the file into parts from its end, shortening it as it goes, so it needs at most one part's size of extra disk
    static List<BtczBootstrap.Part> split(File dump, String releaseTag, long partSize, long startHeight, List<Long> blockOffsets) throws IOException {
        long length = dump.length();
        int count = (int) ((length + partSize - 1) / partSize);
        String[] names = new String[count];
        for (int i = 0; i < count; i++) names[i] = dump.getName() + String.format(".%03d", i + 1);
        File folder = dump.getAbsoluteFile().getParentFile();
        for (int i = count - 1; i >= 1; i--) {
            File part = new File(folder, names[i]);
            try (RandomAccessFile raf = new RandomAccessFile(dump, "rw")) {
                long start = (long) i * partSize;
                raf.seek(start);
                try (OutputStream out = Files.newOutputStream(part.toPath())) {
                    byte[] buffer = new byte[1 << 16];
                    int read;
                    while ((read = raf.read(buffer)) > 0) out.write(buffer, 0, read);
                }
                raf.setLength(start);
            }
        }
        Files.move(dump.toPath(), new File(folder, names[0]).toPath());
        List<BtczBootstrap.Part> parts = new ArrayList<>();
        int block = 0;
        for (int i = 0; i < count; i++) {
            // the first whole block in the part: a node downloading from this part on starts there
            while (block < blockOffsets.size() && blockOffsets.get(block) < (long) i * partSize) block++;
            File part = new File(folder, names[i]);
            parts.add(new BtczBootstrap.Part(names[i], BtczBootstrap.EXCHANGEZ_URL + releaseTag + "/" + names[i], startHeight + block, part.length(), sha256(part)));
        }
        return parts;
    }

    static String sha256(File file) throws IOException {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeSums(File folder, List<BtczBootstrap.Part> parts) throws IOException {
        StringBuilder sums = new StringBuilder();
        for (BtczBootstrap.Part part : parts) sums.append(part.getSha256()).append("  ").append(part.getName()).append('\n');
        Files.writeString(new File(folder, SUMS_NAME).toPath(), sums.toString(), StandardCharsets.UTF_8);
    }

    private static void writeInfo(File folder, Plan plan, String lastBlockHash, String releaseTag, List<BtczBootstrap.Part> parts) throws IOException {
        StringBuilder info = new StringBuilder();
        info.append("ExchangeZ chain copy addition\n\n");
        info.append("Blocks ").append(plan.getStartHeight()).append(" to ").append(plan.getEndHeight())
                .append(" (").append(plan.getBlockCount()).append(" blocks), made ").append(LocalDate.now()).append(".\n");
        info.append("Last block: ").append(lastBlockHash).append("\n\n");
        info.append("Publish: a new release of iheartshrooms/ExchangeZ with the tag ").append(releaseTag)
                .append(" (a pre-release, not marked as latest), with these files attached:\n");
        for (BtczBootstrap.Part part : parts) info.append("  ").append(part.getName()).append(" (").append(part.getSize()).append(" bytes)\n");
        info.append("  ").append(SUMS_NAME).append("\n\n");
        info.append("Check: anyone with a BitcoinZ node can make the same file and compare the hashes:\n");
        info.append("  bitcoinz-cli dumpbootstrap <file> ").append(plan.getEndHeight()).append(' ').append(plan.getStartHeight()).append("\n\n");
        info.append("For the app (core/src/main/java/haveno/core/btcz/BtczBootstrap.java), after the last part in PARTS:\n");
        for (BtczBootstrap.Part part : parts) {
            info.append("            new Part(\"").append(part.getName()).append("\", EXCHANGEZ_URL + \"").append(releaseTag).append('/').append(part.getName())
                    .append("\", ").append(part.getFirstHeight()).append("L, ").append(part.getSize()).append("L, \"").append(part.getSha256()).append("\"),\n");
        }
        info.append("and LAST_BLOCK_HASH = \"").append(lastBlockHash).append("\", LAST_HEIGHT = ").append(plan.getEndHeight()).append("\n");
        Files.writeString(new File(folder, INFO_NAME).toPath(), info.toString(), StandardCharsets.UTF_8);
    }
}
