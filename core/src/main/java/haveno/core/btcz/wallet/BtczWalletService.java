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

package haveno.core.btcz.wallet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczFees;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.model.BtczDepositTx;
import haveno.core.btcz.model.BtczMultisigAddress;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczPrevOutput;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczSignResult;
import haveno.core.btcz.model.BtczUnspentOutput;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.btcz.rpc.BtczRpcException;
import haveno.core.swap.script.SwapScript;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Utils;

/**
 * Wallet operations backed by a bitcoinzd node's built-in wallet, over JSON-RPC.
 *
 * This is the BitcoinZ counterpart of XmrWalletService. Keys stay in the node's wallet,
 * and the node does all transaction signing, since BitcoinZ uses Zcash's transaction
 * format and signature rules, which Bitcoin libraries such as bitcoinj cannot produce.
 *
 * Only transparent (t-) addresses are used: escrow needs P2SH multisig scripts, which
 * shielded (z-) addresses do not support.
 *
 * All amounts are in atomic units (1 BTCZ = 100,000,000). All methods block on the node,
 * so they must not run on the UI thread.
 *
 * Not yet wired into the app: see PORTING.md, step 2.
 */
@Slf4j
public class BtczWalletService {

    public static final String CHAIN_MAINNET = "main";
    public static final String CHAIN_TESTNET = "test";
    public static final String CHAIN_REGTEST = "regtest";

