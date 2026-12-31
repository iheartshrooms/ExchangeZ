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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import haveno.core.swap.SwapCoin;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;
import org.bitcoinj.crypto.ChildNumber;
import org.bitcoinj.crypto.DeterministicKey;
import org.bitcoinj.crypto.HDKeyDerivation;
import org.bitcoinj.crypto.MnemonicCode;

/**
 * ExchangeZ: a Bitcoin or Litecoin wallet held by ExchangeZ itself, for traders who use public
 * Electrum servers instead of their own node. Its keys come from 12 seed words (BIP 39), with
 * native SegWit addresses (BIP 84: m/84'/coin'/0'), so the same words restore it here or in another
 * Electrum-style wallet.
 *
 * The servers only tell it which transactions touch its addresses: each transaction's id is
 * computed here, and a confirmed one only counts once its Merkle proof holds against the block
 * headers checked by {@link ElectrumHeaderChain}. A server can hide a transaction, but can't
 * invent one, and the wallet asks more than one server.
 */
@Slf4j
public class ElectrumWallet {

    private static final int RECEIVE = 0;
    private static final int CHANGE = 1;
    // unused addresses checked past the last used one, as other wallets do
    private static final int RECEIVE_GAP = 20;
    private static final int CHANGE_GAP = 10;
    // outputs smaller than this cost more to spend than they hold, so they go to the fee instead
    static final long DUST = 546;

    @Value
    public static class Utxo {
        String txid;
        int vout;
        long amount;
        int confirmations;
        boolean ownChange; // made by this wallet's own transaction, so safe to spend before it confirms
    }

    @Value
    public static class WalletTx {
        String txid;
        long amount; // what the transaction added to the wallet, negative when it paid out
        int confirmations;
        long time; // the block's time in seconds, or 0 while unconfirmed
    }

    @Value
    public static class PreparedSend {
        String address;
        long amount; // what the address receives
        long fee;
        long feeRate; // in satoshis per virtual byte
        ElectrumTx tx;
    }

    private static final class Key {
        final int branch;
        final int index;
        final ECKey key;
        final byte[] script;
        final String address;

        Key(int branch, int index, ECKey key, byte[] script, String address) {
            this.branch = branch;
            this.index = index;
            this.key = key;
            this.script = script;
            this.address = address;
        }
    }

    private static final class Known {
        final ElectrumTx tx;
        int height;
        int confirmations;

        Known(ElectrumTx tx, int height) {
            this.tx = tx;
            this.height = height;
        }
    }

    @Getter
    private final SwapCoin coin;
    private final ElectrumNetwork network;
    private final ElectrumAddress addresses;
    private final File file;
    private final List<String> words;
    private final DeterministicKey account;
    private final Map<String, Key> keysByScripthash = new LinkedHashMap<>();
    private final int[] used = {-1, -1}; // the highest used index of each branch
    private final Map<String, Known> transactions = new HashMap<>();

    private ElectrumWallet(ElectrumNetwork network, File file, List<String> words, int receiveUsed, int changeUsed) {
        this.coin = network.getParams().getCoin();
        this.network = network;
        this.addresses = ElectrumAddress.of(coin, network.getParams().isRegtest());
        this.file = file;
        this.words = List.copyOf(words);
        byte[] seed = MnemonicCode.toSeed(words, "");
        int coinType = network.getParams().isRegtest() ? 1 : coin == SwapCoin.BTC ? 0 : 2;
        DeterministicKey key = HDKeyDerivation.createMasterPrivateKey(seed);
        for (ChildNumber child : List.of(new ChildNumber(84, true), new ChildNumber(coinType, true), new ChildNumber(0, true))) {
            key = HDKeyDerivation.deriveChildKey(key, child);
        }
        this.account = key;
        used[RECEIVE] = receiveUsed;
        used[CHANGE] = changeUsed;
        deriveUpToGap();
    }

    /**
     * Opens the wallet kept in {@code file}, or makes a new one with fresh seed words.
     */
    public static ElectrumWallet openOrCreate(ElectrumNetwork network, File file) throws IOException {
        if (file.exists()) {
            JsonObject saved = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> words = Arrays.asList(saved.get("words").getAsString().split(" "));
            return new ElectrumWallet(network, file, words, saved.get("receiveUsed").getAsInt(), saved.get("changeUsed").getAsInt());
        }
        byte[] entropy = new byte[16]; // 128 bits: 12 words
        new SecureRandom().nextBytes(entropy);
        try {
            ElectrumWallet wallet = new ElectrumWallet(network, file, MnemonicCode.INSTANCE.toMnemonic(entropy), -1, -1);
            wallet.save();
            return wallet;
        } catch (Exception e) {
            throw new IOException("Couldn't make the wallet's seed words: " + e.getMessage(), e);
        }
    }

