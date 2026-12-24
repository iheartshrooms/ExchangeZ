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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.script.SwapScript;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Bech32;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: the pretend Bitcoin or Litecoin chain of practice mode, kept by the app itself
 * instead of a real node. It has blocks (mined by the practice network), transactions with their
 * coins, and a mempool, and it checks every transaction the way a node does for what swaps use:
 * its inputs exist and are unspent, it pays no more than it spends, its time lock has passed, and
 * each input's witness satisfies the output it spends, signatures included (native SegWit key
 * outputs, the swap lock and the deposit escrow). New coins come from mint(), the practice faucet.
 * The chain is saved in the practice folder.
 */
@Slf4j
final class PracticeSwapChain {

    // an error a node would answer sendrawtransaction with
    static final class RejectException extends RuntimeException {
        final int code;

        RejectException(int code, String reason) {
            super(reason);
            this.code = code;
        }
    }

    static final int RPC_VERIFY_ERROR = -25;
    static final int RPC_VERIFY_REJECTED = -26;
    static final int RPC_VERIFY_ALREADY_IN_CHAIN = -27;

    static final class Coin {
        final String txid;
        final int vout;
        final long value;
        final byte[] script;
        int height; // -1 while its transaction is in the mempool

        Coin(String txid, int vout, long value, byte[] script, int height) {
            this.txid = txid;
            this.vout = vout;
            this.value = value;
            this.script = script;
            this.height = height;
        }
    }

    static final class TxRecord {
        final String hex;
        int height; // -1 in the mempool
        final long time;

        TxRecord(String hex, int height, long time) {
            this.hex = hex;
            this.height = height;
            this.time = time;
        }
    }

    final SwapCoin coin;
    final String hrp; // the address prefix of the coin's regtest
    private final File stateFile;
    private final List<Long> blockTimes = new ArrayList<>(); // seconds, by height
    private final Map<String, TxRecord> txs = new LinkedHashMap<>(); // by txid, in the order they came
    private final Map<String, Coin> coins = new LinkedHashMap<>(); // unspent, by outpoint
    private final Map<String, String> spentBy = new LinkedHashMap<>(); // outpoint → the transaction that spent it
    private long mintCount;

    PracticeSwapChain(SwapCoin coin, File stateFile) {
        this.coin = coin;
        this.hrp = coin == SwapCoin.BTC ? "bcrt" : "rltc";
        this.stateFile = stateFile;
        load();
        if (blockTimes.isEmpty()) blockTimes.add(System.currentTimeMillis() / 1000); // the genesis block
    }

    static String outpoint(String txid, long vout) {
        return txid.toLowerCase() + ":" + vout;
    }

    synchronized int getHeight() {
        return blockTimes.size() - 1;
    }

    synchronized long getBlockTime(int height) {
        if (height < 0 || height >= blockTimes.size()) throw new IllegalArgumentException("Block height out of range");
        return blockTimes.get(height);
    }

    static String blockHash(SwapCoin coin, int height) {
        return HexFormat.of().formatHex(PracticeSwapTx.doubleSha256((coin.name() + " practice block " + height).getBytes(StandardCharsets.UTF_8)));
    }

    synchronized int getHeight(String blockHash) {
        for (int height = 0; height < blockTimes.size(); height++) if (blockHash(coin, height).equalsIgnoreCase(blockHash)) return height;
        throw new IllegalArgumentException("Block not found");
    }

    synchronized int confirmations(int height) {
        return height < 0 ? 0 : getHeight() - height + 1;
    }

    @Nullable
    synchronized TxRecord getTx(String txid) {
        return txs.get(txid.toLowerCase());
    }

    synchronized List<String> getTxids() {
        return new ArrayList<>(txs.keySet());
    }

    /**
     * An unspent coin, counting spends in the mempool, or null.
     */
    @Nullable
    synchronized Coin getCoin(String txid, long vout) {
        return coins.get(outpoint(txid, vout));
    }

    synchronized List<Coin> getCoins() {
        return new ArrayList<>(coins.values());
    }

    @Nullable
    synchronized String getSpender(String txid, long vout) {
        return spentBy.get(outpoint(txid, vout));
    }

    /**
     * Mines a block with all of the mempool's transactions.
     */
    synchronized void mine() {
        blockTimes.add(Math.max(System.currentTimeMillis() / 1000, blockTimes.get(blockTimes.size() - 1) + 1));
        int height = getHeight();
        for (TxRecord record : txs.values()) if (record.height < 0) record.height = height;
        for (Coin coin : coins.values()) if (coin.height < 0) coin.height = height;
        save();
    }