    // compressed secp256k1 public key, as hex
    private static final Pattern PUBLIC_KEY_PATTERN = Pattern.compile("^0[23][0-9a-fA-F]{64}$");
    private static final Pattern TXID_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern HEX_PATTERN = Pattern.compile("^([0-9a-fA-F]{2})+$");
    private static final Pattern BACKUP_FILE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9]+$");
    private static final Pattern P2PKH_SCRIPT_PATTERN = Pattern.compile("^76a914[0-9a-fA-F]{40}88ac$");
    private static final int MAX_MULTISIG_KEYS = 16;

    // most inputs a reserve tx may spend, which keeps it well under the size limit
    // for standard transactions and bounds the arbitrator's checks
    public static final int MAX_RESERVE_INPUTS = 100;

    private final BtczRpcClient rpc;
    private final String expectedChain;

    /**
     * @param rpc client for the node
     * @param expectedChain the network this app is configured for: CHAIN_MAINNET, CHAIN_TESTNET or CHAIN_REGTEST
     */
    public BtczWalletService(BtczRpcClient rpc, String expectedChain) {
        this.rpc = Objects.requireNonNull(rpc);
        if (!CHAIN_MAINNET.equals(expectedChain) && !CHAIN_TESTNET.equals(expectedChain) && !CHAIN_REGTEST.equals(expectedChain)) {
            throw new IllegalArgumentException("Unknown BitcoinZ chain: " + expectedChain);
        }
        this.expectedChain = expectedChain;
    }

    // ------------------------------- node -------------------------------

    /**
     * The chain name the node must report: CHAIN_MAINNET, CHAIN_TESTNET or CHAIN_REGTEST.
     */
    public String getExpectedChain() {
        return expectedChain;
    }

    public BtczChainInfo getChainInfo() {
        JsonObject info = rpc.call("getblockchaininfo").getAsJsonObject();
        return new BtczChainInfo(
                info.get("chain").getAsString(),
                info.get("blocks").getAsLong(),
                info.get("headers").getAsLong(),
                getDouble(info, "verificationprogress", 0));
    }

    /**
     * ExchangeZ: the hashes of the blocks the node has marked invalid that are higher than the
     * given height (the tips of chains it refuses, from getchaintips).
     */
    public List<String> getInvalidTipsAbove(long height) {
        List<String> hashes = new ArrayList<>();
        for (JsonElement element : rpc.call("getchaintips").getAsJsonArray()) {
            JsonObject tip = element.getAsJsonObject();
            if ("invalid".equals(tip.get("status").getAsString()) && tip.get("height").getAsLong() > height) {
                hashes.add(tip.get("hash").getAsString());
            }
        }
        return hashes;
    }

    /**
     * ExchangeZ: asks the node to check again a block it marked invalid, and the blocks after it.
     */
    public void reconsiderBlock(String hash) {
        rpc.call("reconsiderblock", hash);
    }

    /**
     * Checks that the node is reachable and on the expected network, so that, for example,
     * a testnet build never sends real mainnet coins.
     *
     * @throws BtczRpcException if the node cannot be reached
     * @throws IllegalStateException if the node is on a different network
     */
    public BtczChainInfo checkNode() {
        BtczChainInfo info = getChainInfo();
        if (!expectedChain.equals(info.getChain())) {
            throw new IllegalStateException("BitcoinZ node is on chain '" + info.getChain() + "' but the app expects '" + expectedChain + "'");
        }
        return info;
    }

    public long getHeight() {
        return rpc.call("getblockcount").getAsLong();
    }

    /**
     * The time of the block at a height of the node's current chain, in milliseconds since 1970.
     */
    public long getBlockTime(long height) {
        String hash = rpc.call("getblockhash", height).getAsString();
        return rpc.call("getblockheader", hash).getAsJsonObject().get("time").getAsLong() * 1000;
    }

    // ------------------------------- balances and addresses -------------------------------

    /**
     * Returns the transparent balance the wallet can spend on its own, counting only outputs
     * with at least the given number of confirmations.
     *
     * Escrow (multisig) funds are not included, since the wallet holds only one of their keys.
     */
    public BigInteger getBalance(int minConfirmations) {
        if (minConfirmations < 0) throw new IllegalArgumentException("minConfirmations must not be negative");
        return BtczAmounts.fromJson(rpc.call("getbalance", "*", minConfirmations));
    }

    /**
     * Returns coins received but not yet confirmed. getBalance(0) leaves these out, because
     * the node only counts unconfirmed coins it trusts, such as its own change.
     */
    public BigInteger getUnconfirmedBalance() {
        return BtczAmounts.fromJson(rpc.call("getunconfirmedbalance"));
    }

    /**
     * Creates a new transparent receiving address in the node's wallet.
     */
    public String getNewAddress() {
        return rpc.call("getnewaddress").getAsString();
    }

    public boolean isValidAddress(String address) {
        if (address == null || address.isBlank()) return false;
        JsonObject result = rpc.call("validateaddress", address).getAsJsonObject();
        return result.has("isvalid") && result.get("isvalid").getAsBoolean();
    }

    /**
     * Returns true if the address is valid and its key is in this node's wallet.
     */
    public boolean isMine(String address) {
        JsonObject result = rpc.call("validateaddress", address).getAsJsonObject();
        return getBoolean(result, "isvalid") && getBoolean(result, "ismine");
    }

    /**
     * Returns the public key of an address in this wallet. Traders share public keys,
     * never addresses or private keys, to build a multisig escrow address.
     *
     * @throws IllegalArgumentException if the address is not a key address in this wallet
     */
    public String getPublicKey(String address) {
        JsonObject result = rpc.call("validateaddress", address).getAsJsonObject();
        if (!getBoolean(result, "isvalid")) throw new IllegalArgumentException("Invalid BitcoinZ address: " + address);
        if (!getBoolean(result, "ismine")) throw new IllegalArgumentException("Address is not in this wallet: " + address);
        if (!result.has("pubkey")) throw new IllegalArgumentException("Address has no public key (is it a script address?): " + address);
        return result.get("pubkey").getAsString();
    }

    /**
     * Creates a new key in the wallet and returns its public key, for use in a new escrow.
     *
     * The key comes from getrawchangeaddress, so it stays out of the wallet's list of receiving
     * addresses and is never offered as a deposit address by getUnusedReceiveAddress(), which
     * would link a user's deposits to their escrows on-chain. Like any key, it is covered by
     * wallet backups (it comes from the same keypool).
     */
    public String getNewPublicKey() {
        return getPublicKey(rpc.call("getrawchangeaddress").getAsString());
    }

    /**
     * Returns a receiving address that has never received coins, creating one if needed, so the
     * deposit address shown to the user stays the same until it is used.
     */
    public String getUnusedReceiveAddress() {
        List<String> unused = new ArrayList<>();
        for (JsonElement element : rpc.call("listreceivedbyaddress", 0, true, false).getAsJsonArray()) {
            JsonObject entry = element.getAsJsonObject();
            boolean used = entry.has("txids") && entry.getAsJsonArray("txids").size() > 0;
            if (!used && BtczAmounts.fromJson(entry.get("amount")).signum() == 0) unused.add(entry.get("address").getAsString());
        }
        Collections.sort(unused); // the node lists them in no fixed order
        for (String address : unused) {
            if (isOwnKeyAddress(address)) return address;
        }
        return getNewAddress();
    }

    /**
     * Whether the address is a key address of this wallet. The wallet's address list also holds
     * the trades' escrow addresses (added with addmultisigaddress): those are script addresses,
     * and coins sent to one can only leave it with the trade's signatures, so one must never be
     * shown as the user's deposit address.
     */
    private boolean isOwnKeyAddress(String address) {
        JsonObject result = rpc.call("validateaddress", address).getAsJsonObject();
        return getBoolean(result, "isvalid") && getBoolean(result, "ismine") && !getBoolean(result, "isscript");
    }

    // ------------------------------- sending and history -------------------------------

    /**
     * Sends coins from the wallet's transparent balance. The node chooses the inputs and adds the fee.
     *
     * @return the transaction id
     */
    public String send(String address, BigInteger amount) {
        BtczAmounts.checkValidAmount(amount);
        if (!isValidAddress(address)) throw new IllegalArgumentException("Invalid BitcoinZ address: " + address);
        String txid = rpc.call("sendtoaddress", address, BtczAmounts.toJson(amount)).getAsString();
        log.info("Sent {} BTCZ to {} in tx {}", BtczAmounts.toBtcz(amount).toPlainString(), address, txid);
        return txid;
    }

    /**
     * Returns the total an address of this wallet has received, counting transactions with at
     * least the given number of confirmations (0 includes unconfirmed ones).
     */
    public BigInteger getReceivedByAddress(String address, int minConfirmations) {
        return BtczAmounts.fromJson(rpc.call("getreceivedbyaddress", address, minConfirmations));
    }

    /**
     * Returns the total the wallet can send right now: spendable outputs with at least one
     * confirmation that are not locked (e.g. reserved for an open offer).
     */
    public BigInteger getAvailableBalance() {
        BigInteger total = BigInteger.ZERO;
        for (BtczUnspentOutput output : listUnspent(1, List.of())) {
            if (output.isSpendable()) total = total.add(output.getAmount());
        }
        return total;
    }

    /**
     * Sends the whole available balance (getAvailableBalance()) to an address, with the network
     * fee taken from the amount sent.
     *
     * @return the transaction id
     */
    public String sendAll(String address) {
        if (!isValidAddress(address)) throw new IllegalArgumentException("Invalid BitcoinZ address: " + address);
        BigInteger amount = getAvailableBalance();
        BtczAmounts.checkValidAmount(amount);
        String txid = rpc.call("sendtoaddress", address, BtczAmounts.toJson(amount), "", "", true).getAsString();
        log.info("Sent all {} BTCZ (minus the fee) to {} in tx {}", BtczAmounts.toBtcz(amount).toPlainString(), address, txid);
        return txid;
    }

    /**
     * Lists unspent outputs the wallet knows about, including multisig outputs added with
     * addMultisigAddress().
     *
     * @param addresses only list outputs to these addresses, or all if empty
     */
    public List<BtczUnspentOutput> listUnspent(int minConfirmations, Collection<String> addresses) {
        JsonArray addressArray = new JsonArray();
        if (addresses != null) addresses.forEach(addressArray::add);
        JsonArray result = rpc.call("listunspent", minConfirmations, 9999999, addressArray).getAsJsonArray();
        List<BtczUnspentOutput> outputs = new ArrayList<>();
        for (JsonElement element : result) {
            JsonObject utxo = element.getAsJsonObject();
            outputs.add(new BtczUnspentOutput(
                    utxo.get("txid").getAsString(),
                    utxo.get("vout").getAsInt(),
                    getString(utxo, "address"),
                    utxo.get("scriptPubKey").getAsString(),
                    getString(utxo, "redeemScript"),
                    BtczAmounts.fromJson(utxo.get("amount")),
                    utxo.get("confirmations").getAsLong(),
                    getBoolean(utxo, "spendable"),
                    getBoolean(utxo, "generated")));
        }
        return outputs;
    }

    /**
     * Locks outputs so the node's wallet does not spend them in send() or other automatic
     * coin selection, e.g. funds reserved for an open offer. Locked outputs are left out of
     * listUnspent() but still count in getBalance().
     *
     * Locks are kept in the node's memory only and are cleared whenever the node stops,
     * so they must be applied again after the node restarts.
     */
    public void lockOutputs(Collection<BtczOutpoint> outputs) {
        setOutputsLocked(outputs, true);
    }

    /**
     * Unlocks outputs locked with lockOutputs(), so the wallet can spend them again.
     */
    public void unlockOutputs(Collection<BtczOutpoint> outputs) {
        setOutputsLocked(outputs, false);
    }

    /**
     * Returns the outputs currently locked in the node's memory.
     */
    public List<BtczOutpoint> listLockedOutputs() {
        List<BtczOutpoint> locked = new ArrayList<>();
        for (JsonElement element : rpc.call("listlockunspent").getAsJsonArray()) {
            JsonObject outpoint = element.getAsJsonObject();
            locked.add(new BtczOutpoint(outpoint.get("txid").getAsString(), outpoint.get("vout").getAsInt()));
        }
        return locked;
    }

    /**
     * Returns the total of the outputs currently locked, e.g. reserved for open offers. Locked
     * outputs that are already spent are not counted.
     */
    public BigInteger getLockedBalance() {
        BigInteger total = BigInteger.ZERO;
        for (BtczOutpoint outpoint : listLockedOutputs()) {
            JsonElement txOut = rpc.call("gettxout", outpoint.getTxid(), outpoint.getVout(), true);
            if (txOut != null && !txOut.isJsonNull()) total = total.add(BtczAmounts.fromJson(txOut.getAsJsonObject().get("value")));
        }
        return total;
    }

    private void setOutputsLocked(Collection<BtczOutpoint> outputs, boolean lock) {
        if (outputs == null || outputs.isEmpty()) return;
        JsonArray outpoints = new JsonArray();
        for (BtczOutpoint output : outputs) {
            checkTxid(output.getTxid());
            JsonObject outpoint = new JsonObject();
            outpoint.addProperty("txid", output.getTxid());
            outpoint.addProperty("vout", output.getVout());
            outpoints.add(outpoint);
        }
        if (!rpc.call("lockunspent", !lock, outpoints).getAsBoolean()) {
            throw new BtczRpcException("BitcoinZ node did not " + (lock ? "lock" : "unlock") + " the outputs", null, null);
        }
    }

    /**
     * Copies the node's wallet file, which holds every key, including escrow keys.
     *
     * BitcoinZ transparent keys are random, not derived from a seed (CWallet::GenerateNewKey in
     * src/wallet/wallet.cpp), so there are no seed words to write down: a wallet file backup is the
     * only way to recover them. The node pre-generates keys (its keypool, 100 by default), so a backup
     * also covers the next addresses; take a new one before the keypool runs out.
     *
     * @param fileName letters and digits only; the node saves it in the folder set by its -exportdir option
     * @return the full path of the backup on the node's machine
     * @throws BtczRpcException if the node was started without -exportdir
     */
    public String backupWallet(String fileName) {
        if (fileName == null || !BACKUP_FILE_NAME_PATTERN.matcher(fileName).matches()) {
            throw new IllegalArgumentException("Backup file name must be letters and digits only: " + fileName);
        }
        String path = rpc.call("backupwallet", fileName).getAsString();
        log.info("Backed up BitcoinZ wallet to {}", path);
        return path;
    }

    /**
     * Returns the most recent wallet transactions, newest last, including those of watched escrow addresses.
     */
    public List<BtczWalletTx> listTransactions(int count, int skip) {
        return listTransactions(count, skip, true);
    }

    /**
     * Returns the most recent wallet transactions, newest last.
     *
     * @param includeWatchOnly whether to include transactions of watched escrow addresses, which
     *                         this wallet cannot spend on its own
     */
    public List<BtczWalletTx> listTransactions(int count, int skip, boolean includeWatchOnly) {
        if (count <= 0 || skip < 0) throw new IllegalArgumentException("Invalid count or skip");
        JsonArray result = rpc.call("listtransactions", "*", count, skip, includeWatchOnly).getAsJsonArray();
        List<BtczWalletTx> txs = new ArrayList<>();
        for (JsonElement element : result) {
            JsonObject tx = element.getAsJsonObject();
            txs.add(new BtczWalletTx(
                    tx.get("txid").getAsString(),
                    tx.get("category").getAsString(),
                    getString(tx, "address"),
                    BtczAmounts.fromJson(tx.get("amount")),
                    tx.has("fee") ? BtczAmounts.fromJson(tx.get("fee")) : null,
                    tx.has("confirmations") ? tx.get("confirmations").getAsLong() : 0,
                    tx.has("time") ? tx.get("time").getAsLong() : 0));
        }
        return txs;
    }

    /**
     * Returns the ids of this wallet's transactions (watched addresses included) in the blocks
     * after the one holding the given transaction, and those still waiting in the mempool, with
     * no limit on how many: everything that could have spent one of its outputs. Before the
     * transaction confirms, the most recent 500.
     */
    public List<String> listTransactionIdsAfter(String txid) {
        checkTxid(txid);
        JsonObject tx = rpc.call("gettransaction", txid, true).getAsJsonObject();
        Set<String> txids = new LinkedHashSet<>();
        if (tx.has("blockhash") && !tx.get("blockhash").isJsonNull()) {
            JsonObject since = rpc.call("listsinceblock", tx.get("blockhash").getAsString(), 1, true).getAsJsonObject();
            for (JsonElement element : since.getAsJsonArray("transactions")) txids.add(element.getAsJsonObject().get("txid").getAsString());
        } else {
            for (BtczWalletTx walletTx : listTransactions(500, 0, true)) txids.add(walletTx.getTxid());
        }
        return new ArrayList<>(txids);
    }

    /**
     * Returns the number of confirmations of a transaction that involves this wallet,
     * including watched multisig addresses, or -1 if it is neither in the chain nor waiting
     * in the mempool.
     *
     * -1 can also mean a transaction that was confirmed has dropped out: when a block is
     * undone (a reorg), bitcoinzd does not always put its transactions back in the mempool.
     * If the transaction is still valid, rebroadcastTransaction() sends it again.
     *
     * The node adds new transactions to its wallet on a background thread, so a transaction
     * broadcast with sendRawTransaction() is usually not in the wallet yet when the call returns.
     * Such a transaction is found in the mempool instead and reported as 0 confirmations.
     */
    public long getConfirmations(String txid) {
        checkTxid(txid);
        try {
            JsonObject tx = rpc.call("gettransaction", txid, true).getAsJsonObject();
            return tx.get("confirmations").getAsLong();
        } catch (BtczRpcException e) {
            if (!Objects.equals(e.getRpcErrorCode(), BtczRpcException.RPC_INVALID_ADDRESS_OR_KEY)) throw e;
        }
        for (JsonElement mempoolTxid : rpc.call("getrawmempool").getAsJsonArray()) {
            if (txid.equalsIgnoreCase(mempoolTxid.getAsString())) return 0;
        }
        return -1;
    }

    /**
     * The network fee this wallet paid for one of its own transactions, or null if the wallet
     * does not know it (not its transaction, or not sent by it).
     */
    @Nullable
    public BigInteger getWalletTxFee(String txid) {
        checkTxid(txid);
        try {
            JsonObject tx = rpc.call("gettransaction", txid, true).getAsJsonObject();
            return tx.has("fee") ? BtczAmounts.fromJson(tx.get("fee")).abs() : null;
        } catch (BtczRpcException e) {
            if (!Objects.equals(e.getRpcErrorCode(), BtczRpcException.RPC_INVALID_ADDRESS_OR_KEY)) throw e;
            return null;
        }
    }

    /**
     * Returns the raw hex of a transaction that involves this wallet.
     */
    public String getTransactionHex(String txid) {
        checkTxid(txid);
        return rpc.call("gettransaction", txid, true).getAsJsonObject().get("hex").getAsString();
    }

    // ------------------------------- multisig escrow -------------------------------

    /**
     * Computes an m-of-n multisig address from public keys, without changing the wallet.
     *
     * The keys are sorted first (as in BIP 67), so every trader who has the same keys gets
     * the same address no matter what order they received them in.
     */
    public BtczMultisigAddress createMultisig(int requiredSignatures, Collection<String> publicKeys) {
        List<String> sortedKeys = checkAndSortKeys(requiredSignatures, publicKeys);
        JsonObject result = rpc.call("createmultisig", requiredSignatures, toJsonArray(sortedKeys)).getAsJsonObject();
        return new BtczMultisigAddress(
                result.get("address").getAsString(),
                result.get("redeemScript").getAsString(),
                requiredSignatures,
                sortedKeys);
    }

    /**
     * Adds an m-of-n multisig address to the wallet, so the node tracks its funds and can
     * sign spends from it with this wallet's key. One of the keys should be in this wallet.
     *
     * The node treats a multisig address as its own only if it holds every key, so the
     * address is also imported as watch-only. Its funds then show in listUnspent() (as not
     * spendable) and getConfirmations(), but not in getBalance(), since this wallet alone
     * cannot spend them.
     *
     * @param rescan true to scan the whole chain for earlier payments to the address, which
     *               can take minutes; false for a new escrow address that has not been funded yet
     */
    public BtczMultisigAddress addMultisigAddress(int requiredSignatures, Collection<String> publicKeys, boolean rescan) {
        BtczMultisigAddress multisig = createMultisig(requiredSignatures, publicKeys);
        String added = rpc.call("addmultisigaddress", requiredSignatures, toJsonArray(multisig.getPublicKeys())).getAsString();
        if (!multisig.getAddress().equals(added)) {
            throw new IllegalStateException("Node returned multisig address " + added + " but expected " + multisig.getAddress());
        }
        rpc.call("importaddress", multisig.getAddress(), "", rescan);
        return multisig;
    }

    /**
     * Starts watching an address this wallet has no key for, such as a swap lock, from now on
     * (earlier payments to it are not looked for), so listUnspent() and the wallet's transactions include it.
     */
    public void watchAddress(String address) {
        rpc.call("importaddress", address, "", false);
    }

    /**
     * An unspent transaction output from the node's chain state, counting spends in the mempool,
     * or null if it is spent or does not exist.
     */
    @Nullable
    public JsonObject getTxOut(String txid, int vout) {
        JsonElement txOut = rpc.call("gettxout", txid, vout, true);
        return txOut == null || txOut.isJsonNull() ? null : txOut.getAsJsonObject();
    }

    /**
     * Builds an unsigned transaction.
     *
     * Any amount not sent to an output is paid as the fee, so callers must check the totals.
     * For escrow payouts, use createPayoutTransaction(), which does.
     *
     * @param inputs the outputs to spend
     * @param outputs addresses and amounts to pay, in atomic units
     * @param lockTime 0, or the block height or time before which the transaction cannot be mined
     * @param expiryHeight the block height after which the transaction can no longer be mined, 0 for none,
     *                     or null to use the node's default. Spends that several parties sign over time
     *                     (such as an escrow payout) should use 0, or the default may expire before
     *                     the last signature is added.
     * @return the unsigned transaction, as hex
     */
    public String createRawTransaction(List<BtczOutpoint> inputs,
                                       Map<String, BigInteger> outputs,
                                       long lockTime,
                                       @Nullable Long expiryHeight) {
        if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("A transaction needs at least one input");
        if (outputs == null || outputs.isEmpty()) throw new IllegalArgumentException("A transaction needs at least one output");
        if (lockTime < 0) throw new IllegalArgumentException("lockTime must not be negative");
        if (expiryHeight != null && expiryHeight < 0) throw new IllegalArgumentException("expiryHeight must not be negative");

        JsonArray inputArray = new JsonArray();
        for (BtczOutpoint input : inputs) {
            checkTxid(input.getTxid());
            JsonObject in = new JsonObject();
            in.addProperty("txid", input.getTxid());
            in.addProperty("vout", input.getVout());
            inputArray.add(in);
        }
        JsonObject outputObject = new JsonObject();
        for (Map.Entry<String, BigInteger> output : outputs.entrySet()) {
            BtczAmounts.checkValidAmount(output.getValue());
            outputObject.add(output.getKey(), BtczAmounts.toJson(output.getValue()));
        }

        JsonElement result = expiryHeight == null
                ? rpc.call("createrawtransaction", inputArray, outputObject, lockTime)
                : rpc.call("createrawtransaction", inputArray, outputObject, lockTime, expiryHeight);
        return result.getAsString();
    }

    /**
     * Builds an unsigned escrow payout that spends every given escrow output, pays exactly
     * the given outputs, and pays exactly the given network fee. The payout never expires,
     * so the second signer can add their signature at any later time.
     *
     * @param escrowOutputs the escrow's unspent outputs, all of which are spent
     * @param outputs addresses and amounts to pay, in atomic units; none may be dust
     * @param fee the network fee, from BtczFees.DEFAULT_FEE to BtczFees.MAX_FEE
     * @throws IllegalArgumentException if the inputs do not equal the outputs plus the fee exactly
     * @return the unsigned transaction, as hex
     */
    public String createPayoutTransaction(List<BtczUnspentOutput> escrowOutputs, Map<String, BigInteger> outputs, BigInteger fee) {
        if (escrowOutputs == null || escrowOutputs.isEmpty()) throw new IllegalArgumentException("No escrow outputs to spend");
        BtczFees.checkFee(fee);
        List<BtczPrevOutput> spent = new ArrayList<>();
        for (BtczUnspentOutput output : escrowOutputs) spent.add(output.toPrevOutput());
        checkPayoutAmounts(spent, outputs, fee);
        List<BtczOutpoint> inputs = new ArrayList<>();
        for (BtczUnspentOutput output : escrowOutputs) inputs.add(output.toOutpoint());
        return createRawTransaction(inputs, outputs, 0, 0L);
    }

    /**
     * Checks that a payout transaction, typically received from the other signer, is exactly
     * the expected one before this wallet signs it: it spends exactly the given escrow outputs,
     * pays exactly the expected outputs and fee, has no time lock or expiry, and has no shielded parts.
     *
     * The escrow outputs and their amounts must come from this wallet's own node, not from the
     * other signer, or a dishonest signer could hide a larger fee.
     *
     * @throws IllegalArgumentException describing the first difference found
     */
    public void checkPayoutTransaction(String txHex,
                                       List<BtczPrevOutput> escrowOutputs,
                                       Map<String, BigInteger> expectedOutputs,
                                       BigInteger expectedFee) {
        BtczFees.checkFee(expectedFee);
        checkPayoutAmounts(escrowOutputs, expectedOutputs, expectedFee);
        JsonObject tx = decodeRawTransaction(txHex);

        if (tx.get("locktime").getAsLong() != 0) throw new IllegalArgumentException("Payout has a time lock");
        if (tx.has("expiryheight") && tx.get("expiryheight").getAsLong() != 0) {
            throw new IllegalArgumentException("Payout expires at block " + tx.get("expiryheight").getAsLong());
        }
        checkNoShieldedParts(tx, "Payout");

        // inputs: exactly the escrow outputs, each once
        Set<String> expectedInputs = new HashSet<>();
        for (BtczPrevOutput prev : escrowOutputs) expectedInputs.add(prev.getTxid().toLowerCase() + ":" + prev.getVout());
        Set<String> actualInputs = new HashSet<>();
        JsonArray vin = tx.getAsJsonArray("vin");
        for (JsonElement element : vin) {
            JsonObject in = element.getAsJsonObject();
            if (!in.has("txid")) throw new IllegalArgumentException("Payout has an unexpected coinbase input");
            actualInputs.add(in.get("txid").getAsString().toLowerCase() + ":" + in.get("vout").getAsInt());
        }
        if (vin.size() != actualInputs.size() || !actualInputs.equals(expectedInputs)) {
            throw new IllegalArgumentException("Payout spends " + actualInputs + " but expected " + expectedInputs);
        }

        // outputs: exactly the expected addresses and amounts
        Map<String, BigInteger> actualOutputs = getSingleAddressOutputs(tx, "Payout");
        if (!actualOutputs.equals(new HashMap<>(expectedOutputs))) {
            throw new IllegalArgumentException("Payout pays " + actualOutputs + " but expected " + expectedOutputs);
        }
    }

    private static void checkPayoutAmounts(List<BtczPrevOutput> spent, Map<String, BigInteger> outputs, BigInteger fee) {
        if (spent == null || spent.isEmpty()) throw new IllegalArgumentException("No escrow outputs given");
        if (outputs == null || outputs.isEmpty()) throw new IllegalArgumentException("A payout needs at least one output");
        Set<String> outpoints = new HashSet<>();
        BigInteger totalIn = BigInteger.ZERO;
        for (BtczPrevOutput prev : spent) {
            if (!outpoints.add(prev.getTxid().toLowerCase() + ":" + prev.getVout())) {
                throw new IllegalArgumentException("Escrow output listed twice: " + prev.getTxid() + ":" + prev.getVout());
            }
            totalIn = totalIn.add(prev.getAmount());
        }
        BigInteger totalOut = BigInteger.ZERO;
        for (Map.Entry<String, BigInteger> output : outputs.entrySet()) {
            BtczAmounts.checkValidAmount(output.getValue());
            if (BtczFees.isDust(output.getValue())) {
                throw new IllegalArgumentException("Output to " + output.getKey() + " is below the dust threshold: " + output.getValue());
            }
            totalOut = totalOut.add(output.getValue());
        }
        if (!totalIn.equals(totalOut.add(fee))) {
            throw new IllegalArgumentException("Escrow holds " + totalIn + " but outputs plus fee add up to " + totalOut.add(fee));
        }
    }

    /**
     * Adds this wallet's signatures to a transaction, keeping any signatures already in it.
     * For a 2-of-3 escrow payout, the first signer gets back an incomplete transaction and
     * passes its hex to the second signer.
     *
     * To sign a multisig input, the wallet must have added the multisig address first with
     * addMultisigAddress(): the node only uses a redeem script given here when signing with
     * explicit private keys, which this service never does.
     *
     * @param txHex the transaction to sign
     * @param prevOutputs details of every output being spent; the amount is required because
     *                    BitcoinZ signatures commit to it
     */
    public BtczSignResult signRawTransaction(String txHex, List<BtczPrevOutput> prevOutputs) {
        checkHex(txHex);
        JsonArray prevArray = new JsonArray();
        if (prevOutputs != null) {
            for (BtczPrevOutput prev : prevOutputs) {
                checkTxid(prev.getTxid());
                JsonObject p = new JsonObject();
                p.addProperty("txid", prev.getTxid());
                p.addProperty("vout", prev.getVout());
                p.addProperty("scriptPubKey", prev.getScriptPubKey());
                if (prev.getRedeemScript() != null) p.addProperty("redeemScript", prev.getRedeemScript());
                p.add("amount", BtczAmounts.toJson(prev.getAmount()));
                prevArray.add(p);
            }
        }
        JsonObject result = rpc.call("signrawtransaction", txHex, prevArray).getAsJsonObject();
        List<String> errors = new ArrayList<>();
        if (result.has("errors") && result.get("errors").isJsonArray()) {
            for (JsonElement error : result.getAsJsonArray("errors")) {
                JsonObject e = error.getAsJsonObject();
                errors.add(getString(e, "txid") + ":" + (e.has("vout") ? e.get("vout").getAsInt() : "?") + " " + getString(e, "error"));
            }
        }
        return new BtczSignResult(result.get("hex").getAsString(), getBoolean(result, "complete"), Collections.unmodifiableList(errors));
    }

    /**
     * Broadcasts a fully signed transaction.
     *
     * @return the transaction id
     */
    public String sendRawTransaction(String txHex) {
        checkHex(txHex);
        String txid = rpc.call("sendrawtransaction", txHex).getAsString();
        log.info("Broadcast BitcoinZ tx {}", txid);
        return txid;
    }

    /**
     * Sends a transaction this wallet knows about (including one involving a watched escrow
     * address) to the network again, for example after a reorg dropped it.
     *
     * @return true if the node accepted it again or it is already waiting in the mempool,
     *         false if it is already in the chain
     * @throws BtczRpcException if the node rejects it, e.g. because its inputs were spent elsewhere
     */
    public boolean rebroadcastTransaction(String txid) {
        String txHex = getTransactionHex(txid);
        try {
            sendRawTransaction(txHex);
            return true;
        } catch (BtczRpcException e) {
            if (Objects.equals(e.getRpcErrorCode(), BtczRpcException.RPC_VERIFY_ALREADY_IN_CHAIN)) return false;
            throw e;
        }
    }

    // ------------------------------------- atomic swaps --------------------------------------

    /**
     * The pay-to-script-hash address of a script, such as a swap lock.
     */
    public String getScriptHashAddress(byte[] script) {
        return rpc.call("decodescript", Utils.HEX.encode(script)).getAsJsonObject().get("p2sh").getAsString();
    }

    /**
     * The output script that pays an address.
     *
     * @throws IllegalArgumentException if the node does not take the address
     */
    public byte[] getScriptPubKey(String address) {
        JsonObject info = rpc.call("validateaddress", address).getAsJsonObject();
        if (!info.get("isvalid").getAsBoolean()) throw new IllegalArgumentException("Not a BitcoinZ address: " + address);
        return Utils.HEX.decode(info.get("scriptPubKey").getAsString());
    }

    /**
     * The consensus branch id of the next block, which a signature hash (ZIP 243) commits to.
     */
    public long getNextBlockBranchId() {
        return Long.parseLong(rpc.call("getblockchaininfo").getAsJsonObject().getAsJsonObject("consensus").get("nextblock").getAsString(), 16);
    }

    /**
     * Signs this wallet's inputs of a signed transaction again, under the network upgrade of the
     * next block. A BitcoinZ signature commits to the network upgrade it was made under (ZIP 243),
     * so a transaction signed before an upgrade is refused once the upgrade is active.
     * Signatures are deterministic, so while the upgrade is the same the transaction comes back
     * unchanged.
     *
     * @return the transaction signed again, as raw hex
     * @throws IllegalStateException if the wallet cannot sign all of its inputs
     */
    public String signAgain(String txHex) {
        checkHex(txHex);
        JsonObject result = rpc.call("signrawtransaction", txHex).getAsJsonObject();
        if (!getBoolean(result, "complete")) throw new IllegalStateException("Could not sign the transaction again: " + result.get("errors"));
        return result.get("hex").getAsString();
    }

    /**
     * The data an input's script pushes, such as a swap claim's signature, secret and script.
     */
    public List<byte[]> getInputPushes(String txHex, int inputIndex) {
        JsonObject input = decodeRawTransaction(txHex).getAsJsonArray("vin").get(inputIndex).getAsJsonObject();
        return SwapScript.parsePushes(Utils.HEX.decode(input.getAsJsonObject("scriptSig").get("hex").getAsString()));
    }

    /**
     * Decodes a raw transaction so its inputs and outputs can be checked before signing.
     */
    public JsonObject decodeRawTransaction(String txHex) {
        checkHex(txHex);
        return rpc.call("decoderawtransaction", txHex).getAsJsonObject();
    }

    // ------------------------------- reserve (proof of funds) -------------------------------

    /**
     * Builds and signs a reserve transaction that proves this wallet holds the funds for an
     * offer or trade, without broadcasting it, and locks the outputs it spends so the wallet
     * does not spend them elsewhere.
     *
     * The transaction spends confirmed, non-mining-reward outputs of this wallet's own
     * addresses, pays exactly the penalty outputs, and returns the rest, less the standard
     * fee, to the return address. It has no time lock or expiry, so it can still be mined
     * whenever the arbitrator broadcasts it to apply the penalty.
     *
     * The outputs stay locked until releaseReserve() is called; locks are kept in the node's
     * memory only, so they must be applied again after the node restarts.
     *
     * @param reserveAmount the least amount that must come back to the return address, in atomic units
     * @param penaltyOutputs addresses and amounts paid if the penalty is applied, in atomic units; none may be dust
     * @param returnAddress this wallet's own address that receives the rest
     * @throws IllegalStateException if the wallet does not have enough available funds
     */
    public synchronized BtczReserveTx createReserveTransaction(BigInteger reserveAmount,
                                                               Map<String, BigInteger> penaltyOutputs,
                                                               String returnAddress) {
        BtczAmounts.checkValidAmount(reserveAmount);
        if (BtczFees.isDust(reserveAmount)) throw new IllegalArgumentException("Reserve amount is below the dust threshold: " + reserveAmount);
        BigInteger penaltyTotal = checkPenaltyOutputs(penaltyOutputs, returnAddress);
        if (!isMine(returnAddress)) throw new IllegalArgumentException("Return address is not in this wallet: " + returnAddress);
        BigInteger fee = BtczFees.DEFAULT_FEE;
        BigInteger needed = reserveAmount.add(penaltyTotal).add(fee);

        // largest outputs first, to keep the transaction small
        List<BtczUnspentOutput> candidates = new ArrayList<>();
        for (BtczUnspentOutput output : listUnspent(1, null)) {
            if (output.isSpendable() && !output.isCoinbase() && isPayToPublicKeyHash(output.getScriptPubKey())) candidates.add(output);
        }
        candidates.sort(Comparator.comparing(BtczUnspentOutput::getAmount).reversed());
        List<BtczUnspentOutput> selected = new ArrayList<>();
        BigInteger total = BigInteger.ZERO;
        for (BtczUnspentOutput output : candidates) {
            if (total.compareTo(needed) >= 0 || selected.size() >= MAX_RESERVE_INPUTS) break;

            // while a new block is being added, the wallet can briefly list an output a transaction in
            // that block spends, so check each one against the node's chain and mempool as well
            if (!getSpentOutputs(List.of(output.toOutpoint())).isEmpty()) {
                log.info("Skipping BitcoinZ output {}:{} the wallet lists but the node already sees spent", output.getTxid(), output.getVout());
                continue;
            }
            selected.add(output);
            total = total.add(output.getAmount());
        }
        if (total.compareTo(needed) < 0) {
            throw new IllegalStateException("Not enough available BTCZ: need " + BtczAmounts.format(needed) + " but "
                    + (selected.size() >= MAX_RESERVE_INPUTS ? "the " + MAX_RESERVE_INPUTS + " largest confirmed outputs hold " : "only ")
                    + BtczAmounts.format(total) + " is confirmed and not reserved");
        }

        List<BtczOutpoint> inputs = new ArrayList<>();
        List<BtczPrevOutput> prevOutputs = new ArrayList<>();
        for (BtczUnspentOutput output : selected) {
            inputs.add(output.toOutpoint());
            prevOutputs.add(output.toPrevOutput());
        }
        lockOutputs(inputs);
        try {
            BigInteger returnAmount = total.subtract(penaltyTotal).subtract(fee);
            Map<String, BigInteger> outputs = new LinkedHashMap<>(penaltyOutputs);
            outputs.put(returnAddress, returnAmount);
            String unsigned = createRawTransaction(inputs, outputs, 0, 0L);
            BtczSignResult signed = signRawTransaction(unsigned, prevOutputs);
            if (!signed.isComplete()) throw new IllegalStateException("Could not sign the reserve transaction: " + signed.getErrors());
            String txid = decodeRawTransaction(signed.getHex()).get("txid").getAsString();
            log.info("Created BitcoinZ reserve tx {} spending {} outputs", txid, inputs.size());
            return new BtczReserveTx(txid, signed.getHex(), Collections.unmodifiableList(inputs), total,
                    Collections.unmodifiableMap(new LinkedHashMap<>(penaltyOutputs)), returnAddress, returnAmount, fee);
        } catch (RuntimeException e) {
            unlockOutputs(inputs);
            throw e;
        }
    }

    /**
     * Unlocks the outputs reserved by createReserveTransaction(), e.g. when an offer is
     * cancelled, so the wallet can spend them again.
     */
    public void releaseReserve(BtczReserveTx reserveTx) {
        unlockOutputs(reserveTx.getInputs());
    }

    /**
     * Checks a reserve transaction received from a trader, as the arbitrator does before
     * signing their offer, using only this node's view of the chain:
     * <ul>
     *   <li>every input is an unspent pay-to-public-key-hash output (not spent, even in the mempool),
     *       is not a mining reward, and has at least the given confirmations</li>
     *   <li>every signature is valid and signs the whole transaction (SIGHASH_ALL), so nobody can change its outputs</li>
     *   <li>it pays exactly the expected penalty outputs, and everything else, at least minReturnAmount,
     *       to the return address</li>
     *   <li>its fee is within the network's limits, and it has no time lock, expiry or shielded parts</li>
     * </ul>
     *
     * The transaction is not broadcast. It stays valid only while its inputs are unspent:
     * see getSpentOutputs().
     *
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczReserveTx verifyReserveTransaction(String txHex,
                                                  Map<String, BigInteger> expectedPenaltyOutputs,
                                                  String returnAddress,
                                                  BigInteger minReturnAmount,
                                                  int minConfirmations) {
        BigInteger penaltyTotal = checkPenaltyOutputs(expectedPenaltyOutputs, returnAddress);
        BtczAmounts.checkValidAmount(minReturnAmount);
        if (minConfirmations < 1) throw new IllegalArgumentException("Reserve inputs must have at least 1 confirmation");
        JsonObject tx = decodeRawTransaction(txHex);

        if (tx.get("locktime").getAsLong() != 0) throw new IllegalArgumentException("Reserve tx has a time lock");
        if (tx.has("expiryheight") && tx.get("expiryheight").getAsLong() != 0) {
            throw new IllegalArgumentException("Reserve tx expires at block " + tx.get("expiryheight").getAsLong());
        }
        checkNoShieldedParts(tx, "Reserve tx");

        // inputs and signatures
        SignedInputs signedInputs = checkSignedInputs(tx, txHex, "Reserve tx", minConfirmations);
        List<BtczOutpoint> inputs = signedInputs.outpoints;
        BigInteger inputAmount = signedInputs.amount;

        // outputs: exactly the penalty outputs plus one return output
        Map<String, BigInteger> actualOutputs = getSingleAddressOutputs(tx, "Reserve tx");
        BigInteger returnAmount = actualOutputs.remove(returnAddress);
        if (returnAmount == null) throw new IllegalArgumentException("Reserve tx does not pay the return address " + returnAddress);
        if (returnAmount.compareTo(minReturnAmount) < 0) {
            throw new IllegalArgumentException("Reserve tx returns " + returnAmount + " but at least " + minReturnAmount + " is needed");
        }
        if (!actualOutputs.equals(new HashMap<>(expectedPenaltyOutputs))) {
            throw new IllegalArgumentException("Reserve tx pays penalty outputs " + actualOutputs + " but expected " + expectedPenaltyOutputs);
        }
        BigInteger fee = inputAmount.subtract(penaltyTotal).subtract(returnAmount);
        BtczFees.checkFee(fee);

        return new BtczReserveTx(tx.get("txid").getAsString(), txHex, Collections.unmodifiableList(inputs), inputAmount,
                Collections.unmodifiableMap(new LinkedHashMap<>(expectedPenaltyOutputs)), returnAddress, returnAmount, fee);
    }

    // the inputs of a signed transaction from another party, with their total, as checked by checkSignedInputs()
    private static class SignedInputs {
        final List<BtczOutpoint> outpoints;
        final BigInteger amount;

        SignedInputs(List<BtczOutpoint> outpoints, BigInteger amount) {
            this.outpoints = outpoints;
            this.amount = amount;
        }
    }

    /**
     * Checks the inputs of a signed transaction from another party, using only this node's view
     * of the chain: each is a distinct, unspent (even in the mempool), confirmed, transparent
     * pay-to-public-key-hash output that is not a mining reward, signed with SIGHASH_ALL so nobody
     * can change the outputs, and every signature is valid.
     */
    private SignedInputs checkSignedInputs(JsonObject tx, String txHex, String what, int minConfirmations) {
        JsonArray vin = tx.getAsJsonArray("vin");
        if (vin.size() == 0 || vin.size() > MAX_RESERVE_INPUTS) throw new IllegalArgumentException(what + " has " + vin.size() + " inputs");
        List<BtczOutpoint> inputs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        BigInteger inputAmount = BigInteger.ZERO;
        for (JsonElement element : vin) {
            JsonObject in = element.getAsJsonObject();
            if (!in.has("txid")) throw new IllegalArgumentException(what + " has a coinbase input");
            BtczOutpoint outpoint = new BtczOutpoint(in.get("txid").getAsString(), in.get("vout").getAsInt());
            if (!seen.add(outpoint.getTxid().toLowerCase() + ":" + outpoint.getVout())) {
                throw new IllegalArgumentException(what + " spends " + outpoint + " twice");
            }
            JsonElement txOut = rpc.call("gettxout", outpoint.getTxid(), outpoint.getVout(), true);
            if (txOut == null || txOut.isJsonNull()) throw new IllegalArgumentException(what + " input " + outpoint + " is spent or does not exist");
            JsonObject coin = txOut.getAsJsonObject();
            if (getBoolean(coin, "coinbase")) throw new IllegalArgumentException(what + " input " + outpoint + " is a mining reward");
            long confirmations = coin.get("confirmations").getAsLong();
            if (confirmations < minConfirmations) {
                throw new IllegalArgumentException(what + " input " + outpoint + " has " + confirmations + " confirmations, need " + minConfirmations);
            }
            if (!isPayToPublicKeyHash(coin.getAsJsonObject("scriptPubKey").get("hex").getAsString())) {
                throw new IllegalArgumentException(what + " input " + outpoint + " is not a pay-to-public-key-hash output");
            }
            String[] scriptSig = in.getAsJsonObject("scriptSig").get("asm").getAsString().trim().split(" ");
            if (scriptSig.length != 2 || !scriptSig[0].endsWith("[ALL]")) {
                throw new IllegalArgumentException(what + " input " + outpoint + " is not signed with SIGHASH_ALL");
            }
            inputs.add(outpoint);
            inputAmount = inputAmount.add(BtczAmounts.fromJson(coin.get("value")));
        }

        // signatures: the node checks every input's signature against the coins it spends,
        // without adding any (an empty key list means it signs with no keys)
        JsonObject check = rpc.call("signrawtransaction", txHex, new JsonArray(), new JsonArray()).getAsJsonObject();
        if (!getBoolean(check, "complete") || !txHex.equalsIgnoreCase(check.get("hex").getAsString())) {
            throw new IllegalArgumentException(what + " signatures are not valid: " + check.get("errors"));
        }
        return new SignedInputs(Collections.unmodifiableList(inputs), inputAmount);
    }

    /**
     * Whether a transaction is completely and validly signed, as the node checks it against the
     * coins it spends, without adding any signature.
     */
    public boolean isFullySigned(String txHex) {
        JsonObject check = rpc.call("signrawtransaction", txHex, new JsonArray(), new JsonArray()).getAsJsonObject();
        return getBoolean(check, "complete") && txHex.equalsIgnoreCase(check.get("hex").getAsString());
    }

    // ------------------------------- deposits into escrow -------------------------------

    /**
     * Builds and signs a trader's deposit into a trade's escrow, without broadcasting it: the
     * arbitrator broadcasts both traders' deposits together.
     *
     * It spends exactly the outputs the trader reserved for the trade (see
     * createReserveTransaction()), so the reserve transaction can no longer be mined once the
     * deposit is, pays the escrow amount to the escrow address and the trade fee outputs, and
     * returns the rest, less the standard fee, to the change address. Change too small to
     * send (dust) is added to the network fee instead. The deposit has no time lock or expiry.
     *
     * @param reservedInputs the trader's reserved outputs, all of which are spent
     * @param escrowAddress the trade's 2-of-3 escrow address
     * @param escrowAmount the amount the trader locks in escrow, in atomic units
     * @param feeOutputs addresses and amounts of the trade fee, in atomic units; none may be dust; may be empty
     * @param changeAddress this wallet's own address that receives the rest
     * @throws IllegalStateException if the reserved outputs do not hold enough
     */
    public BtczDepositTx createDepositTransaction(List<BtczOutpoint> reservedInputs,
                                                  String escrowAddress,
                                                  BigInteger escrowAmount,
                                                  Map<String, BigInteger> feeOutputs,
                                                  String changeAddress) {
        if (reservedInputs == null || reservedInputs.isEmpty()) throw new IllegalArgumentException("No reserved outputs to deposit");
        BigInteger feeTotal = checkDepositOutputs(escrowAddress, escrowAmount, feeOutputs, changeAddress);
        if (!isMine(changeAddress)) throw new IllegalArgumentException("Change address is not in this wallet: " + changeAddress);

        // the reserved outputs are locked, so their details come from the chain rather than listUnspent()
        List<BtczPrevOutput> prevOutputs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        BigInteger total = BigInteger.ZERO;
        for (BtczOutpoint input : reservedInputs) {
            checkTxid(input.getTxid());
            if (!seen.add(input.getTxid().toLowerCase() + ":" + input.getVout())) throw new IllegalArgumentException("Reserved output listed twice: " + input);
            JsonElement txOut = rpc.call("gettxout", input.getTxid(), input.getVout(), true);
            if (txOut == null || txOut.isJsonNull()) throw new IllegalStateException("Reserved output " + input + " is spent or does not exist");
            JsonObject coin = txOut.getAsJsonObject();
            BigInteger amount = BtczAmounts.fromJson(coin.get("value"));
            prevOutputs.add(new BtczPrevOutput(input.getTxid(), input.getVout(), coin.getAsJsonObject("scriptPubKey").get("hex").getAsString(), null, amount));
            total = total.add(amount);
        }

        BigInteger fee = BtczFees.DEFAULT_FEE;
        BigInteger change = total.subtract(escrowAmount).subtract(feeTotal).subtract(fee);
        if (change.signum() < 0) {
            throw new IllegalStateException("Reserved outputs hold " + BtczAmounts.format(total) + " BTCZ but the deposit needs "
                    + BtczAmounts.format(escrowAmount.add(feeTotal).add(fee)));
        }
        Map<String, BigInteger> outputs = new LinkedHashMap<>();
        outputs.put(escrowAddress, escrowAmount);
        outputs.putAll(feeOutputs);
        if (BtczFees.isDust(change)) {
            fee = fee.add(change);
            change = BigInteger.ZERO;
        } else {
            outputs.put(changeAddress, change);
        }
        BtczFees.checkFee(fee);

        String unsigned = createRawTransaction(new ArrayList<>(reservedInputs), outputs, 0, 0L);
        BtczSignResult signed = signRawTransaction(unsigned, prevOutputs);
        if (!signed.isComplete()) throw new IllegalStateException("Could not sign the deposit transaction: " + signed.getErrors());
        String txid = decodeRawTransaction(signed.getHex()).get("txid").getAsString();
        log.info("Created BitcoinZ deposit tx {} paying {} BTCZ into escrow {}", txid, BtczAmounts.format(escrowAmount), escrowAddress);
        return new BtczDepositTx(txid, signed.getHex(), List.copyOf(reservedInputs), total, escrowAddress, escrowAmount,
                Collections.unmodifiableMap(new LinkedHashMap<>(feeOutputs)), change.signum() > 0 ? changeAddress : null, change, fee);
    }

    /**
     * Checks a trader's deposit, as the arbitrator does before broadcasting it, using only this
     * node's view of the chain:
     * <ul>
     *   <li>it spends exactly the outputs the trader reserved, each unspent, confirmed and signed
     *       with SIGHASH_ALL (see verifyReserveTransaction())</li>
     *   <li>it pays exactly the escrow amount to the escrow address and exactly the trade fee
     *       outputs, plus at most one change output</li>
     *   <li>its fee is within the network's limits, and it has no time lock, expiry or shielded parts</li>
     * </ul>
     *
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczDepositTx verifyDepositTransaction(String txHex,
                                                  Collection<BtczOutpoint> reservedInputs,
                                                  String escrowAddress,
                                                  BigInteger escrowAmount,
                                                  Map<String, BigInteger> expectedFeeOutputs,
                                                  int minConfirmations) {
        BigInteger feeTotal = checkDepositOutputs(escrowAddress, escrowAmount, expectedFeeOutputs, null);
        if (minConfirmations < 1) throw new IllegalArgumentException("Deposit inputs must have at least 1 confirmation");
        if (reservedInputs == null || reservedInputs.isEmpty()) throw new IllegalArgumentException("No reserved outputs given");
        JsonObject tx = decodeRawTransaction(txHex);
        if (tx.get("locktime").getAsLong() != 0) throw new IllegalArgumentException("Deposit tx has a time lock");
        if (tx.has("expiryheight") && tx.get("expiryheight").getAsLong() != 0) {
            throw new IllegalArgumentException("Deposit tx expires at block " + tx.get("expiryheight").getAsLong());
        }
        checkNoShieldedParts(tx, "Deposit tx");

        // inputs: exactly the reserved outputs
        SignedInputs signedInputs = checkSignedInputs(tx, txHex, "Deposit tx", minConfirmations);
        Set<String> expected = new HashSet<>();
        for (BtczOutpoint input : reservedInputs) expected.add(input.getTxid().toLowerCase() + ":" + input.getVout());
        Set<String> actual = new HashSet<>();
        for (BtczOutpoint input : signedInputs.outpoints) actual.add(input.getTxid().toLowerCase() + ":" + input.getVout());
        if (!actual.equals(expected)) throw new IllegalArgumentException("Deposit tx spends " + actual + " but the reserved outputs are " + expected);

        // outputs: the escrow amount, the trade fee outputs and at most one change output
        Map<String, BigInteger> outputs = getSingleAddressOutputs(tx, "Deposit tx");
        BigInteger escrowPaid = outputs.remove(escrowAddress);
        if (!escrowAmount.equals(escrowPaid)) throw new IllegalArgumentException("Deposit tx pays " + escrowPaid + " into escrow but expected " + escrowAmount);
        for (Map.Entry<String, BigInteger> feeOutput : expectedFeeOutputs.entrySet()) {
            BigInteger paid = outputs.remove(feeOutput.getKey());
            if (!feeOutput.getValue().equals(paid)) {
                throw new IllegalArgumentException("Deposit tx pays " + paid + " to " + feeOutput.getKey() + " but the trade fee output is " + feeOutput.getValue());
            }
        }
        if (outputs.size() > 1) throw new IllegalArgumentException("Deposit tx has unexpected outputs " + outputs);
        String changeAddress = outputs.isEmpty() ? null : outputs.keySet().iterator().next();
        BigInteger change = outputs.isEmpty() ? BigInteger.ZERO : outputs.get(changeAddress);
        BigInteger fee = signedInputs.amount.subtract(escrowAmount).subtract(feeTotal).subtract(change);
        BtczFees.checkFee(fee);

        return new BtczDepositTx(tx.get("txid").getAsString(), txHex, signedInputs.outpoints, signedInputs.amount, escrowAddress, escrowAmount,
                Collections.unmodifiableMap(new LinkedHashMap<>(expectedFeeOutputs)), changeAddress, change, fee);
    }

    private static BigInteger checkDepositOutputs(String escrowAddress,
                                                  BigInteger escrowAmount,
                                                  Map<String, BigInteger> feeOutputs,
                                                  @Nullable String changeAddress) {
        if (escrowAddress == null || escrowAddress.isEmpty()) throw new IllegalArgumentException("No escrow address given");
        BtczAmounts.checkValidAmount(escrowAmount);
        if (BtczFees.isDust(escrowAmount)) throw new IllegalArgumentException("Escrow amount is below the dust threshold: " + escrowAmount);
        if (feeOutputs == null) throw new IllegalArgumentException("No trade fee outputs given");
        if (feeOutputs.containsKey(escrowAddress)) throw new IllegalArgumentException("The escrow address cannot receive the trade fee");
        if (changeAddress != null && (changeAddress.equals(escrowAddress) || feeOutputs.containsKey(changeAddress))) {
            throw new IllegalArgumentException("The change address must differ from the escrow and trade fee addresses");
        }
        BigInteger total = BigInteger.ZERO;
        for (Map.Entry<String, BigInteger> output : feeOutputs.entrySet()) {
            BtczAmounts.checkValidAmount(output.getValue());
            if (BtczFees.isDust(output.getValue())) {
                throw new IllegalArgumentException("Trade fee output to " + output.getKey() + " is below the dust threshold: " + output.getValue());
            }
            total = total.add(output.getValue());
        }
        return total;
    }

    /**
     * Returns which of the given outputs are spent, counting spends still waiting in the
     * mempool, or no longer exist. Used to watch reserved funds: once any input of a reserve
     * tx is spent, the reserve tx can no longer be mined.
     */
    public List<BtczOutpoint> getSpentOutputs(Collection<BtczOutpoint> outputs) {
        List<BtczOutpoint> spent = new ArrayList<>();
        for (BtczOutpoint output : outputs) {
            checkTxid(output.getTxid());
            JsonElement txOut = rpc.call("gettxout", output.getTxid(), output.getVout(), true);
            if (txOut == null || txOut.isJsonNull()) spent.add(output);
        }
        return spent;
    }

    private static BigInteger checkPenaltyOutputs(Map<String, BigInteger> penaltyOutputs, String returnAddress) {
        if (penaltyOutputs == null || penaltyOutputs.isEmpty()) throw new IllegalArgumentException("A reserve tx needs at least one penalty output");
        if (returnAddress == null || returnAddress.isEmpty()) throw new IllegalArgumentException("No return address given");
        if (penaltyOutputs.containsKey(returnAddress)) throw new IllegalArgumentException("The return address cannot receive the penalty");
        BigInteger total = BigInteger.ZERO;
        for (Map.Entry<String, BigInteger> output : penaltyOutputs.entrySet()) {
            BtczAmounts.checkValidAmount(output.getValue());
            if (BtczFees.isDust(output.getValue())) {
                throw new IllegalArgumentException("Penalty output to " + output.getKey() + " is below the dust threshold: " + output.getValue());
            }
            total = total.add(output.getValue());
        }
        return total;
    }

    // OP_DUP OP_HASH160 <20 bytes> OP_EQUALVERIFY OP_CHECKSIG
    private static boolean isPayToPublicKeyHash(String scriptPubKeyHex) {
        return scriptPubKeyHex != null && P2PKH_SCRIPT_PATTERN.matcher(scriptPubKeyHex).matches();
    }

    // ------------------------------- helpers -------------------------------

    static List<String> checkAndSortKeys(int requiredSignatures, Collection<String> publicKeys) {
        if (publicKeys == null || publicKeys.isEmpty()) throw new IllegalArgumentException("No public keys given");
        if (publicKeys.size() > MAX_MULTISIG_KEYS) throw new IllegalArgumentException("Too many public keys: " + publicKeys.size());
        if (requiredSignatures < 1 || requiredSignatures > publicKeys.size()) {
            throw new IllegalArgumentException("Required signatures must be between 1 and " + publicKeys.size());
        }
        List<String> keys = new ArrayList<>();
        for (String key : publicKeys) {
            if (key == null || !PUBLIC_KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("Not a compressed public key: " + key);
            }
            keys.add(key.toLowerCase());
        }
        if (new HashSet<>(keys).size() != keys.size()) throw new IllegalArgumentException("Public keys must be distinct");
        Collections.sort(keys);
        return keys;
    }

    private static void checkNoShieldedParts(JsonObject tx, String what) {
        for (String shieldedPart : List.of("vJoinSplit", "vShieldedSpend", "vShieldedOutput")) {
            if (tx.has(shieldedPart) && tx.getAsJsonArray(shieldedPart).size() > 0) {
                throw new IllegalArgumentException(what + " has shielded parts (" + shieldedPart + ")");
            }
        }
    }

    // outputs of a decoded transaction by address, each of which must pay a single address once
    private static Map<String, BigInteger> getSingleAddressOutputs(JsonObject tx, String what) {
        Map<String, BigInteger> outputs = new HashMap<>();
        for (JsonElement element : tx.getAsJsonArray("vout")) {
            JsonObject out = element.getAsJsonObject();
            JsonObject script = out.getAsJsonObject("scriptPubKey");
            JsonArray addresses = script.has("addresses") ? script.getAsJsonArray("addresses") : null;
            if (addresses == null || addresses.size() != 1) {
                throw new IllegalArgumentException(what + " output " + out.get("n") + " does not pay a single address");
            }
            String address = addresses.get(0).getAsString();
            if (outputs.put(address, BigInteger.valueOf(out.get("valueZat").getAsLong())) != null) {
                throw new IllegalArgumentException(what + " pays " + address + " more than once");
            }
        }
        return outputs;
    }

    private static void checkTxid(String txid) {
        if (txid == null || !TXID_PATTERN.matcher(txid).matches()) throw new IllegalArgumentException("Invalid transaction id: " + txid);
    }

    private static void checkHex(String hex) {
        if (hex == null || !HEX_PATTERN.matcher(hex).matches()) throw new IllegalArgumentException("Invalid transaction hex");
    }

    private static JsonArray toJsonArray(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    @Nullable
    private static String getString(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static boolean getBoolean(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        return value != null && !value.isJsonNull() && value.getAsBoolean();
    }

    private static double getDouble(JsonObject obj, String key, double defaultValue) {
        JsonElement value = obj.get(key);
        return value == null || value.isJsonNull() ? defaultValue : value.getAsDouble();
    }
}