    /**
     * Restores a wallet from its seed words into {@code file}, replacing what's there. Its coins
     * show up after the next {@link #refresh()}.
     */
    public static ElectrumWallet restore(ElectrumNetwork network, File file, List<String> words) throws IOException {
        try {
            MnemonicCode.INSTANCE.check(words);
        } catch (Exception e) {
            throw new IOException("These aren't valid seed words: " + e.getMessage(), e);
        }
        ElectrumWallet wallet = new ElectrumWallet(network, file, words, -1, -1);
        wallet.save();
        return wallet;
    }

    /**
     * The seed words, for the trader to write down.
     */
    public List<String> getSeedWords() {
        return words;
    }

    /**
     * Updates the headers, the wallet's transactions and their confirmations from the servers.
     */
    public synchronized void refresh() throws ElectrumException {
        try {
            refreshOnce();
        } catch (LyingServerException e) {
            network.distrustLastAnswered();
            refreshOnce(); // from the other servers
        }
    }

    private void refreshOnce() throws ElectrumException {
        network.refresh();
        Map<String, Integer> heights = new HashMap<>();
        boolean grew = true;
        while (grew) { // using an address reveals more addresses to check, up to the gap past the newest used one
            grew = false;
            for (Map.Entry<String, Key> entry : new ArrayList<>(keysByScripthash.entrySet())) {
                for (JsonElement item : network.call("blockchain.scripthash.get_history", entry.getKey()).getAsJsonArray()) {
                    JsonObject history = item.getAsJsonObject();
                    heights.put(history.get("tx_hash").getAsString(), history.get("height").getAsInt());
                    Key key = entry.getValue();
                    if (key.index > used[key.branch]) {
                        used[key.branch] = key.index;
                        grew = true;
                    }
                }
            }
            if (grew) deriveUpToGap();
        }
        transactions.keySet().removeIf(txid -> !heights.containsKey(txid)); // gone in a reorganization, or dropped before confirming
        for (Map.Entry<String, Integer> entry : heights.entrySet()) {
            Known known = transactions.get(entry.getKey());
            if (known == null) {
                ElectrumTx tx = ElectrumTx.parse(network.call("blockchain.transaction.get", entry.getKey()).getAsString());
                if (!tx.getTxid().equals(entry.getKey())) throw new LyingServerException("A server sent another transaction than " + entry.getKey());
                known = new Known(tx, entry.getValue());
                transactions.put(entry.getKey(), known);
            }
            known.height = entry.getValue();
            try {
                known.confirmations = network.getConfirmations(entry.getKey(), known.height);
            } catch (ElectrumException e) {
                log.warn("Not counting {} as confirmed: {}", entry.getKey(), e.getMessage());
                known.confirmations = 0;
            }
        }
        save();
    }

    /**
     * A new address to receive coins at (the first unused one).
     */
    public synchronized String getReceiveAddress() {
        return keyAt(RECEIVE, used[RECEIVE] + 1).address;
    }

    /**
     * The coins the wallet holds, as of the last refresh.
     */
    public synchronized List<Utxo> getUtxos() {
        Set<String> spent = new HashSet<>();
        for (Known known : transactions.values()) {
            for (ElectrumTx.Input input : known.tx.getInputs()) spent.add(input.getPrevTxid() + ":" + input.getPrevVout());
        }
        List<Utxo> utxos = new ArrayList<>();
        for (Known known : transactions.values()) {
            boolean own = isOwn(known.tx);
            List<ElectrumTx.Output> outputs = known.tx.getOutputs();
            for (int vout = 0; vout < outputs.size(); vout++) {
                if (spent.contains(known.tx.getTxid() + ":" + vout) || keyFor(outputs.get(vout).getScript()) == null) continue;
                utxos.add(new Utxo(known.tx.getTxid(), vout, outputs.get(vout).getAmount(), known.confirmations, own));
            }
        }
        return utxos;
    }

    /**
     * What can be spent now: confirmed coins, and change from the wallet's own payments.
     */
    public long getAvailableBalance() {
        return getUtxos().stream().filter(this::isSpendable).mapToLong(Utxo::getAmount).sum();
    }

