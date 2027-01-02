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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.Getter;
import lombok.Value;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;
import org.bouncycastle.crypto.digests.Blake2bDigest;

/**
 * ExchangeZ: a transaction for the wallet ExchangeZ holds itself: read from a server's raw
 * transaction (its id computed here, so a server can't pass off one transaction as another), or
 * built and signed from the wallet's coins: native SegWit coins on Bitcoin and Litecoin (BIP 143),
 * and on BitcoinZ transparent (t1) coins in a Zcash version 4 transaction (ZIP 243).
 *
 * BitcoinZ transactions are read in every version BitcoinZ has had (1 to 4), shielded parts
 * included, so their ids come out right; only their transparent inputs and outputs are kept.
 *
 * Litecoin's MimbleWimble (MWEB) transactions aren't read: the wallet neither sends nor receives them.
 */
public final class ElectrumTx {

    private static final int VERSION = 2;
    private static final long SEQUENCE = 0xfffffffeL; // final, and lets a lock time apply
    private static final int SIGHASH_ALL = 1;
    // Zcash version 4: the overwintered flag and version 4, with the Sapling version group
    private static final long ZCASH_V4_HEADER = 0x80000004L;
    private static final long ZCASH_SAPLING_VERSION_GROUP_ID = 0x892F2085L;
    private static final long ZCASH_SEQUENCE = 0xffffffffL;
    // sizes of the shielded parts of a Zcash transaction, skipped when reading
    private static final int SAPLING_SPEND_SIZE = 384;
    private static final int SAPLING_OUTPUT_SIZE = 948;
    private static final int JOINSPLIT_SIZE_PHGR = 1802; // versions 2 and 3
    private static final int JOINSPLIT_SIZE_GROTH = 1698; // version 4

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
    // a BitcoinZ (Zcash format) transaction
    @Getter
    private final boolean zcash;
    @Getter
    private final long expiryHeight;
    // a BitcoinZ transaction's shielded parts (Sapling spends and outputs, JoinSplits), which this class doesn't keep
    @Getter
    private final int shieldedParts;

    private ElectrumTx(String txid, String hex, long version, List<Input> inputs, List<Output> outputs, long lockTime) {
        this(txid, hex, version, inputs, outputs, lockTime, false, 0, 0);
    }

    private ElectrumTx(String txid, String hex, long version, List<Input> inputs, List<Output> outputs, long lockTime, boolean zcash, long expiryHeight,
                       int shieldedParts) {
        this.txid = txid;
        this.hex = hex;
        this.version = version;
        this.inputs = Collections.unmodifiableList(inputs);
        this.outputs = Collections.unmodifiableList(outputs);
        this.lockTime = lockTime;
        this.zcash = zcash;
        this.expiryHeight = expiryHeight;
        this.shieldedParts = shieldedParts;
    }

    /**
     * Reads a raw transaction of the given chain: BitcoinZ's in the Zcash format, the others' as
     * Bitcoin's.
     */
    public static ElectrumTx parse(String hex, boolean zcash) {
        return zcash ? parseZcash(hex) : parse(hex);
    }

