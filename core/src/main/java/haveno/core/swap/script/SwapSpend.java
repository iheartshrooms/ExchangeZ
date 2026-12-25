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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;
import org.bouncycastle.crypto.digests.Blake2bDigest;

/**
 * Builds and signs the transactions that spend a swap lock: the claim, which reveals the secret,
 * and the refund after the refund height. Node wallets cannot sign these, so the app signs them
 * with the trade's own keys. Each spends the one lock output to one address, less a network fee.
 *
 * BitcoinZ transactions are Zcash version 4 (Sapling format, transparent only) and are signed per
 * ZIP 243, whose hash commits to the chain's consensus branch id (the node's
 * getblockchaininfo "consensus.nextblock"). Bitcoin and Litecoin spends are SegWit, signed per
 * BIP 143.
 */
public final class SwapSpend {

    private static final int SIGHASH_ALL = 1;
    private static final long SEQUENCE_FINAL = 0xffffffffL;
    private static final long SEQUENCE_LOCKTIME = 0xfffffffeL; // lets nLockTime apply

    // Zcash version 4: the overwintered flag and version 4, with the Sapling version group
    private static final long ZCASH_V4_HEADER = 0x80000004L;
    private static final long ZCASH_SAPLING_VERSION_GROUP_ID = 0x892F2085L;

    private static final int BITCOIN_TX_VERSION = 2;

    private SwapSpend() {
    }

    /**
     * The claim: spends the lock with the claim key, revealing the secret, as a raw hex
     * transaction ready to broadcast.
     *
     * @param branchId the BitcoinZ consensus branch id of the next block; unused on other chains
     */
    public static String createClaim(SwapChain chain, SwapScript lock, String lockTxid, int lockVout, long lockAmount,
                                     byte[] payToScriptPubKey, long fee, ECKey claimKey, byte[] secret, long branchId) {
        if (!SwapSecret.matches(secret, lock.getSecretHash())) throw new IllegalArgumentException("The secret does not match the lock");
        if (!Arrays.equals(claimKey.getPubKey(), lock.getClaimPubKey())) throw new IllegalArgumentException("Not the lock's claim key");
        Unsigned tx = new Unsigned(chain, lockTxid, lockVout, lockAmount, SEQUENCE_FINAL, payToScriptPubKey, lockAmount - fee, 0, branchId);
        byte[] signature = tx.sign(lock.getScript(), claimKey);
        return tx.serialize(List.of(signature, secret, new byte[] {1}, lock.getScript()));
    }

    /**
     * The refund: spends the lock with the refund key once the chain reaches the refund height,
     * as a raw hex transaction. Nodes refuse it before then.
     *
     * @param branchId the BitcoinZ consensus branch id of the next block; unused on other chains
     */
    public static String createRefund(SwapChain chain, SwapScript lock, String lockTxid, int lockVout, long lockAmount,
                                      byte[] payToScriptPubKey, long fee, ECKey refundKey, long branchId) {
        if (!Arrays.equals(refundKey.getPubKey(), lock.getRefundPubKey())) throw new IllegalArgumentException("Not the lock's refund key");
        Unsigned tx = new Unsigned(chain, lockTxid, lockVout, lockAmount, SEQUENCE_LOCKTIME, payToScriptPubKey, lockAmount - fee,
                lock.getRefundHeight(), branchId);
        byte[] signature = tx.sign(lock.getScript(), refundKey);
        return tx.serialize(List.of(signature, new byte[0], lock.getScript()));
    }

    /**
     * The secret revealed by a claim of the given lock, from the claim input's items: its input
     * script's pushes on BitcoinZ, its witness on Bitcoin and Litecoin. Null if they hold no
     * secret matching the lock, as in a refund.
     */
    public static byte[] findSecret(SwapScript lock, List<byte[]> inputItems) {
        // our own claims are: signature, secret, true, lock script; but a claim made by other software can
        // order or add items differently and still be valid, so any item hashing to the lock's hash is the secret
        for (byte[] item : inputItems) {
            if (SwapSecret.matches(item, lock.getSecretHash())) return SwapSecret.copy(item);
        }
        return null;
    }

    // ------------------------------------ transaction building ------------------------------------

    // a transaction with one input and one output, before its input is signed
    private static final class Unsigned {
        private final SwapChain chain;
        private final byte[] prevTxid; // internal byte order
        private final int prevVout;
        private final long prevAmount;
        private final long sequence;
        private final byte[] outScript;
        private final long outAmount;
        private final long lockTime;
        private final long branchId;

        Unsigned(SwapChain chain, String txid, int vout, long prevAmount, long sequence, byte[] outScript, long outAmount, long lockTime,
                 long branchId) {
            if (outAmount <= 0) throw new IllegalArgumentException("The fee is more than the lock holds");
            this.chain = chain;
            this.prevTxid = Utils.reverseBytes(Utils.HEX.decode(txid));
            this.prevVout = vout;
            this.prevAmount = prevAmount;
            this.sequence = sequence;
            this.outScript = SwapSecret.copy(outScript);
            this.outAmount = outAmount;
            this.lockTime = lockTime;
            this.branchId = branchId;
        }

        byte[] sign(byte[] lockScript, ECKey key) {
            byte[] hash = chain.isSegwit() ? bip143Hash(lockScript) : zip243Hash(lockScript);
            ECKey.ECDSASignature signature = key.sign(Sha256Hash.wrap(hash)).toCanonicalised();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] der = signature.encodeToDER();
            out.write(der, 0, der.length);
            out.write(SIGHASH_ALL);
            return out.toByteArray();
        }

