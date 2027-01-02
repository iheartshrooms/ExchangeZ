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
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import haveno.core.btcz.rpc.BtczRpcConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.SignatureDecodeException;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: a stand-in for bitcoinzd for traders who reach BitcoinZ through public Electrum
 * servers. It answers, on this computer only and with a password, the node calls ExchangeZ makes
 * for BitcoinZ (BtczWalletService), from the wallet ExchangeZ holds ({@link ElectrumWallet}) and
 * the servers, so offers, trades and swaps work the same way with or without a BitcoinZ node. It
 * follows the stand-in for Bitcoin and Litecoin ({@link ElectrumSwapNode}).
 *
 * Its signature checks (signrawtransaction without keys) cover the inputs traders meet: the
 * wallet's transparent coins and the trades' multisig escrows. Other checks only an arbitrator
 * makes, on a whole chain's view, and arbitrators keep full BitcoinZ nodes. A transaction is
 * known only if it pays or spends a wallet or watched address, or when asked for by its id.
 */
@Slf4j
public class ElectrumBtczNode {

    private static final String USER = "exchangez";
    // how often the wallet asks the servers for news, in the background
    private static final long REFRESH_SECONDS = 20;
    // the expiry bitcoinzd gives a new transaction when none is asked for (DEFAULT_TX_EXPIRY_DELTA)
    private static final int DEFAULT_EXPIRY_DELTA = 20;
    private static final int OP_0 = 0x00;
    private static final int OP_PUSHDATA1 = 0x4c;
    private static final int OP_PUSHDATA2 = 0x4d;
    private static final int OP_1 = 0x51;
    private static final int OP_16 = 0x60;
    private static final int OP_CHECKMULTISIG = 0xae;
    private static final int SIGHASH_ALL = 1;
    private static final int RPC_MISC_ERROR = -1;
    private static final int RPC_INVALID_PARAMETER = -8;
    private static final int RPC_INVALID_ADDRESS_OR_KEY = -5;
    private static final int RPC_WALLET_ERROR = -4;
    private static final int RPC_WALLET_INSUFFICIENT_FUNDS = -6;
    private static final int RPC_DESERIALIZATION_ERROR = -22;
    private static final int RPC_VERIFY_REJECTED = -26;
    private static final int RPC_VERIFY_ALREADY_IN_CHAIN = -27;
    private static final int RPC_IN_WARMUP = -28;
    private static final int RPC_METHOD_NOT_FOUND = -32601;

    // a node error, as bitcoinzd returns it
    static final class RpcError extends RuntimeException {
        final int code;

        RpcError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    // an output being spent, as signing and checking need it
    private static final class Spent {
        final byte[] script;
        final long amount;
        @Nullable
        final byte[] redeemScript;

        Spent(byte[] script, long amount, @Nullable byte[] redeemScript) {
            this.script = script;
            this.amount = amount;
            this.redeemScript = redeemScript;
        }
    }

    private final ElectrumNetwork network;
    private final ElectrumWallet wallet;
    private final BitcoinZChainParams params;
    private final ElectrumAddress addresses;
    private final File stateFile;
    private final String password;
    // the redeem scripts of the multisig escrows added with addmultisigaddress, by address
    private final Map<String, byte[]> redeemScripts = new LinkedHashMap<>();
    // outpoints locked with lockunspent; forgotten on restart, as by a node
    private final Set<String> locked = new HashSet<>();
    @Nullable
    private HttpServer server;
    @Nullable
    private ScheduledExecutorService refresher;
    @Nullable
    private volatile String refreshProblem;
    private volatile boolean refreshed; // the wallet has been brought up to date since start

    /**
     * @param stateFile where the escrows' redeem scripts are kept
     */
    public ElectrumBtczNode(ElectrumNetwork network, ElectrumWallet wallet, File stateFile) {
        if (!(network.getParams() instanceof BitcoinZChainParams)) throw new IllegalArgumentException("Not a BitcoinZ network");
        this.network = network;
        this.wallet = wallet;
        this.params = (BitcoinZChainParams) network.getParams();
        this.addresses = ElectrumAddress.ofBitcoinZ(params.isRegtest());
        this.stateFile = stateFile;
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        this.password = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        load();
    }

    public ElectrumWallet getWallet() {
        return wallet;
    }

