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
import haveno.core.swap.SwapCoin;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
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
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: a stand-in for Bitcoin Core or Litecoin Core for traders who use public Electrum
 * servers. It answers, on this computer only and with a password, the node calls the swap code
 * makes (SwapNodeService), from the wallet ExchangeZ holds ({@link ElectrumWallet}) and the
 * servers, so swaps work the same way with or without a node. It follows practice mode's
 * stand-in (PracticeSwapNode), which answers the same calls on a pretend chain.
 *
 * Two things a node does can't be done through servers: checking whether a transaction would be
 * accepted (testmempoolaccept) is refused, as only an arbitrator needs it and arbitrators run
 * nodes; and a transaction is known only if it pays or spends a wallet or watched address, or
 * when asked for by its id.
 */
@Slf4j
public class ElectrumSwapNode {

    private static final String USER = "exchangez";
    // how often the wallet asks the servers for news, in the background
    private static final long REFRESH_SECONDS = 20;
    private static final long DUST = ElectrumWallet.DUST;
    private static final long KEY_INPUT_VBYTES = 68; // a signed native SegWit input: outpoint, sequence and its witness
    private static final long SEQUENCE_RBF = 0xfffffffdL;
    private static final int RPC_MISC_ERROR = -1;
    private static final int RPC_INVALID_PARAMETER = -8;
    private static final int RPC_INVALID_ADDRESS_OR_KEY = -5;
    private static final int RPC_WALLET_ERROR = -4;
    private static final int RPC_WALLET_INSUFFICIENT_FUNDS = -6;
    private static final int RPC_WALLET_NOT_FOUND = -18;
    private static final int RPC_DESERIALIZATION_ERROR = -22;
    private static final int RPC_VERIFY_REJECTED = -26;
    private static final int RPC_VERIFY_ALREADY_IN_CHAIN = -27;
    private static final int RPC_IN_WARMUP = -28;
    private static final int RPC_WALLET_ALREADY_LOADED = -35;
    private static final int RPC_METHOD_NOT_FOUND = -32601;
    private static final String DESCRIPTOR_INPUT_CHARSET = "0123456789()[],'/*abcdefgh@:$%{}IJKLMNOPQRSTUVWXYZ&+-.;<=>?!^_|~ijklmnopqrstuvwxyzABCDEFGH`#\"\\ ";
    private static final String CHECKSUM_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";

    // a node error, as Bitcoin Core returns it
    static final class RpcError extends RuntimeException {
        final int code;

        RpcError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final SwapCoin coin;
    private final ElectrumNetwork network;
    private final ElectrumWallet wallet;
    private final ElectrumAddress addresses;
    private final File stateFile;
    private final String password;
    private final Map<String, Boolean> wallets = new LinkedHashMap<>(); // name → whether it holds keys; all key wallets are the Electrum wallet
    private final Map<String, Set<String>> locked = new HashMap<>(); // outpoints locked per wallet; forgotten on restart, as by a node
    @Nullable
    private HttpServer server;
    @Nullable
    private ScheduledExecutorService refresher;
    @Nullable
    private volatile String refreshProblem;
    private volatile boolean refreshed; // the wallet has been brought up to date since start

