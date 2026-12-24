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
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;

/**
 * ExchangeZ: practice mode's stand-in for one app's Bitcoin Core or Litecoin Core node, on this
 * computer only. It answers the JSON-RPC calls the swap code makes (SwapNodeService), with the
 * node's wallets (keys or watch-only, kept in the practice folder), on top of the shared pretend
 * chain (PracticeSwapChain). Each app of the practice network (the trader's, the robot trader's
 * and the robot arbitrator's) has its own stand-in on its own port, as each would have its own
 * node, and they all see the same chain.
 */
@Slf4j
final class PracticeSwapNode {

    static final long DUST = 546;
    static final long FEE_PER_VBYTE = 2;
    private static final int RPC_MISC_ERROR = -1;
    private static final int RPC_INVALID_PARAMETER = -8;
    private static final int RPC_INVALID_ADDRESS_OR_KEY = -5;
    private static final int RPC_WALLET_ERROR = -4;
    private static final int RPC_WALLET_INSUFFICIENT_FUNDS = -6;
    private static final int RPC_WALLET_NOT_FOUND = -18;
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

    static final class Wallet {
        final String name;
        final boolean privateKeys;
        final Map<String, ECKey> keys = new LinkedHashMap<>(); // output script hex → key
        final Set<String> watched = new LinkedHashSet<>(); // output script hex
        final Set<String> locked = new HashSet<>(); // outpoints; forgotten on restart, as by a node

        Wallet(String name, boolean privateKeys) {
            this.name = name;
            this.privateKeys = privateKeys;
        }

        boolean owns(byte[] script) {
            String hex = HexFormat.of().formatHex(script);
            return keys.containsKey(hex) || watched.contains(hex);
        }
    }

    private final PracticeSwapChain chain;
    private final int port;
    private final File stateFile;
    private final Map<String, Wallet> wallets = new LinkedHashMap<>();
    @Nullable
    private HttpServer server;

    PracticeSwapNode(PracticeSwapChain chain, int port, File stateFile) {
        this.chain = chain;
        this.port = port;
        this.stateFile = stateFile;
        load();
    }

    int getPort() {
        return port;
    }

    synchronized void start() throws IOException {
        if (server != null) return;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", this::handle);
        server.start();
        log.info("Practice {} node answers on port {}", chain.coin.getDisplayName(), port);
    }

    synchronized void stop() {
        if (server != null) server.stop(0);
        server = null;
    }

