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

import haveno.core.swap.SwapOutput;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Value;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.SignatureDecodeException;
import org.bitcoinj.core.Utils;

/**
 * A payout of the Bitcoin or Litecoin deposit escrow: every escrow output it spends, to the given
 * outputs in the given order, the rest going to the network fee. Each party builds the same
 * payout from the trade's data and signs every input with its escrow key; any two parties'
 * signatures complete it (BIP 143, SegWit version 2 transactions, no lock time).
 */
public final class SwapEscrowPayout {

    private static final int SIGHASH_ALL = 1;
    private static final int TX_VERSION = 2;
    private static final long SEQUENCE_FINAL = 0xffffffffL;

    /**
     * One output of the payout: its output script and amount in the coin's smallest units.
     */
    @Value
    public static class Output {
        byte[] scriptPubKey;
        long amount;
    }

    private final SwapEscrow escrow;
    private final List<SwapOutput> inputs;
    private final List<Output> outputs;

    public SwapEscrowPayout(SwapEscrow escrow, List<SwapOutput> inputs, List<Output> outputs) {
        if (inputs.isEmpty()) throw new IllegalArgumentException("A payout spends at least one escrow output");
        if (outputs.isEmpty()) throw new IllegalArgumentException("A payout has at least one output");
        long in = 0;
        long out = 0;
        for (SwapOutput input : inputs) {
            if (!Utils.HEX.encode(escrow.getScriptPubKey()).equals(input.getScriptPubKey())) {
                throw new IllegalArgumentException("Input " + input.getTxid() + ":" + input.getVout() + " does not pay the escrow");
            }
            in += input.getSatoshis();
        }
        for (Output output : outputs) {
            if (output.getAmount() <= 0) throw new IllegalArgumentException("Payout outputs must be positive");
            out += output.getAmount();
        }
        if (out >= in) throw new IllegalArgumentException("The outputs (" + out + ") leave no network fee from the escrow (" + in + ")");
        this.escrow = escrow;
        this.inputs = Collections.unmodifiableList(new ArrayList<>(inputs));
        this.outputs = Collections.unmodifiableList(new ArrayList<>(outputs));
    }

    public long getFee() {
        long fee = 0;
        for (SwapOutput input : inputs) fee += input.getSatoshis();
        for (Output output : outputs) fee -= output.getAmount();
        return fee;
    }

