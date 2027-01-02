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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bouncycastle.crypto.digests.Blake2bDigest;

/**
 * ExchangeZ: checks an Equihash proof of work, as BitcoinZ's node does (EhIsValidSolution in
 * crypto/equihash.cpp): the 2^k indices in the solution each name a BLAKE2b hash of the block
 * header, and those hashes must collide pairwise level by level and XOR to zero in the end, with
 * the indices distinct and in the canonical order. BitcoinZ uses n=144, k=5 with its own
 * personalization ("BitcoinZ"); its regtest uses n=48, k=5 with Zcash's ("ZcashPoW").
 */
public final class Equihash {

    private final int n;
    private final int k;
    private final byte[] personalization = new byte[16];
    private final int collisionBytes;
    private final int indicesPerHash;
    private final int hashOutputBytes;

    public Equihash(int n, int k) {
        if (n % 8 != 0 || (n / (k + 1)) % 8 != 0) throw new IllegalArgumentException("Unsupported Equihash parameters " + n + "," + k);
        this.n = n;
        this.k = k;
        byte[] name = (n == 144 && k == 5 ? "BitcoinZ" : "ZcashPoW").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, personalization, 0, 8);
        writeUint32(personalization, 8, n);
        writeUint32(personalization, 12, k);
        this.collisionBytes = n / (k + 1) / 8;
        this.indicesPerHash = 512 / n;
        this.hashOutputBytes = indicesPerHash * n / 8;
    }

    /**
     * The size of a solution in bytes: 2^k indices of n/(k+1)+1 bits each.
     */
    public int getSolutionSize() {
        return (1 << k) * (n / (k + 1) + 1) / 8;
    }

    /**
     * Whether the solution is valid for the header's first 140 bytes (everything but the solution).
     */
    public boolean isValid(byte[] input, byte[] solution) {
        if (solution.length != getSolutionSize()) return false;
        int[] indices = indicesOf(solution);
        int hashBytes = n / 8;
        List<byte[]> hashes = new ArrayList<>();
        List<int[]> groups = new ArrayList<>();
        for (int index : indices) {
            hashes.add(hashOf(input, index, hashBytes));
            groups.add(new int[]{index});
        }
        int length = hashBytes;
        while (hashes.size() > 1) {
            List<byte[]> nextHashes = new ArrayList<>();
            List<int[]> nextGroups = new ArrayList<>();
            for (int i = 0; i < hashes.size(); i += 2) {
                byte[] a = hashes.get(i);
                byte[] b = hashes.get(i + 1);
                int[] left = groups.get(i);
                int[] right = groups.get(i + 1);
                // the pair collides on the next collision length
                for (int j = 0; j < collisionBytes; j++) if (a[j] != b[j]) return false;
                // canonical order: the left group starts with the smaller index
                if (Integer.compareUnsigned(left[0], right[0]) >= 0) return false;
                if (!distinct(left, right)) return false;
                byte[] xor = new byte[length - collisionBytes];
                for (int j = collisionBytes; j < length; j++) xor[j - collisionBytes] = (byte) (a[j] ^ b[j]);
                nextHashes.add(xor);
                int[] joined = Arrays.copyOf(left, left.length + right.length);
                System.arraycopy(right, 0, joined, left.length, right.length);
                nextGroups.add(joined);
            }
            hashes = nextHashes;
            groups = nextGroups;
            length -= collisionBytes;
        }
        for (byte value : hashes.get(0)) if (value != 0) return false;
        return true;
    }

    // the indices packed in a solution, big-endian, each n/(k+1)+1 bits
    private int[] indicesOf(byte[] solution) {
        int bits = n / (k + 1) + 1;
        int[] indices = new int[1 << k];
        int bitPosition = 0;
        for (int i = 0; i < indices.length; i++) {
            int value = 0;
            for (int j = 0; j < bits; j++, bitPosition++) {
                int bit = (solution[bitPosition >> 3] >> (7 - (bitPosition & 7))) & 1;
                value = (value << 1) | bit;
            }
            indices[i] = value;
        }
        return indices;
    }

    // the n/8-byte hash of an index: part of BLAKE2b(input, index / indicesPerHash)
    private byte[] hashOf(byte[] input, int index, int hashBytes) {
        Blake2bDigest digest = new Blake2bDigest(null, hashOutputBytes, null, personalization);
        digest.update(input, 0, input.length);
        byte[] counter = new byte[4];
        writeUint32(counter, 0, index / indicesPerHash);
        digest.update(counter, 0, 4);
        byte[] output = new byte[hashOutputBytes];
        digest.doFinal(output, 0);
        int start = (index % indicesPerHash) * hashBytes;
        return Arrays.copyOfRange(output, start, start + hashBytes);
    }

    private static boolean distinct(int[] left, int[] right) {
        Set<Integer> seen = new HashSet<>();
        for (int index : left) seen.add(index);
        for (int index : right) if (!seen.add(index)) return false;
        return true;
    }

    private static void writeUint32(byte[] bytes, int offset, long value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >> 8);
        bytes[offset + 2] = (byte) (value >> 16);
        bytes[offset + 3] = (byte) (value >> 24);
    }
}