    private void handle(HttpExchange exchange) throws IOException {
        JsonElement id = JsonNull.INSTANCE;
        JsonObject response = new JsonObject();
        int status = 200;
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
        } catch (PracticeSwapChain.RejectException e) {
            status = 500;
            response.add("result", JsonNull.INSTANCE);
            response.add("error", error(e.code, e.getMessage()));
        } catch (RuntimeException e) {
            status = 500;
            log.info("Practice {} node could not answer: {}", chain.coin.getDisplayName(), e.toString());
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

    private static JsonObject error(int code, String message) {
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        return error;
    }

    // ------------------------------------- the calls -------------------------------------

    synchronized JsonElement call(String method, JsonArray params, @Nullable String walletName) {
        switch (method) {
            case "getblockchaininfo": return blockchainInfo();
            case "getblockcount": return new JsonPrimitive(chain.getHeight());
            case "getblockhash": return new JsonPrimitive(PracticeSwapChain.blockHash(chain.coin, intParam(params, 0)));
            case "getblockheader": return blockHeader(params.get(0).getAsString());
            case "gettxout": return txOut(params.get(0).getAsString(), params.get(1).getAsLong());
            case "decoderawtransaction": return decode(params.get(0).getAsString());
            case "decodescript": return decodeScript(params.get(0).getAsString());
            case "validateaddress": return validateAddress(params.get(0).getAsString());
            case "estimatesmartfee": return estimateFee();
            case "testmempoolaccept": return testAccept(params.get(0).getAsJsonArray());
            case "sendrawtransaction": return new JsonPrimitive(chain.accept(params.get(0).getAsString(), false));
            case "getdescriptorinfo": return descriptorInfo(params.get(0).getAsString());
            case "listwallets": return listWallets();
            case "createwallet": return createWallet(params);
            case "loadwallet": return loadWallet(params.get(0).getAsString());
            default: break;
        }
        Wallet wallet = getWallet(walletName);
        switch (method) {
            case "getwalletinfo": return walletInfo(wallet);
            case "getbalances": return balances(wallet);
            case "getnewaddress": return new JsonPrimitive(newAddress(wallet));
            case "getaddressinfo": return addressInfo(wallet, params.get(0).getAsString());
            case "listunspent": return listUnspent(wallet, params);
            case "lockunspent": return lockUnspent(wallet, params.get(0).getAsBoolean(), params.size() > 1 ? params.get(1).getAsJsonArray() : new JsonArray());
            case "listlockunspent": return listLocked(wallet);
            case "createrawtransaction": return new JsonPrimitive(createRaw(params.get(0).getAsJsonArray(), params.get(1)));
            case "fundrawtransaction": return fund(wallet, params.get(0).getAsString(), params.size() > 1 && params.get(1).isJsonObject() ? params.get(1).getAsJsonObject() : new JsonObject());
            case "signrawtransactionwithwallet": return sign(wallet, params.get(0).getAsString());
            case "sendtoaddress": return new JsonPrimitive(sendToAddress(wallet, params.get(0).getAsString(), toSatoshis(params.get(1))));
            case "gettransaction": return getTransaction(wallet, params.get(0).getAsString());
            case "listtransactions": return listTransactions(wallet, params.size() > 1 ? params.get(1).getAsInt() : 10, params.size() > 2 ? params.get(2).getAsInt() : 0);
            case "importdescriptors": return importDescriptors(wallet, params.get(0).getAsJsonArray());
            case "importaddress": return watch(wallet, params.get(0).getAsString());
            case "backupwallet": return backup(wallet, params.get(0).getAsString());
            default: throw new RpcError(RPC_METHOD_NOT_FOUND, "Method not found");
        }
    }

    private static int intParam(JsonArray params, int index) {
        return params.get(index).getAsInt();
    }

    private JsonObject blockchainInfo() {
        JsonObject info = new JsonObject();
        info.addProperty("chain", "regtest");
        info.addProperty("blocks", chain.getHeight());
        info.addProperty("headers", chain.getHeight());
        info.addProperty("bestblockhash", PracticeSwapChain.blockHash(chain.coin, chain.getHeight()));
        info.addProperty("verificationprogress", 1.0);
        info.addProperty("initialblockdownload", false);
        return info;
    }

    private JsonObject blockHeader(String hash) {
        int height;
        try {
            height = chain.getHeight(hash);
        } catch (IllegalArgumentException e) {
            throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Block not found");
        }
        JsonObject header = new JsonObject();
        header.addProperty("hash", hash);
        header.addProperty("height", height);
        header.addProperty("confirmations", chain.getHeight() - height + 1);
        header.addProperty("time", chain.getBlockTime(height));
        header.addProperty("mediantime", chain.getBlockTime(height));
        return header;
    }

    @Nullable
    private JsonElement txOut(String txid, long vout) {
        PracticeSwapChain.Coin coin = chain.getCoin(txid, vout);
        if (coin == null) return JsonNull.INSTANCE;
        JsonObject out = new JsonObject();
        out.addProperty("bestblock", PracticeSwapChain.blockHash(chain.coin, chain.getHeight()));
        out.addProperty("confirmations", chain.confirmations(coin.height));
        out.add("value", amount(coin.value));
        out.add("scriptPubKey", scriptJson(coin.script));
        out.addProperty("coinbase", false);
        return out;
    }

    private JsonObject scriptJson(byte[] script) {
        JsonObject json = new JsonObject();
        json.addProperty("hex", HexFormat.of().formatHex(script));
        json.addProperty("type", PracticeSwapChain.scriptType(script));
        String address = chain.toAddress(script);
        if (address != null) json.addProperty("address", address);
        return json;
    }

    private JsonObject decode(String hex) {
        PracticeSwapTx tx;
        try {
            tx = PracticeSwapTx.parse(hex);
        } catch (IllegalArgumentException e) {
            throw new RpcError(-22, "TX decode failed");
        }
        JsonObject json = new JsonObject();
        json.addProperty("txid", tx.txid());
        json.addProperty("hash", HexFormat.of().formatHex(PracticeSwapTx.reversed(PracticeSwapTx.doubleSha256(tx.serialize(true)))));
        json.addProperty("version", tx.version);
        json.addProperty("size", tx.serialize(true).length);
        json.addProperty("vsize", tx.vsize());
        json.addProperty("locktime", tx.lockTime);
        JsonArray vin = new JsonArray();
        for (PracticeSwapTx.Input input : tx.inputs) {
            JsonObject in = new JsonObject();
            if (input.isCoinbase()) {
                in.addProperty("coinbase", HexFormat.of().formatHex(input.scriptSig));
            } else {
                in.addProperty("txid", input.prevTxid());
                in.addProperty("vout", input.vout);
                JsonObject scriptSig = new JsonObject();
                scriptSig.addProperty("asm", "");
                scriptSig.addProperty("hex", HexFormat.of().formatHex(input.scriptSig));
                in.add("scriptSig", scriptSig);
                if (!input.witness.isEmpty()) {
                    JsonArray witness = new JsonArray();
                    for (byte[] item : input.witness) witness.add(HexFormat.of().formatHex(item));
                    in.add("txinwitness", witness);
                }
            }
            in.addProperty("sequence", input.sequence);
            vin.add(in);
        }
        json.add("vin", vin);
        JsonArray vout = new JsonArray();
        for (int i = 0; i < tx.outputs.size(); i++) {
            JsonObject out = new JsonObject();
            out.add("value", amount(tx.outputs.get(i).value));
            out.addProperty("n", i);
            out.add("scriptPubKey", scriptJson(tx.outputs.get(i).script));
            vout.add(out);
        }
        json.add("vout", vout);
        return json;
    }

    private JsonObject decodeScript(String hex) {
        byte[] script = HexFormat.of().parseHex(hex);
        byte[] witnessScriptPubKey = new byte[34];
        witnessScriptPubKey[1] = 32;
        System.arraycopy(PracticeSwapTx.sha256(script), 0, witnessScriptPubKey, 2, 32);
        JsonObject segwit = scriptJson(witnessScriptPubKey);
        JsonObject json = new JsonObject();
        json.addProperty("type", "nonstandard");
        json.add("segwit", segwit);
        return json;
    }

    private JsonObject validateAddress(String address) {
        JsonObject json = new JsonObject();
        byte[] script = chain.toScript(address);
        json.addProperty("isvalid", script != null);
        if (script == null) return json;
        json.addProperty("address", address);
        json.addProperty("scriptPubKey", HexFormat.of().formatHex(script));
        json.addProperty("isscript", PracticeSwapChain.isScriptHash(script));
        json.addProperty("iswitness", true);
        json.addProperty("witness_version", 0);
        json.addProperty("witness_program", HexFormat.of().formatHex(Arrays.copyOfRange(script, 2, script.length)));
        return json;
    }

    // like a fresh regtest node: no estimate, so the app uses its fallback rate
    private static JsonObject estimateFee() {
        JsonObject json = new JsonObject();
        JsonArray errors = new JsonArray();
        errors.add("Insufficient data or no feerate found");
        json.add("errors", errors);
        json.addProperty("blocks", 0);
        return json;
    }

    private JsonArray testAccept(JsonArray hexes) {
        JsonArray results = new JsonArray();
        for (JsonElement element : hexes) {
            JsonObject result = new JsonObject();
            try {
                result.addProperty("txid", chain.accept(element.getAsString(), true));
                result.addProperty("allowed", true);
            } catch (PracticeSwapChain.RejectException e) {
                result.addProperty("allowed", false);
                result.addProperty("reject-reason", e.getMessage());
            }
            results.add(result);
        }
        return results;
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
        wallets.put(name, new Wallet(name, !watchOnly));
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

    private Wallet getWallet(@Nullable String name) {
        if (name == null) {
            if (wallets.size() == 1) return wallets.values().iterator().next();
            throw new RpcError(RPC_WALLET_NOT_FOUND, "Wallet file not specified (must request wallet RPC through /wallet/<filename> uri-path).");
        }
        Wallet wallet = wallets.get(name);
        if (wallet == null) throw new RpcError(RPC_WALLET_NOT_FOUND, "Requested wallet does not exist or is not loaded");
        return wallet;
    }

    /**
     * Whether this stand-in has a wallet by that name yet.
     */
    synchronized boolean hasWallet(String name) {
        return wallets.containsKey(name);
    }

    /**
     * A new address of a wallet, for the practice faucet.
     */
    synchronized String newAddress(String walletName) {
        return newAddress(getWallet(walletName));
    }

    synchronized byte[] toScript(String address) {
        byte[] script = chain.toScript(address);
        if (script == null) throw new IllegalArgumentException("Not a practice " + chain.coin.getDisplayName() + " address: " + address);
        return script;
    }

    private JsonObject walletInfo(Wallet wallet) {
        JsonObject info = new JsonObject();
        info.addProperty("walletname", wallet.name);
        info.addProperty("private_keys_enabled", wallet.privateKeys);
        info.addProperty("descriptors", true);
        info.addProperty("txcount", walletTxids(wallet).size());
        return info;
    }

    private String newAddress(Wallet wallet) {
        if (!wallet.privateKeys) throw new RpcError(RPC_WALLET_ERROR, "Error: This wallet has no available keys");
        ECKey key = new ECKey();
        byte[] script = PracticeSwapChain.keyHashScript(key.getPubKey());
        wallet.keys.put(HexFormat.of().formatHex(script), key);
        save();
        return chain.toAddress(script);
    }

    private JsonObject addressInfo(Wallet wallet, String address) {
        byte[] script = chain.toScript(address);
        if (script == null) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid address");
        String hex = HexFormat.of().formatHex(script);
        JsonObject info = new JsonObject();
        info.addProperty("address", address);
        info.addProperty("scriptPubKey", hex);
        info.addProperty("ismine", wallet.keys.containsKey(hex));
        info.addProperty("iswatchonly", wallet.watched.contains(hex));
        info.addProperty("solvable", wallet.keys.containsKey(hex));
        return info;
    }

    // the wallet's unspent coins, locked ones included
    private List<PracticeSwapChain.Coin> walletCoins(Wallet wallet) {
        List<PracticeSwapChain.Coin> coins = new ArrayList<>();
        for (PracticeSwapChain.Coin coin : chain.getCoins()) if (wallet.owns(coin.script)) coins.add(coin);
        return coins;
    }

    // whether a transaction spends one of the wallet's coins
    private boolean spendsFromWallet(Wallet wallet, PracticeSwapTx tx) {
        for (PracticeSwapTx.Input input : tx.inputs) {
            if (input.isCoinbase()) continue;
            byte[] script = spentScript(input);
            if (script != null && wallet.owns(script)) return true;
        }
        return false;
    }

    @Nullable
    private byte[] spentScript(PracticeSwapTx.Input input) {
        PracticeSwapChain.TxRecord prev = chain.getTx(input.prevTxid());
        if (prev == null) return null;
        PracticeSwapTx prevTx = PracticeSwapTx.parse(prev.hex);
        return input.vout < prevTx.outputs.size() ? prevTx.outputs.get((int) input.vout).script : null;
    }

    private long spentValue(PracticeSwapTx.Input input) {
        PracticeSwapChain.TxRecord prev = chain.getTx(input.prevTxid());
        if (prev == null) return 0;
        PracticeSwapTx prevTx = PracticeSwapTx.parse(prev.hex);
        return input.vout < prevTx.outputs.size() ? prevTx.outputs.get((int) input.vout).value : 0;
    }

    private JsonObject balances(Wallet wallet) {
        long trusted = 0;
        long pending = 0;
        for (PracticeSwapChain.Coin coin : walletCoins(wallet)) {
            if (!wallet.keys.containsKey(HexFormat.of().formatHex(coin.script))) continue;
            // unconfirmed change from the wallet's own payments is trusted, as by a node
            boolean trustedCoin = coin.height >= 0 || spendsFromWallet(wallet, PracticeSwapTx.parse(chain.getTx(coin.txid).hex));
            if (trustedCoin) trusted += coin.value;
            else pending += coin.value;
        }
        JsonObject mine = new JsonObject();
        mine.add("trusted", amount(trusted));
        mine.add("untrusted_pending", amount(pending));
        mine.add("immature", amount(0));
        JsonObject json = new JsonObject();
        json.add("mine", mine);
        return json;
    }

    private JsonArray listUnspent(Wallet wallet, JsonArray params) {
        int minConf = params.size() > 0 ? params.get(0).getAsInt() : 1;
        int maxConf = params.size() > 1 ? params.get(1).getAsInt() : 9999999;
        Set<String> scripts = null;
        if (params.size() > 2 && params.get(2).isJsonArray()) {
            scripts = new HashSet<>();
            for (JsonElement address : params.get(2).getAsJsonArray()) {
                byte[] script = chain.toScript(address.getAsString());
                if (script == null) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid address: " + address.getAsString());
                scripts.add(HexFormat.of().formatHex(script));
            }
        }
        JsonArray list = new JsonArray();
        for (PracticeSwapChain.Coin coin : walletCoins(wallet)) {
            String scriptHex = HexFormat.of().formatHex(coin.script);
            int confirmations = chain.confirmations(coin.height);
            if (confirmations < minConf || confirmations > maxConf) continue;
            if (scripts != null && !scripts.contains(scriptHex)) continue;
            if (wallet.locked.contains(PracticeSwapChain.outpoint(coin.txid, coin.vout))) continue;
            JsonObject json = new JsonObject();
            json.addProperty("txid", coin.txid);
            json.addProperty("vout", coin.vout);
            String address = chain.toAddress(coin.script);
            if (address != null) json.addProperty("address", address);
            json.addProperty("scriptPubKey", scriptHex);
            json.add("amount", amount(coin.value));
            json.addProperty("confirmations", confirmations);
            json.addProperty("spendable", wallet.keys.containsKey(scriptHex));
            json.addProperty("solvable", wallet.keys.containsKey(scriptHex));
            json.addProperty("safe", true);
            list.add(json);
        }
        return list;
    }

    private JsonElement lockUnspent(Wallet wallet, boolean unlock, JsonArray outputs) {
        List<String> outpoints = new ArrayList<>();
        for (JsonElement element : outputs) {
            JsonObject output = element.getAsJsonObject();
            String outpoint = PracticeSwapChain.outpoint(output.get("txid").getAsString(), output.get("vout").getAsLong());
            if (unlock) {
                if (!wallet.locked.contains(outpoint)) throw new RpcError(RPC_INVALID_PARAMETER, "Invalid parameter, expected locked output");
            } else {
                if (chain.getTx(output.get("txid").getAsString()) == null) throw new RpcError(RPC_INVALID_PARAMETER, "Invalid parameter, unknown transaction");
                if (chain.getCoin(output.get("txid").getAsString(), output.get("vout").getAsLong()) == null) {
                    throw new RpcError(RPC_INVALID_PARAMETER, "Invalid parameter, expected unspent output");
                }
            }
            outpoints.add(outpoint);
        }
        if (unlock) outpoints.forEach(wallet.locked::remove);
        else wallet.locked.addAll(outpoints);
        return new JsonPrimitive(true);
    }

    private JsonArray listLocked(Wallet wallet) {
        JsonArray list = new JsonArray();
        for (String outpoint : wallet.locked) {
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
        PracticeSwapTx tx = new PracticeSwapTx();
        for (JsonElement element : inputs) {
            JsonObject json = element.getAsJsonObject();
            PracticeSwapTx.Input input = new PracticeSwapTx.Input();
            input.prevHash = PracticeSwapTx.reversed(HexFormat.of().parseHex(json.get("txid").getAsString()));
            input.vout = json.get("vout").getAsLong();
            input.sequence = 0xfffffffdL;
            tx.inputs.add(input);
        }
        List<JsonObject> outputObjects = new ArrayList<>();
        if (outputs.isJsonArray()) outputs.getAsJsonArray().forEach(element -> outputObjects.add(element.getAsJsonObject()));
        else outputObjects.add(outputs.getAsJsonObject());
        for (JsonObject object : outputObjects) {
            for (Map.Entry<String, JsonElement> output : object.entrySet()) {
                byte[] script = chain.toScript(output.getKey());
                if (script == null) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid " + chain.coin.getDisplayName() + " address: " + output.getKey());
                tx.outputs.add(new PracticeSwapTx.Output(toSatoshis(output.getValue()), script));
            }
        }
        return HexFormat.of().formatHex(tx.serialize(false));
    }

    // a key input's virtual bytes once signed (outpoint, sequence and its witness), and an output's
    private static final long KEY_INPUT_VBYTES = 68;

    private static long outputVbytes(byte[] script) {
        return 8 + 1 + script.length;
    }

    private JsonObject fund(Wallet wallet, String hex, JsonObject options) {
        PracticeSwapTx tx = PracticeSwapTx.parse(hex);
        boolean addInputs = !options.has("add_inputs") || options.get("add_inputs").getAsBoolean();
        boolean lock = options.has("lockUnspents") && options.get("lockUnspents").getAsBoolean();
        Set<Integer> subtractFrom = new HashSet<>();
        if (options.has("subtractFeeFromOutputs")) options.getAsJsonArray("subtractFeeFromOutputs").forEach(index -> subtractFrom.add(index.getAsInt()));

        long in = 0;
        Set<String> used = new HashSet<>();
        for (PracticeSwapTx.Input input : tx.inputs) {
            PracticeSwapChain.Coin coin = chain.getCoin(input.prevTxid(), input.vout);
            if (coin == null) throw new RpcError(RPC_INVALID_PARAMETER, "Input not found or already spent");
            in += coin.value;
            used.add(PracticeSwapChain.outpoint(coin.txid, coin.vout));
        }
        long out = tx.outputs.stream().mapToLong(output -> output.value).sum();
        long vbytes = 11 + tx.inputs.size() * KEY_INPUT_VBYTES + tx.outputs.stream().mapToLong(output -> outputVbytes(output.script)).sum();

        // the wallet's biggest coins first, as few as needed for the outputs and the fee
        List<PracticeSwapChain.Coin> candidates = new ArrayList<>();
        if (addInputs) {
            for (PracticeSwapChain.Coin coin : walletCoins(wallet)) {
                String outpoint = PracticeSwapChain.outpoint(coin.txid, coin.vout);
                if (!wallet.keys.containsKey(HexFormat.of().formatHex(coin.script)) || wallet.locked.contains(outpoint) || used.contains(outpoint)) continue;
                candidates.add(coin);
            }
            candidates.sort(Comparator.comparingLong((PracticeSwapChain.Coin coin) -> coin.value).reversed());
        }
        List<PracticeSwapChain.Coin> chosen = new ArrayList<>();
        while (in < out + (subtractFrom.isEmpty() ? vbytes * FEE_PER_VBYTE : 0)) {
            if (chosen.size() == candidates.size()) throw new RpcError(RPC_WALLET_INSUFFICIENT_FUNDS, "Insufficient funds");
            PracticeSwapChain.Coin coin = candidates.get(chosen.size());
            chosen.add(coin);
            in += coin.value;
            vbytes += KEY_INPUT_VBYTES;
        }
        for (PracticeSwapChain.Coin coin : chosen) {
            PracticeSwapTx.Input input = new PracticeSwapTx.Input();
            input.prevHash = PracticeSwapTx.reversed(HexFormat.of().parseHex(coin.txid));
            input.vout = coin.vout;
            input.sequence = 0xfffffffdL;
            tx.inputs.add(input);
        }

        long fee = vbytes * FEE_PER_VBYTE;
        if (!subtractFrom.isEmpty()) {
            long share = (fee + subtractFrom.size() - 1) / subtractFrom.size();
            for (int index : subtractFrom) {
                PracticeSwapTx.Output output = tx.outputs.get(index);
                output.value -= share;
                if (output.value < DUST) throw new RpcError(RPC_WALLET_ERROR, "The transaction amount is too small to pay the fee");
            }
            out -= share * subtractFrom.size();
            fee = share * subtractFrom.size();
        }

        // change back to the wallet, unless it is too small to be worth an output
        int changePosition = -1;
        byte[] changeScript = chain.toScript(newAddress(wallet));
        long changeFee = outputVbytes(changeScript) * FEE_PER_VBYTE;
        long change = in - out - fee - changeFee;
        if (change >= DUST) {
            tx.outputs.add(new PracticeSwapTx.Output(change, changeScript));
            changePosition = tx.outputs.size() - 1;
            fee += changeFee;
        } else {
            fee = in - out;
        }
        if (lock) for (PracticeSwapChain.Coin coin : chosen) wallet.locked.add(PracticeSwapChain.outpoint(coin.txid, coin.vout));
        JsonObject json = new JsonObject();
        json.addProperty("hex", HexFormat.of().formatHex(tx.serialize(false)));
        json.add("fee", amount(fee));
        json.addProperty("changepos", changePosition);
        return json;
    }

    private JsonObject sign(Wallet wallet, String hex) {
        PracticeSwapTx tx = PracticeSwapTx.parse(hex);
        JsonArray errors = new JsonArray();
        for (int i = 0; i < tx.inputs.size(); i++) {
            PracticeSwapTx.Input input = tx.inputs.get(i);
            if (!input.witness.isEmpty()) continue;
            PracticeSwapChain.Coin coin = chain.getCoin(input.prevTxid(), input.vout);
            ECKey key = coin == null ? null : wallet.keys.get(HexFormat.of().formatHex(coin.script));
            if (key == null) {
                JsonObject error = new JsonObject();
                error.addProperty("txid", input.prevTxid());
                error.addProperty("vout", input.vout);
                error.addProperty("error", coin == null ? "Input not found or already spent" : "Unable to sign input, invalid stack size (possibly missing key)");
                errors.add(error);
                continue;
            }
            byte[] hash = tx.sighashAll(i, PracticeSwapTx.keyHashScriptCode(key.getPubKeyHash()), coin.value);
            byte[] der = key.sign(Sha256Hash.wrap(hash)).toCanonicalised().encodeToDER();
            byte[] signature = Arrays.copyOf(der, der.length + 1);
            signature[der.length] = PracticeSwapTx.SIGHASH_ALL;
            input.witness = new ArrayList<>(List.of(signature, key.getPubKey()));
        }
        JsonObject json = new JsonObject();
        json.addProperty("hex", tx.toHex());
        json.addProperty("complete", errors.size() == 0);
        if (errors.size() > 0) json.add("errors", errors);
        return json;
    }

    private String sendToAddress(Wallet wallet, String address, long satoshis) {
        JsonObject outputs = new JsonObject();
        outputs.add(address, amount(satoshis));
        String unfunded = createRaw(new JsonArray(), outputs);
        JsonObject funded = fund(wallet, unfunded, new JsonObject());
        JsonObject signed = sign(wallet, funded.get("hex").getAsString());
        if (!signed.get("complete").getAsBoolean()) throw new RpcError(RPC_WALLET_ERROR, "Signing transaction failed");
        return chain.accept(signed.get("hex").getAsString(), false);
    }

    // the wallet's transactions, oldest first: those that pay or spend its addresses
    private List<String> walletTxids(Wallet wallet) {
        List<String> txids = new ArrayList<>();
        for (String txid : chain.getTxids()) {
            PracticeSwapTx tx = PracticeSwapTx.parse(chain.getTx(txid).hex);
            boolean mine = spendsFromWallet(wallet, tx);
            for (PracticeSwapTx.Output output : tx.outputs) mine |= wallet.owns(output.script);
            if (mine) txids.add(txid);
        }
        return txids;
    }

    // a wallet transaction as listtransactions and gettransaction show it
    private JsonObject walletTxJson(Wallet wallet, String txid) {
        PracticeSwapChain.TxRecord record = chain.getTx(txid);
        PracticeSwapTx tx = PracticeSwapTx.parse(record.hex);
        boolean sends = spendsFromWallet(wallet, tx);
        long toWallet = 0;
        long toOthers = 0;
        String address = null;
        for (PracticeSwapTx.Output output : tx.outputs) {
            if (wallet.owns(output.script)) {
                toWallet += output.value;
                if (address == null && !sends) address = chain.toAddress(output.script);
            } else {
                toOthers += output.value;
                if (address == null && sends) address = chain.toAddress(output.script);
            }
        }
        JsonObject json = new JsonObject();
        json.addProperty("txid", txid);
        if (address != null) json.addProperty("address", address);
        json.addProperty("category", sends ? "send" : "receive");
        if (sends) {
            long in = 0;
            for (PracticeSwapTx.Input input : tx.inputs) if (!input.isCoinbase()) in += spentValue(input);
            json.add("amount", amount(-toOthers));
            json.add("fee", amount(-(in - toWallet - toOthers)));
        } else {
            json.add("amount", amount(toWallet));
        }
        json.addProperty("confirmations", chain.confirmations(record.height));
        if (record.height >= 0) {
            json.addProperty("blockheight", record.height);
            json.addProperty("blockhash", PracticeSwapChain.blockHash(chain.coin, record.height));
        }
        json.addProperty("time", record.time);
        json.addProperty("timereceived", record.time);
        return json;
    }

    private JsonObject getTransaction(Wallet wallet, String txid) {
        if (chain.getTx(txid) == null || !walletTxids(wallet).contains(txid.toLowerCase())) {
            throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid or non-wallet transaction id");
        }
        JsonObject json = walletTxJson(wallet, txid.toLowerCase());
        json.addProperty("hex", chain.getTx(txid).hex);
        return json;
    }

    private JsonArray listTransactions(Wallet wallet, int count, int skip) {
        List<String> txids = walletTxids(wallet);
        int end = Math.max(0, txids.size() - skip);
        int start = Math.max(0, end - count);
        JsonArray list = new JsonArray();
        for (String txid : txids.subList(start, end)) list.add(walletTxJson(wallet, txid));
        return list;
    }

    private JsonArray importDescriptors(Wallet wallet, JsonArray requests) {
        JsonArray results = new JsonArray();
        for (JsonElement element : requests) {
            String descriptor = element.getAsJsonObject().get("desc").getAsString();
            String bare = descriptor.contains("#") ? descriptor.substring(0, descriptor.indexOf('#')) : descriptor;
            JsonObject result = new JsonObject();
            if (bare.startsWith("addr(") && bare.endsWith(")") && chain.toScript(bare.substring(5, bare.length() - 1)) != null) {
                watch(wallet, bare.substring(5, bare.length() - 1));
                result.addProperty("success", true);
            } else {
                result.addProperty("success", false);
                result.add("error", error(RPC_INVALID_PARAMETER, "Practice nodes only watch addr() descriptors of their own chain"));
            }
            results.add(result);
        }
        return results;
    }

    private JsonElement watch(Wallet wallet, String address) {
        byte[] script = chain.toScript(address);
        if (script == null) throw new RpcError(RPC_INVALID_ADDRESS_OR_KEY, "Invalid address");
        wallet.watched.add(HexFormat.of().formatHex(script));
        save();
        return JsonNull.INSTANCE;
    }

    private JsonElement backup(Wallet wallet, String destination) {
        try {
            Files.writeString(new File(destination).toPath(), new Gson().toJson(walletJson(wallet)), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RpcError(RPC_WALLET_ERROR, "Error: Wallet backup failed! " + e.getMessage());
        }
        return JsonNull.INSTANCE;
    }

    // ------------------------------------- amounts -------------------------------------

    static JsonPrimitive amount(long satoshis) {
        return new JsonPrimitive(BigDecimal.valueOf(satoshis, 8));
    }

    static long toSatoshis(JsonElement amount) {
        return amount.getAsBigDecimal().movePointRight(8).longValueExact();
    }

    // ------------------------------------- saving -------------------------------------

    private static JsonObject walletJson(Wallet wallet) {
        JsonObject json = new JsonObject();
        json.addProperty("name", wallet.name);
        json.addProperty("privateKeys", wallet.privateKeys);
        JsonArray keys = new JsonArray();
        for (ECKey key : wallet.keys.values()) keys.add(HexFormat.of().formatHex(key.getPrivKeyBytes()));
        json.add("keys", keys);
        JsonArray watched = new JsonArray();
        wallet.watched.forEach(watched::add);
        json.add("watched", watched);
        return json;
    }

    private void save() {
        JsonArray list = new JsonArray();
        for (Wallet wallet : wallets.values()) list.add(walletJson(wallet));
        try {
            Files.createDirectories(stateFile.getParentFile().toPath());
            File temp = new File(stateFile.getPath() + ".tmp");
            Files.writeString(temp.toPath(), new Gson().toJson(list), StandardCharsets.UTF_8);
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Could not save the practice {} wallets: {}", chain.coin.getDisplayName(), e.getMessage());
        }
    }

    private void load() {
        if (!stateFile.isFile()) return;
        try {
            for (JsonElement element : JsonParser.parseString(Files.readString(stateFile.toPath(), StandardCharsets.UTF_8)).getAsJsonArray()) {
                JsonObject json = element.getAsJsonObject();
                Wallet wallet = new Wallet(json.get("name").getAsString(), json.get("privateKeys").getAsBoolean());
                for (JsonElement key : json.getAsJsonArray("keys")) {
                    ECKey ecKey = ECKey.fromPrivate(HexFormat.of().parseHex(key.getAsString()));
                    wallet.keys.put(HexFormat.of().formatHex(PracticeSwapChain.keyHashScript(ecKey.getPubKey())), ecKey);
                }
                for (JsonElement script : json.getAsJsonArray("watched")) wallet.watched.add(script.getAsString());
                wallets.put(wallet.name, wallet);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the practice {} wallets: {}", chain.coin.getDisplayName(), e.getMessage());
        }
    }

    SwapCoin getCoin() {
        return chain.coin;
    }
}