    /**
     * New practice coins: a transaction from nowhere that pays the script, in the mempool until
     * the next block. Returns its txid.
     */
    synchronized String mint(byte[] script, long value) {
        PracticeSwapTx tx = new PracticeSwapTx();
        PracticeSwapTx.Input input = new PracticeSwapTx.Input();
        input.vout = 0xffffffffL;
        input.scriptSig = (coin.name() + " practice coins " + (++mintCount) + " " + System.nanoTime()).getBytes(StandardCharsets.UTF_8);
        tx.inputs.add(input);
        tx.outputs.add(new PracticeSwapTx.Output(value, script));
        String txid = tx.txid();
        add(tx, txid, -1);
        save();
        return txid;
    }

    /**
     * Checks a transaction as a node does before taking it into its mempool, and takes it unless
     * only testing. Returns its txid.
     *
     * @throws RejectException with the node's error code and reason
     */
    synchronized String accept(String hex, boolean testOnly) {
        PracticeSwapTx tx;
        try {
            tx = PracticeSwapTx.parse(hex);
        } catch (IllegalArgumentException e) {
            throw new RejectException(-22, "TX decode failed");
        }
        String txid = tx.txid();
        TxRecord known = txs.get(txid);
        if (known != null) {
            if (known.height >= 0) throw new RejectException(RPC_VERIFY_ALREADY_IN_CHAIN, "Transaction outputs already in utxo set");
            if (testOnly) throw new RejectException(RPC_VERIFY_REJECTED, "txn-already-in-mempool");
            return txid;
        }
        check(tx);
        if (!testOnly) {
            add(tx, txid, -1);
            save();
            log.info("Practice {} took transaction {}", coin.getDisplayName(), txid);
        }
        return txid;
    }

    private void check(PracticeSwapTx tx) {
        if (tx.inputs.isEmpty() || tx.outputs.isEmpty()) throw new RejectException(RPC_VERIFY_REJECTED, "bad-txns-vin-empty");
        long in = 0;
        List<Coin> spent = new ArrayList<>();
        for (PracticeSwapTx.Input input : tx.inputs) {
            if (input.isCoinbase()) throw new RejectException(RPC_VERIFY_REJECTED, "coinbase");
            Coin coin = coins.get(outpoint(input.prevTxid(), input.vout));
            if (coin == null) throw new RejectException(RPC_VERIFY_ERROR, "bad-txns-inputs-missingorspent");
            if (spent.contains(coin)) throw new RejectException(RPC_VERIFY_REJECTED, "bad-txns-inputs-duplicate");
            spent.add(coin);
            in += coin.value;
        }
        long out = 0;
        for (PracticeSwapTx.Output output : tx.outputs) {
            if (output.value < 0) throw new RejectException(RPC_VERIFY_REJECTED, "bad-txns-vout-negative");
            out += output.value;
        }
        if (out > in) throw new RejectException(RPC_VERIFY_REJECTED, "bad-txns-in-belowout");

        // a time lock counts only if an input asks for it; it must have passed by the next block
        boolean lockTimeApplies = tx.inputs.stream().anyMatch(input -> input.sequence != PracticeSwapTx.FINAL_SEQUENCE);
        if (lockTimeApplies && tx.lockTime != 0) {
            if (tx.lockTime >= SwapScript.MAX_HEIGHT || tx.lockTime > getHeight()) throw new RejectException(RPC_VERIFY_REJECTED, "non-final");
        }
        for (int i = 0; i < tx.inputs.size(); i++) {
            String problem = checkInput(tx, i, spent.get(i));
            if (problem != null) {
                throw new RejectException(RPC_VERIFY_REJECTED, "mandatory-script-verify-flag-failed (" + problem + ")");
            }
        }
    }

