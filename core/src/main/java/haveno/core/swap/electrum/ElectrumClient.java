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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import haveno.common.app.Version;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: one connection to an Electrum server (protocol 1.4), through Tor when a proxy is given.
 *
 * Nothing a server says is trusted on its own: block headers are checked by {@link ElectrumHeaderChain}
 * and transactions by their Merkle proof against those headers. So TLS here only hides the traffic
 * from the network on the way, and a server's self-signed certificate (common for Electrum servers)
 * is accepted.
 */
@Slf4j
public class ElectrumClient implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "1.4";
    private static final int CONNECT_TIMEOUT_MS = 60_000; // a Tor circuit to a new server can take a while
    private static final long CALL_TIMEOUT_SECONDS = 60;

    @Getter
    private final ElectrumServer server;
    private final Socket socket;
    private final OutputStream out;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    @Nullable
    private volatile BiConsumer<String, JsonArray> notificationListener;
    private volatile boolean closed;
    @Getter
    private String serverSoftware = "";

    private ElectrumClient(ElectrumServer server, Socket socket) throws IOException {
        this.server = server;
        this.socket = socket;
        this.out = socket.getOutputStream();
        Thread reader = new Thread(this::readLoop, "Electrum-" + server.getHost());
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * Connects and agrees on the protocol version.
     *
     * @param proxy Tor's SOCKS proxy, or null to connect directly (tests and a server on this computer only)
     */
    public static ElectrumClient connect(ElectrumServer server, @Nullable InetSocketAddress proxy) throws ElectrumException {
        if (server.isOnion() && proxy == null) throw new ElectrumException(server + " can only be reached through Tor");
        Socket socket = null;
        try {
            socket = proxy == null ? new Socket() : new Socket(new Proxy(Proxy.Type.SOCKS, proxy));
            // unresolved, so Tor looks up the name (and reaches .onion addresses) instead of this computer
            InetSocketAddress target = proxy == null ? new InetSocketAddress(server.getHost(), server.getPort())
                    : InetSocketAddress.createUnresolved(server.getHost(), server.getPort());
            socket.connect(target, CONNECT_TIMEOUT_MS);
            if (server.isTls()) {
                SSLSocket tlsSocket = (SSLSocket) acceptAnyCertificate().getSocketFactory().createSocket(socket, server.getHost(), server.getPort(), true);
                tlsSocket.startHandshake();
                socket = tlsSocket;
            }
            ElectrumClient client = new ElectrumClient(server, socket);
            JsonArray versions = client.call("server.version", "ExchangeZ " + Version.VERSION, PROTOCOL_VERSION).getAsJsonArray();
            client.serverSoftware = versions.get(0).getAsString();
            return client;
        } catch (ElectrumException e) {
            closeQuietly(socket);
            throw e;
        } catch (Exception e) {
            closeQuietly(socket);
            throw new ElectrumException("Couldn't connect to " + server + ": " + e.getMessage(), e);
        }
    }

    /**
     * Receives the server's notifications (method and parameters), e.g. of a new block or of
     * activity on a subscribed address. Called on the connection's own thread.
     */
    public void setNotificationListener(@Nullable BiConsumer<String, JsonArray> listener) {
        this.notificationListener = listener;
    }

    /**
     * Calls a method and waits for its result.
     */
    public JsonElement call(String method, Object... params) throws ElectrumException {
        if (closed) throw new ElectrumException("The connection to " + server + " is closed");
        int id = nextId.getAndIncrement();
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0");
        request.addProperty("id", id);
        request.addProperty("method", method);
        request.add("params", new Gson().toJsonTree(params));
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        pending.put(id, answer);
        try {
            synchronized (out) {
                out.write((request + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            JsonObject response = answer.get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            JsonElement error = response.get("error");
            if (error != null && !error.isJsonNull()) {
                String message = error.isJsonObject() && error.getAsJsonObject().has("message") ? error.getAsJsonObject().get("message").getAsString() : error.toString();
                throw new ElectrumException(server + " refused " + method + ": " + message);
            }
            JsonElement result = response.get("result");
            if (result == null) throw new ElectrumException(server + " gave no result for " + method);
            return result;
        } catch (TimeoutException e) {
            throw new ElectrumException(server + " didn't answer " + method + " in time");
        } catch (ExecutionException | IOException e) {
            close();
            throw new ElectrumException("The connection to " + server + " broke: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ElectrumException("Interrupted while asking " + server, e);
        } finally {
            pending.remove(id);
        }
    }

    /**
     * Calls one method several times, sending every request before waiting for the answers, so
     * a server that slows each request down answers them side by side instead of one by one.
     * Answers come in the order of {@code paramsList}.
     */
    public List<JsonElement> callAll(String method, List<Object[]> paramsList) throws ElectrumException {
        if (paramsList.isEmpty()) return List.of();
        if (closed) throw new ElectrumException("The connection to " + server + " is closed");
        List<Integer> ids = new ArrayList<>();
        List<CompletableFuture<JsonObject>> answers = new ArrayList<>();
        try {
            StringBuilder requests = new StringBuilder();
            for (Object[] params : paramsList) {
                int id = nextId.getAndIncrement();
                JsonObject request = new JsonObject();
                request.addProperty("jsonrpc", "2.0");
                request.addProperty("id", id);
                request.addProperty("method", method);
                request.add("params", new Gson().toJsonTree(params));
                CompletableFuture<JsonObject> answer = new CompletableFuture<>();
                pending.put(id, answer);
                ids.add(id);
                answers.add(answer);
                requests.append(request).append('\n');
            }
            synchronized (out) {
                out.write(requests.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            // a busy server may take about a second for each request past its allowance
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(CALL_TIMEOUT_SECONDS + paramsList.size());
            List<JsonElement> results = new ArrayList<>();
            for (CompletableFuture<JsonObject> answer : answers) {
                JsonObject response = answer.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                JsonElement error = response.get("error");
                if (error != null && !error.isJsonNull()) {
                    String message = error.isJsonObject() && error.getAsJsonObject().has("message") ? error.getAsJsonObject().get("message").getAsString() : error.toString();
                    throw new ElectrumException(server + " refused " + method + ": " + message);
                }
                JsonElement result = response.get("result");
                if (result == null) throw new ElectrumException(server + " gave no result for " + method);
                results.add(result);
            }
            return results;
        } catch (TimeoutException e) {
            throw new ElectrumException(server + " didn't answer " + method + " in time");
        } catch (ExecutionException | IOException e) {
            close();
            throw new ElectrumException("The connection to " + server + " broke: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ElectrumException("Interrupted while asking " + server, e);
        } finally {
            ids.forEach(pending::remove);
        }
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        closeQuietly(socket);
        IOException closedError = new IOException("connection closed");
        pending.values().forEach(answer -> answer.completeExceptionally(closedError));
    }

    private void readLoop() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (!closed && (line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonObject message;
                try {
                    message = JsonParser.parseString(line).getAsJsonObject();
                } catch (Exception e) {
                    log.warn("Electrum server {} sent something that isn't JSON, closing", server);
                    break;
                }
                JsonElement id = message.get("id");
                if (id != null && !id.isJsonNull()) {
                    CompletableFuture<JsonObject> answer = id.getAsJsonPrimitive().isNumber() ? pending.get(id.getAsInt()) : null;
                    if (answer != null) answer.complete(message);
                } else if (message.has("method")) {
                    BiConsumer<String, JsonArray> listener = notificationListener;
                    JsonElement params = message.get("params");
                    if (listener != null) {
                        try {
                            listener.accept(message.get("method").getAsString(), params != null && params.isJsonArray() ? params.getAsJsonArray() : new JsonArray());
                        } catch (Exception e) {
                            log.warn("Error handling a notification from {}: {}", server, e.getMessage());
                        }
                    }
                }
            }
        } catch (IOException e) {
            if (!closed) log.info("Lost the connection to Electrum server {}: {}", server, e.getMessage());
        } finally {
            close();
        }
    }

    private static SSLContext acceptAnyCertificate() throws Exception {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{trustAll}, new SecureRandom());
        return context;
    }

    private static void closeQuietly(@Nullable Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
