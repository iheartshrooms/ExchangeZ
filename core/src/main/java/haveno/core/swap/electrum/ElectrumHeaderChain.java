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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: a coin's block headers from a checkpoint to the newest block, each checked here
 * (that it follows the one before, carries the right difficulty target and enough proof of work),
 * whatever server sent it. With several servers, the chain with the most proof of work wins, as it
 * would for a node. Transactions are then checked against these headers by their Merkle proof, so a
 * server can't make up a payment or a swap lock: it would need to do the proof of work of real blocks.
 */
@Slf4j
public class ElectrumHeaderChain {

    public static final int HEADER_SIZE = 80;
    private static final int BATCH = 2016;
    // the deepest reorganization followed, as nodes rarely see more than a block or two
    static final int MAX_REORG = 100;
    private static final BigInteger TWO_TO_256 = BigInteger.ONE.shiftLeft(256);

    @Getter
    private final ElectrumChainParams params;
    @Nullable
    private final File file;
    private final List<byte[]> headers = new ArrayList<>(); // headers.get(0) is the checkpoint
    // headers of older blocks holding the wallet's transactions, checked by linking up to the checkpoint
    private final Map<Integer, byte[]> oldHeaders = new HashMap<>();
    private final List<BigInteger> totalWork = new ArrayList<>(); // proof of work from the checkpoint up to each header

    /**
     * @param file where checked headers are kept between runs, or null to keep them in memory only
     */
    public ElectrumHeaderChain(ElectrumChainParams params, @Nullable File file) {
        this.params = params;
        this.file = file;
        load();
        loadOld();
    }

    public synchronized int getCheckpointHeight() {
        return params.getCheckpoint().getHeight();
    }

    /**
     * The newest checked height, or -1 before the checkpoint's header has been fetched.
     */
    public synchronized int getTipHeight() {
        return headers.isEmpty() ? -1 : getCheckpointHeight() + headers.size() - 1;
    }

    @Nullable
    public synchronized byte[] getHeader(int height) {
        int index = height - getCheckpointHeight();
        if (index < 0) {
            byte[] old = oldHeaders.get(height);
            return old == null ? null : old.clone();
        }
        return index >= headers.size() ? null : headers.get(index).clone();
    }

    /**
     * Fetches the headers of blocks older than the checkpoint, so transactions in them can be
     * checked by their Merkle proof (as for coins received long ago). Every header from the lowest
     * of them up to the checkpoint is fetched and must be the one the next names, ending at the
     * checkpoint's hash built into ExchangeZ, so none can be faked; those at the given heights are kept.
     *
     * @throws WrongHeaderException if the server's headers don't lead to the checkpoint
     */
    public void fetchOldHeaders(ElectrumClient client, Collection<Integer> heights) throws ElectrumException {
        TreeSet<Integer> wanted = new TreeSet<>();
        byte[] next;
        int top;
        synchronized (this) {
            top = getCheckpointHeight();
            for (int height : heights) if (height >= 0 && height < top && !oldHeaders.containsKey(height)) wanted.add(height);
            if (wanted.isEmpty() || headers.isEmpty()) return;
            next = headers.get(0).clone();
        }
        log.info("Fetching {} headers from block {} up to the checkpoint, to check older transactions", top - wanted.first(), wanted.first());
        Map<Integer, byte[]> found = new HashMap<>();
        while (top > wanted.first()) {
            int start = Math.max(wanted.first(), top - BATCH);
            int count = top - start;
            JsonObject answer = client.call("blockchain.block.headers", start, count).getAsJsonObject();
            byte[] all = Utils.HEX.decode(answer.get("hex").getAsString());
            if (all.length != count * HEADER_SIZE) throw new ElectrumException(client.getServer() + " sent " + all.length / HEADER_SIZE + " of " + count + " headers");
            for (int i = count - 1; i >= 0; i--) {
                byte[] header = Arrays.copyOfRange(all, i * HEADER_SIZE, (i + 1) * HEADER_SIZE);
                if (!Arrays.equals(Arrays.copyOfRange(next, 4, 36), Sha256Hash.hashTwice(header))) {
                    throw new WrongHeaderException(client.getServer() + " sent a header for block " + (start + i) + " that doesn't lead to the checkpoint");
                }
                if (wanted.contains(start + i)) found.put(start + i, header);
                next = header;
            }
            top = start;
        }
        synchronized (this) {
            oldHeaders.putAll(found);
            saveOld();
        }
    }

    @Nullable
    public synchronized String getBlockHash(int height) {
        byte[] header = getHeader(height);
        return header == null ? null : hashOf(header);
    }

