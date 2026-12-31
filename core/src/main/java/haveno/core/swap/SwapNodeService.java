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
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.rpc.BtczRpcException;
import haveno.core.locale.Res;
import haveno.core.btcz.wallet.ReserveWallet;
import haveno.core.swap.electrum.ElectrumSwapNode;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javax.annotation.Nullable;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Utils;

/**
 * The node of a swap coin (Bitcoin Core or Litecoin Core): whether it can be reached and is
 * synced on the expected network, and the wallet calls atomic swaps need. The app keeps its coins
 * in its own wallet on the node ("exchangez"), or in an existing wallet of the trader's named by
 * btcNodeWallet or ltcNodeWallet, and watches swap and escrow addresses in a second, watch-only
 * wallet ("exchangez-watch"), since a wallet that holds keys cannot watch an address without
 * them. They are created (the app's own) or loaded when the node is first seen synced.
 *
 * Without an RPC password the service reports NOT_CONFIGURED and never contacts a node, so
 * swaps in that coin are not offered.
 */
@Slf4j
public class SwapNodeService implements ReserveWallet {

    public static final String WALLET = "exchangez";
    public static final String WATCH_WALLET = "exchangez-watch";
    private static final int RPC_VERIFY_ALREADY_IN_CHAIN = -27;

    // node error codes for wallets, from src/rpc/protocol.h in Bitcoin Core
    private static final int RPC_WALLET_NOT_FOUND = -18;
    private static final int RPC_WALLET_ALREADY_LOADED = -35;
    private static final int RPC_WALLET_ERROR = -4;

    private final SwapCoin coin;
    private final BtczRpcConfig rpcConfig;
    private final String expectedChain;
    private final Duration pollInterval;
    private final BtczRpcClient nodeClient;
    private final String walletName; // the wallet that holds the trader's coins: the app's own, or one named by btcNodeWallet or ltcNodeWallet
    private final boolean existingWallet;
    private final BtczRpcClient walletClient;
    private final BtczRpcClient watchClient;
    private final ObjectProperty<BtczNodeStatus> status = new SimpleObjectProperty<>(BtczNodeStatus.CONNECTING);
    private volatile BtczNodeStatus lastStatus = BtczNodeStatus.CONNECTING;
    private volatile boolean walletsReady;
    private volatile Boolean watchWalletHasDescriptors;
    private ScheduledExecutorService executor;
    @Nullable
    private SwapManagedNode managedNode; // the node the app runs for the user, if it runs one
    @Nullable
    private SwapSnapshot snapshot; // a fresh Bitcoin node the app runs starts from a snapshot
    @Nullable
    private ElectrumSwapNode publicServers; // the stand-in for a node, when the user reaches the coin through public servers
    private volatile boolean nodeOnHold; // ExchangeZ: the node the app runs waits for the BitcoinZ node's sync

    public SwapNodeService(SwapCoin coin, BtczRpcConfig rpcConfig, String btczNetwork, Duration pollInterval) {
        this(coin, rpcConfig, btczNetwork, pollInterval, null);
    }

    /**
     * @param existingWalletName a wallet already on the node to use instead of the app's own, or
     *                           null or empty for the app's own (created the first time)
     */
    public SwapNodeService(SwapCoin coin, BtczRpcConfig rpcConfig, String btczNetwork, Duration pollInterval, @Nullable String existingWalletName) {
        this.coin = Objects.requireNonNull(coin);
        this.existingWallet = existingWalletName != null && !existingWalletName.isBlank();
        this.walletName = existingWallet ? existingWalletName.trim() : WALLET;
        if (WATCH_WALLET.equals(walletName)) throw new IllegalArgumentException("The " + coin.getDisplayName() + " wallet cannot be the app's watch-only wallet, " + WATCH_WALLET);
        this.rpcConfig = rpcConfig.withNodeName(coin.getDisplayName());
        this.expectedChain = coin.getExpectedChain(btczNetwork);
        this.pollInterval = Objects.requireNonNull(pollInterval);
        this.nodeClient = new BtczRpcClient(this.rpcConfig);
        this.walletClient = new BtczRpcClient(this.rpcConfig.withWallet(walletName));
        this.watchClient = new BtczRpcClient(this.rpcConfig.withWallet(WATCH_WALLET));
    }

    @Override
    public String getCoinCode() {
        return coin.name();
    }

    @Override
    public boolean isUsable() {
        return isReady();
    }

    public SwapCoin getCoin() {
        return coin;
    }

    /**
     * Lets the node service start and stop the node the app runs for this coin, and report its
     * download and start.
     */
    public SwapNodeService withManagedNode(@Nullable SwapManagedNode managedNode) {
        this.managedNode = managedNode;
        this.snapshot = managedNode == null ? null : SwapSnapshot.forNode(managedNode, rpcConfig).orElse(null);
        return this;
    }

    @Nullable
    public SwapManagedNode getManagedNode() {
        return managedNode;
    }

    /**
     * ExchangeZ: the coin is reached through public Electrum servers, by way of this stand-in for
     * a node (already answering), which stops with the node service.
     */
    public SwapNodeService withPublicServers(@Nullable ElectrumSwapNode publicServers) {
        this.publicServers = publicServers;
        return this;
    }

    @Nullable
    public ElectrumSwapNode getPublicServers() {
        return publicServers;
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
        start(false);
    }

