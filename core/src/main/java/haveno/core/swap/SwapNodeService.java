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

package haveno.core.swap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haveno.common.UserThread;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.rpc.BtczRpcException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Utils;

/**
 * The node of a swap coin (Bitcoin Core or Litecoin Core): whether it can be reached and is
 * synced on the expected network, and the wallet calls atomic swaps need. The app keeps its coins
 * in its own wallet on the node ("exchangez"), and watches swap and escrow addresses in a second,
 * watch-only wallet ("exchangez-watch"), since a wallet that holds keys cannot watch an address
 * without them. Both are created or loaded when the node is first seen synced.
 *
 * Without an RPC password the service reports NOT_CONFIGURED and never contacts a node, so
 * swaps in that coin are not offered.
 */
@Slf4j
public class SwapNodeService {

    public static final String WALLET = "exchangez";
    public static final String WATCH_WALLET = "exchangez-watch";

    // node error codes for wallets, from src/rpc/protocol.h in Bitcoin Core
    private static final int RPC_WALLET_NOT_FOUND = -18;
    private static final int RPC_WALLET_ALREADY_LOADED = -35;
    private static final int RPC_WALLET_ERROR = -4;

    private final SwapCoin coin;
    private final BtczRpcConfig rpcConfig;
    private final String expectedChain;
    private final Duration pollInterval;
    private final BtczRpcClient nodeClient;
    private final BtczRpcClient walletClient;
    private final BtczRpcClient watchClient;
    private final ObjectProperty<BtczNodeStatus> status = new SimpleObjectProperty<>(BtczNodeStatus.CONNECTING);
    private volatile BtczNodeStatus lastStatus = BtczNodeStatus.CONNECTING;
    private volatile boolean walletsReady;
    private volatile Boolean watchWalletHasDescriptors;
    private ScheduledExecutorService executor;

    public SwapNodeService(SwapCoin coin, BtczRpcConfig rpcConfig, String btczNetwork, Duration pollInterval) {
        this.coin = Objects.requireNonNull(coin);
        this.rpcConfig = rpcConfig.withNodeName(coin.getDisplayName());
        this.expectedChain = coin.getExpectedChain(btczNetwork);
        this.pollInterval = Objects.requireNonNull(pollInterval);
        this.nodeClient = new BtczRpcClient(this.rpcConfig);
        this.walletClient = new BtczRpcClient(this.rpcConfig.withWallet(WALLET));
        this.watchClient = new BtczRpcClient(this.rpcConfig.withWallet(WATCH_WALLET));
    }

    public SwapCoin getCoin() {
        return coin;
    }

    /**
     * Returns true if an RPC password is set, i.e. the user has set up a node for this coin.
     */
    public boolean isConfigured() {
        return !rpcConfig.getPassword().isEmpty();
    }

    /**
     * The chain name the node must report ("main", "test" or "regtest").
     */
    public String getExpectedChain() {
        return expectedChain;
    }

    // -------------------------------------- node status ---------------------------------------

    /**
     * Starts checking the node. Calling it again has no effect.
     */
    public synchronized void start() {
        if (executor != null) return;
        if (!isConfigured()) {
            log.info("No {} node configured", coin.getDisplayName());
            update(BtczNodeStatus.NOT_CONFIGURED);
            return;
        }
        log.info("Checking {} node at {} every {} seconds", coin.getDisplayName(), rpcConfig.getUrl(), pollInterval.toSeconds());
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "SwapNodeService-" + coin);
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::poll, 0, pollInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Stops checking the node, waiting up to 5 seconds for a check in progress to end.
     */
    public synchronized void shutDown() {
        if (executor == null) return;
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) log.warn("{} node check did not stop within 5 seconds", coin.getDisplayName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor = null;
    }

    /**
     * The latest status, as a JavaFX property updated on the user thread, for the UI to bind to.
     */
    public ReadOnlyObjectProperty<BtczNodeStatus> statusProperty() {
        return status;
    }