    /**
     * Starts answering on a free port of this computer.
     */
    public synchronized void start() throws IOException {
        if (server != null) return;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        refresher = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BitcoinZ public servers");
            thread.setDaemon(true);
            return thread;
        });
        refresher.scheduleWithFixedDelay(this::refresh, 0, REFRESH_SECONDS, TimeUnit.SECONDS);
        log.info("BitcoinZ through public servers answers on port {}", server.getAddress().getPort());
    }

    public synchronized void stop() {
        if (refresher != null) refresher.shutdownNow();
        refresher = null;
        if (server != null) server.stop(0);
        server = null;
        network.close();
    }

    /**
     * How ExchangeZ reaches this stand-in, as it would a node.
     */
    public synchronized BtczRpcConfig getRpcConfig() {
        if (server == null) throw new IllegalStateException("Not started");
        return new BtczRpcConfig("127.0.0.1", server.getAddress().getPort(), USER, password);
    }

    /**
     * Whether the wallet has been brought up to date since start.
     */
    public boolean isRefreshed() {
        return refreshed;
    }

    private void refresh() {
        try {
            wallet.refresh();
            refreshed = true;
            refreshProblem = null;
        } catch (Exception e) {
            refreshProblem = e.getMessage();
            log.info("Couldn't update the BitcoinZ wallet from public servers: {}", e.getMessage());
        }
    }

    // after something that changes what the wallet watches: look straight away
    private void refreshNow() {
        ScheduledExecutorService executor = refresher;
        if (executor != null) executor.execute(this::refresh);
    }

    private void handle(HttpExchange exchange) throws IOException {
        JsonElement id = JsonNull.INSTANCE;
        JsonObject response = new JsonObject();
        int status = 200;
        if (!isAuthorized(exchange.getRequestHeaders().getFirst("Authorization"))) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        try (InputStream in = exchange.getRequestBody()) {
            JsonObject request = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (request.has("id")) id = request.get("id");
            JsonArray params = request.has("params") && request.get("params").isJsonArray() ? request.getAsJsonArray("params") : new JsonArray();
            JsonElement result = call(request.get("method").getAsString(), params);
            response.add("result", result == null ? JsonNull.INSTANCE : result);
            response.add("error", JsonNull.INSTANCE);
        } catch (RpcError e) {
            status = e.code == RPC_METHOD_NOT_FOUND ? 404 : 500;
            response.add("result", JsonNull.INSTANCE);
            response.add("error", error(e.code, e.getMessage()));
        } catch (RuntimeException e) {
            status = 500;
            log.info("BitcoinZ through public servers could not answer: {}", e.toString());
            response.add("result", JsonNull.INSTANCE);
            response.add("error", error(RPC_MISC_ERROR, String.valueOf(e.getMessage())));
        }
        response.add("id", id);
        byte[] body = response.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private boolean isAuthorized(@Nullable String header) {
        if (header == null || !header.startsWith("Basic ")) return false;
        byte[] given = header.substring(6).trim().getBytes(StandardCharsets.US_ASCII);
        byte[] expected = Base64.getEncoder().encodeToString((USER + ":" + password).getBytes(StandardCharsets.UTF_8)).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(given, expected);
    }

    private static JsonObject error(int code, String message) {
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        return error;
    }

    // ------------------------------------- the calls -------------------------------------

    synchronized JsonElement call(String method, JsonArray params) {
        try {
            return answer(method, params);
        } catch (ElectrumException e) {
            throw new RpcError(RPC_MISC_ERROR, e.getMessage());
        }
    }

    private JsonElement answer(String method, JsonArray params) throws ElectrumException {
        switch (method) {
            case "getblockchaininfo": return blockchainInfo();
            case "getblockcount": return new JsonPrimitive(tip());
            case "getblockhash": return new JsonPrimitive(blockHash(params.get(0).getAsInt()));
            case "getblockheader": return blockHeader(params.get(0).getAsString());
            case "getchaintips": return chainTips();
            case "reconsiderblock": return JsonNull.INSTANCE; // no invalid blocks: a server's bad header is refused, not kept
            case "getbalance": return amount(balance(params.size() > 1 ? params.get(1).getAsInt() : 1));
            case "getunconfirmedbalance": return amount(wallet.getPendingBalance());
            case "getnewaddress": return new JsonPrimitive(wallet.newAddress());
            case "getrawchangeaddress": return new JsonPrimitive(wallet.newChangeAddress());
            case "validateaddress": return validateAddress(params.get(0).getAsString());
            case "listreceivedbyaddress": return listReceived();
            case "getreceivedbyaddress": return amount(receivedBy(params.get(0).getAsString(), params.size() > 1 ? params.get(1).getAsInt() : 1));
            case "sendtoaddress": return new JsonPrimitive(sendToAddress(params));
            case "listunspent": return listUnspent(params);
            case "lockunspent": return lockUnspent(params.get(0).getAsBoolean(), params.size() > 1 ? params.get(1).getAsJsonArray() : new JsonArray());
            case "listlockunspent": return listLocked();
            case "gettxout": return txOut(params.get(0).getAsString(), params.get(1).getAsInt());
            case "backupwallet": return new JsonPrimitive(backup(params.get(0).getAsString()));
            case "listtransactions": return listTransactions(params);
            case "gettransaction": return getTransaction(params.get(0).getAsString());
            case "listsinceblock": return listSinceBlock(params.get(0).getAsString());
            case "getrawmempool": return rawMempool();
            case "createmultisig": return multisig(params.get(0).getAsInt(), params.get(1).getAsJsonArray(), false);
            case "addmultisigaddress": return multisig(params.get(0).getAsInt(), params.get(1).getAsJsonArray(), true).get("address");
            case "importaddress": return importAddress(params.get(0).getAsString());
            case "createrawtransaction": return new JsonPrimitive(createRaw(params));
            case "signrawtransaction": return sign(params);
            case "sendrawtransaction": return new JsonPrimitive(broadcast(params.get(0).getAsString()));
            case "decodescript": return decodeScript(params.get(0).getAsString());
            case "decoderawtransaction": return decode(params.get(0).getAsString());
            case "stop": return new JsonPrimitive("BitcoinZ through public servers doesn't stop this way");
            default: throw new RpcError(RPC_METHOD_NOT_FOUND, "Method not found: " + method);
        }
    }

    private int tip() {
        int tip = network.getHeaderChain().getTipHeight();
        if (tip < 0) throw new RpcError(RPC_IN_WARMUP, "Connecting to public BitcoinZ servers");
        return tip;
    }

    private JsonObject blockchainInfo() {
        // headers saved by the last run don't make the wallet up to date: starting until the first refresh is done
        if (!refreshed || network.getHeaderChain().getTipHeight() < 0) {
            // like a node that's still starting, so the app shows it as starting rather than as an error
            throw new RpcError(RPC_IN_WARMUP, "Connecting to public BitcoinZ servers" + (refreshProblem == null ? "" : ": " + refreshProblem));
        }
        int tip = tip();
        JsonObject info = new JsonObject();
        info.addProperty("chain", params.isRegtest() ? "regtest" : "main");
        info.addProperty("blocks", tip);
        info.addProperty("headers", tip);
        info.addProperty("bestblockhash", blockHash(tip));
        info.addProperty("verificationprogress", 1.0);
        JsonObject consensus = new JsonObject();
        consensus.addProperty("chaintip", String.format("%08x", params.getBranchId(tip)));
        consensus.addProperty("nextblock", String.format("%08x", params.getBranchId(tip + 1)));
        info.add("consensus", consensus);
        return info;
    }

    private String blockHash(int height) {
        String hash = network.getHeaderChain().getBlockHash(height);
        if (hash == null) throw new RpcError(RPC_INVALID_PARAMETER, "Block height out of range");
        return hash;
    }

    private JsonObject blockHeader(String hash) {
        ElectrumHeaderChain headers = network.getHeaderChain();
        for (int height = headers.getTipHeight(); height >= headers.getCheckpointHeight(); height--) {
            if (!hash.equalsIgnoreCase(headers.getBlockHash(height))) continue;
            long time = Utils.readUint32(headers.getHeader(height), 100); // BitcoinZ's header: the time after the Sapling root
            JsonObject header = new JsonObject();
            header.addProperty("hash", hash.toLowerCase(Locale.ROOT));
            header.addProperty("height", height);
            header.addProperty("confirmations", headers.getTipHeight() - height + 1);
            header.addProperty("time", time);
            return header;
        }
        throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Block not found");
    }

    private JsonArray chainTips() {
        JsonObject active = new JsonObject();
        active.addProperty("height", tip());
        active.addProperty("hash", blockHash(tip()));
        active.addProperty("branchlen", 0);
        active.addProperty("status", "active");
        JsonArray tips = new JsonArray();
        tips.add(active);
        return tips;
    }

    // ------------------------------------- balances and addresses -------------------------------------

    // what the wallet can spend on its own with at least minConfirmations, locked coins included, as getbalance counts it
    private long balance(int minConfirmations) {
        long total = 0;
        for (ElectrumWallet.Utxo utxo : wallet.getUtxos()) {
            if (utxo.getConfirmations() >= minConfirmations || (minConfirmations == 0 && utxo.isOwnChange())) total += utxo.getAmount();
        }
        return total;
    }

    private JsonObject validateAddress(String address) {
        JsonObject json = new JsonObject();
        byte[] script;
        try {
            script = addresses.toScriptPubKey(address);
        } catch (IllegalArgumentException e) {
            json.addProperty("isvalid", false);
            return json;
        }
        boolean isScript = isPayToScriptHash(script);
        ECKey key = wallet.getKey(script);
        json.addProperty("isvalid", true);
        json.addProperty("address", address);
        json.addProperty("scriptPubKey", Utils.HEX.encode(script));
        json.addProperty("ismine", key != null);
        json.addProperty("iswatchonly", key == null && wallet.isWatched(script));
        json.addProperty("isscript", isScript);
        if (key != null) {
            json.addProperty("pubkey", Utils.HEX.encode(key.getPubKey()));
            json.addProperty("iscompressed", key.isCompressed());
        }
        return json;
    }

    // the one unused receiving address, so the app shows the same deposit address until it's used
    private JsonArray listReceived() {
        JsonObject entry = new JsonObject();
        entry.addProperty("address", wallet.getReceiveAddress());
        entry.add("amount", amount(0));
        entry.addProperty("confirmations", 0);
        entry.add("txids", new JsonArray());
        JsonArray list = new JsonArray();
        list.add(entry);
        return list;
    }

    private long receivedBy(String address, int minConfirmations) {
        byte[] script = toScriptOrThrow(address);
        long total = 0;
        for (String txid : wallet.getKnownTxids()) {
            ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
            if (known == null || known.getConfirmations() < minConfirmations) continue;
            for (ElectrumTx.Output output : known.getTx().getOutputs()) if (Arrays.equals(output.getScript(), script)) total += output.getAmount();
        }
        return total;
    }

    // sendtoaddress address amount comment comment_to subtract_fee: never spends locked coins
    private String sendToAddress(JsonArray params) throws ElectrumException {
        String address = params.get(0).getAsString();
        toScriptOrThrow(address);
        long amount = toZats(params.get(1));
        boolean subtractFee = params.size() > 4 && params.get(4).getAsBoolean();
        ElectrumWallet.PreparedSend prepared;
        try {
            prepared = wallet.prepareSend(address, amount, subtractFee, new HashSet<>(locked));
        } catch (ElectrumException e) {
            throw new RpcError(RPC_WALLET_INSUFFICIENT_FUNDS, e.getMessage());
        }
        if (subtractFee && prepared.getAmount() + prepared.getFee() > amount) {
            throw new RpcError(RPC_WALLET_INSUFFICIENT_FUNDS, "The wallet holds more than the amount to send with the fee taken from it");
        }
        return wallet.send(prepared);
    }

    private JsonArray listUnspent(JsonArray params) {
        int minConf = params.size() > 0 ? params.get(0).getAsInt() : 1;
        int maxConf = params.size() > 1 ? params.get(1).getAsInt() : 9999999;
        Set<String> scripts = null;
        if (params.size() > 2 && params.get(2).isJsonArray() && params.get(2).getAsJsonArray().size() > 0) {
            scripts = new HashSet<>();
            for (JsonElement address : params.get(2).getAsJsonArray()) scripts.add(Utils.HEX.encode(toScriptOrThrow(address.getAsString())));
        }
        JsonArray list = new JsonArray();
        for (ElectrumWallet.Output coin : wallet.getUnspentOutputs()) {
            String scriptHex = Utils.HEX.encode(coin.getScript());
            if (coin.getConfirmations() < minConf || coin.getConfirmations() > maxConf) continue;
            if (scripts != null && !scripts.contains(scriptHex)) continue;
            if (locked.contains(outpoint(coin.getTxid(), coin.getVout()))) continue;
            JsonObject json = new JsonObject();
            json.addProperty("txid", coin.getTxid());
            json.addProperty("vout", coin.getVout());
            json.addProperty("generated", false);
            String address = addresses.fromScript(coin.getScript());
            if (address != null) json.addProperty("address", address);
            json.addProperty("scriptPubKey", scriptHex);
            byte[] redeem = address == null ? null : redeemScripts.get(address);
            if (redeem != null) json.addProperty("redeemScript", Utils.HEX.encode(redeem));
            json.add("amount", amount(coin.getAmount()));
            json.addProperty("amountZat", coin.getAmount());
            json.addProperty("confirmations", coin.getConfirmations());
            json.addProperty("spendable", wallet.getKey(coin.getScript()) != null);
            list.add(json);
        }
        return list;
    }

    // lockunspent unlock [{txid, vout}]: locks are kept in memory only, as by a node
    private JsonElement lockUnspent(boolean unlock, JsonArray outputs) {
        for (JsonElement element : outputs) {
            JsonObject output = element.getAsJsonObject();
            String outpoint = outpoint(output.get("txid").getAsString(), output.get("vout").getAsLong());
            if (unlock) locked.remove(outpoint);
            else locked.add(outpoint);
        }
        return new JsonPrimitive(true);
    }

    private JsonArray listLocked() {
        JsonArray list = new JsonArray();
        for (String outpoint : locked) {
            int colon = outpoint.indexOf(':');
            JsonObject json = new JsonObject();
            json.addProperty("txid", outpoint.substring(0, colon));
            json.addProperty("vout", Integer.parseInt(outpoint.substring(colon + 1)));
            list.add(json);
        }
        return list;
    }

    // an unspent output, counting spends waiting to confirm, or null: the wallet's own first, else asked of the servers
    private JsonElement txOut(String txid, int vout) throws ElectrumException {
        ElectrumWallet.Output found = null;
        for (ElectrumWallet.Output coin : wallet.getUnspentOutputs()) {
            if (coin.getTxid().equalsIgnoreCase(txid) && coin.getVout() == vout) found = coin;
        }
        if (found == null) found = wallet.getTxOut(txid, vout);
        if (found == null) return JsonNull.INSTANCE;
        JsonObject out = new JsonObject();
        out.addProperty("bestblock", blockHash(tip()));
        out.addProperty("confirmations", found.getConfirmations());
        out.add("value", amount(found.getAmount()));
        out.add("scriptPubKey", scriptJson(found.getScript()));
        out.addProperty("version", 4);
        out.addProperty("coinbase", false);
        return out;
    }

    // the wallet file, which holds its seed words, copied into a backups folder beside it
    private String backup(String name) {
        File source = wallet.getFile();
        File dir = new File(source.getAbsoluteFile().getParentFile(), "backups");
        File destination = new File(dir, name);
        try {
            Files.createDirectories(dir.toPath());
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new RpcError(RPC_WALLET_ERROR, "Error: Wallet backup failed! " + e.getMessage());
        }
        return destination.getAbsolutePath();
    }

    // ------------------------------------- wallet transactions -------------------------------------

    private boolean owns(byte[] script, boolean includeWatched) {
        return wallet.getKey(script) != null || (includeWatched && wallet.isWatched(script));
    }

    // the wallet's transactions, oldest first: those that pay or spend its addresses (watched ones too, if asked)
    private List<ElectrumWallet.KnownTx> walletTxs(boolean includeWatched) {
        List<ElectrumWallet.KnownTx> list = new ArrayList<>();
        for (String txid : wallet.getKnownTxids()) {
            ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
            if (known != null && involves(known.getTx(), includeWatched)) list.add(known);
        }
        return list;
    }

    private boolean involves(ElectrumTx tx, boolean includeWatched) {
        for (ElectrumTx.Output output : tx.getOutputs()) if (owns(output.getScript(), includeWatched)) return true;
        for (ElectrumTx.Input input : tx.getInputs()) {
            ElectrumTx.Output spent = knownOutput(input.getPrevTxid(), input.getPrevVout());
            if (spent != null && owns(spent.getScript(), includeWatched)) return true;
        }
        return false;
    }

    @Nullable
    private ElectrumTx.Output knownOutput(String txid, int vout) {
        ElectrumWallet.KnownTx prev = wallet.getKnownTx(txid);
        if (prev == null || vout < 0 || vout >= prev.getTx().getOutputs().size()) return null;
        return prev.getTx().getOutputs().get(vout);
    }

    // a wallet transaction as listtransactions and gettransaction show it, from the wallet's point of view
    private JsonObject walletTxJson(ElectrumWallet.KnownTx known, boolean includeWatched) {
        ElectrumTx tx = known.getTx();
        long spentFromWallet = 0;
        boolean sends = false;
        boolean allInputsKnown = true;
        for (ElectrumTx.Input input : tx.getInputs()) {
            ElectrumTx.Output spent = knownOutput(input.getPrevTxid(), input.getPrevVout());
            if (spent == null) {
                allInputsKnown = false;
                continue;
            }
            if (owns(spent.getScript(), includeWatched)) {
                sends = true;
                spentFromWallet += spent.getAmount();
            }
        }
        long toWallet = 0;
        long toOthers = 0;
        String address = null;
        for (ElectrumTx.Output output : tx.getOutputs()) {
            if (owns(output.getScript(), includeWatched)) {
                toWallet += output.getAmount();
                if (address == null && !sends) address = addresses.fromScript(output.getScript());
            } else {
                toOthers += output.getAmount();
                if (address == null && sends) address = addresses.fromScript(output.getScript());
            }
        }
        JsonObject json = new JsonObject();
        json.addProperty("txid", tx.getTxid());
        if (address != null) json.addProperty("address", address);
        json.addProperty("category", sends ? "send" : "receive");
        if (sends) {
            json.add("amount", amount(-toOthers));
            if (allInputsKnown) json.add("fee", amount(-(spentFromWallet - toWallet - toOthers)));
        } else {
            json.add("amount", amount(toWallet));
        }
        json.addProperty("confirmations", known.getConfirmations());
        if (known.getConfirmations() > 0) {
            String hash = network.getHeaderChain().getBlockHash(known.getHeight());
            if (hash != null) json.addProperty("blockhash", hash);
            json.addProperty("blocktime", known.getTime());
        }
        json.addProperty("time", known.getTime());
        json.addProperty("timereceived", known.getTime());
        return json;
    }

    // listtransactions account count skip include_watchonly: newest last
    private JsonArray listTransactions(JsonArray params) {
        int count = params.size() > 1 ? params.get(1).getAsInt() : 10;
        int skip = params.size() > 2 ? params.get(2).getAsInt() : 0;
        boolean includeWatched = params.size() > 3 && params.get(3).getAsBoolean();
        List<ElectrumWallet.KnownTx> txs = walletTxs(includeWatched);
        txs.sort((a, b) -> Integer.compare(order(a), order(b)));
        int end = Math.max(0, txs.size() - skip);
        int start = Math.max(0, end - count);
        JsonArray list = new JsonArray();
        for (ElectrumWallet.KnownTx known : txs.subList(start, end)) list.add(walletTxJson(known, includeWatched));
        return list;
    }

    // confirmed transactions by height, then the unconfirmed ones
    private static int order(ElectrumWallet.KnownTx known) {
        return known.getConfirmations() > 0 ? known.getHeight() : Integer.MAX_VALUE;
    }

    private JsonObject getTransaction(String txid) {
        ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
        if (known == null || !involves(known.getTx(), true)) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid or non-wallet transaction id");
        JsonObject json = walletTxJson(known, true);
        json.add("details", new JsonArray());
        json.addProperty("hex", known.getTx().getHex());
        return json;
    }

    // the wallet's transactions in blocks after the given one, and those waiting to confirm
    private JsonObject listSinceBlock(String blockHash) {
        int height = blockHeader(blockHash).get("height").getAsInt();
        JsonArray transactions = new JsonArray();
        for (ElectrumWallet.KnownTx known : walletTxs(true)) {
            if (known.getConfirmations() == 0 || known.getHeight() > height) transactions.add(walletTxJson(known, true));
        }
        JsonObject json = new JsonObject();
        json.add("transactions", transactions);
        json.addProperty("lastblock", blockHash(tip()));
        return json;
    }

    // the transactions the wallet knows that wait to confirm
    private JsonArray rawMempool() {
        JsonArray list = new JsonArray();
        for (String txid : wallet.getKnownTxids()) {
            ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
            if (known != null && known.getConfirmations() == 0) list.add(txid);
        }
        return list;
    }

    // ------------------------------------- multisig escrows and watching -------------------------------------

    // createmultisig / addmultisigaddress required keys: the keys in the order given, as bitcoinzd takes them
    private JsonObject multisig(int required, JsonArray keys, boolean add) {
        if (keys.size() < 1 || keys.size() > 16 || required < 1 || required > keys.size()) {
            throw new RpcError(RPC_INVALID_PARAMETER, "a multisignature address must require at least one key to redeem");
        }
        ByteArrayOutputStream redeem = new ByteArrayOutputStream();
        redeem.write(OP_1 + required - 1);
        for (JsonElement element : keys) {
            byte[] key;
            try {
                key = Utils.HEX.decode(element.getAsString());
            } catch (RuntimeException e) {
                throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid public key: " + element.getAsString());
            }
            if (key.length != 33 || (key[0] != 2 && key[0] != 3)) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid public key: " + element.getAsString());
            redeem.write(33);
            redeem.write(key, 0, 33);
        }
        redeem.write(OP_1 + keys.size() - 1);
        redeem.write(OP_CHECKMULTISIG);
        byte[] redeemScript = redeem.toByteArray();
        String address = addresses.fromScript(p2shScript(redeemScript));
        if (add) {
            redeemScripts.put(address, redeemScript);
            save();
        }
        JsonObject json = new JsonObject();
        json.addProperty("address", address);
        json.addProperty("redeemScript", Utils.HEX.encode(redeemScript));
        return json;
    }

    // importaddress address label rescan: payments to it are followed (earlier ones too)
    private JsonElement importAddress(String address) {
        wallet.watch(toScriptOrThrow(address));
        refreshNow();
        return JsonNull.INSTANCE;
    }

    // ------------------------------------- raw transactions -------------------------------------

    // createrawtransaction [{txid, vout}] {address: amount} locktime expiryheight
    private String createRaw(JsonArray params) {
        JsonArray inputs = params.get(0).getAsJsonArray();
        JsonObject outputs = params.get(1).getAsJsonObject();
        long lockTime = params.size() > 2 ? params.get(2).getAsLong() : 0;
        long expiryHeight = params.size() > 3 ? params.get(3).getAsLong() : tip() + 1 + DEFAULT_EXPIRY_DELTA;
        long sequence = lockTime != 0 ? 0xfffffffeL : 0xffffffffL;
        List<ElectrumTx.Input> txInputs = new ArrayList<>();
        for (JsonElement element : inputs) {
            JsonObject input = element.getAsJsonObject();
            long inputSequence = input.has("sequence") ? input.get("sequence").getAsLong() : sequence;
            txInputs.add(new ElectrumTx.Input(input.get("txid").getAsString().toLowerCase(Locale.ROOT), input.get("vout").getAsInt(), new byte[0], inputSequence, List.of()));
        }
        List<ElectrumTx.Output> txOutputs = new ArrayList<>();
        for (Map.Entry<String, JsonElement> output : outputs.entrySet()) {
            txOutputs.add(new ElectrumTx.Output(toZats(output.getValue()), toScriptOrThrow(output.getKey())));
        }
        return ElectrumTx.ofZcash(txInputs, txOutputs, lockTime, expiryHeight).getHex();
    }

    /**
     * signrawtransaction hex [prevtxs] [privatekeys]: adds the wallet's signatures to the inputs it
     * can sign (its transparent coins, and its key's part of a multisig escrow), keeping the valid
     * signatures already there, and says whether every input is then validly signed. With a list
     * of private keys (ExchangeZ only ever gives an empty one), nothing is signed: it only checks.
     */
    private JsonObject sign(JsonArray params) throws ElectrumException {
        ElectrumTx tx = parse(params.get(0).getAsString());
        boolean useWallet = params.size() < 3;
        if (!useWallet && params.get(2).getAsJsonArray().size() > 0) throw new RpcError(RPC_INVALID_PARAMETER, "Private keys can't be given here");
        Map<String, Spent> given = new HashMap<>();
        if (params.size() > 1 && params.get(1).isJsonArray()) {
            for (JsonElement element : params.get(1).getAsJsonArray()) {
                JsonObject prev = element.getAsJsonObject();
                byte[] redeem = prev.has("redeemScript") ? Utils.HEX.decode(prev.get("redeemScript").getAsString()) : null;
                given.put(outpoint(prev.get("txid").getAsString(), prev.get("vout").getAsLong()),
                        new Spent(Utils.HEX.decode(prev.get("scriptPubKey").getAsString()), toZats(prev.get("amount")), redeem));
            }
        }
        long branchId = nextBranchId();
        List<ElectrumTx.Input> inputs = new ArrayList<>(tx.getInputs());
        JsonArray errors = new JsonArray();
        for (int i = 0; i < inputs.size(); i++) {
            ElectrumTx.Input input = inputs.get(i);
            Spent spent = spentBy(input, given);
            String problem;
            if (spent == null) {
                problem = "Input not found or already spent";
            } else if (isPayToPublicKeyHash(spent.script)) {
                problem = signPayToPublicKeyHash(tx, inputs, i, spent, useWallet, branchId);
            } else if (isPayToScriptHash(spent.script)) {
                problem = signMultisig(tx, inputs, i, spent, useWallet, branchId);
            } else {
                problem = "Unsupported script: only transparent key and multisig escrow inputs are signed or checked here";
            }
            if (problem != null) {
                JsonObject error = new JsonObject();
                error.addProperty("txid", input.getPrevTxid());
                error.addProperty("vout", input.getPrevVout());
                error.addProperty("scriptSig", Utils.HEX.encode(inputs.get(i).getScriptSig()));
                error.addProperty("sequence", input.getSequence());
                error.addProperty("error", problem);
                errors.add(error);
            }
        }
        JsonObject json = new JsonObject();
        json.addProperty("hex", tx.withInputs(inputs).getHex());
        json.addProperty("complete", errors.size() == 0);
        if (errors.size() > 0) json.add("errors", errors);
        return json;
    }

    // the branch id new signatures commit to, and that signatures are checked under: the next block's
    private long nextBranchId() {
        return params.getBranchId(tip() + 1);
    }

    // the output an input spends: as given, else from the wallet's transactions, else asked of the servers
    @Nullable
    private Spent spentBy(ElectrumTx.Input input, Map<String, Spent> given) throws ElectrumException {
        Spent spent = given.get(outpoint(input.getPrevTxid(), input.getPrevVout()));
        if (spent != null) return spent;
        ElectrumTx.Output output = knownOutput(input.getPrevTxid(), input.getPrevVout());
        if (output == null) {
            try {
                ElectrumTx prev = wallet.fetchTransaction(input.getPrevTxid());
                if (input.getPrevVout() < prev.getOutputs().size()) output = prev.getOutputs().get(input.getPrevVout());
            } catch (ElectrumException e) {
                log.info("Couldn't fetch the BitcoinZ output {}:{} a transaction spends: {}", input.getPrevTxid(), input.getPrevVout(), e.getMessage());
            }
        }
        if (output == null) return null;
        String address = addresses.fromScript(output.getScript());
        return new Spent(output.getScript(), output.getAmount(), address == null ? null : redeemScripts.get(address));
    }

    // a transparent key input: signed by the wallet if it's its coin and not validly signed yet, then checked
    @Nullable
    private String signPayToPublicKeyHash(ElectrumTx tx, List<ElectrumTx.Input> inputs, int index, Spent spent, boolean useWallet, long branchId) {
        ElectrumTx.Input input = inputs.get(index);
        if (isValidKeySpend(tx, index, input.getScriptSig(), spent, branchId)) return null;
        ECKey key = useWallet ? wallet.getKey(spent.script) : null;
        if (key == null) return input.getScriptSig().length == 0 ? "Input not signed" : "Script evaluated without error but finished with a false/empty top stack element";
        byte[] sig = ElectrumTx.signZcashInput(tx, index, spent.script, spent.amount, key, branchId);
        byte[] pubKey = key.getPubKey();
        ByteArrayOutputStream scriptSig = new ByteArrayOutputStream();
        writePush(scriptSig, sig);
        writePush(scriptSig, pubKey);
        inputs.set(index, new ElectrumTx.Input(input.getPrevTxid(), input.getPrevVout(), scriptSig.toByteArray(), input.getSequence(), List.of()));
        return null;
    }

    private static boolean isValidKeySpend(ElectrumTx tx, int index, byte[] scriptSig, Spent spent, long branchId) {
        List<byte[]> pushes = pushesOf(scriptSig);
        if (pushes == null || pushes.size() != 2) return false;
        byte[] pubKey = pushes.get(1);
        if (!Arrays.equals(Utils.sha256hash160(pubKey), Arrays.copyOfRange(spent.script, 3, 23))) return false;
        return isValidSignature(tx, index, pushes.get(0), pubKey, spent.script, spent.amount, branchId);
    }

    /**
     * A pay-to-script-hash input with an m-of-n multisig redeem script: the valid signatures
     * already there are kept, the wallet's key adds its own if it's one of the keys, and the input
     * script is rebuilt as a node makes it (OP_0, the signatures in the keys' order, the redeem script).
     */
    @Nullable
    private String signMultisig(ElectrumTx tx, List<ElectrumTx.Input> inputs, int index, Spent spent, boolean useWallet, long branchId) {
        ElectrumTx.Input input = inputs.get(index);
        byte[] redeem = spent.redeemScript;
        if (redeem == null) {
            List<byte[]> pushes = pushesOf(input.getScriptSig());
            if (pushes != null && !pushes.isEmpty()) redeem = pushes.get(pushes.size() - 1); // the redeem script the input carries
        }
        if (redeem == null || !Arrays.equals(p2shScript(redeem), spent.script)) return "Unknown script address: add the multisig address first";
        List<byte[]> keys = multisigKeys(redeem);
        if (keys == null) return "Unsupported script: not a multisig redeem script";
        int required = (redeem[0] & 0xff) - OP_1 + 1;

        // the valid signatures already there, each matched to its key
        byte[][] sigs = new byte[keys.size()][];
        List<byte[]> pushes = pushesOf(input.getScriptSig());
        if (pushes != null && pushes.size() >= 2) {
            for (byte[] sig : pushes.subList(1, pushes.size() - 1)) {
                for (int k = 0; k < keys.size(); k++) {
                    if (sigs[k] == null && sig.length > 0 && isValidSignature(tx, index, sig, keys.get(k), redeem, spent.amount, branchId)) {
                        sigs[k] = sig;
                        break;
                    }
                }
            }
        }
        int count = 0;
        for (byte[] sig : sigs) if (sig != null) count++;
        if (useWallet) {
            for (int k = 0; k < keys.size() && count < required; k++) {
                if (sigs[k] != null) continue;
                ECKey key = wallet.getKeyForPublicKey(keys.get(k));
                if (key == null) continue;
                sigs[k] = ElectrumTx.signZcashInput(tx, index, redeem, spent.amount, key, branchId);
                count++;
            }
        }
        ByteArrayOutputStream scriptSig = new ByteArrayOutputStream();
        scriptSig.write(OP_0);
        int written = 0;
        for (byte[] sig : sigs) {
            if (sig == null || written == required) continue;
            writePush(scriptSig, sig);
            written++;
        }
        writePush(scriptSig, redeem);
        inputs.set(index, new ElectrumTx.Input(input.getPrevTxid(), input.getPrevVout(), scriptSig.toByteArray(), input.getSequence(), List.of()));
        return count >= required ? null : "Operation not valid with the current stack size";
    }

    // whether a signature (DER with its hash type) is valid for the key over one input, under ZIP 243
    private static boolean isValidSignature(ElectrumTx tx, int index, byte[] sig, byte[] pubKey, byte[] scriptCode, long amount, long branchId) {
        if (sig.length < 9 || (sig[sig.length - 1] & 0xff) != SIGHASH_ALL) return false;
        try {
            byte[] hash = ElectrumTx.zcashSighash(tx, index, scriptCode, amount, branchId, SIGHASH_ALL);
            ECKey.ECDSASignature signature = ECKey.ECDSASignature.decodeFromDER(Arrays.copyOf(sig, sig.length - 1));
            return ECKey.verify(hash, signature, pubKey);
        } catch (SignatureDecodeException | RuntimeException e) {
            return false;
        }
    }

    // the keys of an m-of-n multisig redeem script (OP_m <key>... OP_n OP_CHECKMULTISIG), or null for another script
    @Nullable
    private static List<byte[]> multisigKeys(byte[] redeem) {
        if (redeem.length < 3 || (redeem[redeem.length - 1] & 0xff) != OP_CHECKMULTISIG) return null;
        int m = redeem[0] & 0xff;
        int n = redeem[redeem.length - 2] & 0xff;
        if (m < OP_1 || m > OP_16 || n < OP_1 || n > OP_16 || m > n) return null;
        List<byte[]> keys = new ArrayList<>();
        int pos = 1;
        while (pos < redeem.length - 2) {
            int length = redeem[pos] & 0xff;
            if (length != 33 && length != 65) return null;
            if (pos + 1 + length > redeem.length - 2) return null;
            keys.add(Arrays.copyOfRange(redeem, pos + 1, pos + 1 + length));
            pos += 1 + length;
        }
        return keys.size() == n - OP_1 + 1 ? keys : null;
    }

    private String broadcast(String hex) {
        parse(hex);
        try {
            return wallet.broadcast(hex);
        } catch (ElectrumException e) {
            String message = String.valueOf(e.getMessage());
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("already in block chain") || lower.contains("already known") || lower.contains("txn-already")) {
                throw new RpcError(RPC_VERIFY_ALREADY_IN_CHAIN, "Transaction already in block chain");
            }
            throw new RpcError(RPC_VERIFY_REJECTED, message);
        }
    }

    private JsonObject decodeScript(String hex) {
        byte[] script = Utils.HEX.decode(hex);
        JsonObject json = new JsonObject();
        json.addProperty("asm", asm(script, false));
        json.addProperty("hex", hex.toLowerCase(Locale.ROOT));
        json.addProperty("type", scriptType(script));
        json.addProperty("p2sh", addresses.fromScript(p2shScript(script)));
        return json;
    }

    // a transaction as bitcoinzd decodes it
    private JsonObject decode(String hex) {
        ElectrumTx tx = parse(hex);
        JsonObject json = new JsonObject();
        json.addProperty("txid", tx.getTxid());
        json.addProperty("overwintered", tx.getVersion() >= 3);
        json.addProperty("version", tx.getVersion());
        if (tx.getVersion() >= 3) json.addProperty("versiongroupid", tx.getVersion() == 4 ? "892f2085" : "03c48270");
        json.addProperty("locktime", tx.getLockTime());
        if (tx.getVersion() >= 3) json.addProperty("expiryheight", tx.getExpiryHeight());
        JsonArray vin = new JsonArray();
        for (ElectrumTx.Input input : tx.getInputs()) {
            JsonObject in = new JsonObject();
            if (input.getPrevTxid().equals("0".repeat(64)) && input.getPrevVout() == -1) {
                in.addProperty("coinbase", Utils.HEX.encode(input.getScriptSig()));
            } else {
                in.addProperty("txid", input.getPrevTxid());
                in.addProperty("vout", input.getPrevVout());
                JsonObject scriptSig = new JsonObject();
                scriptSig.addProperty("asm", asm(input.getScriptSig(), true));
                scriptSig.addProperty("hex", Utils.HEX.encode(input.getScriptSig()));
                in.add("scriptSig", scriptSig);
            }
            in.addProperty("sequence", input.getSequence());
            vin.add(in);
        }
        json.add("vin", vin);
        JsonArray vout = new JsonArray();
        for (int i = 0; i < tx.getOutputs().size(); i++) {
            ElectrumTx.Output output = tx.getOutputs().get(i);
            JsonObject out = new JsonObject();
            out.add("value", amount(output.getAmount()));
            out.addProperty("valueZat", output.getAmount());
            out.addProperty("n", i);
            out.add("scriptPubKey", scriptJson(output.getScript()));
            vout.add(out);
        }
        json.add("vout", vout);
        json.add("vjoinsplit", new JsonArray());
        json.add("valueBalance", amount(0));
        // the shielded parts aren't kept: they're counted, so a check for none still sees them
        JsonArray shielded = new JsonArray();
        for (int i = 0; i < tx.getShieldedParts(); i++) shielded.add(new JsonObject());
        json.add("vShieldedSpend", shielded);
        json.add("vShieldedOutput", new JsonArray());
        return json;
    }

    private static ElectrumTx parse(String hex) {
        try {
            return ElectrumTx.parseZcash(hex);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_DESERIALIZATION_ERROR, "TX decode failed");
        }
    }

    // ------------------------------------- scripts and amounts -------------------------------------

    private JsonObject scriptJson(byte[] script) {
        JsonObject json = new JsonObject();
        json.addProperty("asm", asm(script, false));
        json.addProperty("hex", Utils.HEX.encode(script));
        String type = scriptType(script);
        json.addProperty("type", type);
        String address = addresses.fromScript(script);
        if (address != null) {
            json.addProperty("reqSigs", 1);
            JsonArray list = new JsonArray();
            list.add(address);
            json.add("addresses", list);
        }
        return json;
    }

    private byte[] toScriptOrThrow(String address) {
        try {
            return addresses.toScriptPubKey(address);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid BitcoinZ address: " + address);
        }
    }

    private static byte[] p2shScript(byte[] script) {
        byte[] out = new byte[23];
        out[0] = (byte) 0xa9;
        out[1] = 20;
        System.arraycopy(Utils.sha256hash160(script), 0, out, 2, 20);
        out[22] = (byte) 0x87;
        return out;
    }

    private static boolean isPayToPublicKeyHash(byte[] script) {
        return script.length == 25 && (script[0] & 0xff) == 0x76 && (script[1] & 0xff) == 0xa9 && script[2] == 20
                && (script[23] & 0xff) == 0x88 && (script[24] & 0xff) == 0xac;
    }

    private static boolean isPayToScriptHash(byte[] script) {
        return script.length == 23 && (script[0] & 0xff) == 0xa9 && script[1] == 20 && (script[22] & 0xff) == 0x87;
    }

    private static String scriptType(byte[] script) {
        if (isPayToPublicKeyHash(script)) return "pubkeyhash";
        if (isPayToScriptHash(script)) return "scripthash";
        if (multisigKeys(script) != null) return "multisig";
        return "nonstandard";
    }

    // the data pushes of a script that only pushes data, or null for one that does anything else
    @Nullable
    private static List<byte[]> pushesOf(byte[] script) {
        List<byte[]> pushes = new ArrayList<>();
        int pos = 0;
        while (pos < script.length) {
            int op = script[pos++] & 0xff;
            int length;
            if (op == OP_0) {
                pushes.add(new byte[0]);
                continue;
            } else if (op < OP_PUSHDATA1) {
                length = op;
            } else if (op == OP_PUSHDATA1 && pos < script.length) {
                length = script[pos++] & 0xff;
            } else if (op == OP_PUSHDATA2 && pos + 1 < script.length) {
                length = (script[pos] & 0xff) | ((script[pos + 1] & 0xff) << 8);
                pos += 2;
            } else {
                return null;
            }
            if (pos + length > script.length) return null;
            pushes.add(Arrays.copyOfRange(script, pos, pos + length));
            pos += length;
        }
        return pushes;
    }

    private static void writePush(ByteArrayOutputStream out, byte[] data) {
        if (data.length < OP_PUSHDATA1) {
            out.write(data.length);
        } else if (data.length <= 0xff) {
            out.write(OP_PUSHDATA1);
            out.write(data.length);
        } else {
            out.write(OP_PUSHDATA2);
            out.write(data.length & 0xff);
            out.write(data.length >> 8);
        }
        out.write(data, 0, data.length);
    }

    // a script as bitcoinzd shows it, roughly: pushes in hex (a signature with its hash type, as [ALL], in an input script), other opcodes by number
    private static String asm(byte[] script, boolean inputScript) {
        List<byte[]> pushes = pushesOf(script);
        if (pushes == null) return Utils.HEX.encode(script);
        List<String> parts = new ArrayList<>();
        for (byte[] push : pushes) {
            if (push.length == 0) {
                parts.add("0");
            } else if (inputScript && push.length > 8 && push[0] == 0x30 && (push[push.length - 1] & 0xff) == SIGHASH_ALL) {
                parts.add(Utils.HEX.encode(Arrays.copyOf(push, push.length - 1)) + "[ALL]");
            } else {
                parts.add(Utils.HEX.encode(push));
            }
        }
        return String.join(" ", parts);
    }

    private static String outpoint(String txid, long vout) {
        return txid.toLowerCase(Locale.ROOT) + ":" + vout;
    }

    static JsonPrimitive amount(long zats) {
        return new JsonPrimitive(BigDecimal.valueOf(zats, 8));
    }

    static long toZats(JsonElement amount) {
        return amount.getAsBigDecimal().movePointRight(8).longValueExact();
    }

    // ------------------------------------- saving -------------------------------------

    private void save() {
        JsonObject json = new JsonObject();
        for (Map.Entry<String, byte[]> entry : redeemScripts.entrySet()) json.addProperty(entry.getKey(), Utils.HEX.encode(entry.getValue()));
        try {
            Files.createDirectories(stateFile.getAbsoluteFile().getParentFile().toPath());
            File temp = new File(stateFile.getPath() + ".tmp");
            Files.writeString(temp.toPath(), json.toString(), StandardCharsets.UTF_8);
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Could not save the BitcoinZ escrow scripts: {}", e.getMessage());
        }
    }

    private void load() {
        if (!stateFile.isFile()) return;
        try {
            JsonObject json = JsonParser.parseString(Files.readString(stateFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : json.entrySet()) redeemScripts.put(entry.getKey(), Utils.HEX.decode(entry.getValue().getAsString()));
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the BitcoinZ escrow scripts: {}", e.getMessage());
        }
    }
}
