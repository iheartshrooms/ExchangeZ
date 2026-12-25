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

package haveno.core.swap.script;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.bitcoinj.core.Utils;

/**
 * The lock of an atomic swap, the same script on all three chains:
 *
 * <pre>
 * OP_IF
 *     OP_SIZE 32 OP_EQUALVERIFY OP_SHA256 &lt;secret hash&gt; OP_EQUALVERIFY &lt;claim key&gt;
 * OP_ELSE
 *     &lt;refund height&gt; OP_CHECKLOCKTIMEVERIFY OP_DROP &lt;refund key&gt;
 * OP_ENDIF
 * OP_CHECKSIG
 * </pre>
 *
 * The claim key's owner spends it at any time by revealing the secret; the refund key's owner
 * from the refund block height on. The size check keeps a secret of another length, which one
 * chain might accept and the other not, from being used.
 */
public final class SwapScript {

    static final int OP_0 = 0x00;
    static final int OP_1 = 0x51;
    static final int OP_IF = 0x63;
    static final int OP_ELSE = 0x67;
    static final int OP_ENDIF = 0x68;
    static final int OP_DROP = 0x75;
    static final int OP_SIZE = 0x82;
    static final int OP_EQUAL = 0x87;
    static final int OP_EQUALVERIFY = 0x88;
    static final int OP_SHA256 = 0xa8;
    static final int OP_HASH160 = 0xa9;
    static final int OP_CHECKSIG = 0xac;
    static final int OP_CHECKLOCKTIMEVERIFY = 0xb1;
    static final int OP_PUSHDATA1 = 0x4c;
    static final int OP_PUSHDATA2 = 0x4d;
    static final int OP_PUSHDATA4 = 0x4e;
    static final int OP_1NEGATE = 0x4f;
    static final int OP_16 = 0x60;

    // block heights below this are heights; nLockTime reads larger values as times
    public static final long MAX_HEIGHT = 500_000_000L;

    private final byte[] secretHash;
    private final byte[] claimPubKey;
    private final byte[] refundPubKey;
    private final long refundHeight;
    private final byte[] script;

    public SwapScript(byte[] secretHash, byte[] claimPubKey, byte[] refundPubKey, long refundHeight) {
        if (secretHash == null || secretHash.length != 32) throw new IllegalArgumentException("Secret hash must be 32 bytes");
        checkPubKey(claimPubKey);
        checkPubKey(refundPubKey);
        if (refundHeight <= 0 || refundHeight >= MAX_HEIGHT) throw new IllegalArgumentException("Refund height out of range: " + refundHeight);
        this.secretHash = SwapSecret.copy(secretHash);
        this.claimPubKey = SwapSecret.copy(claimPubKey);
        this.refundPubKey = SwapSecret.copy(refundPubKey);
        this.refundHeight = refundHeight;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(OP_IF);
        out.write(OP_SIZE);
        writePush(out, encodeNumber(SwapSecret.LENGTH));
        out.write(OP_EQUALVERIFY);
        out.write(OP_SHA256);
        writePush(out, secretHash);
        out.write(OP_EQUALVERIFY);
        writePush(out, claimPubKey);
        out.write(OP_ELSE);
        writePush(out, encodeNumber(refundHeight));
        out.write(OP_CHECKLOCKTIMEVERIFY);
        out.write(OP_DROP);
        writePush(out, refundPubKey);
        out.write(OP_ENDIF);
        out.write(OP_CHECKSIG);
        this.script = out.toByteArray();
    }

    private static void checkPubKey(byte[] pubKey) {
        if (pubKey == null || pubKey.length != 33 || (pubKey[0] != 2 && pubKey[0] != 3)) {
            throw new IllegalArgumentException("Public key must be 33 bytes, compressed");
        }
    }

    public byte[] getScript() {
        return SwapSecret.copy(script);
    }

    public byte[] getSecretHash() {
        return SwapSecret.copy(secretHash);
    }

    public byte[] getClaimPubKey() {
        return SwapSecret.copy(claimPubKey);
    }

    public byte[] getRefundPubKey() {
        return SwapSecret.copy(refundPubKey);
    }

    public long getRefundHeight() {
        return refundHeight;
    }

    /**
     * The output script that pays this lock on the given chain: pay-to-script-hash on BitcoinZ,
     * pay-to-witness-script-hash on Bitcoin and Litecoin.
     */
    public byte[] getScriptPubKey(SwapChain chain) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (chain.isSegwit()) {
            out.write(OP_0);
            writePush(out, SwapSecret.sha256(script));
        } else {
            out.write(OP_HASH160);
            writePush(out, Utils.sha256hash160(script));
            out.write(OP_EQUAL);
        }
        return out.toByteArray();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SwapScript && Arrays.equals(script, ((SwapScript) o).script);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(script);
    }

    // a script number: little endian, minimal, with a sign bit
    static byte[] encodeNumber(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative script number");
        if (value == 0) return new byte[0];
        List<Byte> bytes = new ArrayList<>();
        while (value > 0) {
            bytes.add((byte) (value & 0xff));
            value >>= 8;
        }
        if ((bytes.get(bytes.size() - 1) & 0x80) != 0) bytes.add((byte) 0);
        byte[] result = new byte[bytes.size()];
        for (int i = 0; i < result.length; i++) result[i] = bytes.get(i);
        return result;
    }

    // pushes data with the shortest push opcode
    static void writePush(ByteArrayOutputStream out, byte[] data) {
        if (data.length < OP_PUSHDATA1) {
            out.write(data.length);
        } else if (data.length <= 0xff) {
            out.write(OP_PUSHDATA1);
            out.write(data.length);
        } else {
            throw new IllegalArgumentException("Push too long: " + data.length);
        }
        out.write(data, 0, data.length);
    }

    /**
     * The data pushed by a script that only pushes, such as a claim's input script, with every
     * push opcode the node accepts: OP_0 comes out as an empty array, OP_1NEGATE and OP_1 to
     * OP_16 as the number's one-byte encoding.
     */
    public static List<byte[]> parsePushes(byte[] script) {
        List<byte[]> pushes = new ArrayList<>();
        int i = 0;
        while (i < script.length) {
            int op = script[i++] & 0xff;
            long length;
            if (op == OP_0) {
                pushes.add(new byte[0]);
                continue;
            } else if (op == OP_1NEGATE) {
                pushes.add(new byte[] {(byte) 0x81});
                continue;
            } else if (op >= OP_1 && op <= OP_16) {
                pushes.add(new byte[] {(byte) (op - OP_1 + 1)});
                continue;
            } else if (op < OP_PUSHDATA1) {
                length = op;
            } else if (op == OP_PUSHDATA1 && i + 1 <= script.length) {
                length = script[i] & 0xff;
                i += 1;
            } else if (op == OP_PUSHDATA2 && i + 2 <= script.length) {
                length = (script[i] & 0xff) | (script[i + 1] & 0xff) << 8;
                i += 2;
            } else if (op == OP_PUSHDATA4 && i + 4 <= script.length) {
                length = (script[i] & 0xffL) | (script[i + 1] & 0xffL) << 8 | (script[i + 2] & 0xffL) << 16 | (script[i + 3] & 0xffL) << 24;
                i += 4;
            } else {
                throw new IllegalArgumentException("Not a push-only script at byte " + (i - 1));
            }
            if (i + length > script.length) throw new IllegalArgumentException("Push runs past the script's end");
            pushes.add(Arrays.copyOfRange(script, i, i + (int) length));
            i += (int) length;
        }
        return pushes;
    }
}
