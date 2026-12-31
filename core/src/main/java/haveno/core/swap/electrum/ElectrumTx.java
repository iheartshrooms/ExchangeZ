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

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import lombok.Getter;
import lombok.Value;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: a Bitcoin or Litecoin transaction for the wallet ExchangeZ holds itself: read from a
 * server's raw transaction (its id computed here, so a server can't pass off one transaction as
 * another), or built and signed from the wallet's native SegWit coins (BIP 143).
 *
 * Litecoin's MimbleWimble (MWEB) transactions aren't read: the wallet neither sends nor receives them.
 */
public final class ElectrumTx {

    private static final int VERSION = 2;
    private static final long SEQUENCE = 0xfffffffeL; // final, and lets a lock time apply
    private static final int SIGHASH_ALL = 1;

    @Value
    public static class Input {
        String prevTxid;
        int prevVout;
        long sequence;
    }

    @Value
    public static class Output {
        long amount;
        byte[] script;
    }

    @Getter
    private final String txid;
    @Getter
    private final String hex;
    @Getter
    private final List<Input> inputs;
    @Getter
    private final List<Output> outputs;

    private ElectrumTx(String txid, String hex, List<Input> inputs, List<Output> outputs) {
        this.txid = txid;
        this.hex = hex;
        this.inputs = Collections.unmodifiableList(inputs);
        this.outputs = Collections.unmodifiableList(outputs);
    }