    /**
     * The latest status, safe to read from any thread.
     */
    public BtczNodeStatus getStatus() {
        return lastStatus;
    }

    /**
     * Returns true when the node is synced and the app's wallets on it are loaded.
     */
    public boolean isReady() {
        return lastStatus.isUsable() && walletsReady;
    }

    /**
     * Checks the node once, loads or creates the app's wallets once it is synced, and returns
     * the result. Normally called by the background thread.
     */
    public BtczNodeStatus poll() {
        BtczNodeStatus next;
        try {
            BtczChainInfo info = getChainInfo();
            if (!expectedChain.equals(info.getChain())) {
                next = new BtczNodeStatus(BtczNodeStatus.State.WRONG_NETWORK, null,
                        coin.getDisplayName() + " node is on chain '" + info.getChain() + "' but the app expects '" + expectedChain + "'");
            } else {
                next = new BtczNodeStatus(info.isSynced() ? BtczNodeStatus.State.SYNCED : BtczNodeStatus.State.SYNCING, info, null);
                if (info.isSynced() && !walletsReady) {
                    loadOrCreateWallet(WALLET, false);
                    loadOrCreateWallet(WATCH_WALLET, true);
                    walletsReady = true;
                }
            }
        } catch (BtczRpcException e) {
            if (e.isWarmingUp()) next = new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, e.getMessage());
            else if (e.isConnectionError()) next = new BtczNodeStatus(BtczNodeStatus.State.OFFLINE, null, e.getMessage());
            else next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.getMessage());
        } catch (RuntimeException e) {
            next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.toString());
        }
        if (next.getState() == BtczNodeStatus.State.OFFLINE) walletsReady = false; // the node may have restarted without them
        update(next);
        return next;
    }

    private void update(BtczNodeStatus next) {
        BtczNodeStatus previous = lastStatus;
        lastStatus = next;
        if (previous.getState() != next.getState()) {
            if (next.getMessage() == null) log.info("{} node is {}", coin.getDisplayName(), next.getState());
            else log.warn("{} node is {}: {}", coin.getDisplayName(), next.getState(), next.getMessage());
        }
        UserThread.execute(() -> status.set(next));
    }

    /**
     * The node's view of its chain, from getblockchaininfo.
     */
    public BtczChainInfo getChainInfo() {
        JsonObject info = nodeClient.call("getblockchaininfo").getAsJsonObject();
        return new BtczChainInfo(info.get("chain").getAsString(), info.get("blocks").getAsLong(), info.get("headers").getAsLong(),
                info.get("verificationprogress").getAsDouble());
    }

    public long getBlockCount() {
        return nodeClient.call("getblockcount").getAsLong();
    }

    // loads the wallet, creating it the first time; a watch-only wallet holds no keys
    private void loadOrCreateWallet(String name, boolean watchOnly) {
        for (JsonElement loaded : nodeClient.call("listwallets").getAsJsonArray()) {
            if (name.equals(loaded.getAsString())) return;
        }
        try {
            nodeClient.call("loadwallet", name);
            log.info("Loaded {} wallet '{}'", coin.getDisplayName(), name);
        } catch (BtczRpcException e) {
            Integer code = e.getRpcErrorCode();
            if (code != null && code == RPC_WALLET_ALREADY_LOADED) return;
            if (code == null || code != RPC_WALLET_NOT_FOUND) throw e;
            // createwallet name disable_private_keys blank passphrase avoid_reuse descriptors load_on_startup
            try {
                nodeClient.call("createwallet", name, watchOnly, watchOnly, "", false, true, true);
            } catch (BtczRpcException createError) {
                // Litecoin Core 0.21 has only the older (legacy) wallets
                if (createError.getRpcErrorCode() == null || createError.getRpcErrorCode() != BtczRpcException.RPC_MISC_ERROR
                        && createError.getRpcErrorCode() != RPC_WALLET_ERROR) throw createError;
                if (!createError.getMessage().contains("Descriptor wallets not supported")) throw createError;
                nodeClient.call("createwallet", name, watchOnly, watchOnly, "", false, false, true);
            }
            log.info("Created {} wallet '{}'{}", coin.getDisplayName(), name, watchOnly ? " (watch-only)" : "");
        }
    }

    // whether the watch-only wallet is a descriptor wallet, which watches addresses through importdescriptors
    private boolean isDescriptorWatchWallet() {
        Boolean descriptors = watchWalletHasDescriptors;
        if (descriptors == null) {
            JsonObject info = watchClient.call("getwalletinfo").getAsJsonObject();
            descriptors = info.has("descriptors") && info.get("descriptors").getAsBoolean();
            watchWalletHasDescriptors = descriptors;
        }
        return descriptors;
    }

    // ----------------------------------------- wallet -----------------------------------------

    /**
     * The app wallet's spendable balance, in the coin's smallest units.
     */
    public long getAvailableBalance() {
        return SwapCoin.toSatoshis(getBalances().get("trusted"));
    }

    /**
     * Incoming funds the app wallet cannot spend yet, in the coin's smallest units.
     */
    public long getPendingBalance() {
        JsonObject mine = getBalances();
        return SwapCoin.toSatoshis(mine.get("untrusted_pending")) + SwapCoin.toSatoshis(mine.get("immature"));
    }

    private JsonObject getBalances() {
        return walletClient.call("getbalances").getAsJsonObject().getAsJsonObject("mine");
    }

    /**
     * A new receiving address of the app wallet (native SegWit).
     */
    public String getNewAddress() {
        return walletClient.call("getnewaddress", "", "bech32").getAsString();
    }

    /**
     * Sends from the app wallet, the node choosing the fee, and returns the transaction id.
     */
    public String send(String address, long satoshis) {
        return walletClient.call("sendtoaddress", address, SwapCoin.toCoinString(satoshis)).getAsString();
    }

    /**
     * Starts watching an address the app has no key for, such as a swap or escrow address, from
     * now on (earlier payments to it are not looked for).
     */
    public void watchAddress(String address) {
        if (!isDescriptorWatchWallet()) {
            // importaddress address label rescan
            watchClient.call("importaddress", address, "", false);
            return;
        }
        String descriptor = nodeClient.call("getdescriptorinfo", "addr(" + address + ")").getAsJsonObject().get("descriptor").getAsString();
        JsonObject request = new JsonObject();
        request.addProperty("desc", descriptor);
        request.addProperty("timestamp", "now");
        JsonArray requests = new JsonArray();
        requests.add(request);
        JsonObject result = watchClient.call("importdescriptors", requests).getAsJsonArray().get(0).getAsJsonObject();
        if (!result.get("success").getAsBoolean()) throw new IllegalStateException("Could not watch " + address + ": " + result);
    }

    /**
     * Unspent outputs paying a watched address with at least the given confirmations.
     */
    public List<SwapOutput> getWatchedOutputs(String address, int minConfirmations) {
        JsonArray addresses = new JsonArray();
        addresses.add(address);
        List<SwapOutput> outputs = new ArrayList<>();
        for (JsonElement element : watchClient.call("listunspent", minConfirmations, 9999999, addresses).getAsJsonArray()) {
            JsonObject output = element.getAsJsonObject();
            outputs.add(new SwapOutput(output.get("txid").getAsString(), output.get("vout").getAsInt(), output.get("scriptPubKey").getAsString(),
                    SwapCoin.toSatoshis(output.get("amount")), output.get("confirmations").getAsInt()));
        }
        return outputs;
    }

    /**
     * The confirmations of a transaction of either app wallet: 0 while in the mempool, -1 if
     * the node does not know it.
     */
    public int getConfirmations(String txid) {
        for (BtczRpcClient client : List.of(walletClient, watchClient)) {
            try {
                return client.call("gettransaction", txid, true).getAsJsonObject().get("confirmations").getAsInt();
            } catch (BtczRpcException e) {
                if (e.getRpcErrorCode() == null || e.getRpcErrorCode() != BtczRpcException.RPC_INVALID_ADDRESS_OR_KEY) throw e;
            }
        }
        return -1;
    }

    /**
     * The raw hex of a transaction of either app wallet.
     *
     * @throws IllegalArgumentException if neither wallet knows it
     */
    public String getTransactionHex(String txid) {
        for (BtczRpcClient client : List.of(walletClient, watchClient)) {
            try {
                return client.call("gettransaction", txid, true).getAsJsonObject().get("hex").getAsString();
            } catch (BtczRpcException e) {
                if (e.getRpcErrorCode() == null || e.getRpcErrorCode() != BtczRpcException.RPC_INVALID_ADDRESS_OR_KEY) throw e;
            }
        }
        throw new IllegalArgumentException(coin.getDisplayName() + " wallets do not know transaction " + txid);
    }

    /**
     * The pay-to-witness-script-hash address of a script, such as a swap lock.
     */
    public String getWitnessScriptAddress(byte[] script) {
        JsonObject segwit = nodeClient.call("decodescript", Utils.HEX.encode(script)).getAsJsonObject().getAsJsonObject("segwit");
        // Litecoin Core 0.21 lists it in an "addresses" array, as older Bitcoin Core did
        if (segwit.has("address")) return segwit.get("address").getAsString();
        return segwit.getAsJsonArray("addresses").get(0).getAsString();
    }

    /**
     * The output script that pays an address.
     *
     * @throws IllegalArgumentException if the node does not take the address
     */
    public byte[] getScriptPubKey(String address) {
        JsonObject info = nodeClient.call("validateaddress", address).getAsJsonObject();
        if (!info.get("isvalid").getAsBoolean()) throw new IllegalArgumentException("Not a " + coin.getDisplayName() + " address: " + address);
        return Utils.HEX.decode(info.get("scriptPubKey").getAsString());
    }

    /**
     * The witness of an input, such as a swap claim's signature, secret, flag and script.
     */
    public List<byte[]> getInputWitness(String txHex, int inputIndex) {
        JsonObject input = nodeClient.call("decoderawtransaction", txHex).getAsJsonObject().getAsJsonArray("vin").get(inputIndex).getAsJsonObject();
        List<byte[]> items = new ArrayList<>();
        if (input.has("txinwitness")) {
            for (JsonElement item : input.getAsJsonArray("txinwitness")) items.add(Utils.HEX.decode(item.getAsString()));
        }
        return items;
    }

    // ---------------------------------------- deposits ----------------------------------------

    /**
     * A trader's deposit in this coin: pays the deposit to the escrow and this trader's share of
     * the trade fee to the fee addresses, funded and signed by the app wallet but not sent, so
     * the arbitrator can check it and broadcast it together with the other deposit. The coins it
     * spends stay locked in the wallet until it is broadcast or released.
     *
     * @param feeOutputs fee address and amount, in the coin's smallest units
     */
    public SwapDepositTx createDepositTransaction(String escrowAddress, long amount, Map<String, Long> feeOutputs) {
        JsonObject outputs = new JsonObject();
        Map<String, Long> totals = new LinkedHashMap<>();
        totals.put(escrowAddress, amount);
        for (Map.Entry<String, Long> fee : feeOutputs.entrySet()) totals.merge(fee.getKey(), fee.getValue(), Long::sum);
        for (Map.Entry<String, Long> output : totals.entrySet()) outputs.addProperty(output.getKey(), SwapCoin.toCoinString(output.getValue()));
        String unfunded = walletClient.call("createrawtransaction", new JsonArray(), outputs).getAsString();
        JsonObject options = new JsonObject();
        options.addProperty("lockUnspents", true);
        String funded = walletClient.call("fundrawtransaction", unfunded, options).getAsJsonObject().get("hex").getAsString();
        JsonObject signed = walletClient.call("signrawtransactionwithwallet", funded).getAsJsonObject();
        if (!signed.get("complete").getAsBoolean()) {
            releaseInputs(funded);
            throw new IllegalStateException(coin.getDisplayName() + " wallet could not sign the deposit: " + signed.get("errors"));
        }
        String hex = signed.get("hex").getAsString();
        return new SwapDepositTx(nodeClient.call("decoderawtransaction", hex).getAsJsonObject().get("txid").getAsString(), hex);
    }

    /**
     * Unlocks the coins a deposit that will not be sent would have spent.
     */
    public void releaseInputs(String txHex) {
        JsonArray outpoints = new JsonArray();
        for (JsonElement element : nodeClient.call("decoderawtransaction", txHex).getAsJsonObject().getAsJsonArray("vin")) {
            JsonObject input = element.getAsJsonObject();
            JsonObject outpoint = new JsonObject();
            outpoint.addProperty("txid", input.get("txid").getAsString());
            outpoint.addProperty("vout", input.get("vout").getAsInt());
            outpoints.add(outpoint);
        }
        try {
            walletClient.call("lockunspent", true, outpoints);
        } catch (BtczRpcException e) {
            // outputs that were never locked, or are already spent, have nothing to unlock
            log.info("{} wallet unlocked no coins for a deposit: {}", coin.getDisplayName(), e.getMessage());
        }
    }

    /**
     * Checks a deposit, as the arbitrator does before broadcasting it: it pays exactly the amount
     * to the escrow and each fee to its address, and the node would accept it now (valid
     * signatures, unspent inputs). Returns its transaction id.
     *
     * @throws IllegalArgumentException if it does not
     */
    public String verifyDepositTransaction(String txHex, byte[] escrowScriptPubKey, long amount, Map<String, Long> feeOutputs) {
        JsonObject tx = nodeClient.call("decoderawtransaction", txHex).getAsJsonObject();
        Map<String, Long> expected = new LinkedHashMap<>();
        expected.put(Utils.HEX.encode(escrowScriptPubKey), amount);
        for (Map.Entry<String, Long> fee : feeOutputs.entrySet()) expected.merge(Utils.HEX.encode(getScriptPubKey(fee.getKey())), fee.getValue(), Long::sum);
        Map<String, Long> paid = new LinkedHashMap<>();
        for (JsonElement element : tx.getAsJsonArray("vout")) {
            JsonObject output = element.getAsJsonObject();
            paid.merge(output.getAsJsonObject("scriptPubKey").get("hex").getAsString(), SwapCoin.toSatoshis(output.get("value")), Long::sum);
        }
        for (Map.Entry<String, Long> output : expected.entrySet()) {
            Long amountPaid = paid.get(output.getKey());
            if (amountPaid == null || amountPaid != output.getValue().longValue()) {
                throw new IllegalArgumentException(coin.getDisplayName() + " deposit pays " + amountPaid + " to " + output.getKey() + ", expected " + output.getValue());
            }
        }
        JsonArray hexes = new JsonArray();
        hexes.add(txHex);
        JsonObject accept = nodeClient.call("testmempoolaccept", hexes).getAsJsonArray().get(0).getAsJsonObject();
        if (!accept.get("allowed").getAsBoolean()) {
            throw new IllegalArgumentException(coin.getDisplayName() + " node would not accept the deposit: " + accept.get("reject-reason"));
        }
        return tx.get("txid").getAsString();
    }

    /**
     * Broadcasts a signed transaction and returns its id.
     */
    public String broadcast(String txHex) {
        return nodeClient.call("sendrawtransaction", txHex).getAsString();
    }
}