    /**
     * ExchangeZ: starts checking the node; with holdNode, a node the app runs is not started until
     * releaseNode() (so it doesn't sync alongside the BitcoinZ node's first sync).
     */
    public synchronized void start(boolean holdNode) {
        if (executor != null) return;
        nodeOnHold = holdNode && managedNode != null;
        if (!isConfigured()) {
            log.info("No {} node configured", coin.getDisplayName());
            update(BtczNodeStatus.NOT_CONFIGURED);
            return;
        }
        if (managedNode != null && !nodeOnHold) managedNode.startInBackground();
        if (nodeOnHold) log.info("The {} node waits until the BitcoinZ node is synced", coin.getDisplayName());
        log.info("Checking {} node at {} every {} seconds", coin.getDisplayName(), rpcConfig.getUrl(), pollInterval.toSeconds());
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "SwapNodeService-" + coin);
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::poll, 0, pollInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * ExchangeZ: starts the node the app runs, if it was held back by start(true).
     */
    public synchronized void releaseNode() {
        if (!nodeOnHold) return;
        nodeOnHold = false;
        log.info("The BitcoinZ node is synced: starting the {} node", coin.getDisplayName());
        managedNode.startInBackground();
    }

    /**
     * ExchangeZ: asks the node the app runs to stop, without waiting.
     */
    public void requestNodeStop() {
        if (managedNode != null) managedNode.requestStop();
    }

