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

package haveno.core.practice;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * ExchangeZ: a Bitcoin or Litecoin transaction for practice mode's stand-in swap coin node:
 * read from and written to the network format (with SegWit witnesses), its id, and its BIP 143
 * signature hash, which both coins use for SegWit inputs.
 */
final class PracticeSwapTx {

    static final long FINAL_SEQUENCE = 0xffffffffL;
    static final int SIGHASH_ALL = 1;

    static final class Input {
        byte[] prevHash = new byte[32]; // in the transaction's own byte order (the txid reversed)
        long vout;
        byte[] scriptSig = new byte[0];
        long sequence = FINAL_SEQUENCE;
        List<byte[]> witness = new ArrayList<>();

        String prevTxid() {
            return HexFormat.of().formatHex(reversed(prevHash));
        }

        boolean isCoinbase() {
            return vout == 0xffffffffL && allZero(prevHash);
        }
    }

    static final class Output {
        long value;
        byte[] script;

        Output(long value, byte[] script) {
            this.value = value;
            this.script = script;
        }
    }

    long version = 2;
    final List<Input> inputs = new ArrayList<>();
    final List<Output> outputs = new ArrayList<>();
    long lockTime;

    static PracticeSwapTx parse(String hex) {
        try {
            return parse(HexFormat.of().parseHex(hex));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("TX decode failed", e);
        }
    }

    // a transaction without inputs (before funding) starts like a SegWit one, so, as a node does, it is read as SegWit first and plainly if that fails
    static PracticeSwapTx parse(byte[] raw) {
        try {
            PracticeSwapTx tx = parse(raw, true);
            if (!tx.inputs.isEmpty() && tx.hasWitness()) return tx;
        } catch (RuntimeException e) {
            // not SegWit
        }
        return parse(raw, false);
    }

    private static PracticeSwapTx parse(byte[] raw, boolean allowWitness) {
        ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        PracticeSwapTx tx = new PracticeSwapTx();
        tx.version = Integer.toUnsignedLong(in.getInt());
        boolean segwit = false;
        long inputCount = readCompactSize(in);
        if (inputCount == 0 && allowWitness) {
            int flag = in.get() & 0xff;
            if (flag != 1) throw new IllegalArgumentException("Unknown transaction flag " + flag);
            segwit = true;
            inputCount = readCompactSize(in);
        }
        for (long i = 0; i < inputCount; i++) {
            Input input = new Input();
            in.get(input.prevHash);
            input.vout = Integer.toUnsignedLong(in.getInt());
            input.scriptSig = readBytes(in);
            input.sequence = Integer.toUnsignedLong(in.getInt());
            tx.inputs.add(input);
        }
        long outputCount = readCompactSize(in);
        for (long i = 0; i < outputCount; i++) {
            long value = in.getLong();
            tx.outputs.add(new Output(value, readBytes(in)));
        }
        if (segwit) {
            for (Input input : tx.inputs) {
                long items = readCompactSize(in);
                for (long i = 0; i < items; i++) input.witness.add(readBytes(in));
            }
        }
        tx.lockTime = Integer.toUnsignedLong(in.getInt());
        if (in.hasRemaining()) throw new IllegalArgumentException("Extra bytes after the transaction");
        return tx;
    }

    boolean hasWitness() {
        for (Input input : inputs) if (!input.witness.isEmpty()) return true;
        return false;
    }

    byte[] serialize(boolean withWitness) {
        boolean segwit = withWitness && hasWitness();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUint32(out, version);
        if (segwit) {
            out.write(0);
            out.write(1);
        }
        writeCompactSize(out, inputs.size());
        for (Input input : inputs) {
            out.writeBytes(input.prevHash);
            writeUint32(out, input.vout);
            writeBytes(out, input.scriptSig);
            writeUint32(out, input.sequence);
        }
        writeCompactSize(out, outputs.size());
        for (Output output : outputs) {
            writeUint64(out, output.value);
            writeBytes(out, output.script);
        }
        if (segwit) {
            for (Input input : inputs) {
                writeCompactSize(out, input.witness.size());
                for (byte[] item : input.witness) writeBytes(out, item);
            }
        }
        writeUint32(out, lockTime);
        return out.toByteArray();
    }