    /**
     * @param stateFile where the names of the wallets the swap code created are kept
     */
    public ElectrumSwapNode(ElectrumNetwork network, ElectrumWallet wallet, File stateFile) {
        this.coin = network.getParams().getCoin();
        this.network = network;
        this.wallet = wallet;
        this.addresses = ElectrumAddress.of(coin, network.getParams().isRegtest());
        this.stateFile = stateFile;
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        this.password = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        load();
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
            Thread thread = new Thread(runnable, coin.getDisplayName() + " public servers");
            thread.setDaemon(true);
            return thread;
        });
        refresher.scheduleWithFixedDelay(this::refresh, 0, REFRESH_SECONDS, TimeUnit.SECONDS);
        log.info("{} through public servers answers the swap code on port {}", coin.getDisplayName(), server.getAddress().getPort());
    }

    public synchronized void stop() {
        if (refresher != null) refresher.shutdownNow();
        refresher = null;
        if (server != null) server.stop(0);
        server = null;
        network.close();
    }

    /**
     * How the swap code reaches this stand-in, as it would a node.
     */
    public synchronized BtczRpcConfig getRpcConfig() {
        if (server == null) throw new IllegalStateException("Not started");
        return new BtczRpcConfig("127.0.0.1", server.getAddress().getPort(), USER, password);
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
            String path = exchange.getRequestURI().getPath();
            String walletName = path.startsWith("/wallet/") ? URLDecoder.decode(path.substring("/wallet/".length()), StandardCharsets.UTF_8) : null;
            JsonArray params = request.has("params") && request.get("params").isJsonArray() ? request.getAsJsonArray("params") : new JsonArray();
            JsonElement result = call(request.get("method").getAsString(), params, walletName);
            response.add("result", result == null ? JsonNull.INSTANCE : result);
            response.add("error", JsonNull.INSTANCE);
        } catch (RpcError e) {
            status = e.code == RPC_METHOD_NOT_FOUND ? 404 : 500;
            response.add("result", JsonNull.INSTANCE);
            response.add("error", error(e.code, e.getMessage()));
        } catch (RuntimeException e) {
            status = 500;
            log.info("{} through public servers could not answer: {}", coin.getDisplayName(), e.toString());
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

    synchronized JsonElement call(String method, JsonArray params, @Nullable String walletName) {
        try {
            return answer(method, params, walletName);
        } catch (ElectrumException e) {
            throw new RpcError(RPC_MISC_ERROR, e.getMessage());
        }
    }

    private JsonElement answer(String method, JsonArray params, @Nullable String walletName) throws ElectrumException {
        switch (method) {
            case "getblockchaininfo": return blockchainInfo();
            case "getblockcount": return new JsonPrimitive(tip());
            case "getblockhash": return new JsonPrimitive(blockHash(params.get(0).getAsInt()));
            case "getblockheader": return blockHeader(params.get(0).getAsString());
            case "gettxout": return txOut(params.get(0).getAsString(), params.get(1).getAsInt());
            case "decoderawtransaction": return decode(params.get(0).getAsString());
            case "decodescript": return decodeScript(params.get(0).getAsString());
            case "validateaddress": return validateAddress(params.get(0).getAsString());
            case "estimatesmartfee": return estimateFee();
            case "testmempoolaccept": return testAccept(params.get(0).getAsJsonArray());
            case "sendrawtransaction": return new JsonPrimitive(broadcast(params.get(0).getAsString()));
            case "getdescriptorinfo": return descriptorInfo(params.get(0).getAsString());
            case "listwallets": return listWallets();
            case "createwallet": return createWallet(params);
            case "loadwallet": return loadWallet(params.get(0).getAsString());
            default: break;
        }
        String name = walletName(walletName);
        boolean keys = wallets.get(name);
        switch (method) {
            case "getwalletinfo": return walletInfo(name, keys);
            case "getbalances": return balances(keys);
            case "getnewaddress": return new JsonPrimitive(newAddress(keys));
            case "getaddressinfo": return addressInfo(params.get(0).getAsString());
            case "listunspent": return listUnspent(name, keys, params);
            case "lockunspent": return lockUnspent(name, keys, params.get(0).getAsBoolean(), params.size() > 1 ? params.get(1).getAsJsonArray() : new JsonArray());
            case "listlockunspent": return listLocked(name);
            case "createrawtransaction": return new JsonPrimitive(createRaw(params.get(0).getAsJsonArray(), params.get(1)));
            case "fundrawtransaction": return fund(name, keys, params.get(0).getAsString(), params.size() > 1 && params.get(1).isJsonObject() ? params.get(1).getAsJsonObject() : new JsonObject());
            case "signrawtransactionwithwallet": return sign(keys, params.get(0).getAsString());
            case "sendtoaddress": return new JsonPrimitive(sendToAddress(name, keys, params.get(0).getAsString(), toSatoshis(params.get(1))));
            case "gettransaction": return getTransaction(keys, params.get(0).getAsString());
            case "listtransactions": return listTransactions(keys, params.size() > 1 ? params.get(1).getAsInt() : 10, params.size() > 2 ? params.get(2).getAsInt() : 0);
            case "importdescriptors": return importDescriptors(keys, params.get(0).getAsJsonArray());
            case "importaddress": return watch(keys, params.get(0).getAsString());
            case "backupwallet": return backup(params.get(0).getAsString());
            default: throw new RpcError(RPC_METHOD_NOT_FOUND, "Method not found");
        }
    }

    // asks the servers for news: new blocks, and payments to the wallet's and watched addresses
    private void refresh() {
        try {
            wallet.refresh();
            refreshProblem = null;
            refreshed = true;
        } catch (ElectrumException | RuntimeException e) {
            refreshProblem = e.getMessage();
            log.info("{} public servers: {}", coin.getDisplayName(), e.getMessage());
        }
    }

    public ElectrumWallet getWallet() {
        return wallet;
    }

    public ElectrumNetwork getNetwork() {
        return network;
    }

    /**
     * Why the last refresh failed (such as no server reached), or null if it worked.
     */
    @Nullable
    public String getProblem() {
        return refreshProblem;
    }

    /**
     * Asks the servers for news now, instead of at the next background refresh.
     */
    public void refreshNow() {
        ScheduledExecutorService executor = refresher;
        if (executor != null) executor.execute(this::refresh);
    }

    private int tip() {
        int tip = network.getHeaderChain().getTipHeight();
        if (tip < 0) throw new RpcError(RPC_IN_WARMUP, "Connecting to public " + coin.getDisplayName() + " servers");
        return tip;
    }

    private JsonObject blockchainInfo() {
        // headers saved by the last run don't make the wallet up to date: starting until the first refresh is done
        if (!refreshed || network.getHeaderChain().getTipHeight() < 0) {
            // like a node that's still starting, so the app shows it as starting rather than as an error
            throw new RpcError(RPC_IN_WARMUP, "Connecting to public " + coin.getDisplayName() + " servers" + (refreshProblem == null ? "" : ": " + refreshProblem));
        }
        JsonObject info = new JsonObject();
        info.addProperty("chain", network.getParams().isRegtest() ? "regtest" : "main");
        info.addProperty("blocks", tip());
        info.addProperty("headers", tip());
        info.addProperty("bestblockhash", blockHash(tip()));
        info.addProperty("verificationprogress", 1.0);
        info.addProperty("initialblockdownload", false);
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
            long time = Utils.readUint32(headers.getHeader(height), 68);
            JsonObject header = new JsonObject();
            header.addProperty("hash", hash.toLowerCase(Locale.ROOT));
            header.addProperty("height", height);
            header.addProperty("confirmations", headers.getTipHeight() - height + 1);
            header.addProperty("time", time);
            header.addProperty("mediantime", time);
            return header;
        }
        throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Block not found");
    }

    private JsonElement txOut(String txid, int vout) throws ElectrumException {
        ElectrumWallet.Output output = wallet.getTxOut(txid, vout);
        if (output == null) return JsonNull.INSTANCE;
        JsonObject out = new JsonObject();
        out.addProperty("bestblock", blockHash(tip()));
        out.addProperty("confirmations", output.getConfirmations());
        out.add("value", amount(output.getAmount()));
        out.add("scriptPubKey", scriptJson(output.getScript()));
        out.addProperty("coinbase", false);
        return out;
    }

    private JsonObject scriptJson(byte[] script) {
        JsonObject json = new JsonObject();
        json.addProperty("hex", Utils.HEX.encode(script));
        json.addProperty("type", scriptType(script));
        String address = toAddress(script);
        if (address != null) json.addProperty("address", address);
        return json;
    }

    private JsonObject decode(String hex) {
        ElectrumTx tx;
        try {
            tx = ElectrumTx.parse(hex);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_DESERIALIZATION_ERROR, "TX decode failed");
        }
        byte[] raw = Utils.HEX.decode(tx.getHex());
        JsonObject json = new JsonObject();
        json.addProperty("txid", tx.getTxid());
        json.addProperty("hash", Utils.HEX.encode(Utils.reverseBytes(Sha256Hash.hashTwice(raw))));
        json.addProperty("version", tx.getVersion());
        json.addProperty("size", raw.length);
        json.addProperty("vsize", tx.getVsize());
        json.addProperty("locktime", tx.getLockTime());
        JsonArray vin = new JsonArray();
        for (ElectrumTx.Input input : tx.getInputs()) {
            JsonObject in = new JsonObject();
            in.addProperty("txid", input.getPrevTxid());
            in.addProperty("vout", input.getPrevVout());
            JsonObject scriptSig = new JsonObject();
            scriptSig.addProperty("asm", "");
            scriptSig.addProperty("hex", Utils.HEX.encode(input.getScriptSig()));
            in.add("scriptSig", scriptSig);
            if (!input.getWitness().isEmpty()) {
                JsonArray witness = new JsonArray();
                for (byte[] item : input.getWitness()) witness.add(Utils.HEX.encode(item));
                in.add("txinwitness", witness);
            }
            in.addProperty("sequence", input.getSequence());
            vin.add(in);
        }
        json.add("vin", vin);
        JsonArray vout = new JsonArray();
        for (int i = 0; i < tx.getOutputs().size(); i++) {
            JsonObject out = new JsonObject();
            out.add("value", amount(tx.getOutputs().get(i).getAmount()));
            out.addProperty("n", i);
            out.add("scriptPubKey", scriptJson(tx.getOutputs().get(i).getScript()));
            vout.add(out);
        }
        json.add("vout", vout);
        return json;
    }

    private JsonObject decodeScript(String hex) {
        byte[] witnessScriptPubKey = new byte[34];
        witnessScriptPubKey[1] = 32;
        System.arraycopy(Sha256Hash.hash(Utils.HEX.decode(hex)), 0, witnessScriptPubKey, 2, 32);
        JsonObject json = new JsonObject();
        json.addProperty("type", "nonstandard");
        json.add("segwit", scriptJson(witnessScriptPubKey));
        return json;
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
        boolean witness = script.length >= 4 && (script[0] == 0 || (script[0] & 0xff) >= 0x51) && (script[1] & 0xff) == script.length - 2;
        json.addProperty("isvalid", true);
        json.addProperty("address", address);
        json.addProperty("scriptPubKey", Utils.HEX.encode(script));
        json.addProperty("isscript", scriptType(script).equals("scripthash") || scriptType(script).equals("witness_v0_scripthash"));
        json.addProperty("iswitness", witness);
        if (witness) {
            json.addProperty("witness_version", script[0] == 0 ? 0 : (script[0] & 0xff) - 0x50);
            json.addProperty("witness_program", Utils.HEX.encode(Arrays.copyOfRange(script, 2, script.length)));
        }
        return json;
    }

    private JsonObject estimateFee() throws ElectrumException {
        JsonObject json = new JsonObject();
        double estimate = network.call("blockchain.estimatefee", 2).getAsDouble(); // in coins per 1000 virtual bytes, -1 if unknown
        if (estimate <= 0) {
            JsonArray errors = new JsonArray();
            errors.add("Insufficient data or no feerate found");
            json.add("errors", errors);
            json.addProperty("blocks", 0);
            return json;
        }
        json.addProperty("feerate", estimate);
        json.addProperty("blocks", 2);
        return json;
    }

    // only an arbitrator checks transactions this way, and arbitrators run nodes
    private JsonArray testAccept(JsonArray hexes) {
        JsonArray results = new JsonArray();
        for (JsonElement element : hexes) {
            JsonObject result = new JsonObject();
            try {
                result.addProperty("txid", ElectrumTx.parse(element.getAsString()).getTxid());
            } catch (IllegalArgumentException e) {
                throw new RpcError(RPC_DESERIALIZATION_ERROR, "TX decode failed");
            }
            result.addProperty("allowed", false);
            result.addProperty("reject-reason", "public servers can't check this; it needs your own " + coin.getDisplayName() + " node");
            results.add(result);
        }
        return results;
    }

    private String broadcast(String hex) {
        try {
            return wallet.broadcast(hex);
        } catch (ElectrumException e) {
            String message = String.valueOf(e.getMessage());
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("already in block chain") || lower.contains("already known") || lower.contains("txn-already")) {
                throw new RpcError(RPC_VERIFY_ALREADY_IN_CHAIN, "Transaction already in block chain");
            }
            throw new RpcError(RPC_VERIFY_REJECTED, message);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_DESERIALIZATION_ERROR, "TX decode failed");
        }
    }

    private static JsonObject descriptorInfo(String descriptor) {
        String bare = descriptor.contains("#") ? descriptor.substring(0, descriptor.indexOf('#')) : descriptor;
        String checksum = descriptorChecksum(bare);
        JsonObject json = new JsonObject();
        json.addProperty("descriptor", bare + "#" + checksum);
        json.addProperty("checksum", checksum);
        json.addProperty("isrange", false);
        json.addProperty("issolvable", false);
        json.addProperty("hasprivatekeys", false);
        return json;
    }

    // the descriptor checksum of Bitcoin Core (src/script/descriptor.cpp)
    static String descriptorChecksum(String descriptor) {
        long c = 1;
        int cls = 0;
        int clsCount = 0;
        for (char ch : descriptor.toCharArray()) {
            int pos = DESCRIPTOR_INPUT_CHARSET.indexOf(ch);
            if (pos < 0) throw new RpcError(RPC_INVALID_PARAMETER, "Invalid character in descriptor");
            c = polymod(c, pos & 31);
            cls = cls * 3 + (pos >> 5);
            if (++clsCount == 3) {
                c = polymod(c, cls);
                cls = 0;
                clsCount = 0;
            }
        }
        if (clsCount > 0) c = polymod(c, cls);
        for (int j = 0; j < 8; j++) c = polymod(c, 0);
        c ^= 1;
        StringBuilder checksum = new StringBuilder();
        for (int j = 0; j < 8; j++) checksum.append(CHECKSUM_CHARSET.charAt((int) ((c >> (5 * (7 - j))) & 31)));
        return checksum.toString();
    }

    private static long polymod(long c, int value) {
        long c0 = c >> 35;
        c = ((c & 0x7ffffffffL) << 5) ^ value;
        if ((c0 & 1) != 0) c ^= 0xf5dee51989L;
        if ((c0 & 2) != 0) c ^= 0xa9fdca3312L;
        if ((c0 & 4) != 0) c ^= 0x1bab10e32dL;
        if ((c0 & 8) != 0) c ^= 0x3706b1677aL;
        if ((c0 & 16) != 0) c ^= 0x644d626ffdL;
        return c;
    }

    // ------------------------------------- wallets -------------------------------------

    private JsonArray listWallets() {
        JsonArray names = new JsonArray();
        wallets.keySet().forEach(names::add);
        return names;
    }

    // createwallet name disable_private_keys blank passphrase avoid_reuse descriptors load_on_startup
    private JsonObject createWallet(JsonArray params) {
        String name = params.get(0).getAsString();
        if (wallets.containsKey(name)) throw new RpcError(RPC_WALLET_ERROR, "Wallet file verification failed. Failed to create database path, database already exists.");
        boolean watchOnly = params.size() > 1 && params.get(1).getAsBoolean();
        wallets.put(name, !watchOnly);
        save();
        JsonObject json = new JsonObject();
        json.addProperty("name", name);
        return json;
    }

    // every wallet stays loaded, so loading one that exists says so
    private JsonObject loadWallet(String name) {
        if (wallets.containsKey(name)) throw new RpcError(RPC_WALLET_ALREADY_LOADED, "Wallet \"" + name + "\" is already loaded.");
        throw new RpcError(RPC_WALLET_NOT_FOUND, "Wallet file not found");
    }

    private String walletName(@Nullable String name) {
        if (name == null) {
            if (wallets.size() == 1) return wallets.keySet().iterator().next();
            throw new RpcError(RPC_WALLET_NOT_FOUND, "Wallet file not specified (must request wallet RPC through /wallet/<filename> uri-path).");
        }
        if (!wallets.containsKey(name)) throw new RpcError(RPC_WALLET_NOT_FOUND, "Requested wallet does not exist or is not loaded");
        return name;
    }

    // a key wallet owns the Electrum wallet's addresses, a watch-only wallet the watched ones
    private boolean owns(boolean keys, byte[] script) {
        return keys ? wallet.isOwned(script) : wallet.isWatched(script);
    }

    private JsonObject walletInfo(String name, boolean keys) {
        JsonObject info = new JsonObject();
        info.addProperty("walletname", name);
        info.addProperty("private_keys_enabled", keys);
        info.addProperty("descriptors", true);
        info.addProperty("txcount", walletTxids(keys).size());
        return info;
    }

    private JsonObject balances(boolean keys) {
        JsonObject mine = new JsonObject();
        mine.add("trusted", amount(keys ? wallet.getAvailableBalance() : 0));
        mine.add("untrusted_pending", amount(keys ? wallet.getPendingBalance() : 0));
        mine.add("immature", amount(0));
        JsonObject json = new JsonObject();
        json.add("mine", mine);
        return json;
    }

    private String newAddress(boolean keys) {
        if (!keys) throw new RpcError(RPC_WALLET_ERROR, "Error: This wallet has no available keys");
        return wallet.newAddress();
    }

    private JsonObject addressInfo(String address) {
        byte[] script = toScriptOrThrow(address);
        JsonObject info = new JsonObject();
        info.addProperty("address", address);
        info.addProperty("scriptPubKey", Utils.HEX.encode(script));
        info.addProperty("ismine", wallet.isOwned(script));
        info.addProperty("iswatchonly", wallet.isWatched(script));
        info.addProperty("solvable", wallet.isOwned(script));
        return info;
    }

    // the wallet's unspent coins, locked ones included
    private List<ElectrumWallet.Output> walletCoins(boolean keys) {
        List<ElectrumWallet.Output> coins = new ArrayList<>();
        for (ElectrumWallet.Output output : wallet.getUnspentOutputs()) if (owns(keys, output.getScript())) coins.add(output);
        return coins;
    }

    private Set<String> lockedOf(String name) {
        return locked.computeIfAbsent(name, n -> new HashSet<>());
    }

    private JsonArray listUnspent(String name, boolean keys, JsonArray params) {
        int minConf = params.size() > 0 ? params.get(0).getAsInt() : 1;
        int maxConf = params.size() > 1 ? params.get(1).getAsInt() : 9999999;
        Set<String> scripts = null;
        if (params.size() > 2 && params.get(2).isJsonArray()) {
            scripts = new HashSet<>();
            for (JsonElement address : params.get(2).getAsJsonArray()) scripts.add(Utils.HEX.encode(toScriptOrThrow(address.getAsString())));
        }
        JsonArray list = new JsonArray();
        for (ElectrumWallet.Output coin : walletCoins(keys)) {
            String scriptHex = Utils.HEX.encode(coin.getScript());
            if (coin.getConfirmations() < minConf || coin.getConfirmations() > maxConf) continue;
            if (scripts != null && !scripts.contains(scriptHex)) continue;
            if (lockedOf(name).contains(outpoint(coin.getTxid(), coin.getVout()))) continue;
            JsonObject json = new JsonObject();
            json.addProperty("txid", coin.getTxid());
            json.addProperty("vout", coin.getVout());
            String address = toAddress(coin.getScript());
            if (address != null) json.addProperty("address", address);
            json.addProperty("scriptPubKey", scriptHex);
            json.add("amount", amount(coin.getAmount()));
            json.addProperty("confirmations", coin.getConfirmations());
            json.addProperty("spendable", keys);
            json.addProperty("solvable", keys);
            json.addProperty("safe", true);
            list.add(json);
        }
        return list;
    }

    private JsonElement lockUnspent(String name, boolean keys, boolean unlock, JsonArray outputs) {
        Set<String> walletLocked = lockedOf(name);
        List<String> outpoints = new ArrayList<>();
        Set<String> unspent = new HashSet<>();
        for (ElectrumWallet.Output coin : walletCoins(keys)) unspent.add(outpoint(coin.getTxid(), coin.getVout()));
        for (JsonElement element : outputs) {
            JsonObject output = element.getAsJsonObject();
            String outpoint = outpoint(output.get("txid").getAsString(), output.get("vout").getAsLong());
            if (unlock) {
                if (!walletLocked.contains(outpoint)) throw new RpcError(RPC_INVALID_PARAMETER, "Invalid parameter, expected locked output");
            } else if (!unspent.contains(outpoint)) {
                throw new RpcError(RPC_INVALID_PARAMETER, "Invalid parameter, expected unspent output");
            }
            outpoints.add(outpoint);
        }
        if (unlock) outpoints.forEach(walletLocked::remove);
        else walletLocked.addAll(outpoints);
        return new JsonPrimitive(true);
    }

    private JsonArray listLocked(String name) {
        JsonArray list = new JsonArray();
        for (String outpoint : lockedOf(name)) {
            int colon = outpoint.indexOf(':');
            JsonObject json = new JsonObject();
            json.addProperty("txid", outpoint.substring(0, colon));
            json.addProperty("vout", Integer.parseInt(outpoint.substring(colon + 1)));
            list.add(json);
        }
        return list;
    }

    // createrawtransaction inputs outputs: outputs an object of address → amount, or an array of such objects
    private String createRaw(JsonArray inputs, JsonElement outputs) {
        List<ElectrumTx.Input> txInputs = new ArrayList<>();
        for (JsonElement element : inputs) {
            JsonObject json = element.getAsJsonObject();
            txInputs.add(new ElectrumTx.Input(json.get("txid").getAsString().toLowerCase(Locale.ROOT), json.get("vout").getAsInt(), new byte[0], SEQUENCE_RBF, List.of()));
        }
        List<JsonObject> outputObjects = new ArrayList<>();
        if (outputs.isJsonArray()) outputs.getAsJsonArray().forEach(element -> outputObjects.add(element.getAsJsonObject()));
        else outputObjects.add(outputs.getAsJsonObject());
        List<ElectrumTx.Output> txOutputs = new ArrayList<>();
        for (JsonObject object : outputObjects) {
            for (Map.Entry<String, JsonElement> output : object.entrySet()) {
                txOutputs.add(new ElectrumTx.Output(toSatoshis(output.getValue()), toScriptOrThrow(output.getKey())));
            }
        }
        return ElectrumTx.of(2, txInputs, txOutputs, 0).getHex();
    }

    private static long outputVbytes(byte[] script) {
        return 8 + 1 + script.length;
    }

    // a coin the transaction spends: one of the wallet's (locked or not), or any unspent output the servers know
    private ElectrumWallet.Output findCoin(String txid, int vout) throws ElectrumException {
        for (ElectrumWallet.Output coin : wallet.getUnspentOutputs()) {
            if (coin.getTxid().equalsIgnoreCase(txid) && coin.getVout() == vout) return coin;
        }
        ElectrumWallet.Output coin = wallet.getTxOut(txid, vout);
        if (coin == null) throw new RpcError(RPC_INVALID_PARAMETER, "Input not found or already spent");
        return coin;
    }

    private JsonObject fund(String name, boolean keys, String hex, JsonObject options) throws ElectrumException {
        if (!keys) throw new RpcError(RPC_WALLET_ERROR, "Error: This wallet has no available keys");
        ElectrumTx tx = ElectrumTx.parse(hex);
        boolean addInputs = !options.has("add_inputs") || options.get("add_inputs").getAsBoolean();
        boolean lock = options.has("lockUnspents") && options.get("lockUnspents").getAsBoolean();
        Set<Integer> subtractFrom = new HashSet<>();
        if (options.has("subtractFeeFromOutputs")) options.getAsJsonArray("subtractFeeFromOutputs").forEach(index -> subtractFrom.add(index.getAsInt()));
        long feeRate = wallet.getFeeRate();

        List<ElectrumTx.Input> inputs = new ArrayList<>(tx.getInputs());
        List<ElectrumTx.Output> outputs = new ArrayList<>(tx.getOutputs());
        long in = 0;
        Set<String> used = new HashSet<>();
        for (ElectrumTx.Input input : inputs) {
            in += findCoin(input.getPrevTxid(), input.getPrevVout()).getAmount();
            used.add(outpoint(input.getPrevTxid(), input.getPrevVout()));
        }
        long out = outputs.stream().mapToLong(ElectrumTx.Output::getAmount).sum();
        long vbytes = 11 + inputs.size() * KEY_INPUT_VBYTES + outputs.stream().mapToLong(output -> outputVbytes(output.getScript())).sum();

        // the wallet's biggest spendable coins first, as few as needed for the outputs and the fee
        List<ElectrumWallet.Output> candidates = new ArrayList<>();
        if (addInputs) {
            Set<String> spendable = new HashSet<>();
            for (ElectrumWallet.Utxo utxo : wallet.getUtxos()) {
                if (utxo.getConfirmations() > 0 || utxo.isOwnChange()) spendable.add(outpoint(utxo.getTxid(), utxo.getVout()));
            }
            for (ElectrumWallet.Output coin : walletCoins(true)) {
                String outpoint = outpoint(coin.getTxid(), coin.getVout());
                if (!spendable.contains(outpoint) || lockedOf(name).contains(outpoint) || used.contains(outpoint)) continue;
                candidates.add(coin);
            }
            candidates.sort(Comparator.comparingLong(ElectrumWallet.Output::getAmount).reversed());
        }
        List<ElectrumWallet.Output> chosen = new ArrayList<>();
        while (in < out + (subtractFrom.isEmpty() ? vbytes * feeRate : 0)) {
            if (chosen.size() == candidates.size()) throw new RpcError(RPC_WALLET_INSUFFICIENT_FUNDS, "Insufficient funds");
            ElectrumWallet.Output coin = candidates.get(chosen.size());
            chosen.add(coin);
            in += coin.getAmount();
            vbytes += KEY_INPUT_VBYTES;
        }
        for (ElectrumWallet.Output coin : chosen) inputs.add(new ElectrumTx.Input(coin.getTxid(), coin.getVout(), new byte[0], SEQUENCE_RBF, List.of()));

        long fee = vbytes * feeRate;
        if (!subtractFrom.isEmpty()) {
            long share = (fee + subtractFrom.size() - 1) / subtractFrom.size();
            for (int index : subtractFrom) {
                ElectrumTx.Output output = outputs.get(index);
                if (output.getAmount() - share < DUST) throw new RpcError(RPC_WALLET_ERROR, "The transaction amount is too small to pay the fee");
                outputs.set(index, new ElectrumTx.Output(output.getAmount() - share, output.getScript()));
            }
            out -= share * subtractFrom.size();
            fee = share * subtractFrom.size();
        }

        // change back to the wallet, unless it is too small to be worth an output
        int changePosition = -1;
        byte[] changeScript = wallet.newChangeScript();
        long changeFee = outputVbytes(changeScript) * feeRate;
        long change = in - out - fee - changeFee;
        if (change >= DUST) {
            outputs.add(new ElectrumTx.Output(change, changeScript));
            changePosition = outputs.size() - 1;
            fee += changeFee;
        } else {
            fee = in - out;
        }
        if (lock) for (ElectrumWallet.Output coin : chosen) lockedOf(name).add(outpoint(coin.getTxid(), coin.getVout()));
        JsonObject json = new JsonObject();
        json.addProperty("hex", ElectrumTx.of(tx.getVersion(), inputs, outputs, tx.getLockTime()).getHex());
        json.add("fee", amount(fee));
        json.addProperty("changepos", changePosition);
        return json;
    }

    private JsonObject sign(boolean keys, String hex) throws ElectrumException {
        ElectrumTx tx = ElectrumTx.parse(hex);
        JsonArray errors = new JsonArray();
        Map<Integer, ElectrumTx.Coin> toSign = new HashMap<>();
        for (int i = 0; i < tx.getInputs().size(); i++) {
            ElectrumTx.Input input = tx.getInputs().get(i);
            if (!input.getWitness().isEmpty()) continue;
            ElectrumWallet.Output coin;
            try {
                coin = findCoin(input.getPrevTxid(), input.getPrevVout());
            } catch (RpcError e) {
                coin = null;
            }
            ECKey key = coin == null || !keys ? null : wallet.getKey(coin.getScript());
            if (key == null) {
                JsonObject error = new JsonObject();
                error.addProperty("txid", input.getPrevTxid());
                error.addProperty("vout", input.getPrevVout());
                error.addProperty("error", coin == null ? "Input not found or already spent" : "Unable to sign input, invalid stack size (possibly missing key)");
                errors.add(error);
                continue;
            }
            toSign.put(i, new ElectrumTx.Coin(coin.getTxid(), coin.getVout(), coin.getAmount(), key));
        }
        JsonObject json = new JsonObject();
        json.addProperty("hex", ElectrumTx.signInputs(tx, toSign).getHex());
        json.addProperty("complete", errors.size() == 0);
        if (errors.size() > 0) json.add("errors", errors);
        return json;
    }

    private String sendToAddress(String name, boolean keys, String address, long satoshis) throws ElectrumException {
        JsonObject outputs = new JsonObject();
        outputs.add(address, amount(satoshis));
        String unfunded = createRaw(new JsonArray(), outputs);
        JsonObject funded = fund(name, keys, unfunded, new JsonObject());
        JsonObject signed = sign(keys, funded.get("hex").getAsString());
        if (!signed.get("complete").getAsBoolean()) throw new RpcError(RPC_WALLET_ERROR, "Signing transaction failed");
        return broadcast(signed.get("hex").getAsString());
    }

    // the wallet's transactions, oldest first: those that pay or spend its addresses
    private List<String> walletTxids(boolean keys) {
        List<String> txids = new ArrayList<>();
        for (String txid : wallet.getKnownTxids()) {
            ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
            if (known != null && (spendsFromWallet(keys, known.getTx()) || paysWallet(keys, known.getTx()))) txids.add(txid);
        }
        return txids;
    }

    private boolean paysWallet(boolean keys, ElectrumTx tx) {
        for (ElectrumTx.Output output : tx.getOutputs()) if (owns(keys, output.getScript())) return true;
        return false;
    }

    // whether a transaction spends one of the wallet's coins
    private boolean spendsFromWallet(boolean keys, ElectrumTx tx) {
        for (ElectrumTx.Input input : tx.getInputs()) {
            ElectrumTx.Output spent = spentOutput(input);
            if (spent != null && owns(keys, spent.getScript())) return true;
        }
        return false;
    }

    @Nullable
    private ElectrumTx.Output spentOutput(ElectrumTx.Input input) {
        ElectrumWallet.KnownTx prev = wallet.getKnownTx(input.getPrevTxid());
        if (prev == null || input.getPrevVout() >= prev.getTx().getOutputs().size()) return null;
        return prev.getTx().getOutputs().get(input.getPrevVout());
    }

    // a wallet transaction as listtransactions and gettransaction show it
    private JsonObject walletTxJson(boolean keys, ElectrumWallet.KnownTx known) {
        ElectrumTx tx = known.getTx();
        boolean sends = spendsFromWallet(keys, tx);
        long toWallet = 0;
        long toOthers = 0;
        String address = null;
        for (ElectrumTx.Output output : tx.getOutputs()) {
            if (owns(keys, output.getScript())) {
                toWallet += output.getAmount();
                if (address == null && !sends) address = toAddress(output.getScript());
            } else {
                toOthers += output.getAmount();
                if (address == null && sends) address = toAddress(output.getScript());
            }
        }
        JsonObject json = new JsonObject();
        json.addProperty("txid", tx.getTxid());
        if (address != null) json.addProperty("address", address);
        json.addProperty("category", sends ? "send" : "receive");
        if (sends) {
            long in = 0;
            for (ElectrumTx.Input input : tx.getInputs()) {
                ElectrumTx.Output spent = spentOutput(input);
                if (spent != null) in += spent.getAmount();
            }
            json.add("amount", amount(-toOthers));
            json.add("fee", amount(-(in - toWallet - toOthers)));
        } else {
            json.add("amount", amount(toWallet));
        }
        json.addProperty("confirmations", known.getConfirmations());
        if (known.getConfirmations() > 0) {
            json.addProperty("blockheight", known.getHeight());
            String hash = network.getHeaderChain().getBlockHash(known.getHeight());
            if (hash != null) json.addProperty("blockhash", hash);
        }
        json.addProperty("time", known.getTime());
        json.addProperty("timereceived", known.getTime());
        return json;
    }

    private JsonObject getTransaction(boolean keys, String txid) {
        ElectrumWallet.KnownTx known = wallet.getKnownTx(txid);
        if (known == null || !(spendsFromWallet(keys, known.getTx()) || paysWallet(keys, known.getTx()))) {
            throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid or non-wallet transaction id");
        }
        JsonObject json = walletTxJson(keys, known);
        json.addProperty("hex", known.getTx().getHex());
        return json;
    }

    private JsonArray listTransactions(boolean keys, int count, int skip) {
        List<String> txids = walletTxids(keys);
        int end = Math.max(0, txids.size() - skip);
        int start = Math.max(0, end - count);
        JsonArray list = new JsonArray();
        for (String txid : txids.subList(start, end)) list.add(walletTxJson(keys, wallet.getKnownTx(txid)));
        return list;
    }

    private JsonArray importDescriptors(boolean keys, JsonArray requests) {
        JsonArray results = new JsonArray();
        for (JsonElement element : requests) {
            String descriptor = element.getAsJsonObject().get("desc").getAsString();
            String bare = descriptor.contains("#") ? descriptor.substring(0, descriptor.indexOf('#')) : descriptor;
            JsonObject result = new JsonObject();
            if (!keys && bare.startsWith("addr(") && bare.endsWith(")") && addresses.isValid(bare.substring(5, bare.length() - 1))) {
                watch(false, bare.substring(5, bare.length() - 1));
                result.addProperty("success", true);
            } else {
                result.addProperty("success", false);
                result.add("error", error(RPC_INVALID_PARAMETER, "Only addr() descriptors can be watched through public servers"));
            }
            results.add(result);
        }
        return results;
    }

    private JsonElement watch(boolean keys, String address) {
        if (keys) throw new RpcError(RPC_WALLET_ERROR, "Only a watch-only wallet watches addresses here");
        wallet.watch(toScriptOrThrow(address));
        refreshNow(); // look for its payments straight away
        return JsonNull.INSTANCE;
    }

    private JsonElement backup(String destination) {
        try {
            File source = wallet.getFile();
            Files.copy(source.toPath(), new File(destination).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new RpcError(RPC_WALLET_ERROR, "Error: Wallet backup failed! " + e.getMessage());
        }
        return JsonNull.INSTANCE;
    }

    // ------------------------------------- scripts and amounts -------------------------------------

    private byte[] toScriptOrThrow(String address) {
        try {
            return addresses.toScriptPubKey(address);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid " + coin.getDisplayName() + " address: " + address);
        }
    }

    @Nullable
    private String toAddress(byte[] script) {
        return addresses.fromScript(script);
    }

    static String scriptType(byte[] script) {
        int length = script.length;
        if (length == 22 && script[0] == 0 && script[1] == 20) return "witness_v0_keyhash";
        if (length == 34 && script[0] == 0 && script[1] == 32) return "witness_v0_scripthash";
        if (length == 34 && script[0] == 0x51 && script[1] == 32) return "witness_v1_taproot";
        if (length >= 4 && length <= 42 && (script[0] & 0xff) >= 0x51 && (script[0] & 0xff) <= 0x60 && (script[1] & 0xff) == length - 2) return "witness_unknown";
        if (length == 25 && (script[0] & 0xff) == 0x76 && (script[1] & 0xff) == 0xa9 && script[2] == 20) return "pubkeyhash";
        if (length == 23 && (script[0] & 0xff) == 0xa9 && script[1] == 20 && (script[22] & 0xff) == 0x87) return "scripthash";
        return "nonstandard";
    }

    private static String outpoint(String txid, long vout) {
        return txid.toLowerCase(Locale.ROOT) + ":" + vout;
    }

    static JsonPrimitive amount(long satoshis) {
        return new JsonPrimitive(BigDecimal.valueOf(satoshis, 8));
    }

    static long toSatoshis(JsonElement amount) {
        return amount.getAsBigDecimal().movePointRight(8).longValueExact();
    }

    // ------------------------------------- saving -------------------------------------

    private void save() {
        JsonObject json = new JsonObject();
        for (Map.Entry<String, Boolean> entry : wallets.entrySet()) json.addProperty(entry.getKey(), entry.getValue());
        try {
            Files.createDirectories(stateFile.getAbsoluteFile().getParentFile().toPath());
            File temp = new File(stateFile.getPath() + ".tmp");
            Files.writeString(temp.toPath(), json.toString(), StandardCharsets.UTF_8);
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Could not save the {} wallet names: {}", coin.getDisplayName(), e.getMessage());
        }
    }

    private void load() {
        if (!stateFile.isFile()) return;
        try {
            JsonObject json = JsonParser.parseString(Files.readString(stateFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : json.entrySet()) wallets.put(entry.getKey(), entry.getValue().getAsBoolean());
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the {} wallet names: {}", coin.getDisplayName(), e.getMessage());
        }
    }
}