    /**
     * Brings the chain up to date from the given servers: each one's newest headers are fetched
     * and checked, and the chain with the most proof of work is kept. A server that sends a header
     * that fails a check is skipped, and so are servers that can't be reached.
     *
     * @return the servers whose headers failed a check (likely dishonest or on another chain)
     */
    public List<ElectrumServer> sync(List<ElectrumClient> clients) {
        List<ElectrumServer> refused = new ArrayList<>();
        // the servers claiming the highest tip first, so the others only have to confirm it
        List<Object[]> tips = new ArrayList<>();
        for (ElectrumClient client : clients) {
            try {
                JsonObject tip = client.call("blockchain.headers.subscribe").getAsJsonObject();
                tips.add(new Object[]{client, tip.get("height").getAsInt()});
            } catch (Exception e) {
                log.info("No tip from {}: {}", client.getServer(), e.getMessage());
            }
        }
        tips.sort(Comparator.comparingInt((Object[] tip) -> (Integer) tip[1]).reversed());
        for (Object[] tip : tips) {
            ElectrumClient client = (ElectrumClient) tip[0];
            try {
                syncFrom(client, (Integer) tip[1]);
            } catch (ElectrumException e) {
                log.info("Couldn't get headers from {}: {}", client.getServer(), e.getMessage());
            } catch (InvalidHeaderException e) {
                log.warn("Electrum server {} sent a header that fails the checks, not using it: {}", client.getServer(), e.getMessage());
                refused.add(client.getServer());
            }
        }
        return refused;
    }

    /**
     * Fetches and checks one server's headers up to its tip. A branch replaces the current chain
     * only if it carries more proof of work.
     */
    public void syncFrom(ElectrumClient client, int remoteTip) throws ElectrumException, InvalidHeaderException {
        int checkpointHeight = getCheckpointHeight();
        if (remoteTip < checkpointHeight) throw new ElectrumException(client.getServer() + " is behind the checkpoint");
        if (getTipHeight() < 0) fetchCheckpoint(client);

        // where the server's chain and this one part: the highest height whose header both agree on
        int fork = Math.min(getTipHeight(), remoteTip);
        int lowest = Math.max(checkpointHeight, getTipHeight() - MAX_REORG);
        while (true) {
            if (fork < lowest) throw new InvalidHeaderException(client.getServer() + " is on a chain that parts more than " + MAX_REORG + " blocks back");
            int from = Math.max(lowest, fork - 15);
            List<byte[]> theirs = fetchHeaders(client, from, fork - from + 1);
            int agreed = -1;
            for (int i = theirs.size() - 1; i >= 0; i--) {
                if (Arrays.equals(theirs.get(i), getHeader(from + i))) {
                    agreed = from + i;
                    break;
                }
            }
            if (agreed >= 0) {
                fork = agreed;
                break;
            }
            fork = from - 1;
        }
        if (fork == remoteTip) return; // nothing new

        // the server's headers after the fork, each checked against the chain below it
        List<byte[]> branch = new ArrayList<>();
        List<BigInteger> branchWork = new ArrayList<>();
        BigInteger work = getTotalWork(fork);
        final int forkHeight = fork;
        IntFunction<byte[]> lookup = height -> height <= forkHeight ? getHeader(height) : branch.get(height - forkHeight - 1);
        for (int start = fork + 1; start <= remoteTip; start += BATCH) {
            List<byte[]> batch = fetchHeaders(client, start, Math.min(BATCH, remoteTip - start + 1));
            if (batch.isEmpty()) break;
            for (byte[] header : batch) {
                int height = forkHeight + branch.size() + 1;
                check(header, height, lookup);
                work = work.add(workOf(header));
                branch.add(header);
                branchWork.add(work);
            }
        }
        synchronized (this) {
            if (getTipHeight() != forkHeight && work.compareTo(getTotalWork(getTipHeight())) <= 0) {
                log.info("{} has a branch from block {} with less proof of work, keeping this chain", client.getServer(), forkHeight);
                return;
            }
            if (getTipHeight() > forkHeight) log.info("Following a reorganization from block {} ({} blocks replaced)", forkHeight, getTipHeight() - forkHeight);
            int keep = forkHeight - getCheckpointHeight() + 1;
            headers.subList(keep, headers.size()).clear();
            totalWork.subList(keep, totalWork.size()).clear();
            headers.addAll(branch);
            totalWork.addAll(branchWork);
            save(keep);
        }
    }