    /**
     * Reads a raw BitcoinZ transaction, signed or not, of any version: its id is the hash of all of
     * it, shielded parts included.
     *
     * @throws IllegalArgumentException if it isn't a transaction this wallet can read
     */
    public static ElectrumTx parseZcash(String hex) {
        byte[] raw = Utils.HEX.decode(hex);
        Reader in = new Reader(raw);
        long header = in.readUint32();
        boolean overwintered = (header & 0x80000000L) != 0;
        long version = header & 0x7fffffffL;
        if (overwintered) {
            long group = in.readUint32();
            if (!(version == 3 && group == 0x03C48270L) && !(version == 4 && group == ZCASH_SAPLING_VERSION_GROUP_ID)) {
                throw new IllegalArgumentException("unsupported Zcash transaction version " + version);
            }
        } else if (version < 1 || version > 2) {
            throw new IllegalArgumentException("unsupported Zcash transaction version " + version);
        }
        long inputCount = in.readCompactSize();
        List<Input> inputs = new ArrayList<>();
        for (long i = 0; i < inputCount; i++) {
            String prevTxid = Utils.HEX.encode(Utils.reverseBytes(in.readBytes(32)));
            int prevVout = (int) in.readUint32();
            byte[] scriptSig = in.readBytes((int) in.readCompactSize());
            inputs.add(new Input(prevTxid, prevVout, scriptSig, in.readUint32(), List.of()));
        }
        long outputCount = in.readCompactSize();
        List<Output> outputs = new ArrayList<>();
        for (long i = 0; i < outputCount; i++) {
            long amount = in.readUint64();
            outputs.add(new Output(amount, in.readBytes((int) in.readCompactSize())));
        }
        long lockTime = in.readUint32();
        long expiryHeight = overwintered ? in.readUint32() : 0;
        long shielded = 0;
        long joinSplits = 0;
        if (version >= 4) {
            in.skip(8); // value balance
            long spends = in.readCompactSize();
            in.skip(checkedSize(spends, SAPLING_SPEND_SIZE));
            long saplingOutputs = in.readCompactSize();
            in.skip(checkedSize(saplingOutputs, SAPLING_OUTPUT_SIZE));
            shielded = spends + saplingOutputs;
        }
        if (version >= 2) {
            joinSplits = in.readCompactSize();
            in.skip(checkedSize(joinSplits, version >= 4 ? JOINSPLIT_SIZE_GROTH : JOINSPLIT_SIZE_PHGR));
            if (joinSplits > 0) in.skip(32 + 64); // public key and signature
        }
        if (version >= 4 && shielded > 0) in.skip(64); // binding signature
        if (in.pos != raw.length) throw new IllegalArgumentException("extra bytes after the transaction");
        String txid = Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hashTwice(raw)));
        return new ElectrumTx(txid, hex.toLowerCase(Locale.ROOT), version, inputs, outputs, lockTime, true, expiryHeight, (int) (shielded + joinSplits));
    }

    private static int checkedSize(long count, int size) {
        if (count < 0 || count > 100_000) throw new IllegalArgumentException("too many shielded parts");
        return (int) count * size;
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
     * A BitcoinZ transaction from its transparent parts: Zcash version 4 without shielded parts.
     */
    public static ElectrumTx ofZcash(List<Input> inputs, List<Output> outputs, long lockTime, long expiryHeight) {
        byte[] raw = serializeZcash(inputs, outputs, lockTime, expiryHeight);
        String txid = Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hashTwice(raw)));
        return new ElectrumTx(txid, Utils.HEX.encode(raw), 4, new ArrayList<>(inputs), new ArrayList<>(outputs), lockTime, true, expiryHeight, 0);
    }

    /**
     * Builds and signs a BitcoinZ transaction spending the wallet's transparent (t1) coins, without
     * an expiry height.
     *
     * @param branchId the consensus branch id of the next block, which the signatures commit to
     */
    public static ElectrumTx signZcash(List<Coin> coins, List<Output> outputs, long branchId) {
        if (coins.isEmpty() || outputs.isEmpty()) throw new IllegalArgumentException("a transaction needs inputs and outputs");
        List<Input> inputs = new ArrayList<>();
        Map<Integer, Coin> toSign = new HashMap<>();
        for (Coin coin : coins) {
            toSign.put(inputs.size(), coin);
            inputs.add(new Input(coin.getTxid(), coin.getVout(), new byte[0], ZCASH_SEQUENCE, List.of()));
        }
        return signZcashInputs(ofZcash(inputs, outputs, 0, 0), toSign, branchId);
    }

    /**
     * Signs the given inputs of a BitcoinZ transaction (ZIP 243, SIGHASH_ALL), each a transparent
     * pay-to-public-key-hash coin of the wallet, by index; the other inputs keep what they have.
     */
    public static ElectrumTx signZcashInputs(ElectrumTx unsigned, Map<Integer, Coin> coins, long branchId) {
        List<Input> signed = new ArrayList<>();
        for (int i = 0; i < unsigned.getInputs().size(); i++) {
            Input input = unsigned.getInputs().get(i);
            Coin coin = coins.get(i);
            if (coin == null) {
                signed.add(input);
                continue;
            }
            byte[] pubKey = coin.getKey().getPubKey();
            byte[] scriptCode = concat(new byte[]{0x76, (byte) 0xa9, 0x14}, Utils.sha256hash160(pubKey), new byte[]{(byte) 0x88, (byte) 0xac});
            byte[] sig = signZcashInput(unsigned, i, scriptCode, coin.getAmount(), coin.getKey(), branchId);
            byte[] scriptSig = concat(new byte[]{(byte) sig.length}, sig, new byte[]{(byte) pubKey.length}, pubKey);
            signed.add(new Input(input.getPrevTxid(), input.getPrevVout(), scriptSig, input.getSequence(), List.of()));
        }
        return unsigned.withInputs(signed);
    }

    /**
     * A signature of one input of a BitcoinZ transaction (ZIP 243, SIGHASH_ALL), with its hash type
     * byte, as an input script pushes it.
     *
     * @param scriptCode the script the input spends: the output script, or the redeem script of a
     *                   pay-to-script-hash output
     */
    public static byte[] signZcashInput(ElectrumTx tx, int index, byte[] scriptCode, long amount, ECKey key, long branchId) {
        byte[] hash = zcashSighash(tx, index, scriptCode, amount, branchId, SIGHASH_ALL);
        ECKey.ECDSASignature signature = key.sign(Sha256Hash.wrap(hash)).toCanonicalised();
        return concat(signature.encodeToDER(), new byte[]{SIGHASH_ALL});
    }

    /**
     * The hash a signature of one input of a BitcoinZ transaction signs (ZIP 243), for
     * SIGHASH_ALL, the only hash type ExchangeZ makes or accepts.
     *
     * @throws IllegalArgumentException for another hash type, or a transaction with shielded parts
     */
    public static byte[] zcashSighash(ElectrumTx tx, int index, byte[] scriptCode, long amount, long branchId, int hashType) {
        if (!tx.isZcash()) throw new IllegalArgumentException("not a BitcoinZ transaction");
        if (hashType != SIGHASH_ALL) throw new IllegalArgumentException("only SIGHASH_ALL is supported");
        if (tx.getShieldedParts() > 0) throw new IllegalArgumentException("transactions with shielded parts aren't signed here");
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (Input input : tx.getInputs()) {
            byte[] outpoint = outpoint(input.getPrevTxid(), input.getPrevVout());
            prevouts.write(outpoint, 0, outpoint.length);
            writeUint32(sequences, input.getSequence());
        }
        ByteArrayOutputStream outputBytes = new ByteArrayOutputStream();
        for (Output output : tx.getOutputs()) writeOutput(outputBytes, output);
        byte[] personalization = new byte[16];
        System.arraycopy("ZcashSigHash".getBytes(StandardCharsets.US_ASCII), 0, personalization, 0, 12);
        for (int i = 0; i < 4; i++) personalization[12 + i] = (byte) (branchId >> (8 * i));
        Input input = tx.getInputs().get(index);
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        writeUint32(preimage, ZCASH_V4_HEADER);
        writeUint32(preimage, ZCASH_SAPLING_VERSION_GROUP_ID);
        preimage.write(blake2b("ZcashPrevoutHash", prevouts.toByteArray()), 0, 32);
        preimage.write(blake2b("ZcashSequencHash", sequences.toByteArray()), 0, 32);
        preimage.write(blake2b("ZcashOutputsHash", outputBytes.toByteArray()), 0, 32);
        preimage.write(new byte[32], 0, 32); // no JoinSplits
        preimage.write(new byte[32], 0, 32); // no shielded spends
        preimage.write(new byte[32], 0, 32); // no shielded outputs
        writeUint32(preimage, tx.getLockTime());
        writeUint32(preimage, tx.getExpiryHeight());
        writeUint64(preimage, 0); // value balance
        writeUint32(preimage, hashType);
        byte[] outpoint = outpoint(input.getPrevTxid(), input.getPrevVout());
        preimage.write(outpoint, 0, outpoint.length);
        writeCompactSize(preimage, scriptCode.length);
        preimage.write(scriptCode, 0, scriptCode.length);
        writeUint64(preimage, amount);
        writeUint32(preimage, input.getSequence());
        return blake2b(personalization, preimage.toByteArray());
    }

    /**
     * This BitcoinZ transaction with other inputs (the same outpoints with other input scripts,
     * once signed), keeping everything else.
     */
    public ElectrumTx withInputs(List<Input> inputs) {
        if (!zcash) throw new IllegalArgumentException("not a BitcoinZ transaction");
        if (shieldedParts > 0) throw new IllegalArgumentException("transactions with shielded parts aren't changed here");
        return ofZcash(inputs, outputs, lockTime, expiryHeight);
    }

    /**
     * The size of a BitcoinZ transaction spending {@code inputs} transparent coins to outputs with
     * these scripts, for its fee: signatures are counted at their largest.
     */
    public static long estimateZcashSize(int inputs, List<byte[]> outputScripts) {
        long size = 4 + 4 + compactSizeLength(inputs) + inputs * (36L + 1 + 1 + 73 + 1 + 33 + 4) + compactSizeLength(outputScripts.size());
        for (byte[] script : outputScripts) size += 8 + compactSizeLength(script.length) + script.length;
        return size + 4 + 4 + 8 + 1 + 1 + 1; // lock time, expiry height, value balance, no shielded spends, outputs or JoinSplits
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
        if (zcash) return full.length;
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

    private static byte[] serializeZcash(List<Input> inputs, List<Output> outputs, long lockTime, long expiryHeight) {
        ByteArrayOutputStream tx = new ByteArrayOutputStream();
        writeUint32(tx, ZCASH_V4_HEADER);
        writeUint32(tx, ZCASH_SAPLING_VERSION_GROUP_ID);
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
        writeUint32(tx, lockTime);
        writeUint32(tx, expiryHeight);
        writeUint64(tx, 0); // value balance
        tx.write(0); // no shielded spends
        tx.write(0); // no shielded outputs
        tx.write(0); // no JoinSplits
        return tx.toByteArray();
    }

    private static byte[] blake2b(String personalization, byte[] data) {
        return blake2b(personalization.getBytes(StandardCharsets.US_ASCII), data);
    }

    private static byte[] blake2b(byte[] personalization, byte[] data) {
        Blake2bDigest digest = new Blake2bDigest(null, 32, null, personalization);
        digest.update(data, 0, data.length);
        byte[] out = new byte[32];
        digest.doFinal(out, 0);
        return out;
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
