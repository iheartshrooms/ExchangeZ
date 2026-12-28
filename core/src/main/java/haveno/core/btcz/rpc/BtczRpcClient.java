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

package haveno.core.btcz.rpc;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;

/**
 * Minimal JSON-RPC 1.0 client for a bitcoinzd node.
 *
 * Calls block until the node answers, so they must not run on the UI thread.
 * The client is thread-safe.
 */
@Slf4j
public class BtczRpcClient {

    private static final Gson GSON = new Gson();

    private final BtczRpcConfig config;
    private final HttpClient httpClient;
    private final URI uri;
    private final String authHeader;
    private final AtomicLong requestId = new AtomicLong();

    public BtczRpcClient(BtczRpcConfig config) {
        this.config = config;
        this.uri = URI.create(config.getUrl());
        String credentials = config.getUsername() + ":" + config.getPassword();
        this.authHeader = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));

        // connect directly, without the system proxy, since the node is expected to be local
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(config.getConnectTimeout())
                .proxy(HttpClient.Builder.NO_PROXY)
                .build();
        if (!config.isLocal()) {
            log.warn("{} node {} is not on this machine; RPC credentials and wallet data are sent over plain HTTP", config.getNodeName(), config.getUrl());
        }
    }

    public BtczRpcConfig getConfig() {
        return config;
    }

    /**
     * Calls an RPC method and returns its result, which is JsonNull if the method returns nothing.
     *
     * @param method the RPC method name, e.g. "getblockchaininfo"
     * @param params positional parameters; Strings, Numbers, Booleans, JsonElements, or null
     * @throws BtczRpcException if the node cannot be reached or returns an error
     */
    public JsonElement call(String method, Object... params) {
        long id = requestId.incrementAndGet();
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "1.0");
        request.addProperty("id", id);
        request.addProperty("method", method);
        request.add("params", toJsonArray(params));

        HttpRequest httpRequest = HttpRequest.newBuilder(uri)
                .timeout(config.getRequestTimeout())
                .header("Authorization", authHeader)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // some connection errors, such as a refused connection, have no message
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new BtczRpcException("Could not reach " + config.getNodeName() + " node at " + config.getUrl() + " for '" + method + "': " + reason, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BtczRpcException("Interrupted while calling " + config.getNodeName() + " node method '" + method + "'", e);
        }
        return parseResponse(config.getNodeName(), method, id, response.statusCode(), response.body());
    }

    static JsonElement parseResponse(String nodeName, String method, long id, int status, String body) {
        if (status == 401 || status == 403) {
            throw new BtczRpcException(nodeName + " node rejected the RPC username or password (HTTP " + status + ")", null, status);
        }

        // the node returns errors as JSON with HTTP 404 or 500, so parse the body before checking the status
        JsonObject json;
        try {
            JsonElement parsed = body == null || body.isBlank() ? null : JsonParser.parseString(body);
            json = parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            json = null;
        }
        if (json == null) {
            throw new BtczRpcException(nodeName + " node returned an unreadable response to '" + method + "' (HTTP " + status + ")", null, status);
        }

        JsonElement error = json.get("error");
        if (error != null && !error.isJsonNull()) {
            Integer code = null;
            String message = error.toString();
            if (error.isJsonObject()) {
                JsonObject errorObj = error.getAsJsonObject();
                if (errorObj.has("code") && errorObj.get("code").isJsonPrimitive()) code = errorObj.get("code").getAsInt();
                if (errorObj.has("message") && errorObj.get("message").isJsonPrimitive()) message = errorObj.get("message").getAsString();
            }
            throw new BtczRpcException(nodeName + " node error for '" + method + "': " + message + (code == null ? "" : " (code " + code + ")"), code, status, message);
        }
        if (status != 200) {
            throw new BtczRpcException(nodeName + " node returned HTTP " + status + " for '" + method + "'", null, status);
        }
        JsonElement responseId = json.get("id");
        if (responseId == null || !responseId.isJsonPrimitive() || responseId.getAsLong() != id) {
            throw new BtczRpcException(nodeName + " node response to '" + method + "' has the wrong id", null, status);
        }
        JsonElement result = json.get("result");
        return result == null ? JsonNull.INSTANCE : result;
    }

    private static JsonArray toJsonArray(Object... params) {
        JsonArray array = new JsonArray();
        if (params == null) return array;
        for (Object param : params) {
            if (param == null) array.add(JsonNull.INSTANCE);
            else if (param instanceof JsonElement) array.add((JsonElement) param);
            else array.add(GSON.toJsonTree(param));
        }
        return array;
    }
}