    /**
     * This party's signatures, one per input in order, with its escrow key.
     */
    public List<byte[]> sign(ECKey key) {
        if (!escrow.hasKey(key.getPubKey())) throw new IllegalArgumentException("Not one of the escrow's keys");
        List<byte[]> signatures = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            ECKey.ECDSASignature signature = key.sign(Sha256Hash.wrap(hash(i))).toCanonicalised();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] der = signature.encodeToDER();
            out.write(der, 0, der.length);
            out.write(SIGHASH_ALL);
            signatures.add(out.toByteArray());
        }
        return signatures;
    }

    /**
     * Returns true if the signatures, one per input, are the given escrow key's valid signatures
     * of this very payout, as a party checks another's before relying on them.
     */
    public boolean verify(byte[] pubKey, List<byte[]> signatures) {
        if (!escrow.hasKey(pubKey) || signatures.size() != inputs.size()) return false;
        ECKey key = ECKey.fromPublicOnly(pubKey);
        for (int i = 0; i < inputs.size(); i++) {
            byte[] signature = signatures.get(i);
            if (signature.length < 9 || (signature[signature.length - 1] & 0xff) != SIGHASH_ALL) return false;
            try {
                ECKey.ECDSASignature ecdsa = ECKey.ECDSASignature.decodeFromDER(Arrays.copyOf(signature, signature.length - 1));
                if (!ecdsa.isCanonical() || !key.verify(Sha256Hash.wrap(hash(i)), ecdsa)) return false;
            } catch (SignatureDecodeException | RuntimeException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * The signed payout as raw hex, from two different parties' signatures, each checked first.
     *
     * @param signatures each party's public key and its signatures, one per input
     * @throws IllegalArgumentException if there are not two valid sets from two escrow keys
     */
    public String complete(Map<byte[], List<byte[]>> signatures) {
        Map<Integer, List<byte[]>> byIndex = new LinkedHashMap<>();
        for (Map.Entry<byte[], List<byte[]>> entry : signatures.entrySet()) {
            int index = escrow.indexOf(entry.getKey());
            if (index < 0) throw new IllegalArgumentException("Not one of the escrow's keys");
            if (!verify(entry.getKey(), entry.getValue())) throw new IllegalArgumentException("Invalid signatures from key " + Utils.HEX.encode(entry.getKey()));
            byIndex.put(index, entry.getValue());
        }
        if (byIndex.size() != 2) throw new IllegalArgumentException("A payout needs the signatures of exactly two of the escrow's keys");
        List<Integer> order = new ArrayList<>(byIndex.keySet());
        Collections.sort(order); // CHECKMULTISIG reads signatures in the keys' order

        ByteArrayOutputStream tx = new ByteArrayOutputStream();
        writeUint32(tx, TX_VERSION);
        tx.write(0); // SegWit marker and flag
        tx.write(1);
        writeCompactSize(tx, inputs.size());
        for (SwapOutput input : inputs) {
            writeRaw(tx, outpoint(input));
            writeCompactSize(tx, 0);
            writeUint32(tx, SEQUENCE_FINAL);
        }
        writeRaw(tx, serializedOutputs());
        for (int i = 0; i < inputs.size(); i++) {
            writeCompactSize(tx, 4);
            writeCompactSize(tx, 0); // the dummy element CHECKMULTISIG pops
            for (int index : order) writeBytes(tx, byIndex.get(index).get(i));
            writeBytes(tx, escrow.getScript());
        }
        writeUint32(tx, 0); // no lock time
        return Utils.HEX.encode(tx.toByteArray());
    }

    // BIP 143 signature hash of input i
    private byte[] hash(int i) {
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (SwapOutput input : inputs) {
            writeRaw(prevouts, outpoint(input));
            writeUint32(sequences, SEQUENCE_FINAL);
        }
        ByteArrayOutputStream outs = new ByteArrayOutputStream();
        for (Output output : outputs) writeOutput(outs, output);
        SwapOutput input = inputs.get(i);
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        writeUint32(preimage, TX_VERSION);
        writeRaw(preimage, SwapSecret.doubleSha256(prevouts.toByteArray()));
        writeRaw(preimage, SwapSecret.doubleSha256(sequences.toByteArray()));
        writeRaw(preimage, outpoint(input));
        writeBytes(preimage, escrow.getScript());
        writeUint64(preimage, input.getSatoshis());
        writeUint32(preimage, SEQUENCE_FINAL);
        writeRaw(preimage, SwapSecret.doubleSha256(outs.toByteArray()));
        writeUint32(preimage, 0);
        writeUint32(preimage, SIGHASH_ALL);
        return SwapSecret.doubleSha256(preimage.toByteArray());
    }

    private byte[] serializedOutputs() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeCompactSize(out, outputs.size());
        for (Output output : outputs) writeOutput(out, output);
        return out.toByteArray();
    }

    private static void writeOutput(ByteArrayOutputStream out, Output output) {
        writeUint64(out, output.getAmount());
        writeBytes(out, output.getScriptPubKey());
    }

    private static byte[] outpoint(SwapOutput input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeRaw(out, Utils.reverseBytes(Utils.HEX.decode(input.getTxid())));
        writeUint32(out, input.getVout());
        return out.toByteArray();
    }

    private static void writeRaw(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        writeCompactSize(out, bytes.length);
        writeRaw(out, bytes);
    }

    private static void writeUint32(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 4; i++) out.write((int) (value >> (8 * i)) & 0xff);
    }

    private static void writeUint64(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 8; i++) out.write((int) (value >> (8 * i)) & 0xff);
    }

    private static void writeCompactSize(ByteArrayOutputStream out, long size) {
        if (size < 0xfd) {
            out.write((int) size);
        } else {
            out.write(0xfd);
            out.write((int) size & 0xff);
            out.write((int) (size >> 8) & 0xff);
        }
    }
}