    /**
     * Stops checking the node, waiting up to 5 seconds for a check in progress to end.
     */
    public synchronized void shutDown() {
        if (managedNode != null) managedNode.stop();
        if (publicServers != null) publicServers.stop();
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
        if (nodeOnHold) {
            update(new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, Res.get("swapNode.waitingForBtcz")));
            return lastStatus;
        }
        try {
            // a node loading the snapshot answers little else until it's done
            if (snapshot != null && snapshot.isLoading()) {
                update(new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, snapshot.getProgress()));
                return lastStatus;
            }
            BtczChainInfo info = getChainInfo();
            if (!expectedChain.equals(info.getChain())) {
                next = new BtczNodeStatus(BtczNodeStatus.State.WRONG_NETWORK, null,
                        coin.getDisplayName() + " node is on chain '" + info.getChain() + "' but the app expects '" + expectedChain + "'");
            } else {
                if (snapshot != null) snapshot.check(info);
                String snapshotProgress = snapshot == null ? null : snapshot.getProgress();
                next = new BtczNodeStatus(info.isSynced() ? BtczNodeStatus.State.SYNCED : BtczNodeStatus.State.SYNCING, info,
                        info.isSynced() ? null : snapshotProgress);
                if (info.isSynced() && !walletsReady) {
                    if (existingWallet) loadExistingWallet();
                    else loadOrCreateWallet(WALLET, false);
                    loadOrCreateWallet(WATCH_WALLET, true);
                    walletsReady = true;
                }
                String problem = walletsReady ? checkWalletCanSign() : null;
                if (problem != null) next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, info, problem);
            }
        } catch (BtczRpcException e) {
            // a node still loading its blocks answers "warming up" (code -28): show the step it is on, not an error
            if (e.isWarmingUp()) next = new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, BtczConnectionService.warmUpMessage(e));
            else if (e.isConnectionError() && managedNode != null) next = managedNodeStatus();
            else if (e.isConnectionError()) next = new BtczNodeStatus(BtczNodeStatus.State.OFFLINE, null, e.getMessage());
            else next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.getMessage());
        } catch (WalletProblem e) {
            next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.getMessage());
        } catch (RuntimeException e) {
            next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.toString());
        }
        if (next.getState() == BtczNodeStatus.State.OFFLINE) walletsReady = false; // the node may have restarted without them
        update(next);
        return next;
    }

    // a node the app runs does not answer while it downloads or starts, or after it failed
    private BtczNodeStatus managedNodeStatus() {
        if (managedNode.getPreparing() != null) return new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, managedNode.getPreparing());
        if (managedNode.getError() != null) return new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, managedNode.getError());
        if (managedNode.hasExited()) return new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, managedNode.getExitMessage());
        return new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, Res.get("btczNode.starting"));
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

    /**
     * The wallet that holds this trader's coins on the node: the app's own (exchangez), or an
     * existing one named by btcNodeWallet or ltcNodeWallet.
     */
    public String getWalletName() {
        return walletName;
    }

    public boolean isExistingWallet() {
        return existingWallet;
    }

    // a wallet problem the trader must fix on the node, in plain words for the status bar
    private static class WalletProblem extends RuntimeException {
        WalletProblem(String message) {
            super(message);
        }
    }

    // loads a wallet the trader already has on the node; the app never creates it
    private void loadExistingWallet() {
        for (JsonElement loaded : nodeClient.call("listwallets").getAsJsonArray()) {
            if (walletName.equals(loaded.getAsString())) return;
        }
        try {
            nodeClient.call("loadwallet", walletName);
            log.info("Loaded the existing {} wallet '{}'", coin.getDisplayName(), walletName);
        } catch (BtczRpcException e) {
            Integer code = e.getRpcErrorCode();
            if (code != null && code == RPC_WALLET_ALREADY_LOADED) return;
            if (code != null && code == RPC_WALLET_NOT_FOUND) {
                throw new WalletProblem("The " + coin.getDisplayName() + " node has no wallet named '" + walletName + "' (the " + coin.name().toLowerCase()
                        + "NodeWallet setting)");
            }
            throw e;
        }
    }

    /**
     * Why the app cannot sign with the trader's wallet, or null if it can: the app signs on its
     * own while it runs (reserving coins, locking, claiming before deadlines), so the wallet must
     * hold its keys and must not be locked with a passphrase.
     */
    @Nullable
    String checkWalletCanSign() {
        JsonObject info = walletClient.call("getwalletinfo").getAsJsonObject();
        if (info.has("private_keys_enabled") && !info.get("private_keys_enabled").getAsBoolean()) {
            return "The " + coin.getDisplayName() + " wallet '" + walletName + "' is watch-only, so ExchangeZ cannot sign with it. Use a wallet that holds its keys.";
        }
        // unlocked_until is only there for a wallet with a passphrase, and is 0 while it is locked
        if (info.has("unlocked_until") && info.get("unlocked_until").getAsLong() == 0) {
            return "The " + coin.getDisplayName() + " wallet '" + walletName + "' is locked with a passphrase. ExchangeZ signs on its own while it runs, "
                    + "so use a wallet without a passphrase.";
        }
        return null;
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
    /**
     * Copies the trader's wallet on the node safely while the node runs.
     *
     * @param destination a full path on the node's computer (the same computer when the node runs locally)
     */
    public void backupWallet(String destination) {
        walletClient.call("backupwallet", destination);
    }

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
     * The app wallet's coins set aside for offers and trades (outputs locked by their reserve
     * transactions), in the coin's smallest units: they stay in the wallet but cannot be sent.
     */
    public long getReservedBalance() {
        long total = 0;
        for (BtczOutpoint outpoint : listLockedOutputs()) {
            JsonObject output = getTxOut(outpoint.getTxid(), outpoint.getVout());
            if (output != null) total += SwapCoin.toSatoshis(output.get("value"));
        }
        return total;
    }

    /**
     * What the app wallet can send now: its spendable balance less what offers and trades have
     * set aside, in the coin's smallest units.
     */
    public long getSendableBalance() {
        return Math.max(0, getAvailableBalance() - getReservedBalance());
    }

    /**
     * A transaction from the app wallet, built and signed but not yet broadcast, so its exact
     * network fee can be shown before it is sent.
     */
    @Value
    public static class PreparedSend {
        String address;
        long amount; // what the address receives
        long fee;
        String txHex;
    }

    /**
     * Builds and signs a payment from the app wallet without broadcasting it, the node choosing
     * the fee from its estimate. With sendAll the whole sendable balance (getSendableBalance())
     * goes, the fee taken from it; otherwise the fee comes on top of the amount. Coins set aside
     * for offers and trades are never spent. Send it with send(PreparedSend).
     */
    public PreparedSend prepareSend(String address, long satoshis, boolean sendAll) {
        long amount = sendAll ? getSendableBalance() : satoshis;
        if (amount <= 0) throw new IllegalArgumentException("Nothing to send");
        if (!isValidAddress(address)) throw new IllegalArgumentException("Not a valid " + coin.getDisplayName() + " address: " + address);
        JsonObject rawOutputs = new JsonObject();
        rawOutputs.addProperty(address, SwapCoin.toCoinString(amount));
        String unfunded = walletClient.call("createrawtransaction", new JsonArray(), rawOutputs).getAsString();
        JsonObject options = new JsonObject();
        options.addProperty("change_type", "bech32");
        if (sendAll) {
            JsonArray subtractFrom = new JsonArray();
            subtractFrom.add(0);
            options.add("subtractFeeFromOutputs", subtractFrom);
        }
        JsonObject funded;
        try {
            funded = walletClient.call("fundrawtransaction", unfunded, options).getAsJsonObject();
        } catch (BtczRpcException e) {
            if (e.getMessage() != null && e.getMessage().contains("Insufficient funds")) {
                throw new IllegalStateException("Not enough " + coin.getDisplayName() + " to send " + SwapCoin.toCoinString(amount) + " plus the network fee", e);
            }
            throw e;
        }
        long fee = SwapCoin.toSatoshis(funded.get("fee"));
        JsonObject signed = walletClient.call("signrawtransactionwithwallet", funded.get("hex").getAsString()).getAsJsonObject();
        if (!signed.get("complete").getAsBoolean()) throw new IllegalStateException(coin.getDisplayName() + " wallet could not sign the payment: " + signed.get("errors"));
        long received = sendAll ? amount - fee : amount;
        return new PreparedSend(address, received, fee, signed.get("hex").getAsString());
    }

    /**
     * Broadcasts a payment from prepareSend() and returns its transaction id.
     */
    public String send(PreparedSend payment) {
        String txid = broadcast(payment.getTxHex());
        log.info("Sent {} {} to {} with a fee of {}: {}", SwapCoin.toCoinString(payment.getAmount()), coin.name(), payment.getAddress(),
                SwapCoin.toCoinString(payment.getFee()), txid);
        return txid;
    }

    /**
     * The app wallet's most recent transactions, newest last, as for the BitcoinZ wallet (the
     * node's amounts have the same 8 decimals).
     */
    public List<BtczWalletTx> listTransactions(int count) {
        if (count <= 0) throw new IllegalArgumentException("Invalid count: " + count);
        List<BtczWalletTx> txs = new ArrayList<>();
        for (JsonElement element : walletClient.call("listtransactions", "*", count, 0, false).getAsJsonArray()) {
            JsonObject tx = element.getAsJsonObject();
            txs.add(new BtczWalletTx(
                    tx.get("txid").getAsString(),
                    tx.get("category").getAsString(),
                    tx.has("address") && !tx.get("address").isJsonNull() ? tx.get("address").getAsString() : null,
                    BtczAmounts.fromJson(tx.get("amount")),
                    tx.has("fee") ? BtczAmounts.fromJson(tx.get("fee")) : null,
                    tx.has("confirmations") ? tx.get("confirmations").getAsLong() : 0,
                    tx.get("time").getAsLong()));
        }
        return txs;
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
     * Starts watching an address, also finding payments to it since the given time (seconds since
     * 1970) where the watch-only wallet can look back; a legacy watch-only wallet (Litecoin Core
     * 0.21) only watches from now on, since its rescan would read the whole chain.
     */
    public void watchAddressSince(String address, long sinceSeconds) {
        if (!isDescriptorWatchWallet()) {
            watchAddress(address);
            return;
        }
        String descriptor = nodeClient.call("getdescriptorinfo", "addr(" + address + ")").getAsJsonObject().get("descriptor").getAsString();
        JsonObject request = new JsonObject();
        request.addProperty("desc", descriptor);
        request.addProperty("timestamp", sinceSeconds);
        JsonArray requests = new JsonArray();
        requests.add(request);
        JsonObject result = watchClient.call("importdescriptors", requests).getAsJsonArray().get(0).getAsJsonObject();
        if (!result.get("success").getAsBoolean()) throw new IllegalStateException("Could not watch " + address + ": " + result);
    }

    /**
     * A transaction the watch-only wallet knows (it pays or spends a watched address), as the
     * node's gettransaction result: confirmations, time first seen, hex and more.
     */
    public Optional<JsonObject> getWatchedTransaction(String txid) {
        try {
            return Optional.of(watchClient.call("gettransaction", txid, true).getAsJsonObject());
        } catch (BtczRpcException e) {
            if (e.getRpcErrorCode() == null || e.getRpcErrorCode() != BtczRpcException.RPC_INVALID_ADDRESS_OR_KEY) throw e;
            return Optional.empty();
        }
    }

    /**
     * What a transaction pays an address, in the coin's smallest units.
     */
    public long getAmountPaidTo(String txHex, String address) {
        long total = 0;
        for (JsonElement element : decodeTransaction(txHex).getAsJsonArray("vout")) {
            JsonObject output = element.getAsJsonObject();
            JsonObject script = output.getAsJsonObject("scriptPubKey");
            boolean toAddress = script.has("address") && address.equals(script.get("address").getAsString());
            // Litecoin Core 0.21 lists an "addresses" array, as older Bitcoin Core did
            if (!toAddress && script.has("addresses")) {
                for (JsonElement listed : script.getAsJsonArray("addresses")) toAddress |= address.equals(listed.getAsString());
            }
            if (toAddress) total += SwapCoin.toSatoshis(output.get("value"));
        }
        return total;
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

    // how many recent transactions of each app wallet findSpendingTransaction() looks through
    private static final int SPEND_SEARCH_DEPTH = 500;

    /**
     * The transaction that spends an output of a watched address, such as an escrow payout or
     * a lock's claim, as its raw hex, if either app wallet has it.
     */
    public Optional<String> findSpendingTransaction(String txid, int vout) {
        Set<String> checked = new HashSet<>();
        for (BtczRpcClient client : List.of(watchClient, walletClient)) {
            for (JsonElement element : client.call("listtransactions", "*", SPEND_SEARCH_DEPTH, 0, true).getAsJsonArray()) {
                String candidate = element.getAsJsonObject().get("txid").getAsString();
                if (candidate.equalsIgnoreCase(txid) || !checked.add(candidate)) continue;
                String hex = client.call("gettransaction", candidate, true).getAsJsonObject().get("hex").getAsString();
                for (JsonElement input : decodeTransaction(hex).getAsJsonArray("vin")) {
                    JsonObject in = input.getAsJsonObject();
                    if (in.has("txid") && txid.equalsIgnoreCase(in.get("txid").getAsString()) && in.get("vout").getAsInt() == vout) return Optional.of(hex);
                }
            }
        }
        return Optional.empty();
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
     * Whether the node takes an address as valid on its chain.
     */
    public boolean isValidAddress(String address) {
        return nodeClient.call("validateaddress", address).getAsJsonObject().get("isvalid").getAsBoolean();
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

    // ---------------------------------------- reserve (proof of funds) ----------------------------------------

    // reserve transactions spend at most this many outputs, as on BitcoinZ
    static final int MAX_RESERVE_INPUTS = 50;

    /**
     * A reserve transaction for a swap trader whose security deposit is in this coin, as on
     * BitcoinZ: it spends confirmed coins of the app wallet, pays exactly the penalty outputs and
     * at least reserveAmount to the return address, and is signed but not sent, so the arbitrator
     * can broadcast it as the penalty if the trader backs out. The node chooses the fee, and any
     * change goes to a new address of the wallet. The outputs it spends are locked until released;
     * the node forgets locks when it restarts, so they are applied again (BtczReservedFundsService).
     *
     * @throws IllegalStateException if the wallet does not have enough confirmed coins
     */
    @Override
    public synchronized BtczReserveTx createReserveTransaction(BigInteger reserveAmount, Map<String, BigInteger> penaltyOutputs, String returnAddress) {
        if (reserveAmount.signum() <= 0) throw new IllegalArgumentException("Reserve amount must be positive: " + reserveAmount);
        BigInteger penaltyTotal = checkPenaltyOutputs(penaltyOutputs, returnAddress);
        if (!isMine(returnAddress)) throw new IllegalArgumentException("Return address is not in the " + coin.getDisplayName() + " app wallet: " + returnAddress);
        Map<String, BigInteger> outputs = new LinkedHashMap<>(penaltyOutputs);
        outputs.put(returnAddress, reserveAmount);
        JsonObject rawOutputs = new JsonObject();
        for (Map.Entry<String, BigInteger> output : outputs.entrySet()) rawOutputs.addProperty(output.getKey(), SwapCoin.toCoinString(output.getValue().longValueExact()));

        // only confirmed coins may be reserved, so the wallet's unconfirmed ones are locked while it picks
        List<BtczOutpoint> unconfirmed = new ArrayList<>();
        for (JsonElement element : walletClient.call("listunspent", 0, 0).getAsJsonArray()) unconfirmed.add(toOutpoint(element.getAsJsonObject()));
        lockOutputs(unconfirmed);
        String funded;
        try {
            String unfunded = walletClient.call("createrawtransaction", new JsonArray(), rawOutputs).getAsString();
            JsonObject options = new JsonObject();
            options.addProperty("lockUnspents", true);
            options.addProperty("change_type", "bech32");
            funded = walletClient.call("fundrawtransaction", unfunded, options).getAsJsonObject().get("hex").getAsString();
        } catch (BtczRpcException e) {
            if (e.getMessage() != null && e.getMessage().contains("Insufficient funds")) {
                throw new IllegalStateException("Not enough confirmed " + coin.getDisplayName() + " in the app wallet: need "
                        + SwapCoin.toCoinString(reserveAmount.add(penaltyTotal).longValueExact()) + " plus the network fee", e);
            }
            throw e;
        } finally {
            unlockOutputs(unconfirmed);
        }
        try {
            JsonObject signed = walletClient.call("signrawtransactionwithwallet", funded).getAsJsonObject();
            if (!signed.get("complete").getAsBoolean()) throw new IllegalStateException(coin.getDisplayName() + " wallet could not sign the reserve tx: " + signed.get("errors"));
            BtczReserveTx reserveTx = readReserveTransaction(signed.get("hex").getAsString(), penaltyOutputs, returnAddress, reserveAmount, 1);
            log.info("Created {} reserve tx {} spending {} outputs", coin.getDisplayName(), reserveTx.getTxid(), reserveTx.getInputs().size());
            return reserveTx;
        } catch (RuntimeException e) {
            releaseInputs(funded);
            throw e;
        }
    }

    /**
     * Checks a reserve transaction from a swap trader, as the arbitrator does before signing an
     * offer or starting a trade, using only this node's view of the chain: each input is a
     * distinct, unspent (even in the mempool), confirmed native SegWit output signed with
     * SIGHASH_ALL, so nobody can change its outputs; it pays exactly the penalty outputs and at
     * least minReturnAmount to the return address, has no time lock, and the node would accept
     * it now (valid signatures, a standard fee). It is not broadcast.
     *
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczReserveTx verifyReserveTransaction(String txHex, Map<String, BigInteger> expectedPenaltyOutputs, String returnAddress,
                                                  BigInteger minReturnAmount, int minConfirmations) {
        checkPenaltyOutputs(expectedPenaltyOutputs, returnAddress);
        if (minConfirmations < 1) throw new IllegalArgumentException("Reserve inputs must have at least 1 confirmation");
        BtczReserveTx reserveTx = readReserveTransaction(txHex, expectedPenaltyOutputs, returnAddress, minReturnAmount, minConfirmations);
        JsonArray hexes = new JsonArray();
        hexes.add(txHex);
        JsonObject accept = nodeClient.call("testmempoolaccept", hexes).getAsJsonArray().get(0).getAsJsonObject();
        if (!accept.get("allowed").getAsBoolean()) {
            throw new IllegalArgumentException(coin.getDisplayName() + " node would not accept the reserve tx: " + accept.get("reject-reason"));
        }
        return reserveTx;
    }

    // reads a signed reserve transaction and checks its inputs and outputs
    private BtczReserveTx readReserveTransaction(String txHex, Map<String, BigInteger> expectedPenaltyOutputs, String returnAddress,
                                                 BigInteger minReturnAmount, int minConfirmations) {
        JsonObject tx = nodeClient.call("decoderawtransaction", txHex).getAsJsonObject();
        String what = coin.getDisplayName() + " reserve tx";
        if (tx.get("locktime").getAsLong() != 0) throw new IllegalArgumentException(what + " has a time lock");

        JsonArray vin = tx.getAsJsonArray("vin");
        if (vin.size() == 0 || vin.size() > MAX_RESERVE_INPUTS) throw new IllegalArgumentException(what + " has " + vin.size() + " inputs");
        List<BtczOutpoint> inputs = new ArrayList<>();
        BigInteger inputAmount = checkSignedInputs(tx, what, minConfirmations, inputs);

        // outputs: exactly the penalty outputs, at least the return amount, and any change
        Map<String, BigInteger> paid = new HashMap<>();
        BigInteger outputAmount = BigInteger.ZERO;
        for (JsonElement element : tx.getAsJsonArray("vout")) {
            JsonObject output = element.getAsJsonObject();
            BigInteger value = BigInteger.valueOf(SwapCoin.toSatoshis(output.get("value")));
            paid.merge(output.getAsJsonObject("scriptPubKey").get("hex").getAsString(), value, BigInteger::add);
            outputAmount = outputAmount.add(value);
        }
        for (Map.Entry<String, BigInteger> penalty : expectedPenaltyOutputs.entrySet()) {
            BigInteger amount = paid.get(Utils.HEX.encode(getScriptPubKey(penalty.getKey())));
            if (amount == null || amount.compareTo(penalty.getValue()) != 0) {
                throw new IllegalArgumentException(what + " pays " + amount + " to " + penalty.getKey() + ", expected " + penalty.getValue());
            }
        }
        BigInteger returnAmount = paid.get(Utils.HEX.encode(getScriptPubKey(returnAddress)));
        if (returnAmount == null || returnAmount.compareTo(minReturnAmount) < 0) {
            throw new IllegalArgumentException(what + " returns " + returnAmount + " to " + returnAddress + " but at least " + minReturnAmount + " is needed");
        }
        BigInteger fee = inputAmount.subtract(outputAmount);
        if (fee.signum() <= 0) throw new IllegalArgumentException(what + " pays no network fee");
        return new BtczReserveTx(tx.get("txid").getAsString(), txHex, Collections.unmodifiableList(inputs), inputAmount,
                Collections.unmodifiableMap(new LinkedHashMap<>(expectedPenaltyOutputs)), returnAddress, returnAmount, fee);
    }

    /**
     * Checks a signed transaction's inputs, as for reserves and deposits: each is a distinct,
     * unspent (even in the mempool), confirmed native SegWit key output signed with SIGHASH_ALL,
     * so the transaction's id and outputs cannot be changed by anyone. Adds them to inputs.
     *
     * @return their total amount
     */
    private BigInteger checkSignedInputs(JsonObject tx, String what, int minConfirmations, List<BtczOutpoint> inputs) {
        Set<String> seen = new HashSet<>();
        BigInteger inputAmount = BigInteger.ZERO;
        for (JsonElement element : tx.getAsJsonArray("vin")) {
            JsonObject in = element.getAsJsonObject();
            if (!in.has("txid")) throw new IllegalArgumentException(what + " has a coinbase input");
            BtczOutpoint outpoint = toOutpoint(in);
            if (!seen.add(outpoint.getTxid().toLowerCase() + ":" + outpoint.getVout())) throw new IllegalArgumentException(what + " spends " + outpoint + " twice");
            JsonElement txOut = nodeClient.call("gettxout", outpoint.getTxid(), outpoint.getVout(), true);
            if (txOut == null || txOut.isJsonNull()) throw new IllegalArgumentException(what + " input " + outpoint + " is spent or does not exist");
            JsonObject spent = txOut.getAsJsonObject();
            long confirmations = spent.get("confirmations").getAsLong();
            if (confirmations < minConfirmations) {
                throw new IllegalArgumentException(what + " input " + outpoint + " has " + confirmations + " confirmations, need " + minConfirmations);
            }
            if (!"witness_v0_keyhash".equals(spent.getAsJsonObject("scriptPubKey").get("type").getAsString())) {
                throw new IllegalArgumentException(what + " input " + outpoint + " is not a native SegWit key output");
            }
            JsonArray witness = in.has("txinwitness") ? in.getAsJsonArray("txinwitness") : new JsonArray();
            if (witness.size() != 2 || !witness.get(0).getAsString().toLowerCase().endsWith("01")) {
                throw new IllegalArgumentException(what + " input " + outpoint + " is not signed with SIGHASH_ALL");
            }
            inputs.add(outpoint);
            inputAmount = inputAmount.add(BigInteger.valueOf(SwapCoin.toSatoshis(spent.get("value"))));
        }
        return inputAmount;
    }

    // the penalty outputs' total; none may pay the return address, or be zero
    private static BigInteger checkPenaltyOutputs(Map<String, BigInteger> penaltyOutputs, String returnAddress) {
        BigInteger total = BigInteger.ZERO;
        for (Map.Entry<String, BigInteger> output : penaltyOutputs.entrySet()) {
            if (output.getKey().equals(returnAddress)) throw new IllegalArgumentException("A penalty output pays the return address");
            if (output.getValue().signum() <= 0) throw new IllegalArgumentException("Penalty output to " + output.getKey() + " is not positive");
            total = total.add(output.getValue());
        }
        return total;
    }

    /**
     * An unspent transaction output from the node's chain state, counting spends in the mempool:
     * its amount, confirmations and output script. Null if it is spent or does not exist.
     */
    @Nullable
    public JsonObject getTxOut(String txid, int vout) {
        JsonElement txOut = nodeClient.call("gettxout", txid, vout, true);
        return txOut == null || txOut.isJsonNull() ? null : txOut.getAsJsonObject();
    }

    // a swap claim or refund: one P2WSH input with its witness, and one output, about 150 virtual bytes
    private static final long SWAP_SPEND_VBYTES = 200;
    private static final long MIN_SWAP_SPEND_FEE = 300;
    private static final double FALLBACK_FEE_RATE = 0.00002; // in coins per 1,000 virtual bytes: 2 per byte

    /**
     * A network fee for a swap claim or refund, in the coin's smallest units: the node's fee
     * estimate for confirmation within 6 blocks, or 2 per byte when it has none (as on regtest).
     */
    public long getSwapSpendFee() {
        double rate = FALLBACK_FEE_RATE;
        try {
            // a 2-block target: a swap's claims and refunds race a deadline, so they shouldn't wait for cheap blocks
            JsonObject estimate = nodeClient.call("estimatesmartfee", 2).getAsJsonObject();
            if (estimate.has("feerate")) rate = estimate.get("feerate").getAsDouble();
        } catch (BtczRpcException e) {
            log.debug("No {} fee estimate: {}", coin.getDisplayName(), e.getMessage());
        }
        return Math.max(MIN_SWAP_SPEND_FEE, (long) Math.ceil(rate * 100_000_000L / 1000 * SWAP_SPEND_VBYTES));
    }

    /**
     * A raw transaction decoded by the node.
     */
    /**
     * The network fee the app wallet paid for one of its own transactions, in satoshis, or null
     * if the wallet does not know it.
     */
    @Nullable
    public Long getWalletTxFee(String txid) {
        try {
            JsonObject tx = walletClient.call("gettransaction", txid, true).getAsJsonObject();
            return tx.has("fee") ? BtczAmounts.fromJson(tx.get("fee")).abs().longValueExact() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The total a transaction pays, in satoshis.
     */
    public long getOutputTotal(String txHex) {
        long total = 0;
        for (JsonElement element : decodeTransaction(txHex).getAsJsonArray("vout")) total += SwapCoin.toSatoshis(element.getAsJsonObject().get("value"));
        return total;
    }

    public JsonObject decodeTransaction(String txHex) {
        return nodeClient.call("decoderawtransaction", txHex).getAsJsonObject();
    }

    /**
     * The addresses a transaction pays, in output order.
     */
    public List<String> getOutputAddresses(String txHex) {
        List<String> addresses = new ArrayList<>();
        for (JsonElement element : nodeClient.call("decoderawtransaction", txHex).getAsJsonObject().getAsJsonArray("vout")) {
            JsonObject script = element.getAsJsonObject().getAsJsonObject("scriptPubKey");
            // Litecoin Core 0.21 lists an "addresses" array, as older Bitcoin Core did
            if (script.has("address")) addresses.add(script.get("address").getAsString());
            else if (script.has("addresses")) script.getAsJsonArray("addresses").forEach(address -> addresses.add(address.getAsString()));
        }
        return addresses;
    }

    /**
     * Whether an address belongs to the app wallet.
     */
    public boolean isMine(String address) {
        return walletClient.call("getaddressinfo", address).getAsJsonObject().get("ismine").getAsBoolean();
    }

    @Override
    public void lockOutputs(Collection<BtczOutpoint> outputs) {
        if (!outputs.isEmpty()) walletClient.call("lockunspent", false, toJson(outputs));
    }

    @Override
    public void unlockOutputs(Collection<BtczOutpoint> outputs) {
        if (outputs.isEmpty()) return;
        try {
            walletClient.call("lockunspent", true, toJson(outputs));
        } catch (BtczRpcException e) {
            // unlocking an output that is not locked fails for all of them, so unlock one by one
            for (BtczOutpoint output : outputs) {
                try {
                    walletClient.call("lockunspent", true, toJson(List.of(output)));
                } catch (BtczRpcException ignored) {
                    // not locked, or already spent
                }
            }
        }
    }

    @Override
    public List<BtczOutpoint> listLockedOutputs() {
        List<BtczOutpoint> locked = new ArrayList<>();
        for (JsonElement element : walletClient.call("listlockunspent").getAsJsonArray()) locked.add(toOutpoint(element.getAsJsonObject()));
        return locked;
    }

    @Override
    public List<BtczOutpoint> getSpentOutputs(Collection<BtczOutpoint> outputs) {
        List<BtczOutpoint> spent = new ArrayList<>();
        for (BtczOutpoint output : outputs) {
            JsonElement txOut = nodeClient.call("gettxout", output.getTxid(), output.getVout(), true);
            if (txOut == null || txOut.isJsonNull()) spent.add(output);
        }
        return spent;
    }

    private static BtczOutpoint toOutpoint(JsonObject json) {
        return new BtczOutpoint(json.get("txid").getAsString(), json.get("vout").getAsInt());
    }

    private static JsonArray toJson(Collection<BtczOutpoint> outputs) {
        JsonArray array = new JsonArray();
        for (BtczOutpoint output : outputs) {
            JsonObject json = new JsonObject();
            json.addProperty("txid", output.getTxid());
            json.addProperty("vout", output.getVout());
            array.add(json);
        }
        return array;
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
        JsonObject decoded = nodeClient.call("decoderawtransaction", hex).getAsJsonObject();
        return new SwapDepositTx(decoded.get("txid").getAsString(), hex, getFee(decoded));
    }

    /**
     * A swap trader's deposit in this coin, as on BitcoinZ: it spends exactly the coins the
     * trader reserved (so their reserve tx can no longer be broadcast as a penalty), pays the
     * deposit to the escrow and the trader's trade fee to the fee addresses, and sends any change
     * to a new address of the app wallet. Signed but not sent, so the arbitrator can check it and
     * broadcast it with the other deposit.
     *
     * @param feeOutputs fee address and amount, in the coin's smallest units
     * @throws IllegalStateException if the reserved coins do not cover it
     */
    public SwapDepositTx createDepositTransaction(List<BtczOutpoint> reservedInputs, String escrowAddress, long amount, Map<String, Long> feeOutputs) {
        if (reservedInputs.isEmpty()) throw new IllegalArgumentException("A deposit must spend the reserved coins");
        Map<String, Long> totals = new LinkedHashMap<>();
        totals.put(escrowAddress, amount);
        for (Map.Entry<String, Long> fee : feeOutputs.entrySet()) totals.merge(fee.getKey(), fee.getValue(), Long::sum);
        JsonObject outputs = new JsonObject();
        for (Map.Entry<String, Long> output : totals.entrySet()) outputs.addProperty(output.getKey(), SwapCoin.toCoinString(output.getValue()));
        String unfunded = walletClient.call("createrawtransaction", toJson(reservedInputs), outputs).getAsString();
        JsonObject options = new JsonObject();
        options.addProperty("add_inputs", false);
        options.addProperty("change_type", "bech32");
        String funded;
        try {
            funded = walletClient.call("fundrawtransaction", unfunded, options).getAsJsonObject().get("hex").getAsString();
        } catch (BtczRpcException e) {
            if (e.getMessage() != null && e.getMessage().contains("Insufficient funds")) {
                throw new IllegalStateException("The reserved " + coin.getDisplayName() + " do not cover the deposit and fee", e);
            }
            throw e;
        }
        JsonObject signed = walletClient.call("signrawtransactionwithwallet", funded).getAsJsonObject();
        if (!signed.get("complete").getAsBoolean()) throw new IllegalStateException(coin.getDisplayName() + " wallet could not sign the deposit: " + signed.get("errors"));
        String hex = signed.get("hex").getAsString();
        JsonObject tx = nodeClient.call("decoderawtransaction", hex).getAsJsonObject();
        return new SwapDepositTx(tx.get("txid").getAsString(), hex, getFee(tx));
    }

    /**
     * Checks a swap trader's deposit in this coin, as the arbitrator does before broadcasting it:
     * it spends exactly the coins the trader reserved, which are unspent, confirmed and signed so
     * nobody can change the transaction (see checkSignedInputs()); it pays exactly the amount to
     * the escrow and each fee to its address, and the node would accept it now.
     *
     * @throws IllegalArgumentException if it does not
     */
    public SwapDepositTx verifyDepositTransaction(String txHex, Collection<BtczOutpoint> reservedInputs, byte[] escrowScriptPubKey, long amount,
                                                  Map<String, Long> feeOutputs, int minConfirmations) {
        String what = coin.getDisplayName() + " deposit";
        JsonObject tx = nodeClient.call("decoderawtransaction", txHex).getAsJsonObject();
        if (tx.get("locktime").getAsLong() != 0) throw new IllegalArgumentException(what + " has a time lock");
        List<BtczOutpoint> inputs = new ArrayList<>();
        checkSignedInputs(tx, what, minConfirmations, inputs);
        if (!toKeySet(inputs).equals(toKeySet(reservedInputs))) throw new IllegalArgumentException(what + " does not spend exactly the reserved coins");
        String txid = verifyDepositTransaction(txHex, escrowScriptPubKey, amount, feeOutputs);
        return new SwapDepositTx(txid, txHex, getFee(tx));
    }

    private static Set<String> toKeySet(Collection<BtczOutpoint> outpoints) {
        Set<String> keys = new HashSet<>();
        for (BtczOutpoint outpoint : outpoints) keys.add(outpoint.getTxid().toLowerCase() + ":" + outpoint.getVout());
        return keys;
    }

    // a transaction's network fee, from its inputs as the node's chain state has them (so before it is sent)
    private long getFee(JsonObject tx) {
        long fee = 0;
        for (JsonElement element : tx.getAsJsonArray("vin")) {
            JsonObject in = element.getAsJsonObject();
            JsonElement txOut = nodeClient.call("gettxout", in.get("txid").getAsString(), in.get("vout").getAsInt(), true);
            if (txOut == null || txOut.isJsonNull()) throw new IllegalArgumentException("Input " + in.get("txid").getAsString() + ":" + in.get("vout") + " is spent or unknown");
            fee += SwapCoin.toSatoshis(txOut.getAsJsonObject().get("value"));
        }
        for (JsonElement element : tx.getAsJsonArray("vout")) fee -= SwapCoin.toSatoshis(element.getAsJsonObject().get("value"));
        return fee;
    }

    /**
     * The time of the block in which a transaction of the app's wallets reached the given number
     * of confirmations, in ms since 1970, or null if it has not reached it yet.
     */
    @Nullable
    public Long getConfirmedTime(String txid, int confirmations) {
        int current = getConfirmations(txid);
        if (current < confirmations) return null;
        long height = getBlockCount() - current + confirmations;
        String hash = nodeClient.call("getblockhash", height).getAsString();
        return nodeClient.call("getblockheader", hash).getAsJsonObject().get("time").getAsLong() * 1000;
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
     * Whether the node would accept a signed transaction now, and if not, why.
     *
     * @return null if it would, else the node's reason
     */
    @Nullable
    public String testAccept(String txHex) {
        JsonArray hexes = new JsonArray();
        hexes.add(txHex);
        JsonObject accept = nodeClient.call("testmempoolaccept", hexes).getAsJsonArray().get(0).getAsJsonObject();
        if (accept.get("allowed").getAsBoolean()) return null;
        return accept.has("reject-reason") ? accept.get("reject-reason").getAsString() : "rejected";
    }

    /**
     * Broadcasts a signed transaction and returns its id. One already in the chain counts as
     * broadcast, as one already in the mempool does.
     */
    public String broadcast(String txHex) {
        try {
            return nodeClient.call("sendrawtransaction", txHex).getAsString();
        } catch (BtczRpcException e) {
            // Bitcoin Core says "Transaction outputs already in utxo set", Litecoin Core 0.21 "Transaction already in block chain"
            if (e.getRpcErrorCode() != null && e.getRpcErrorCode() == RPC_VERIFY_ALREADY_IN_CHAIN) {
                return nodeClient.call("decoderawtransaction", txHex).getAsJsonObject().get("txid").getAsString();
            }
            throw e;
        }
    }
}
