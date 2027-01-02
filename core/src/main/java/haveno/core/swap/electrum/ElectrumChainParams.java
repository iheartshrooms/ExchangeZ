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

import haveno.core.swap.SwapCoin;
import haveno.core.swap.electrum.ElectrumHeaderChain.InvalidHeaderException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Value;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;
import org.bouncycastle.crypto.generators.SCrypt;

/**
 * ExchangeZ: the rules a coin's block headers follow, so {@link ElectrumHeaderChain} can check
 * them itself: the proof-of-work hash (Bitcoin's double SHA-256, Litecoin's scrypt), the easiest
 * target allowed, how the target is recalculated every 2016 blocks, and the checkpoint the
 * checked chain starts from.
 * BitcoinZ's headers follow other rules ({@link BitcoinZChainParams}).
 *
 * Only mainnet and regtest are supported. Testnets have special minimum-difficulty rules.
 */
@Getter
public class ElectrumChainParams {

    public static final int RETARGET_INTERVAL = 2016;
    // newer checkpoints for mainnet, added at release time from synced nodes (see docs/releasing.md)
    private static final String CHECKPOINTS_RESOURCE = "/electrum-checkpoints.txt";
    // bitcoinj's Bitcoin checkpoints: every 2016th block header, the newest from the end of 2018
    private static final String BITCOINJ_CHECKPOINTS = "/org.bitcoin.production.checkpoints.txt";

    @Value
    public static class Checkpoint {
        int height;
        String hash; // as block explorers show it
    }

    // null for BitcoinZ, which isn't a swap coin
    @Nullable
    private final SwapCoin coin;
    private final boolean regtest;
    private final BigInteger powLimit;
    private final long targetTimespan;
    private final Checkpoint checkpoint;

    protected ElectrumChainParams(@Nullable SwapCoin coin, boolean regtest, BigInteger powLimit, long targetTimespan, Checkpoint checkpoint) {
        this.coin = coin;
        this.regtest = regtest;
        this.powLimit = powLimit;
        this.targetTimespan = targetTimespan;
        this.checkpoint = checkpoint;
    }

    /**
     * The rules for a coin on the chain its node would use ("main" or "regtest"), if public servers
     * can be used there.
     */
    public static Optional<ElectrumChainParams> of(SwapCoin coin, String chain) {
        boolean bitcoin = coin == SwapCoin.BTC;
        if ("regtest".equals(chain)) {
            String genesis = bitcoin ? "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206"
                    : "530827f38f93b43ed12af0b3ad25a288dc02ed74d6d7857862df51fc56c416f9";
            return Optional.of(new ElectrumChainParams(coin, true, new BigInteger("7fffff" + "0".repeat(58), 16),
                    bitcoin ? 14 * 24 * 3600 : 3 * 24 * 3600 + 12 * 3600, new Checkpoint(0, genesis)));
        }
        if (!"main".equals(chain)) return Optional.empty();
        Optional<Checkpoint> checkpoint = readCheckpoint(coin);
        if (checkpoint.isEmpty() && bitcoin) checkpoint = readBitcoinjCheckpoint();
        if (checkpoint.isEmpty()) return Optional.empty();
        return Optional.of(bitcoin
                ? new ElectrumChainParams(coin, false, new BigInteger("00000000ffff" + "f".repeat(52), 16), 14 * 24 * 3600, checkpoint.get())
                : new ElectrumChainParams(coin, false, new BigInteger("00000fff" + "f".repeat(56), 16), 3 * 24 * 3600 + 12 * 3600, checkpoint.get()));
    }

    public String getDisplayName() {
        return coin == null ? "BitcoinZ" : coin.getDisplayName();
    }

    /**
     * The size of a block header in bytes: 80 for Bitcoin and Litecoin.
     */
    public int getHeaderSize() {
        return 80;
    }

    /**
     * Where a header's difficulty target (nBits) is.
     */
    public int getBitsOffset() {
        return 72;
    }

    /**
     * How many headers just below the checkpoint the checks of the first headers after it need.
     * They are fetched with the checkpoint and trusted because they link up to its hash.
     */
    public int getHeadersBelowCheckpoint() {
        return 0;
    }

    /**
     * The checks a node makes on a header besides following the one before: its target is the
     * expected one and its proof of work meets it.
     *
     * @param lookup the checked header at a lower height, or null if there is none
     */
    public void check(byte[] header, int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        byte[] previous = lookup.apply(height - 1);
        long bits = Utils.readUint32(header, 72);
        long expectedBits = Utils.readUint32(previous, 72);
        if (isRetargeting() && height % RETARGET_INTERVAL == 0) {
            byte[] first = lookup.apply(getFirstBlockOfWindow(height));
            if (first == null) throw new InvalidHeaderException("no header " + getFirstBlockOfWindow(height) + " to check the target of " + height + " with");
            BigInteger target = nextTarget(Utils.decodeCompactBits(expectedBits), Utils.readUint32(previous, 68), Utils.readUint32(first, 68));
            expectedBits = Utils.encodeCompactBits(target);
        }
        if (bits != expectedBits) throw new InvalidHeaderException("header " + height + " has target " + Long.toHexString(bits) + " instead of " + Long.toHexString(expectedBits));
        checkProofOfWork(header, height, bits);
    }