    /**
     * Whether a transaction is in the block at {@code height} of this chain, by the Merkle proof a
     * server gave ({@code blockchain.transaction.get_merkle}): its sibling hashes up to the root and
     * its position in the block.
     */
    public synchronized boolean isInBlock(String txid, int height, List<String> merkle, int position) {
        byte[] header = getHeader(height);
        if (header == null) return false;
        byte[] hash = Utils.reverseBytes(Utils.HEX.decode(txid));
        int pos = position;
        for (String sibling : merkle) {
            byte[] other = Utils.reverseBytes(Utils.HEX.decode(sibling));
            hash = (pos & 1) == 1 ? Sha256Hash.hashTwice(other, 0, 32, hash, 0, 32) : Sha256Hash.hashTwice(hash, 0, 32, other, 0, 32);
            pos >>= 1;
        }
        return pos == 0 && Arrays.equals(hash, Arrays.copyOfRange(header, 36, 68));
    }

    /**
     * How many confirmations a transaction has on this chain, checked by its Merkle proof from the
     * server: 0 if it isn't in a block yet (as the server says), and an exception if the server's
     * proof doesn't hold.
     */
    public int getConfirmations(ElectrumClient client, String txid, int height) throws ElectrumException {
        if (height <= 0) return 0; // unconfirmed (0) or with unconfirmed parents (-1), as Electrum reports it
        if (height > getTipHeight()) throw new ElectrumException(client.getServer() + " says " + txid + " is in block " + height + ", which isn't checked yet");
        JsonObject proof = client.call("blockchain.transaction.get_merkle", txid, height).getAsJsonObject();
        List<String> merkle = new ArrayList<>();
        for (JsonElement sibling : proof.get("merkle").getAsJsonArray()) merkle.add(sibling.getAsString());
        if (!isInBlock(txid, height, merkle, proof.get("pos").getAsInt())) {
            throw new ElectrumException(client.getServer() + " gave a proof that " + txid + " is in block " + height + " that doesn't hold");
        }
        return getTipHeight() - height + 1;
    }

    // the checks a node makes on a header: it follows the one before, its target is the expected one, and its proof of work meets it
    private void check(byte[] header, int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        if (header.length != HEADER_SIZE) throw new InvalidHeaderException("header " + height + " isn't 80 bytes");
        byte[] previous = lookup.apply(height - 1);
        if (!Arrays.equals(Arrays.copyOfRange(header, 4, 36), Sha256Hash.hashTwice(previous))) {
            throw new InvalidHeaderException("header " + height + " doesn't follow header " + (height - 1));
        }
        long bits = readUint32(header, 72);
        long expectedBits = readUint32(previous, 72);
        if (params.isRetargeting() && height % ElectrumChainParams.RETARGET_INTERVAL == 0) {
            byte[] first = lookup.apply(params.getFirstBlockOfWindow(height));
            if (first == null) throw new InvalidHeaderException("no header " + params.getFirstBlockOfWindow(height) + " to check the target of " + height + " with");
            BigInteger target = params.nextTarget(Utils.decodeCompactBits(expectedBits), readUint32(previous, 68), readUint32(first, 68));
            expectedBits = Utils.encodeCompactBits(target);
        }
        if (bits != expectedBits) throw new InvalidHeaderException("header " + height + " has target " + Long.toHexString(bits) + " instead of " + Long.toHexString(expectedBits));
        BigInteger target = Utils.decodeCompactBits(bits);
        if (target.signum() <= 0 || target.compareTo(params.getPowLimit()) > 0) throw new InvalidHeaderException("header " + height + " has a target outside the allowed range");
        BigInteger pow = new BigInteger(1, Utils.reverseBytes(params.powHash(header)));
        if (pow.compareTo(target) > 0) throw new InvalidHeaderException("header " + height + " doesn't have enough proof of work");
    }

    private void fetchCheckpoint(ElectrumClient client) throws ElectrumException, InvalidHeaderException {
        ElectrumChainParams.Checkpoint checkpoint = params.getCheckpoint();
        byte[] header = Utils.HEX.decode(client.call("blockchain.block.header", checkpoint.getHeight()).getAsString());
        if (header.length != HEADER_SIZE || !hashOf(header).equals(checkpoint.getHash())) {
            throw new InvalidHeaderException(client.getServer() + " has a different block " + checkpoint.getHeight() + " than the checkpoint");
        }
        synchronized (this) {
            if (!headers.isEmpty()) return;
            headers.add(header);
            totalWork.add(BigInteger.ZERO);
            save(0);
        }
    }

