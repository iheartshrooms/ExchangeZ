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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import haveno.core.btcz.BtczFees;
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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;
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
 * ExchangeZ: a wallet held by ExchangeZ itself, for traders who use public Electrum servers
 * instead of their own node. Its keys come from 12 seed words (BIP 39), so the same words restore
 * it here or in another wallet: on Bitcoin and Litecoin with native SegWit addresses (BIP 84:
 * m/84'/coin'/0'), on BitcoinZ with transparent t1 addresses (BIP 44: m/44'/177'/0') in Zcash
 * version 4 transactions signed per ZIP 243.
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
    // BitcoinZ's coin type for key paths (SLIP 44)
    private static final int BITCOINZ_COIN_TYPE = 177;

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
        final long added;
        final long firstSeen; // seconds
        int height;
        int confirmations;

        Known(ElectrumTx tx, int height) {
            this(tx, height, System.currentTimeMillis(), System.currentTimeMillis() / 1000);
        }

        Known(ElectrumTx tx, int height, long added, long firstSeen) {
            this.tx = tx;
            this.height = height;
            this.added = added;
            this.firstSeen = firstSeen;
        }
    }

    /**
     * A transaction that pays or spends one of the wallet's or watched addresses.
     */
    @Value
    public static class KnownTx {
        ElectrumTx tx;
        int height; // 0 while unconfirmed
        int confirmations;
        long time; // the block's time once confirmed, else when the wallet first saw it, in seconds
    }

    /**
     * An unspent output, of the wallet or of a watched address.
     */
    @Value
    public static class Output {
        String txid;
        int vout;
        long amount;
        byte[] script;
        int confirmations;
    }

    @Getter
    @Nullable
    private final SwapCoin coin; // null for BitcoinZ
    private final boolean zcash; // BitcoinZ
    private final ElectrumNetwork network;
    private final ElectrumAddress addresses;
    private final File file;
    private final List<String> words;
    private final DeterministicKey account;
    private final Map<String, Key> keysByScripthash = new LinkedHashMap<>();
    private final int[] used = {-1, -1}; // the highest used index of each branch
    private final int[] issued = {-1, -1}; // the highest index handed out by newAddress() and newChangeScript()
    private final Map<String, byte[]> watched = new LinkedHashMap<>(); // scripts of addresses watched without a key, by scripthash
    private final Map<String, Known> transactions = new HashMap<>();
    private final Object refreshLock = new Object(); // one refresh at a time
    // each address's history as of its last status, so a history is only asked for again when its status changes
    private final Map<String, String> historyStatuses = new HashMap<>();
    private final Map<String, Map<String, Integer>> histories = new HashMap<>();
    // the block each confirmed transaction's Merkle proof was checked in, so it's only checked again if that block is replaced
    private final Map<String, String> provenIn = new HashMap<>();

    private ElectrumWallet(ElectrumNetwork network, File file, List<String> words, int receiveUsed, int changeUsed, int receiveIssued, int changeIssued,
                           List<String> watchedScripts) {
        this.coin = network.getParams().getCoin();
        this.zcash = network.getParams() instanceof BitcoinZChainParams;
        this.network = network;
        this.addresses = zcash ? ElectrumAddress.ofBitcoinZ(network.getParams().isRegtest()) : ElectrumAddress.of(coin, network.getParams().isRegtest());
        this.file = file;
        this.words = List.copyOf(words);
        byte[] seed = MnemonicCode.toSeed(words, "");
        int coinType = network.getParams().isRegtest() ? 1 : zcash ? BITCOINZ_COIN_TYPE : coin == SwapCoin.BTC ? 0 : 2;
        DeterministicKey key = HDKeyDerivation.createMasterPrivateKey(seed);
        for (ChildNumber child : List.of(new ChildNumber(zcash ? 44 : 84, true), new ChildNumber(coinType, true), new ChildNumber(0, true))) {
            key = HDKeyDerivation.deriveChildKey(key, child);
        }
        this.account = key;
        used[RECEIVE] = receiveUsed;
        used[CHANGE] = changeUsed;
        issued[RECEIVE] = receiveIssued;
        issued[CHANGE] = changeIssued;
        for (String script : watchedScripts) watched.put(scripthash(Utils.HEX.decode(script)), Utils.HEX.decode(script));
        deriveUpToGap();
    }

    /**
     * Opens the wallet kept in {@code file}, or makes a new one with fresh seed words.
     */
    public static ElectrumWallet openOrCreate(ElectrumNetwork network, File file) throws IOException {
        if (file.exists()) {
            JsonObject saved = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> words = Arrays.asList(saved.get("words").getAsString().split(" "));
            List<String> watchedScripts = new ArrayList<>();
            if (saved.has("watched")) saved.getAsJsonArray("watched").forEach(script -> watchedScripts.add(script.getAsString()));
            ElectrumWallet wallet = new ElectrumWallet(network, file, words, saved.get("receiveUsed").getAsInt(), saved.get("changeUsed").getAsInt(),
                    intOr(saved, "receiveIssued", -1), intOr(saved, "changeIssued", -1), watchedScripts);
            if (saved.has("cache")) wallet.loadCache(saved.getAsJsonObject("cache"));
            return wallet;
        }
        byte[] entropy = new byte[16]; // 128 bits: 12 words
        new SecureRandom().nextBytes(entropy);
        try {
            ElectrumWallet wallet = new ElectrumWallet(network, file, MnemonicCode.INSTANCE.toMnemonic(entropy), -1, -1, -1, -1, List.of());
            wallet.save();
            return wallet;
        } catch (Exception e) {
            throw new IOException("Couldn't make the wallet's seed words: " + e.getMessage(), e);
        }
    }

    // the saved answers; a transaction is kept only if it still hashes to its id, and its proof only counts while its block stays in the checked chain
    private synchronized void loadCache(JsonObject cache) {
        try {
            if (cache.has("histories")) {
                for (Map.Entry<String, JsonElement> entry : cache.getAsJsonObject("histories").entrySet()) {
                    JsonObject history = entry.getValue().getAsJsonObject();
                    Map<String, Integer> heights = new LinkedHashMap<>();
                    history.getAsJsonObject("heights").entrySet().forEach(h -> heights.put(h.getKey(), h.getValue().getAsInt()));
                    histories.put(entry.getKey(), heights);
                    historyStatuses.put(entry.getKey(), history.get("status").getAsString());
                }
            }
            if (cache.has("transactions")) {
                for (Map.Entry<String, JsonElement> entry : cache.getAsJsonObject("transactions").entrySet()) {
                    JsonObject saved = entry.getValue().getAsJsonObject();
                    ElectrumTx tx = ElectrumTx.parse(saved.get("hex").getAsString(), zcash);
                    if (!tx.getTxid().equals(entry.getKey())) continue;
                    transactions.put(entry.getKey(), new Known(tx, saved.get("height").getAsInt(), 0, saved.get("firstSeen").getAsLong()));
                    if (saved.has("provenIn")) provenIn.put(entry.getKey(), saved.get("provenIn").getAsString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Ignoring the {} wallet's saved server answers: {}", displayName(), e.getMessage());
            histories.clear();
            historyStatuses.clear();
            transactions.clear();
            provenIn.clear();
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
        ElectrumWallet wallet = new ElectrumWallet(network, file, words, -1, -1, -1, -1, List.of());
        wallet.save();
        return wallet;
    }

    // the file the seed words and the wallet's state are kept in, for a backup
    public File getFile() {
        return file;
    }

    /**
     * The seed words, for the trader to write down.
     */
    public List<String> getSeedWords() {
        return words;
    }

    /**
     * Updates the headers, the wallet's transactions and their confirmations from the servers.
     * The servers are asked without holding the wallet, so it keeps answering meanwhile.
     */
    public void refresh() throws ElectrumException {
        synchronized (refreshLock) {
            try {
                refreshOnce();
            } catch (LyingServerException e) {
                network.distrustLastAnswered();
                refreshOnce(); // from the other servers
            }
        }
    }

    private void refreshOnce() throws ElectrumException {
        long started = System.currentTimeMillis();
        network.refresh();
        Map<String, Integer> heights = new HashMap<>();
        Set<String> secondOnly = new HashSet<>(); // transactions only the second server listed, fetched from it
        Set<String> asked = new HashSet<>();
        while (true) { // using an address reveals more addresses to check, up to the gap past the newest used one
            Map<String, Key> keys;
            synchronized (this) {
                keys = new LinkedHashMap<>(keysByScripthash);
            }
            boolean grew = false;
            List<String> toAsk = new ArrayList<>();
            for (String scripthash : keys.keySet()) if (asked.add(scripthash)) toAsk.add(scripthash);
            Map<String, Map<String, Integer>> found = histories(toAsk, secondOnly);
            for (String scripthash : toAsk) {
                Map<String, Integer> history = found.get(scripthash);
                heights.putAll(history);
                Key key = keys.get(scripthash);
                synchronized (this) {
                    if (!history.isEmpty() && key.index > used[key.branch]) {
                        used[key.branch] = key.index;
                        grew = true;
                    }
                }
            }
            if (!grew) break;
            synchronized (this) {
                deriveUpToGap();
            }
        }
        List<String> watchedScripthashes;
        synchronized (this) {
            watchedScripthashes = new ArrayList<>(watched.keySet());
        }
        histories(watchedScripthashes, secondOnly).values().forEach(heights::putAll);

        // new transactions fetched and their ids checked, and every transaction's confirmations checked by its Merkle proof
        Map<String, ElectrumTx> fetched = new HashMap<>();
        List<String> unknown = new ArrayList<>();
        synchronized (this) {
            for (String txid : heights.keySet()) if (!transactions.containsKey(txid)) unknown.add(txid);
        }
        List<String> fromFirst = new ArrayList<>();
        List<String> fromSecond = new ArrayList<>();
        for (String txid : unknown) (secondOnly.contains(txid) ? fromSecond : fromFirst).add(txid);
        List<Object[]> params = new ArrayList<>();
        for (String txid : fromFirst) params.add(new Object[]{txid});
        List<JsonElement> raw = network.callAll("blockchain.transaction.get", params);
        for (int i = 0; i < fromFirst.size(); i++) {
            ElectrumTx tx = ElectrumTx.parse(raw.get(i).getAsString(), zcash);
            if (!tx.getTxid().equals(fromFirst.get(i))) throw new LyingServerException("A server sent another transaction than " + fromFirst.get(i));
            fetched.put(fromFirst.get(i), tx);
        }
        ElectrumClient second = network.getSecondClient();
        if (!fromSecond.isEmpty() && second != null) {
            List<Object[]> secondParams = new ArrayList<>();
            for (String txid : fromSecond) secondParams.add(new Object[]{txid});
            List<JsonElement> secondRaw = second.callAll("blockchain.transaction.get", secondParams);
            network.noteAnswered(second);
            for (int i = 0; i < fromSecond.size(); i++) {
                ElectrumTx tx = ElectrumTx.parse(secondRaw.get(i).getAsString(), zcash);
                if (!tx.getTxid().equals(fromSecond.get(i))) throw new LyingServerException("A server sent another transaction than " + fromSecond.get(i));
                fetched.put(fromSecond.get(i), tx);
            }
        }
        // coins confirmed before the checkpoint need their block's header first
        Set<Integer> old = new HashSet<>();
        for (int height : heights.values()) if (height > 0 && height < network.getHeaderChain().getCheckpointHeight()) old.add(height);
        try {
            network.fetchOldHeaders(old);
        } catch (ElectrumHeaderChain.WrongHeaderException e) {
            throw new LyingServerException(e.getMessage());
        } catch (ElectrumException e) {
            log.warn("Couldn't check {} transactions older than the checkpoint yet: {}", displayName(), e.getMessage());
        }
        Map<String, Integer> confirmations = new HashMap<>();
        for (Map.Entry<String, Integer> entry : heights.entrySet()) confirmations.put(entry.getKey(), confirmations(entry.getKey(), entry.getValue()));
        synchronized (this) {
            // gone in a reorganization, or dropped before confirming; one sent while the servers were asked stays until they list it
            transactions.entrySet().removeIf(entry -> !heights.containsKey(entry.getKey()) && entry.getValue().added < started);
            for (Map.Entry<String, Integer> entry : heights.entrySet()) {
                Known known = transactions.get(entry.getKey());
                if (known == null) {
                    ElectrumTx tx = fetched.get(entry.getKey());
                    if (tx == null) continue; // known when asked, then dropped meanwhile: the next refresh fetches it again
                    known = new Known(tx, entry.getValue());
                    transactions.put(entry.getKey(), known);
                }
                known.height = entry.getValue();
                known.confirmations = confirmations.get(entry.getKey());
            }
            save();
        }
    }

    /**
     * Watches an address the wallet has no key for, such as a swap lock or escrow: its payments
     * and spends are followed from the next refresh on (earlier ones included).
     */
    public synchronized void watch(byte[] script) {
        if (watched.putIfAbsent(scripthash(script), script.clone()) == null) save();
    }

    public synchronized boolean isOwned(byte[] script) {
        return keyFor(script) != null;
    }

    public synchronized boolean isWatched(byte[] script) {
        return watched.containsKey(scripthash(script));
    }

    // the key of one of the wallet's own output scripts, for signing
    @Nullable
    synchronized ECKey getKey(byte[] script) {
        Key key = keyFor(script);
        return key == null ? null : key.key;
    }

    /**
     * An address never handed out before, so two offers or trades never share one.
     */
    public synchronized String newAddress() {
        issued[RECEIVE] = Math.max(issued[RECEIVE], used[RECEIVE]) + 1;
        deriveUpToGap();
        save();
        return keyAt(RECEIVE, issued[RECEIVE]).address;
    }

    /**
     * A change output script never handed out before.
     */
    /**
     * A new change address (with its key), such as the key a trader puts into a trade's escrow,
     * so it stays out of the addresses offered for receiving.
     */
    public synchronized String newChangeAddress() {
        issued[CHANGE] = Math.max(issued[CHANGE], used[CHANGE]) + 1;
        deriveUpToGap();
        save();
        return keyAt(CHANGE, issued[CHANGE]).address;
    }

    /**
     * The wallet's key with this public key, or null if it has none.
     */
    @Nullable
    public synchronized ECKey getKeyForPublicKey(byte[] pubKey) {
        for (Key key : keysByScripthash.values()) if (Arrays.equals(key.key.getPubKey(), pubKey)) return key.key;
        return null;
    }

    public synchronized byte[] newChangeScript() {
        issued[CHANGE] = Math.max(issued[CHANGE], used[CHANGE]) + 1;
        deriveUpToGap();
        save();
        return keyAt(CHANGE, issued[CHANGE]).script.clone();
    }

    /**
     * The ids of the transactions that pay or spend the wallet's or watched addresses, oldest first.
     */
    public synchronized List<String> getKnownTxids() {
        List<Known> list = new ArrayList<>(transactions.values());
        list.sort(Comparator.comparingInt((Known known) -> known.height > 0 ? known.height : Integer.MAX_VALUE).thenComparingLong(known -> known.firstSeen));
        List<String> txids = new ArrayList<>();
        for (Known known : list) txids.add(known.tx.getTxid());
        return txids;
    }

    @Nullable
    public synchronized KnownTx getKnownTx(String txid) {
        Known known = transactions.get(txid.toLowerCase(Locale.ROOT));
        if (known == null) return null;
        byte[] header = known.confirmations > 0 ? network.getHeaderChain().getHeader(known.height) : null;
        return new KnownTx(known.tx, known.confirmations > 0 ? known.height : 0, known.confirmations, header == null ? known.firstSeen : Utils.readUint32(header, 68));
    }

    /**
     * The unspent outputs of the wallet's and watched addresses, as of the last refresh.
     */
    public synchronized List<Output> getUnspentOutputs() {
        Set<String> spent = spentOutpoints();
        List<Output> list = new ArrayList<>();
        for (Known known : transactions.values()) {
            List<ElectrumTx.Output> outputs = known.tx.getOutputs();
            for (int vout = 0; vout < outputs.size(); vout++) {
                byte[] script = outputs.get(vout).getScript();
                if (spent.contains(known.tx.getTxid() + ":" + vout) || (keyFor(script) == null && !isWatched(script))) continue;
                list.add(new Output(known.tx.getTxid(), vout, outputs.get(vout).getAmount(), script, known.confirmations));
            }
        }
        return list;
    }

    /**
     * Any transaction by its id, from the servers, its id checked here.
     */
    public ElectrumTx fetchTransaction(String txid) throws ElectrumException {
        Known known;
        synchronized (this) {
            known = transactions.get(txid.toLowerCase(Locale.ROOT));
        }
        if (known != null) return known.tx;
        ElectrumTx tx = ElectrumTx.parse(network.call("blockchain.transaction.get", txid).getAsString(), zcash);
        if (!tx.getTxid().equalsIgnoreCase(txid)) {
            network.distrustLastAnswered();
            throw new ElectrumException("A server sent another transaction than " + txid);
        }
        return tx;
    }

    /**
     * Whether an output of any transaction is unspent, as a node's gettxout: its amount, script
     * and confirmations (checked by its Merkle proof), or null if it's spent or unknown.
     */
    @Nullable
    public Output getTxOut(String txid, int vout) throws ElectrumException {
        ElectrumTx tx;
        try {
            tx = fetchTransaction(txid);
        } catch (ElectrumException e) {
            if (!network.getClients().isEmpty() && e.getMessage() != null && e.getMessage().contains("refused")) return null; // unknown to the server
            throw e;
        }
        if (vout < 0 || vout >= tx.getOutputs().size()) return null;
        ElectrumTx.Output output = tx.getOutputs().get(vout);
        for (JsonElement item : network.call("blockchain.scripthash.listunspent", scripthash(output.getScript())).getAsJsonArray()) {
            JsonObject unspent = item.getAsJsonObject();
            if (!unspent.get("tx_hash").getAsString().equalsIgnoreCase(txid) || unspent.get("tx_pos").getAsInt() != vout) continue;
            int confirmations;
            try {
                confirmations = network.getConfirmations(txid, unspent.get("height").getAsInt());
            } catch (ElectrumException e) {
                log.warn("Not counting {} as confirmed: {}", txid, e.getMessage());
                confirmations = 0;
            }
            synchronized (this) {
                if (spentOutpoints().contains(txid.toLowerCase(Locale.ROOT) + ":" + vout)) return null; // spent by a transaction of this wallet the server hasn't seen
            }
            return new Output(txid.toLowerCase(Locale.ROOT), vout, output.getAmount(), output.getScript(), confirmations);
        }
        return null;
    }

    /**
     * Sends a signed transaction, and counts it straight away if it touches the wallet.
     *
     * @return its id
     */
    public synchronized String broadcast(String hex) throws ElectrumException {
        ElectrumTx tx = ElectrumTx.parse(hex, zcash);
        String txid = network.call("blockchain.transaction.broadcast", hex).getAsString();
        if (!txid.equalsIgnoreCase(tx.getTxid())) throw new ElectrumException("The server reported another transaction id than " + tx.getTxid());
        transactions.putIfAbsent(tx.getTxid(), new Known(tx, 0));
        for (ElectrumTx.Output output : tx.getOutputs()) {
            Key key = keyFor(output.getScript());
            if (key != null && key.index > used[key.branch]) used[key.branch] = key.index;
        }
        deriveUpToGap();
        save();
        return tx.getTxid();
    }

    // each address's history (transaction id → height), asked for only for the addresses whose status changed since last time;
    // where a second server's status differs, its history is asked for too and what it adds is kept (noted in secondOnly)
    private Map<String, Map<String, Integer>> histories(List<String> scripthashes, Set<String> secondOnly) throws ElectrumException {
        Map<String, String> statuses = network.getStatuses(scripthashes);
        Map<String, Map<String, Integer>> result = new HashMap<>();
        List<String> changed = new ArrayList<>();
        synchronized (this) {
            for (String scripthash : scripthashes) {
                String status = statuses.get(scripthash);
                Map<String, Integer> cached = histories.get(scripthash);
                if (status == null) result.put(scripthash, new LinkedHashMap<>());
                else if (cached != null && status.equals(historyStatuses.get(scripthash))) result.put(scripthash, cached);
                else changed.add(scripthash);
            }
        }
        List<Object[]> params = new ArrayList<>();
        for (String scripthash : changed) params.add(new Object[]{scripthash});
        List<JsonElement> answers = network.callAll("blockchain.scripthash.get_history", params);
        for (int i = 0; i < changed.size(); i++) result.put(changed.get(i), readHistory(answers.get(i)));
        synchronized (this) {
            for (String scripthash : scripthashes) {
                histories.put(scripthash, result.get(scripthash));
                historyStatuses.put(scripthash, statuses.get(scripthash));
            }
        }
        compareWithSecondServer(scripthashes, statuses, result, secondOnly);
        return result;
    }

    // adds to each address's history the transactions a second server lists that the first left out
    private void compareWithSecondServer(List<String> scripthashes, Map<String, String> statuses, Map<String, Map<String, Integer>> result,
                                         Set<String> secondOnly) {
        ElectrumClient second = network.getSecondClient();
        if (second == null || scripthashes.isEmpty()) return;
        try {
            Map<String, String> secondStatuses = network.getSecondStatuses(scripthashes);
            if (secondStatuses == null) return;
            List<String> differing = new ArrayList<>();
            for (String scripthash : scripthashes) {
                if (!Objects.equals(statuses.get(scripthash), secondStatuses.get(scripthash))) differing.add(scripthash);
            }
            if (differing.isEmpty()) return;
            List<Object[]> params = new ArrayList<>();
            for (String scripthash : differing) params.add(new Object[]{scripthash});
            List<JsonElement> answers = second.callAll("blockchain.scripthash.get_history", params);
            network.noteAnswered(second);
            for (int i = 0; i < differing.size(); i++) {
                Map<String, Integer> merged = new LinkedHashMap<>(result.get(differing.get(i)));
                for (Map.Entry<String, Integer> entry : readHistory(answers.get(i)).entrySet()) {
                    Integer height = merged.get(entry.getKey());
                    if (height == null) {
                        merged.put(entry.getKey(), entry.getValue());
                        secondOnly.add(entry.getKey());
                        log.info("{} server {} lists transaction {} that {} didn't", displayName(), second.getServer(),
                                entry.getKey(), network.getClients().get(0).getServer());
                    } else if (height <= 0 && entry.getValue() > 0) {
                        merged.put(entry.getKey(), entry.getValue()); // confirmed, as far as the second server has seen; its proof is checked
                    }
                }
                result.put(differing.get(i), merged);
            }
        } catch (ElectrumException e) {
            log.info("Couldn't compare {} histories with a second server: {}", displayName(), e.getMessage());
        }
    }

    private static Map<String, Integer> readHistory(JsonElement answer) {
        Map<String, Integer> history = new LinkedHashMap<>();
        for (JsonElement item : answer.getAsJsonArray()) {
            JsonObject entry = item.getAsJsonObject();
            history.put(entry.get("tx_hash").getAsString(), entry.get("height").getAsInt());
        }
        return history;
    }

    // a transaction's confirmations: its Merkle proof is checked once per block it's in, then counted from the checked headers
    private int confirmations(String txid, int height) {
        if (height <= 0) return 0;
        String blockHash = network.getHeaderChain().getBlockHash(height);
        synchronized (this) {
            if (blockHash != null && blockHash.equals(provenIn.get(txid))) return network.getHeaderChain().getTipHeight() - height + 1;
        }
        try {
            int confirmations = network.getConfirmations(txid, height);
            synchronized (this) {
                if (blockHash != null) provenIn.put(txid, blockHash);
            }
            return confirmations;
        } catch (ElectrumException e) {
            log.warn("Not counting {} as confirmed: {}", txid, e.getMessage());
            return 0;
        }
    }

    private Set<String> spentOutpoints() {
        Set<String> spent = new HashSet<>();
        for (Known known : transactions.values()) {
            for (ElectrumTx.Input input : known.tx.getInputs()) spent.add(input.getPrevTxid() + ":" + input.getPrevVout());
        }
        return spent;
    }

    private static int intOr(JsonObject json, String name, int fallback) {
        return json.has(name) ? json.get(name).getAsInt() : fallback;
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
        Set<String> spent = spentOutpoints();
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
            boolean touches = false;
            for (ElectrumTx.Input input : known.tx.getInputs()) {
                Long spent = outputAmounts.get(input.getPrevTxid() + ":" + input.getPrevVout());
                if (spent != null) {
                    amount -= spent;
                    touches = true;
                }
            }
            for (int vout = 0; vout < known.tx.getOutputs().size(); vout++) {
                Long received = outputAmounts.get(known.tx.getTxid() + ":" + vout);
                if (received != null) {
                    amount += received;
                    touches = true;
                }
            }
            if (!touches) continue; // only pays or spends watched addresses
            byte[] header = known.confirmations > 0 ? network.getHeaderChain().getHeader(known.height) : null;
            list.add(new WalletTx(known.tx.getTxid(), amount, known.confirmations, header == null ? 0 : Utils.readUint32(header, 68)));
        }
        list.sort(Comparator.comparingInt((WalletTx tx) -> tx.getConfirmations() == 0 ? -1 : tx.getConfirmations())); // unconfirmed, then the newest
        return list;
    }

    /**
     * The fee rate to pay, in satoshis per virtual byte: the servers' estimate for confirmation within
     * about 2 blocks, and never less than what they relay. On BitcoinZ, whose fee is the same for
     * every payment (see {@link #feeFor}), 1.
     */
    public long getFeeRate() throws ElectrumException {
        if (zcash) return 1;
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
        return prepareSend(address, amount, sendAll, Set.of());
    }

    /**
     * The same, leaving out the given coins ("txid:vout"), such as coins reserved for an offer.
     */
    public synchronized PreparedSend prepareSend(String address, long amount, boolean sendAll, Set<String> excluded) throws ElectrumException {
        byte[] destination = addresses.toScriptPubKey(address);
        long feeRate = getFeeRate();
        List<Utxo> spendable = new ArrayList<>(getUtxos().stream()
                .filter(this::isSpendable)
                .filter(utxo -> !excluded.contains(utxo.getTxid().toLowerCase(Locale.ROOT) + ":" + utxo.getVout()))
                .toList());
        spendable.sort(Comparator.comparingLong(Utxo::getAmount).reversed());
        List<Utxo> chosen = new ArrayList<>();
        long total = 0;
        if (sendAll) {
            chosen.addAll(spendable);
            total = chosen.stream().mapToLong(Utxo::getAmount).sum();
            long fee = feeFor(chosen.size(), List.of(destination), feeRate);
            if (chosen.isEmpty() || total - fee < dust()) throw new ElectrumException("Not enough to pay the network fee");
            return sign(address, chosen, List.of(new ElectrumTx.Output(total - fee, destination)), fee, feeRate);
        }
        if (amount < dust()) throw new ElectrumException("The amount is too small to send");
        byte[] change = keyAt(CHANGE, used[CHANGE] + 1).script;
        for (Utxo utxo : spendable) {
            chosen.add(utxo);
            total += utxo.getAmount();
            long feeWithChange = feeFor(chosen.size(), List.of(destination, change), feeRate);
            if (total >= amount + feeWithChange + dust()) {
                return sign(address, chosen, List.of(new ElectrumTx.Output(amount, destination), new ElectrumTx.Output(total - amount - feeWithChange, change)), feeWithChange, feeRate);
            }
            long feeWithoutChange = feeFor(chosen.size(), List.of(destination), feeRate);
            if (total >= amount + feeWithoutChange) { // what's left over is too small for change, so it goes to the fee
                return sign(address, chosen, List.of(new ElectrumTx.Output(amount, destination)), total - amount, feeRate);
            }
        }
        throw new ElectrumException("Not enough " + displayName() + " in the wallet for this amount and its network fee");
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
        ElectrumTx tx = zcash ? ElectrumTx.signZcash(coins, outputs, nextBranchId()) : ElectrumTx.sign(coins, outputs);
        return new PreparedSend(address, outputs.get(0).getAmount(), fee, feeRate, tx);
    }

    /**
     * The network fee of a payment from {@code inputs} of the wallet's coins to outputs with these
     * scripts: the fee rate times its size, or on BitcoinZ the standard fee, the same for any
     * payment (ZIP 313, {@link BtczFees#DEFAULT_FEE}).
     */
    long feeFor(int inputs, List<byte[]> outputScripts, long feeRate) {
        if (zcash) return BtczFees.DEFAULT_FEE.longValueExact();
        return feeRate * ElectrumTx.estimateVsize(inputs, outputScripts);
    }

    // the smallest output nodes relay
    long dust() {
        return zcash ? BtczFees.DUST_THRESHOLD.longValueExact() : DUST;
    }

    /**
     * On BitcoinZ, the consensus branch id of the next block, which new signatures commit to.
     */
    public long nextBranchId() {
        return ((BitcoinZChainParams) network.getParams()).getBranchId(network.getHeaderChain().getTipHeight() + 1);
    }

    private String displayName() {
        return network.getParams().getDisplayName();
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
        String address = zcash ? addresses.p2pkh(hash) : addresses.p2wpkh(hash);
        byte[] script = addresses.toScriptPubKey(address);
        Key derived = new Key(branch, index, key, script, address);
        keysByScripthash.put(scripthash(script), derived);
        return derived;
    }

    private void deriveUpToGap() {
        for (int i = 0; i <= Math.max(used[RECEIVE], issued[RECEIVE]) + RECEIVE_GAP; i++) keyAt(RECEIVE, i);
        for (int i = 0; i <= Math.max(used[CHANGE], issued[CHANGE]) + CHANGE_GAP; i++) keyAt(CHANGE, i);
    }

    // how Electrum servers name an output script: its SHA-256, reversed, in hex
    static String scripthash(byte[] script) {
        return Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hash(script)));
    }

    // the seed words are kept like the nodes' wallet files: in the app's folder, readable only by this user
    private void save() {
        JsonObject saved = new JsonObject();
        saved.addProperty("coin", coin == null ? "BTCZ" : coin.name());
        saved.addProperty("words", String.join(" ", words));
        saved.addProperty("receiveUsed", used[RECEIVE]);
        saved.addProperty("changeUsed", used[CHANGE]);
        saved.addProperty("receiveIssued", issued[RECEIVE]);
        saved.addProperty("changeIssued", issued[CHANGE]);
        JsonArray watchedScripts = new JsonArray();
        for (byte[] script : watched.values()) watchedScripts.add(Utils.HEX.encode(script));
        saved.add("watched", watchedScripts);
        // what the servers said last time, so a restart only asks again about addresses whose history changed
        JsonObject cache = new JsonObject();
        JsonObject savedHistories = new JsonObject();
        for (Map.Entry<String, Map<String, Integer>> entry : histories.entrySet()) {
            String status = historyStatuses.get(entry.getKey());
            if (status == null) continue;
            JsonObject history = new JsonObject();
            history.addProperty("status", status);
            JsonObject heights = new JsonObject();
            entry.getValue().forEach(heights::addProperty);
            history.add("heights", heights);
            savedHistories.add(entry.getKey(), history);
        }
        cache.add("histories", savedHistories);
        JsonObject savedTransactions = new JsonObject();
        for (Map.Entry<String, Known> entry : transactions.entrySet()) {
            JsonObject tx = new JsonObject();
            tx.addProperty("hex", entry.getValue().tx.getHex());
            tx.addProperty("height", entry.getValue().height);
            tx.addProperty("firstSeen", entry.getValue().firstSeen);
            String block = provenIn.get(entry.getKey());
            if (block != null) tx.addProperty("provenIn", block);
            savedTransactions.add(entry.getKey(), tx);
        }
        cache.add("transactions", savedTransactions);
        saved.add("cache", cache);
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
            log.error("Couldn't save the {} wallet to {}: {}", displayName(), file, e.getMessage());
        }
    }

    // an answer caught lying, so the server that gave it is dropped and the refresh tried again
    private static class LyingServerException extends ElectrumException {
        LyingServerException(String message) {
            super(message);
        }
    }
}