    // the target is in the allowed range and the header's proof-of-work hash meets it
    protected void checkProofOfWork(byte[] header, int height, long bits) throws InvalidHeaderException {
        BigInteger target = Utils.decodeCompactBits(bits);
        if (target.signum() <= 0 || target.compareTo(powLimit) > 0) throw new InvalidHeaderException("header " + height + " has a target outside the allowed range");
        BigInteger pow = new BigInteger(1, Utils.reverseBytes(powHash(header)));
        if (pow.compareTo(target) > 0) throw new InvalidHeaderException("header " + height + " doesn't have enough proof of work");
    }

    /**
     * Whether the target is recalculated every 2016 blocks (not on regtest).
     */
    public boolean isRetargeting() {
        return !regtest;
    }

    /**
     * The height of the first block whose time a recalculation at {@code height} measures from:
     * Bitcoin's 2016-block window starts at the period's first block, Litecoin's one block earlier
     * (Litecoin's fix of Bitcoin's off-by-one, so the time between every pair of periods counts).
     */
    public int getFirstBlockOfWindow(int height) {
        return coin == SwapCoin.BTC ? height - RETARGET_INTERVAL : height - RETARGET_INTERVAL - 1;
    }

    /**
     * The proof-of-work hash of a header, in the byte order it's compared as a little-endian number.
     */
    public byte[] powHash(byte[] header) {
        if (coin == SwapCoin.BTC) return Sha256Hash.hashTwice(header);
        return SCrypt.generate(header, header, 1024, 1, 1, 32);
    }

    /**
     * The target of the block after {@code lastHeader}, when that block starts a new period: the
     * last period's target scaled by how long its blocks took against the target timespan, by at
     * most a factor of 4 either way.
     */
    public BigInteger nextTarget(BigInteger lastTarget, long lastBlockTime, long firstBlockTime) {
        long actualTimespan = Math.max(targetTimespan / 4, Math.min(targetTimespan * 4, lastBlockTime - firstBlockTime));
        BigInteger target = lastTarget;
        // Litecoin halves and doubles around the calculation to stay inside 256 bits, losing the last bit like it
        boolean shift = coin == SwapCoin.LTC && target.bitLength() > powLimit.bitLength() - 1;
        if (shift) target = target.shiftRight(1);
        target = target.multiply(BigInteger.valueOf(actualTimespan)).divide(BigInteger.valueOf(targetTimespan));
        if (shift) target = target.shiftLeft(1);
        return target.compareTo(powLimit) > 0 ? powLimit : target;
    }

    private static Optional<Checkpoint> readCheckpoint(SwapCoin coin) {
        return readCheckpoint(coin.name()).filter(checkpoint -> isWindowStart(coin, checkpoint.getHeight()));
    }

    // the newest mainnet checkpoint in the checkpoint file for a coin's ticker
    static Optional<Checkpoint> readCheckpoint(String ticker) {
        Checkpoint newest = null;
        try (InputStream in = ElectrumChainParams.class.getResourceAsStream(CHECKPOINTS_RESOURCE)) {
            if (in == null) return Optional.empty();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+");
                if (parts.length != 4 || !parts[0].equalsIgnoreCase(ticker) || !parts[1].equals("main")) continue;
                Checkpoint checkpoint = new Checkpoint(Integer.parseInt(parts[2]), parts[3].toLowerCase(Locale.ROOT));
                if (newest == null || checkpoint.getHeight() > newest.getHeight()) newest = checkpoint;
            }
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        return Optional.ofNullable(newest);
    }

    // the last of bitcoinj's checkpoints: 12 bytes of chain work, the height and the 80-byte header, in base64
    private static Optional<Checkpoint> readBitcoinjCheckpoint() {
        try (InputStream in = ElectrumChainParams.class.getResourceAsStream(BITCOINJ_CHECKPOINTS)) {
            if (in == null) return Optional.empty();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line;
            String last = null;
            while ((line = reader.readLine()) != null) {
                if (line.length() > 100) last = line.trim();
            }
            if (last == null) return Optional.empty();
            byte[] stored = Base64.getDecoder().decode(last);
            int height = ((stored[12] & 0xff) << 24) | ((stored[13] & 0xff) << 16) | ((stored[14] & 0xff) << 8) | (stored[15] & 0xff);
            byte[] header = java.util.Arrays.copyOfRange(stored, 16, 96);
            Checkpoint checkpoint = new Checkpoint(height, Sha256Hash.wrapReversed(Sha256Hash.hashTwice(header)).toString());
            return Optional.of(checkpoint).filter(c -> isWindowStart(SwapCoin.BTC, c.getHeight()));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    // a checkpoint must be the first block a later recalculation measures from, so every target after it can be checked
    private static boolean isWindowStart(SwapCoin coin, int height) {
        return coin == SwapCoin.BTC ? height % RETARGET_INTERVAL == 0 : height % RETARGET_INTERVAL == RETARGET_INTERVAL - 1;
    }
}