    private static List<byte[]> fetchHeaders(ElectrumClient client, int start, int count) throws ElectrumException {
        JsonObject result = client.call("blockchain.block.headers", start, count).getAsJsonObject();
        byte[] bytes = Utils.HEX.decode(result.get("hex").getAsString());
        if (bytes.length % HEADER_SIZE != 0 || bytes.length / HEADER_SIZE > count) throw new ElectrumException(client.getServer() + " sent headers of the wrong size");
        List<byte[]> list = new ArrayList<>();
        for (int i = 0; i < bytes.length; i += HEADER_SIZE) list.add(Arrays.copyOfRange(bytes, i, i + HEADER_SIZE));
        return list;
    }

    private synchronized BigInteger getTotalWork(int height) {
        return totalWork.get(height - getCheckpointHeight());
    }

    static BigInteger workOf(byte[] header) {
        BigInteger target = Utils.decodeCompactBits(readUint32(header, 72));
        return TWO_TO_256.divide(target.add(BigInteger.ONE));
    }

    static String hashOf(byte[] header) {
        return Sha256Hash.wrapReversed(Sha256Hash.hashTwice(header)).toString();
    }

    private static long readUint32(byte[] bytes, int offset) {
        return Utils.readUint32(bytes, offset);
    }

    // headers kept from an earlier run: only linkage is checked again, as this computer checked them before saving
    private void load() {
        if (file == null || !file.exists()) return;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long count = in.length() / HEADER_SIZE;
            byte[] previous = null;
            BigInteger work = BigInteger.ZERO;
            for (long i = 0; i < count; i++) {
                byte[] header = new byte[HEADER_SIZE];
                in.readFully(header);
                if (i == 0 && !hashOf(header).equals(params.getCheckpoint().getHash())) break; // another checkpoint: start over
                if (previous != null && !Arrays.equals(Arrays.copyOfRange(header, 4, 36), Sha256Hash.hashTwice(previous))) break;
                if (i > 0) work = work.add(workOf(header));
                headers.add(header);
                totalWork.add(work);
                previous = header;
            }
            log.info("Loaded {} checked {} headers up to block {}", headers.size(), params.getCoin().getDisplayName(), getTipHeight());
        } catch (IOException e) {
            log.warn("Couldn't read the saved headers in {}: {}", file, e.getMessage());
            headers.clear();
            totalWork.clear();
        }
    }

    // writes the headers from index {@code from} on, cutting off any old ones after them
    private void save(int from) {
        if (file == null) return;
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) throw new IOException("can't make " + dir);
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
                out.seek((long) from * HEADER_SIZE);
                for (int i = from; i < headers.size(); i++) out.write(headers.get(i));
                out.setLength((long) headers.size() * HEADER_SIZE);
            }
        } catch (IOException e) {
            log.warn("Couldn't save the checked headers to {}: {}", file, e.getMessage());
        }
    }

    /**
     * A header that fails a check: the server that sent it is dishonest or on another chain.
     */
    // a server's older headers that don't lead to the checkpoint: it's lying
    public static class WrongHeaderException extends ElectrumException {
        public WrongHeaderException(String message) {
            super(message);
        }
    }

    // the older headers kept: each one's height (4 bytes) and the header
    @Nullable
    private File oldFile() {
        return file == null ? null : new File(file.getPath() + ".old");
    }

    private void loadOld() {
        File old = oldFile();
        if (old == null || !old.exists()) return;
        try (RandomAccessFile in = new RandomAccessFile(old, "r")) {
            long count = in.length() / (4 + HEADER_SIZE);
            for (long i = 0; i < count; i++) {
                int height = in.readInt();
                byte[] header = new byte[HEADER_SIZE];
                in.readFully(header);
                if (height >= 0 && height < getCheckpointHeight()) oldHeaders.put(height, header);
            }
        } catch (IOException e) {
            log.warn("Couldn't read the saved older headers in {}: {}", old, e.getMessage());
            oldHeaders.clear();
        }
    }

    private void saveOld() {
        File old = oldFile();
        if (old == null) return;
        try (RandomAccessFile out = new RandomAccessFile(old, "rw")) {
            out.setLength(0);
            for (Map.Entry<Integer, byte[]> entry : oldHeaders.entrySet()) {
                out.writeInt(entry.getKey());
                out.write(entry.getValue());
            }
        } catch (IOException e) {
            log.warn("Couldn't save the older headers to {}: {}", old, e.getMessage());
        }
    }

    public static class InvalidHeaderException extends Exception {
        public InvalidHeaderException(String message) {
            super(message);
        }
    }
}