    String toHex() {
        return HexFormat.of().formatHex(serialize(true));
    }

    String txid() {
        return HexFormat.of().formatHex(reversed(doubleSha256(serialize(false))));
    }

    // the transaction's size in virtual bytes (BIP 141): witness bytes count a quarter
    long vsize() {
        long base = serialize(false).length;
        long total = serialize(true).length;
        return (base * 3 + total + 3) / 4;
    }

    /**
     * The BIP 143 hash an input's SIGHASH_ALL signature signs.
     *
     * @param scriptCode the script the input spends (the witness script, or the key-hash script of a key output)
     * @param amount     the value of the output the input spends
     */
    byte[] sighashAll(int index, byte[] scriptCode, long amount) {
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (Input input : inputs) {
            prevouts.writeBytes(input.prevHash);
            writeUint32(prevouts, input.vout);
            writeUint32(sequences, input.sequence);
        }
        ByteArrayOutputStream outs = new ByteArrayOutputStream();
        for (Output output : outputs) {
            writeUint64(outs, output.value);
            writeBytes(outs, output.script);
        }
        Input input = inputs.get(index);
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        writeUint32(preimage, version);
        preimage.writeBytes(doubleSha256(prevouts.toByteArray()));
        preimage.writeBytes(doubleSha256(sequences.toByteArray()));
        preimage.writeBytes(input.prevHash);
        writeUint32(preimage, input.vout);
        writeBytes(preimage, scriptCode);
        writeUint64(preimage, amount);
        writeUint32(preimage, input.sequence);
        preimage.writeBytes(doubleSha256(outs.toByteArray()));
        writeUint32(preimage, lockTime);
        writeUint32(preimage, SIGHASH_ALL);
        return doubleSha256(preimage.toByteArray());
    }

    // the script code BIP 143 signs for a key-hash output
    static byte[] keyHashScriptCode(byte[] pubKeyHash) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x76);
        out.write(0xa9);
        out.write(20);
        out.writeBytes(pubKeyHash);
        out.write(0x88);
        out.write(0xac);
        return out.toByteArray();
    }

    // ------------------------------------- encoding -------------------------------------

    static long readCompactSize(ByteBuffer in) {
        int first = in.get() & 0xff;
        if (first < 0xfd) return first;
        if (first == 0xfd) return Short.toUnsignedLong(in.getShort());
        if (first == 0xfe) return Integer.toUnsignedLong(in.getInt());
        return in.getLong();
    }

    static byte[] readBytes(ByteBuffer in) {
        long length = readCompactSize(in);
        if (length > in.remaining()) throw new IllegalArgumentException("Truncated transaction");
        byte[] bytes = new byte[(int) length];
        in.get(bytes);
        return bytes;
    }

    static void writeCompactSize(ByteArrayOutputStream out, long size) {
        if (size < 0xfd) {
            out.write((int) size);
        } else if (size <= 0xffff) {
            out.write(0xfd);
            out.write((int) size);
            out.write((int) (size >> 8));
        } else {
            out.write(0xfe);
            writeUint32(out, size);
        }
    }

    static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        writeCompactSize(out, bytes.length);
        out.writeBytes(bytes);
    }

    static void writeUint32(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 4; i++) out.write((int) (value >> (8 * i)));
    }

    static void writeUint64(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 8; i++) out.write((int) (value >> (8 * i)));
    }

    static byte[] reversed(byte[] bytes) {
        byte[] copy = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) copy[i] = bytes[bytes.length - 1 - i];
        return copy;
    }

    private static boolean allZero(byte[] bytes) {
        for (byte b : bytes) if (b != 0) return false;
        return true;
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] doubleSha256(byte[] data) {
        return sha256(sha256(data));
    }
}