        private byte[] outpoint() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(prevTxid, 0, 32);
            writeUint32(out, prevVout);
            return out.toByteArray();
        }

        private byte[] output() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeUint64(out, outAmount);
            writeBytes(out, outScript);
            return out.toByteArray();
        }

        // BIP 143: the signature hash of a SegWit input
        private byte[] bip143Hash(byte[] lockScript) {
            ByteArrayOutputStream sequenceBytes = new ByteArrayOutputStream();
            writeUint32(sequenceBytes, sequence);
            ByteArrayOutputStream preimage = new ByteArrayOutputStream();
            writeUint32(preimage, BITCOIN_TX_VERSION);
            writeRaw(preimage, SwapSecret.doubleSha256(outpoint()));
            writeRaw(preimage, SwapSecret.doubleSha256(sequenceBytes.toByteArray()));
            writeRaw(preimage, outpoint());
            writeBytes(preimage, lockScript);
            writeUint64(preimage, prevAmount);
            writeUint32(preimage, sequence);
            writeRaw(preimage, SwapSecret.doubleSha256(output()));
            writeUint32(preimage, lockTime);
            writeUint32(preimage, SIGHASH_ALL);
            return SwapSecret.doubleSha256(preimage.toByteArray());
        }

        // ZIP 243: the signature hash of a transparent input of a Zcash version 4 transaction
        private byte[] zip243Hash(byte[] lockScript) {
            ByteArrayOutputStream sequenceBytes = new ByteArrayOutputStream();
            writeUint32(sequenceBytes, sequence);
            ByteArrayOutputStream preimage = new ByteArrayOutputStream();
            writeUint32(preimage, ZCASH_V4_HEADER);
            writeUint32(preimage, ZCASH_SAPLING_VERSION_GROUP_ID);
            writeRaw(preimage, blake2b("ZcashPrevoutHash", outpoint()));
            writeRaw(preimage, blake2b("ZcashSequencHash", sequenceBytes.toByteArray()));
            writeRaw(preimage, blake2b("ZcashOutputsHash", output()));
            writeRaw(preimage, new byte[32]); // no JoinSplits
            writeRaw(preimage, new byte[32]); // no shielded spends
            writeRaw(preimage, new byte[32]); // no shielded outputs
            writeUint32(preimage, lockTime);
            writeUint32(preimage, 0); // no expiry height
            writeUint64(preimage, 0); // value balance
            writeUint32(preimage, SIGHASH_ALL);
            writeRaw(preimage, outpoint());
            writeBytes(preimage, lockScript);
            writeUint64(preimage, prevAmount);
            writeUint32(preimage, sequence);
            byte[] personalization = new byte[16];
            System.arraycopy("ZcashSigHash".getBytes(StandardCharsets.US_ASCII), 0, personalization, 0, 12);
            personalization[12] = (byte) branchId;
            personalization[13] = (byte) (branchId >> 8);
            personalization[14] = (byte) (branchId >> 16);
            personalization[15] = (byte) (branchId >> 24);
            return blake2b(personalization, preimage.toByteArray());
        }

        // the signed transaction: the input script on BitcoinZ, the witness on Bitcoin and Litecoin
        String serialize(List<byte[]> inputItems) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (chain.isSegwit()) {
                writeUint32(out, BITCOIN_TX_VERSION);
                out.write(0); // SegWit marker and flag
                out.write(1);
            } else {
                writeUint32(out, ZCASH_V4_HEADER);
                writeUint32(out, ZCASH_SAPLING_VERSION_GROUP_ID);
            }
            writeCompactSize(out, 1);
            writeRaw(out, outpoint());
            if (chain.isSegwit()) {
                writeCompactSize(out, 0); // empty input script
            } else {
                ByteArrayOutputStream scriptSig = new ByteArrayOutputStream();
                for (byte[] item : inputItems) {
                    if (item.length == 0) scriptSig.write(SwapScript.OP_0);
                    else if (item.length == 1 && item[0] == 1) scriptSig.write(SwapScript.OP_1);
                    else SwapScript.writePush(scriptSig, item);
                }
                writeBytes(out, scriptSig.toByteArray());
            }
            writeUint32(out, sequence);
            writeCompactSize(out, 1);
            writeRaw(out, output());
            if (chain.isSegwit()) {
                writeCompactSize(out, inputItems.size());
                for (byte[] item : inputItems) writeBytes(out, item);
                writeUint32(out, lockTime);
            } else {
                writeUint32(out, lockTime);
                writeUint32(out, 0); // no expiry height
                writeUint64(out, 0); // value balance
                writeCompactSize(out, 0); // no shielded spends
                writeCompactSize(out, 0); // no shielded outputs
                writeCompactSize(out, 0); // no JoinSplits
            }
            return Utils.HEX.encode(out.toByteArray());
        }
    }

    private static byte[] blake2b(String personalization, byte[] data) {
        return blake2b(personalization.getBytes(StandardCharsets.US_ASCII), data);
    }

    private static byte[] blake2b(byte[] personalization, byte[] data) {
        Blake2bDigest digest = new Blake2bDigest(null, 32, null, personalization);
        digest.update(data, 0, data.length);
        byte[] hash = new byte[32];
        digest.doFinal(hash, 0);
        return hash;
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
        } else if (size <= 0xffff) {
            out.write(0xfd);
            out.write((int) size & 0xff);
            out.write((int) (size >> 8) & 0xff);
        } else {
            out.write(0xfe);
            writeUint32(out, size);
        }
    }
}
