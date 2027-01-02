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

import haveno.core.swap.electrum.ElectrumHeaderChain.InvalidHeaderException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.IntFunction;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: the rules BitcoinZ's block headers follow, as BitcoinZ 2.3.1 checks them (pow.cpp and
 * chainparams.cpp), so traders who reach BitcoinZ through public Electrum servers check every
 * header themselves:
 * <ul>
 * <li>A header is 140 bytes, then the Equihash solution with its length: 241 bytes on mainnet
 * (n=144, k=5), 177 on regtest (n=48, k=5). The target is at byte 104 and the time at byte 100.</li>
 * <li>The proof of work is a valid Equihash solution plus a block hash (double SHA-256 of the
 * whole header) at or under the target.</li>
 * <li>The target of each block comes from the 13 blocks before it (Zcash's DigiShield): their
 * average target, scaled by how long they took as measured between median times, damped to a
 * quarter and held within 34% either way.</li>
 * </ul>
 * The mainnet checkpoint comes after block 1860180, where BitcoinZ 2.3.1 rewound the chain to
 * undo the inflation block 1860181, so a server still on the old chain is refused however much
 * work that chain has.
 */
public class BitcoinZChainParams extends ElectrumChainParams {

    private static final int FIXED_HEADER_SIZE = 140;
    private static final int TIME_OFFSET = 100;
    private static final int BITS_OFFSET = 104;
    private static final int AVERAGING_WINDOW = 13;
    private static final int MEDIAN_TIME_SPAN = 11;
    private static final long TARGET_SPACING = 150;
    // the DigiShield checks need the 13 blocks before a block and the 11 before the first of those
    private static final int HEADERS_NEEDED_BELOW = AVERAGING_WINDOW + MEDIAN_TIME_SPAN;
    // the mainnet block BitcoinZ 2.3.1 rewound to, the last before the inflation block
    public static final int LAST_BLOCK_BEFORE_ROLLBACK = 1860180;
    // consensus branch ids of BitcoinZ's network upgrades (consensus/upgrades.cpp), which signatures commit to (ZIP 243)
    private static final long SAPLING_BRANCH_ID = 0x76b809bbL;
    private static final long CANOPY_BRANCH_ID = 0xe9ff75a6L;

    private final Equihash equihash;
    private final int maxAdjustDown;
    private final int maxAdjustUp;
    private final boolean minDifficultyAllowed;
    // the last block of the first Equihash epoch: the difficulty resets for the window after it
    private final int firstEpochEnd;
    private final int saplingHeight;
    private final int canopyHeight;

    private BitcoinZChainParams(boolean regtest, BigInteger powLimit, Checkpoint checkpoint, Equihash equihash,
                                int maxAdjustDown, int maxAdjustUp, boolean minDifficultyAllowed, int firstEpochEnd,
                                int saplingHeight, int canopyHeight) {
        super(null, regtest, powLimit, AVERAGING_WINDOW * TARGET_SPACING, checkpoint);
        this.equihash = equihash;
        this.maxAdjustDown = maxAdjustDown;
        this.maxAdjustUp = maxAdjustUp;
        this.minDifficultyAllowed = minDifficultyAllowed;
        this.firstEpochEnd = firstEpochEnd;
        this.saplingHeight = saplingHeight;
        this.canopyHeight = canopyHeight;
    }

    /**
     * BitcoinZ's rules on the chain its node would use ("main" or "regtest"), if public servers
     * can be used there: on mainnet, only with a checkpoint after the rollback.
     */
    public static Optional<ElectrumChainParams> of(String chain) {
        if ("regtest".equals(chain)) {
            return Optional.of(new BitcoinZChainParams(true, new BigInteger("0f".repeat(32), 16),
                    new Checkpoint(0, "7ca88ae305f04699bfa1823ec37ebd6c5873a7a9951a77edaa80eeeb6f136ac8"),
                    new Equihash(48, 5), 0, 0, true, 1, 150, 300));
        }
        if (!"main".equals(chain)) return Optional.empty();
        return readCheckpoint("BTCZ")
                .filter(checkpoint -> checkpoint.getHeight() > LAST_BLOCK_BEFORE_ROLLBACK)
                .map(checkpoint -> new BitcoinZChainParams(false, new BigInteger("0007" + "f".repeat(60), 16), checkpoint,
                        new Equihash(144, 5), 34, 34, false, 160010, 328500, 1735000));
    }

    /**
     * The consensus branch id of the network upgrade active at a height, which a signature hash
     * commits to (ZIP 243): the one for the next block is what a new transaction is signed under.
     *
     * @throws IllegalStateException before Sapling, whose transactions this wallet doesn't make
     */
    public long getBranchId(int height) {
        if (height >= canopyHeight) return CANOPY_BRANCH_ID;
        if (height >= saplingHeight) return SAPLING_BRANCH_ID;
        throw new IllegalStateException("No version 4 transactions before block " + saplingHeight);
    }

    @Override
    public int getHeaderSize() {
        return FIXED_HEADER_SIZE + 1 + equihash.getSolutionSize();
    }

    @Override
    public int getBitsOffset() {
        return BITS_OFFSET;
    }

    @Override
    public int getHeadersBelowCheckpoint() {
        return HEADERS_NEEDED_BELOW;
    }

    @Override
    public boolean isRetargeting() {
        return false;
    }

    @Override
    public byte[] powHash(byte[] header) {
        return Sha256Hash.hashTwice(header);
    }

    @Override
    public void check(byte[] header, int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        if ((header[FIXED_HEADER_SIZE] & 0xff) != equihash.getSolutionSize()) throw new InvalidHeaderException("header " + height + " has a solution of the wrong size");
        long bits = Utils.readUint32(header, BITS_OFFSET);
        long expectedBits = nextBits(height, Utils.readUint32(header, TIME_OFFSET), lookup);
        if (bits != expectedBits) throw new InvalidHeaderException("header " + height + " has target " + Long.toHexString(bits) + " instead of " + Long.toHexString(expectedBits));
        checkProofOfWork(header, height, bits);
        byte[] solution = Arrays.copyOfRange(header, FIXED_HEADER_SIZE + 1, header.length);
        if (!equihash.isValid(Arrays.copyOf(header, FIXED_HEADER_SIZE), solution)) throw new InvalidHeaderException("header " + height + " has an invalid Equihash solution");
    }

    // the target a block at this height must have (GetNextWorkRequired)
    private long nextBits(int height, long blockTime, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        long limitBits = Utils.encodeCompactBits(getPowLimit());
        int last = height - 1;
        if (last > firstEpochEnd - 1 && last < firstEpochEnd + AVERAGING_WINDOW) return limitBits;
        if (minDifficultyAllowed && blockTime > timeOf(last, lookup) + TARGET_SPACING * 6) return limitBits;
        BigInteger total = BigInteger.ZERO;
        for (int i = 0; i < AVERAGING_WINDOW; i++) {
            if (last - i < 0) return limitBits;
            total = total.add(Utils.decodeCompactBits(Utils.readUint32(headerAt(last - i, lookup), BITS_OFFSET)));
        }
        int first = last - AVERAGING_WINDOW;
        if (first < 0) return limitBits;
        BigInteger average = total.divide(BigInteger.valueOf(AVERAGING_WINDOW));

        // CalculateNextWorkRequired
        long windowTimespan = AVERAGING_WINDOW * TARGET_SPACING;
        long minTimespan = windowTimespan * (100 - maxAdjustUp) / 100;
        long maxTimespan = windowTimespan * (100 + maxAdjustDown) / 100;
        long actualTimespan = medianTimePast(last, lookup) - medianTimePast(first, lookup);
        actualTimespan = windowTimespan + (actualTimespan - windowTimespan) / 4;
        actualTimespan = Math.max(minTimespan, Math.min(maxTimespan, actualTimespan));
        BigInteger target = average.divide(BigInteger.valueOf(windowTimespan)).multiply(BigInteger.valueOf(actualTimespan));
        if (target.compareTo(getPowLimit()) > 0) target = getPowLimit();
        return Utils.encodeCompactBits(target);
    }

    // the median time of the 11 blocks up to this one, or of those there are near the start
    private long medianTimePast(int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        int count = Math.min(MEDIAN_TIME_SPAN, height + 1);
        long[] times = new long[count];
        for (int i = 0; i < count; i++) times[i] = timeOf(height - i, lookup);
        Arrays.sort(times);
        return times[count / 2];
    }

    private static long timeOf(int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        return Utils.readUint32(headerAt(height, lookup), TIME_OFFSET);
    }

    private static byte[] headerAt(int height, IntFunction<byte[]> lookup) throws InvalidHeaderException {
        byte[] header = lookup.apply(height);
        if (header == null) throw new InvalidHeaderException("no header " + height + " to check the target with");
        return header;
    }
}