    /**
     * Reads a raw transaction.
     *
     * @throws IllegalArgumentException if it isn't a transaction this wallet can read
     */
    public static ElectrumTx parse(String hex) {
        byte[] raw = Utils.HEX.decode(hex);
        Reader in = new Reader(raw);
        ByteArrayOutputStream stripped = new ByteArrayOutputStream(); // the serialization without witnesses, which the id is the hash of
        stripped.write(raw, 0, 4);
        in.skip(4);
        boolean segwit = false;
        if (in.peek() == 0) {
            in.skip(1);
            int flag = in.readByte();
            if (flag != 1) throw new IllegalArgumentException("unsupported transaction flag " + flag + " (MWEB?)");
            segwit = true;
        }
        int start = in.pos;
        long inputCount = in.readCompactSize();
        List<Input> inputs = new ArrayList<>();
        for (long i = 0; i < inputCount; i++) {
            String prevTxid = Utils.HEX.encode(Utils.reverseBytes(in.readBytes(32)));
            int vout = (int) in.readUint32();
            in.readBytes((int) in.readCompactSize());
            inputs.add(new Input(prevTxid, vout, in.readUint32()));
        }
        long outputCount = in.readCompactSize();
        List<Output> outputs = new ArrayList<>();
        for (long i = 0; i < outputCount; i++) {
            long amount = in.readUint64();
            outputs.add(new Output(amount, in.readBytes((int) in.readCompactSize())));
        }
        stripped.write(raw, start, in.pos - start);
        if (segwit) {
            for (long i = 0; i < inputCount; i++) {
                long items = in.readCompactSize();
                for (long j = 0; j < items; j++) in.readBytes((int) in.readCompactSize());
            }
        }
        stripped.write(raw, in.pos, 4);
        in.skip(4);
        if (in.pos != raw.length) throw new IllegalArgumentException("extra bytes after the transaction");
        String txid = Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hashTwice(stripped.toByteArray())));
        return new ElectrumTx(txid, hex, inputs, outputs);
    }

    /**
     * A coin of the wallet to spend: where it is, how much it holds, and its key.
     */
    @Value
    public static class Coin {
        String txid;
        int vout;
        long amount;
        ECKey key;
    }

    /**
     * Builds and signs a transaction spending the wallet's native SegWit coins.
     */
    public static ElectrumTx sign(List<Coin> coins, List<Output> outputs) {
        if (coins.isEmpty() || outputs.isEmpty()) throw new IllegalArgumentException("a transaction needs inputs and outputs");
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (Coin coin : coins) {
            prevouts.write(outpoint(coin), 0, 36);
            writeUint32(sequences, SEQUENCE);
        }
        ByteArrayOutputStream outputBytes = new ByteArrayOutputStream();
        for (Output output : outputs) writeOutput(outputBytes, output);
        byte[] hashPrevouts = Sha256Hash.hashTwice(prevouts.toByteArray());
        byte[] hashSequence = Sha256Hash.hashTwice(sequences.toByteArray());
        byte[] hashOutputs = Sha256Hash.hashTwice(outputBytes.toByteArray());

        List<byte[][]> witnesses = new ArrayList<>();
        for (Coin coin : coins) {
            byte[] pubKey = coin.getKey().getPubKey();
            byte[] scriptCode = concat(new byte[]{0x19, 0x76, (byte) 0xa9, 0x14}, Utils.sha256hash160(pubKey), new byte[]{(byte) 0x88, (byte) 0xac});
            ByteArrayOutputStream preimage = new ByteArrayOutputStream();
            writeUint32(preimage, VERSION);
            preimage.write(hashPrevouts, 0, 32);
            preimage.write(hashSequence, 0, 32);
            preimage.write(outpoint(coin), 0, 36);
            preimage.write(scriptCode, 0, scriptCode.length);
            writeUint64(preimage, coin.getAmount());
            writeUint32(preimage, SEQUENCE);
            preimage.write(hashOutputs, 0, 32);
            writeUint32(preimage, 0); // lock time
            writeUint32(preimage, SIGHASH_ALL);
            ECKey.ECDSASignature signature = coin.getKey().sign(Sha256Hash.wrap(Sha256Hash.hashTwice(preimage.toByteArray()))).toCanonicalised();
            witnesses.add(new byte[][]{concat(signature.encodeToDER(), new byte[]{SIGHASH_ALL}), pubKey});
        }

        ByteArrayOutputStream tx = new ByteArrayOutputStream();
        writeUint32(tx, VERSION);
        tx.write(0); // SegWit marker and flag
        tx.write(1);
        writeCompactSize(tx, coins.size());
        for (Coin coin : coins) {
            tx.write(outpoint(coin), 0, 36);
            writeCompactSize(tx, 0); // empty input script
            writeUint32(tx, SEQUENCE);
        }
        writeCompactSize(tx, outputs.size());
        byte[] out = outputBytes.toByteArray();
        tx.write(out, 0, out.length);
        for (byte[][] witness : witnesses) {
            writeCompactSize(tx, witness.length);
            for (byte[] item : witness) {
                writeCompactSize(tx, item.length);
                tx.write(item, 0, item.length);
            }
        }
        writeUint32(tx, 0); // lock time
        return parse(Utils.HEX.encode(tx.toByteArray()));
    }

    /**
     * The virtual size of a transaction spending {@code inputs} native SegWit coins to outputs
     * with these scripts, for its fee: signatures are counted at their largest.
     */
    public static long estimateVsize(int inputs, List<byte[]> outputScripts) {
        long base = 4 + compactSizeLength(inputs) + inputs * (36L + 1 + 4) + compactSizeLength(outputScripts.size()) + 4;
        for (byte[] script : outputScripts) base += 8 + compactSizeLength(script.length) + script.length;
        long witness = 2 + inputs * (1L + 1 + 73 + 1 + 33); // marker, flag; per input: item count, signature, public key
        return base + (witness + 3) / 4;
    }

    private static byte[] outpoint(Coin coin) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] txid = Utils.reverseBytes(Utils.HEX.decode(coin.getTxid()));
        out.write(txid, 0, 32);
        writeUint32(out, coin.getVout());
        return out.toByteArray();
    }

    private static void writeOutput(ByteArrayOutputStream out, Output output) {
        writeUint64(out, output.getAmount());
        writeCompactSize(out, output.getScript().length);
        out.write(output.getScript(), 0, output.getScript().length);
    }

    private static int compactSizeLength(long value) {
        return value < 0xfd ? 1 : value <= 0xffff ? 3 : value <= 0xffffffffL ? 5 : 9;
    }

    private static void writeCompactSize(ByteArrayOutputStream out, long value) {
        if (value < 0xfd) {
            out.write((int) value);
        } else if (value <= 0xffff) {
            out.write(0xfd);
            out.write((int) value);
            out.write((int) (value >> 8));
        } else {
            out.write(0xfe);
            writeUint32(out, value);
        }
    }

    private static void writeUint32(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 4; i++) out.write((int) (value >> (8 * i)));
    }

    private static void writeUint64(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 8; i++) out.write((int) (value >> (8 * i)));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    private static final class Reader {
        private final byte[] bytes;
        private int pos;

        Reader(byte[] bytes) {
            this.bytes = bytes;
        }

        int peek() {
            check(1);
            return bytes[pos] & 0xff;
        }

        void skip(int count) {
            check(count);
            pos += count;
        }

        int readByte() {
            check(1);
            return bytes[pos++] & 0xff;
        }

        byte[] readBytes(int count) {
            check(count);
            byte[] out = Arrays.copyOfRange(bytes, pos, pos + count);
            pos += count;
            return out;
        }

        long readUint32() {
            check(4);
            long value = Utils.readUint32(bytes, pos);
            pos += 4;
            return value;
        }

        long readUint64() {
            check(8);
            long value = Utils.readInt64(bytes, pos);
            pos += 8;
            return value;
        }

        long readCompactSize() {
            int first = readByte();
            if (first < 0xfd) return first;
            if (first == 0xfd) return readByte() | ((long) readByte() << 8);
            if (first == 0xfe) return readUint32();
            return readUint64();
        }

        private void check(int count) {
            if (count < 0 || pos + count > bytes.length) throw new IllegalArgumentException("the transaction ends too early");
        }
    }
}
