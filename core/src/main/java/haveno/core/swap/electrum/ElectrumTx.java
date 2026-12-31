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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
        byte[] scriptSig; // empty for SegWit inputs
        long sequence;
        List<byte[]> witness; // empty until signed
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
    private final long version;
    @Getter
    private final List<Input> inputs;
    @Getter
    private final List<Output> outputs;
    @Getter
    private final long lockTime;

    private ElectrumTx(String txid, String hex, long version, List<Input> inputs, List<Output> outputs, long lockTime) {
        this.txid = txid;
        this.hex = hex;
        this.version = version;
        this.inputs = Collections.unmodifiableList(inputs);
        this.outputs = Collections.unmodifiableList(outputs);
        this.lockTime = lockTime;
    }

    /**
     * Reads a raw transaction, signed or not.
     *
     * @throws IllegalArgumentException if it isn't a transaction this wallet can read
     */
    public static ElectrumTx parse(String hex) {
        byte[] raw = Utils.HEX.decode(hex);
        // a transaction without inputs (as createrawtransaction makes before funding) starts like the SegWit marker, so
        // like Bitcoin Core, read it as SegWit first and, if that fails, without witnesses
        if (raw.length > 5 && raw[4] == 0 && raw[5] == 1) {
            try {
                return parse(raw, true);
            } catch (IllegalArgumentException e) {
                return parse(raw, false);
            }
        }
        if (raw.length > 5 && raw[4] == 0 && raw[5] != 0) {
            try {
                return parse(raw, false); // no inputs and several outputs
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("unsupported transaction flag " + (raw[5] & 0xff) + " (MWEB?)");
            }
        }
        return parse(raw, false);
    }

    private static ElectrumTx parse(byte[] raw, boolean segwit) {
        Reader in = new Reader(raw);
        long version = in.readUint32();
        if (segwit) in.skip(2);
        long inputCount = in.readCompactSize();
        List<String> prevTxids = new ArrayList<>();
        List<Integer> prevVouts = new ArrayList<>();
        List<byte[]> scriptSigs = new ArrayList<>();
        List<Long> sequences = new ArrayList<>();
        for (long i = 0; i < inputCount; i++) {
            prevTxids.add(Utils.HEX.encode(Utils.reverseBytes(in.readBytes(32))));
            prevVouts.add((int) in.readUint32());
            scriptSigs.add(in.readBytes((int) in.readCompactSize()));
            sequences.add(in.readUint32());
        }
        long outputCount = in.readCompactSize();
        List<Output> outputs = new ArrayList<>();
        for (long i = 0; i < outputCount; i++) {
            long amount = in.readUint64();
            outputs.add(new Output(amount, in.readBytes((int) in.readCompactSize())));
        }
        List<List<byte[]>> witnesses = new ArrayList<>();
        for (long i = 0; i < inputCount; i++) {
            List<byte[]> items = new ArrayList<>();
            if (segwit) {
                long count = in.readCompactSize();
                for (long j = 0; j < count; j++) items.add(in.readBytes((int) in.readCompactSize()));
            }
            witnesses.add(items);
        }
        long lockTime = in.readUint32();
        if (in.pos != raw.length) throw new IllegalArgumentException("extra bytes after the transaction");
        List<Input> inputs = new ArrayList<>();
        for (int i = 0; i < inputCount; i++) inputs.add(new Input(prevTxids.get(i), prevVouts.get(i), scriptSigs.get(i), sequences.get(i), witnesses.get(i)));
        return of(version, inputs, outputs, lockTime);
    }

    /**
     * A transaction from its parts: its id is the hash of the parts without witnesses, and its hex
     * has the witnesses if any input has one.
     */
    public static ElectrumTx of(long version, List<Input> inputs, List<Output> outputs, long lockTime) {
        boolean witness = inputs.stream().anyMatch(input -> !input.getWitness().isEmpty());
        byte[] stripped = serialize(version, inputs, outputs, lockTime, false);
        String txid = Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hashTwice(stripped)));
        String hex = Utils.HEX.encode(witness ? serialize(version, inputs, outputs, lockTime, true) : stripped);
        return new ElectrumTx(txid, hex, version, new ArrayList<>(inputs), new ArrayList<>(outputs), lockTime);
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
        List<Input> inputs = new ArrayList<>();
        Map<Integer, Coin> toSign = new HashMap<>();
        for (Coin coin : coins) {
            toSign.put(inputs.size(), coin);
            inputs.add(new Input(coin.getTxid(), coin.getVout(), new byte[0], SEQUENCE, List.of()));
        }
        return signInputs(of(VERSION, inputs, outputs, 0), toSign);
    }

    /**
     * Signs the given inputs of a transaction (BIP 143, SIGHASH_ALL), each a native SegWit coin of
     * the wallet, by index; the other inputs keep what they have.
     */
    public static ElectrumTx signInputs(ElectrumTx unsigned, Map<Integer, Coin> coins) {
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (Input input : unsigned.getInputs()) {
            byte[] outpoint = outpoint(input.getPrevTxid(), input.getPrevVout());
            prevouts.write(outpoint, 0, outpoint.length);
            writeUint32(sequences, input.getSequence());
        }
        ByteArrayOutputStream outputBytes = new ByteArrayOutputStream();
        for (Output output : unsigned.getOutputs()) writeOutput(outputBytes, output);
        byte[] hashPrevouts = Sha256Hash.hashTwice(prevouts.toByteArray());
        byte[] hashSequence = Sha256Hash.hashTwice(sequences.toByteArray());
        byte[] hashOutputs = Sha256Hash.hashTwice(outputBytes.toByteArray());

        List<Input> signed = new ArrayList<>();
        for (int i = 0; i < unsigned.getInputs().size(); i++) {
            Input input = unsigned.getInputs().get(i);
            Coin coin = coins.get(i);
            if (coin == null) {
                signed.add(input);
                continue;
            }
            byte[] pubKey = coin.getKey().getPubKey();
            byte[] scriptCode = concat(new byte[]{0x19, 0x76, (byte) 0xa9, 0x14}, Utils.sha256hash160(pubKey), new byte[]{(byte) 0x88, (byte) 0xac});
            ByteArrayOutputStream preimage = new ByteArrayOutputStream();
            writeUint32(preimage, unsigned.getVersion());
            preimage.write(hashPrevouts, 0, 32);
            preimage.write(hashSequence, 0, 32);
            byte[] outpoint = outpoint(input.getPrevTxid(), input.getPrevVout());
            preimage.write(outpoint, 0, outpoint.length);
            preimage.write(scriptCode, 0, scriptCode.length);
            writeUint64(preimage, coin.getAmount());
            writeUint32(preimage, input.getSequence());
            preimage.write(hashOutputs, 0, 32);
            writeUint32(preimage, unsigned.getLockTime());
            writeUint32(preimage, SIGHASH_ALL);
            ECKey.ECDSASignature signature = coin.getKey().sign(Sha256Hash.wrap(Sha256Hash.hashTwice(preimage.toByteArray()))).toCanonicalised();
            signed.add(new Input(input.getPrevTxid(), input.getPrevVout(), new byte[0], input.getSequence(),
                    List.of(concat(signature.encodeToDER(), new byte[]{SIGHASH_ALL}), pubKey)));
        }
        return of(unsigned.getVersion(), signed, unsigned.getOutputs(), unsigned.getLockTime());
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

    /**
     * This transaction's virtual size as it is now (unsigned inputs count as empty).
     */
    public long getVsize() {
        byte[] full = Utils.HEX.decode(hex);
        byte[] stripped = serialize(version, inputs, outputs, lockTime, false);
        return (stripped.length * 3L + full.length + 3) / 4;
    }

    private static byte[] serialize(long version, List<Input> inputs, List<Output> outputs, long lockTime, boolean withWitness) {
        ByteArrayOutputStream tx = new ByteArrayOutputStream();
        writeUint32(tx, version);
        if (withWitness) {
            tx.write(0); // SegWit marker and flag
            tx.write(1);
        }
        writeCompactSize(tx, inputs.size());
        for (Input input : inputs) {
            byte[] outpoint = outpoint(input.getPrevTxid(), input.getPrevVout());
            tx.write(outpoint, 0, outpoint.length);
            writeCompactSize(tx, input.getScriptSig().length);
            tx.write(input.getScriptSig(), 0, input.getScriptSig().length);
            writeUint32(tx, input.getSequence());
        }
        writeCompactSize(tx, outputs.size());
        for (Output output : outputs) writeOutput(tx, output);
        if (withWitness) {
            for (Input input : inputs) {
                writeCompactSize(tx, input.getWitness().size());
                for (byte[] item : input.getWitness()) {
                    writeCompactSize(tx, item.length);
                    tx.write(item, 0, item.length);
                }
            }
        }
        writeUint32(tx, lockTime);
        return tx.toByteArray();
    }

    private static byte[] outpoint(String txid, int vout) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] hash = Utils.reverseBytes(Utils.HEX.decode(txid));
        out.write(hash, 0, 32);
        writeUint32(out, vout);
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