    /**
     * Coins received but not yet confirmed.
     */
    public long getPendingBalance() {
        return getUtxos().stream().filter(utxo -> !isSpendable(utxo)).mapToLong(Utxo::getAmount).sum();
    }

    /**
     * The wallet's transactions, newest first.
     */
    public synchronized List<WalletTx> getTransactions() {
        Map<String, Long> outputAmounts = new HashMap<>();
        for (Known known : transactions.values()) {
            List<ElectrumTx.Output> outputs = known.tx.getOutputs();
            for (int vout = 0; vout < outputs.size(); vout++) {
                if (keyFor(outputs.get(vout).getScript()) != null) outputAmounts.put(known.tx.getTxid() + ":" + vout, outputs.get(vout).getAmount());
            }
        }
        List<WalletTx> list = new ArrayList<>();
        for (Known known : transactions.values()) {
            long amount = 0;
            for (ElectrumTx.Input input : known.tx.getInputs()) amount -= outputAmounts.getOrDefault(input.getPrevTxid() + ":" + input.getPrevVout(), 0L);
            for (int vout = 0; vout < known.tx.getOutputs().size(); vout++) amount += outputAmounts.getOrDefault(known.tx.getTxid() + ":" + vout, 0L);
            byte[] header = known.confirmations > 0 ? network.getHeaderChain().getHeader(known.height) : null;
            list.add(new WalletTx(known.tx.getTxid(), amount, known.confirmations, header == null ? 0 : Utils.readUint32(header, 68)));
        }
        list.sort(Comparator.comparingInt((WalletTx tx) -> tx.getConfirmations() == 0 ? -1 : tx.getConfirmations())); // unconfirmed, then the newest
        return list;
    }

    /**
     * The fee rate to pay, in satoshis per virtual byte: the servers' estimate for confirmation within
     * about 2 blocks, and never less than what they relay.
     */
    public long getFeeRate() throws ElectrumException {
        double estimate = network.call("blockchain.estimatefee", 2).getAsDouble(); // in coins per 1000 virtual bytes, -1 if unknown
        double relay = network.call("blockchain.relayfee").getAsDouble();
        double perKb = Math.max(estimate, relay);
        return Math.max(1, (long) Math.ceil(perKb * 100_000_000L / 1000));
    }

    /**
     * Builds and signs a payment, without sending it, so its fee can be shown first.
     *
     * @param sendAll pays everything spendable to the address, less the fee, ignoring {@code amount}
     */
    public synchronized PreparedSend prepareSend(String address, long amount, boolean sendAll) throws ElectrumException {
        byte[] destination = addresses.toScriptPubKey(address);
        long feeRate = getFeeRate();
        List<Utxo> spendable = new ArrayList<>(getUtxos().stream().filter(this::isSpendable).toList());
        spendable.sort(Comparator.comparingLong(Utxo::getAmount).reversed());
        List<Utxo> chosen = new ArrayList<>();
        long total = 0;
        if (sendAll) {
            chosen.addAll(spendable);
            total = chosen.stream().mapToLong(Utxo::getAmount).sum();
            long fee = feeRate * ElectrumTx.estimateVsize(chosen.size(), List.of(destination));
            if (chosen.isEmpty() || total - fee < DUST) throw new ElectrumException("Not enough to pay the network fee");
            return sign(address, chosen, List.of(new ElectrumTx.Output(total - fee, destination)), fee, feeRate);
        }
        if (amount < DUST) throw new ElectrumException("The amount is too small to send");
        byte[] change = keyAt(CHANGE, used[CHANGE] + 1).script;
        for (Utxo utxo : spendable) {
            chosen.add(utxo);
            total += utxo.getAmount();
            long feeWithChange = feeRate * ElectrumTx.estimateVsize(chosen.size(), List.of(destination, change));
            if (total >= amount + feeWithChange + DUST) {
                return sign(address, chosen, List.of(new ElectrumTx.Output(amount, destination), new ElectrumTx.Output(total - amount - feeWithChange, change)), feeWithChange, feeRate);
            }
            long feeWithoutChange = feeRate * ElectrumTx.estimateVsize(chosen.size(), List.of(destination));
            if (total >= amount + feeWithoutChange) { // what's left over is too small for change, so it goes to the fee
                return sign(address, chosen, List.of(new ElectrumTx.Output(amount, destination)), total - amount, feeRate);
            }
        }
        throw new ElectrumException("Not enough " + coin.getDisplayName() + " in the wallet for this amount and its network fee");
    }