    // why an input's witness does not satisfy the output it spends, or null if it does
    @Nullable
    private String checkInput(PracticeSwapTx tx, int index, Coin spent) {
        PracticeSwapTx.Input input = tx.inputs.get(index);
        List<byte[]> witness = input.witness;
        if (input.scriptSig.length != 0) return "Witness requires empty scriptSig";
        byte[] script = spent.script;
        if (isKeyHash(script)) {
            if (witness.size() != 2) return "Witness program hash mismatch";
            byte[] pubKey = witness.get(1);
            if (!Arrays.equals(Utils.sha256hash160(pubKey), Arrays.copyOfRange(script, 2, 22))) return "Witness program hash mismatch";
            byte[] hash = tx.sighashAll(index, PracticeSwapTx.keyHashScriptCode(Arrays.copyOfRange(script, 2, 22)), spent.value);
            return verifySignature(witness.get(0), pubKey, hash) ? null : "Signature must be zero for failed CHECK(MULTI)SIG operation";
        }
        if (!isScriptHash(script)) return "unknown output type";
        if (witness.isEmpty()) return "Witness program was passed an empty witness";
        byte[] witnessScript = witness.get(witness.size() - 1);
        if (!Arrays.equals(PracticeSwapTx.sha256(witnessScript), Arrays.copyOfRange(script, 2, 34))) return "Witness program hash mismatch";
        byte[] hash = tx.sighashAll(index, witnessScript, spent.value);

        // the deposit escrow: OP_2 <key> <key> <key> OP_3 OP_CHECKMULTISIG, signed by two of the keys in their order
        List<Object> tokens = tokenize(witnessScript);
        if (tokens != null && tokens.size() == 6 && Integer.valueOf(0x52).equals(tokens.get(0)) && Integer.valueOf(0x53).equals(tokens.get(4))
                && Integer.valueOf(0xae).equals(tokens.get(5))) {
            if (witness.size() != 4 || witness.get(0).length != 0) return "Witness requires a dummy element and two signatures";
            int key = 1;
            for (int sig = 1; sig <= 2; sig++) {
                while (key <= 3 && !verifySignature(witness.get(sig), (byte[]) tokens.get(key), hash)) key++;
                if (key > 3) return "Signature must be zero for failed CHECK(MULTI)SIG operation";
                key++;
            }
            return null;
        }

        // the swap lock: the claim branch with the secret, or the refund branch after its height
        SwapScript lock = readSwapLock(tokens);
        if (lock == null || !Arrays.equals(lock.getScript(), witnessScript)) return "unknown witness script";
        if (witness.size() == 4 && Arrays.equals(witness.get(2), new byte[] {1})) {
            byte[] secret = witness.get(1);
            if (secret.length != 32 || !Arrays.equals(PracticeSwapTx.sha256(secret), lock.getSecretHash())) return "Script failed an OP_EQUALVERIFY operation";
            return verifySignature(witness.get(0), lock.getClaimPubKey(), hash) ? null : "Signature must be zero for failed CHECK(MULTI)SIG operation";
        }
        if (witness.size() == 3 && witness.get(1).length == 0) {
            if (input.sequence == PracticeSwapTx.FINAL_SEQUENCE || tx.lockTime < lock.getRefundHeight() || tx.lockTime >= SwapScript.MAX_HEIGHT) {
                return "Locktime requirement not satisfied";
            }
            return verifySignature(witness.get(0), lock.getRefundPubKey(), hash) ? null : "Signature must be zero for failed CHECK(MULTI)SIG operation";
        }
        return "OP_IF/NOTIF argument must be minimal";
    }

    // the swap lock a script's tokens make, or null if they are not one
    @Nullable
    static SwapScript readSwapLock(@Nullable List<Object> tokens) {
        if (tokens == null || tokens.size() != 15) return null;
        int[] ops = {0, 0x63, 1, 0x82, 3, 0x88, 4, 0xa8, 6, 0x88, 8, 0x67, 10, 0xb1, 11, 0x75, 13, 0x68, 14, 0xac};
        for (int i = 0; i < ops.length; i += 2) if (!Integer.valueOf(ops[i + 1]).equals(tokens.get(ops[i]))) return null;
        for (int index : new int[] {2, 5, 7, 9, 12}) if (!(tokens.get(index) instanceof byte[])) return null;
        byte[] heightBytes = (byte[]) tokens.get(9);
        if (heightBytes.length == 0 || heightBytes.length > 5) return null;
        long height = 0;
        for (int i = heightBytes.length - 1; i >= 0; i--) height = (height << 8) | (heightBytes[i] & 0xff);
        try {
            return new SwapScript((byte[]) tokens.get(5), (byte[]) tokens.get(7), (byte[]) tokens.get(12), height);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // a script as its opcodes (Integer) and pushed data (byte[]), or null if it cannot be read
    @Nullable
    static List<Object> tokenize(byte[] script) {
        List<Object> tokens = new ArrayList<>();
        int i = 0;
        while (i < script.length) {
            int op = script[i++] & 0xff;
            int length = -1;
            if (op >= 1 && op < 0x4c) length = op;
            else if (op == 0x4c && i < script.length) length = script[i++] & 0xff;
            if (length < 0) {
                tokens.add(op);
                continue;
            }
            if (i + length > script.length) return null;
            tokens.add(Arrays.copyOfRange(script, i, i + length));
            i += length;
        }
        return tokens;
    }

    static boolean verifySignature(byte[] signature, byte[] pubKey, byte[] hash) {
        if (signature.length < 9 || (signature[signature.length - 1] & 0xff) != PracticeSwapTx.SIGHASH_ALL) return false;
        try {
            return ECKey.verify(hash, ECKey.ECDSASignature.decodeFromDER(Arrays.copyOf(signature, signature.length - 1)), pubKey);
        } catch (Exception e) {
            return false;
        }
    }

    private void add(PracticeSwapTx tx, String txid, int height) {
        for (PracticeSwapTx.Input input : tx.inputs) {
            if (input.isCoinbase()) continue;
            String spent = outpoint(input.prevTxid(), input.vout);
            coins.remove(spent);
            spentBy.put(spent, txid);
        }
        for (int i = 0; i < tx.outputs.size(); i++) {
            PracticeSwapTx.Output output = tx.outputs.get(i);
            coins.put(outpoint(txid, i), new Coin(txid, i, output.value, output.script, height));
        }
        txs.put(txid, new TxRecord(tx.toHex(), height, System.currentTimeMillis() / 1000));
    }

    // ------------------------------------- scripts and addresses -------------------------------------

    static boolean isKeyHash(byte[] script) {
        return script.length == 22 && script[0] == 0 && script[1] == 20;
    }

    static boolean isScriptHash(byte[] script) {
        return script.length == 34 && script[0] == 0 && script[1] == 32;
    }

    static String scriptType(byte[] script) {
        if (isKeyHash(script)) return "witness_v0_keyhash";
        if (isScriptHash(script)) return "witness_v0_scripthash";
        return "nonstandard";
    }

    // the native SegWit address of an output script, or null if it has none
    @Nullable
    String toAddress(byte[] script) {
        if (!isKeyHash(script) && !isScriptHash(script)) return null;
        byte[] program = Arrays.copyOfRange(script, 2, script.length);
        byte[] data = convertBits(program, 8, 5, true);
        byte[] withVersion = new byte[data.length + 1];
        System.arraycopy(data, 0, withVersion, 1, data.length);
        return Bech32.encode(hrp, withVersion);
    }

    // the output script of a native SegWit address of this coin's regtest, or null if it is not one
    @Nullable
    byte[] toScript(String address) {
        try {
            Bech32.Bech32Data decoded = Bech32.decode(address);
            if (!hrp.equals(decoded.hrp) || decoded.data.length < 1 || decoded.data[0] != 0) return null;
            byte[] program = convertBits(Arrays.copyOfRange(decoded.data, 1, decoded.data.length), 5, 8, false);
            if (program == null || (program.length != 20 && program.length != 32)) return null;
            byte[] script = new byte[program.length + 2];
            script[1] = (byte) program.length;
            System.arraycopy(program, 0, script, 2, program.length);
            return script;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static byte[] keyHashScript(byte[] pubKey) {
        byte[] script = new byte[22];
        script[1] = 20;
        System.arraycopy(Utils.sha256hash160(pubKey), 0, script, 2, 20);
        return script;
    }

    @Nullable
    private static byte[] convertBits(byte[] data, int from, int to, boolean pad) {
        int acc = 0;
        int bits = 0;
        int maxv = (1 << to) - 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte b : data) {
            int value = b & 0xff;
            if ((value >> from) != 0) return null;
            acc = (acc << from) | value;
            bits += from;
            while (bits >= to) {
                bits -= to;
                out.write((acc >> bits) & maxv);
            }
        }
        if (pad) {
            if (bits > 0) out.write((acc << (to - bits)) & maxv);
        } else if (bits >= from || ((acc << (to - bits)) & maxv) != 0) {
            return null;
        }
        return out.toByteArray();
    }

    // ------------------------------------- saving -------------------------------------

    private void save() {
        JsonObject state = new JsonObject();
        JsonArray times = new JsonArray();
        blockTimes.forEach(times::add);
        state.add("blockTimes", times);
        JsonArray list = new JsonArray();
        for (TxRecord record : txs.values()) {
            JsonObject json = new JsonObject();
            json.addProperty("hex", record.hex);
            json.addProperty("height", record.height);
            json.addProperty("time", record.time);
            list.add(json);
        }
        state.add("txs", list);
        state.addProperty("mintCount", mintCount);
        try {
            Files.createDirectories(stateFile.getParentFile().toPath());
            File temp = new File(stateFile.getPath() + ".tmp");
            Files.writeString(temp.toPath(), new Gson().toJson(state), StandardCharsets.UTF_8);
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Could not save the practice {} chain: {}", coin.getDisplayName(), e.getMessage());
        }
    }

    private void load() {
        if (!stateFile.isFile()) return;
        try {
            JsonObject state = JsonParser.parseString(Files.readString(stateFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement time : state.getAsJsonArray("blockTimes")) blockTimes.add(time.getAsLong());
            for (JsonElement element : state.getAsJsonArray("txs")) {
                JsonObject json = element.getAsJsonObject();
                PracticeSwapTx tx = PracticeSwapTx.parse(json.get("hex").getAsString());
                add(tx, tx.txid(), json.get("height").getAsInt());
            }
            if (state.has("mintCount")) mintCount = state.get("mintCount").getAsLong();
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the practice {} chain, starting a new one: {}", coin.getDisplayName(), e.getMessage());
            blockTimes.clear();
            txs.clear();
            coins.clear();
            spentBy.clear();
        }
    }
}