    /**
     * Sends a prepared payment, and counts it in the wallet straight away.
     *
     * @return the transaction id
     */
    public synchronized String send(PreparedSend payment) throws ElectrumException {
        String txid = network.call("blockchain.transaction.broadcast", payment.getTx().getHex()).getAsString();
        if (!txid.equals(payment.getTx().getTxid())) throw new ElectrumException("The server reported another transaction id than the payment's");
        transactions.put(txid, new Known(payment.getTx(), 0));
        for (ElectrumTx.Output output : payment.getTx().getOutputs()) {
            Key key = keyFor(output.getScript());
            if (key != null && key.index > used[key.branch]) used[key.branch] = key.index;
        }
        deriveUpToGap();
        save();
        return txid;
    }

    private PreparedSend sign(String address, List<Utxo> chosen, List<ElectrumTx.Output> outputs, long fee, long feeRate) {
        List<ElectrumTx.Coin> coins = new ArrayList<>();
        for (Utxo utxo : chosen) {
            byte[] script = transactions.get(utxo.getTxid()).tx.getOutputs().get(utxo.getVout()).getScript();
            coins.add(new ElectrumTx.Coin(utxo.getTxid(), utxo.getVout(), utxo.getAmount(), keyFor(script).key));
        }
        return new PreparedSend(address, outputs.get(0).getAmount(), fee, feeRate, ElectrumTx.sign(coins, outputs));
    }

    private boolean isSpendable(Utxo utxo) {
        return utxo.getConfirmations() > 0 || utxo.isOwnChange();
    }

    // a transaction is the wallet's own when every coin it spends is the wallet's
    private boolean isOwn(ElectrumTx tx) {
        for (ElectrumTx.Input input : tx.getInputs()) {
            Known previous = transactions.get(input.getPrevTxid());
            if (previous == null || input.getPrevVout() >= previous.tx.getOutputs().size()) return false;
            if (keyFor(previous.tx.getOutputs().get(input.getPrevVout()).getScript()) == null) return false;
        }
        return !tx.getInputs().isEmpty();
    }

    private Key keyFor(byte[] script) {
        return keysByScripthash.get(scripthash(script));
    }

    private Key keyAt(int branch, int index) {
        for (Key key : keysByScripthash.values()) if (key.branch == branch && key.index == index) return key;
        DeterministicKey branchKey = HDKeyDerivation.deriveChildKey(account, new ChildNumber(branch, false));
        DeterministicKey child = HDKeyDerivation.deriveChildKey(branchKey, new ChildNumber(index, false));
        ECKey key = ECKey.fromPrivate(child.getPrivKeyBytes());
        byte[] hash = Utils.sha256hash160(key.getPubKey());
        byte[] script = new byte[22];
        script[1] = 0x14; // OP_0, push 20 bytes
        System.arraycopy(hash, 0, script, 2, 20);
        Key derived = new Key(branch, index, key, script, addresses.p2wpkh(hash));
        keysByScripthash.put(scripthash(script), derived);
        return derived;
    }

    private void deriveUpToGap() {
        for (int i = 0; i <= used[RECEIVE] + RECEIVE_GAP; i++) keyAt(RECEIVE, i);
        for (int i = 0; i <= used[CHANGE] + CHANGE_GAP; i++) keyAt(CHANGE, i);
    }

    // how Electrum servers name an output script: its SHA-256, reversed, in hex
    static String scripthash(byte[] script) {
        return Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hash(script)));
    }

    // the seed words are kept like the nodes' wallet files: in the app's folder, readable only by this user
    private void save() {
        JsonObject saved = new JsonObject();
        saved.addProperty("coin", coin.name());
        saved.addProperty("words", String.join(" ", words));
        saved.addProperty("receiveUsed", used[RECEIVE]);
        saved.addProperty("changeUsed", used[CHANGE]);
        try {
            File dir = file.getAbsoluteFile().getParentFile();
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("can't make " + dir);
            File temp = new File(dir, file.getName() + ".tmp");
            Files.writeString(temp.toPath(), saved.toString(), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(temp.toPath(), PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Windows: the folder is already the user's own
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.error("Couldn't save the {} wallet to {}: {}", coin.getDisplayName(), file, e.getMessage());
        }
    }

    // an answer caught lying, so the server that gave it is dropped and the refresh tried again
    private static class LyingServerException extends ElectrumException {
        LyingServerException(String message) {
            super(message);
        }
    }
}
