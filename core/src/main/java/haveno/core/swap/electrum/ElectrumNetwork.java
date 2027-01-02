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
import java.io.File;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: a coin's public Electrum servers: connections to a few of them (through Tor), the
 * block headers checked from all of them, and calls that move on to another server when one
 * stops answering.
 */
@Slf4j
public class ElectrumNetwork {

    // enough servers that one lying or falling behind doesn't decide what the wallet sees
    static final int CONNECTIONS = 3;

    @Getter
    private final ElectrumChainParams params;
    @Getter
    private final ElectrumHeaderChain headerChain;
    private final List<ElectrumServer> servers;
    private final Supplier<InetSocketAddress> proxy;
    private volatile boolean torOnly; // never connect without Tor (on the real networks), waiting for it instead
    private final List<ElectrumClient> clients = new ArrayList<>();
    private final List<ElectrumServer> refused = new ArrayList<>();
    @Nullable
    private volatile ElectrumServer lastAnswered;
    // address subscriptions on the first connection, and on a second to compare with (see getSecondStatuses)
    private final Subscription primary = new Subscription();
    private final Subscription second = new Subscription();

    // address subscriptions on one connection: each address's latest status from it (missing: no history yet)
    private static final class Subscription {
        @Nullable
        private ElectrumClient client;
        private final Map<String, String> statuses = new ConcurrentHashMap<>();
        private final Set<String> subscribed = ConcurrentHashMap.newKeySet();
    }

    /**
     * @param servers the servers to choose from, in a random order each time
     * @param proxy Tor's SOCKS proxy when it's needed (null only in tests and for a server on this computer)
     * @param headersFile where checked headers are kept between runs, or null
     */
    public ElectrumNetwork(ElectrumChainParams params, List<ElectrumServer> servers, Supplier<InetSocketAddress> proxy, @Nullable File headersFile) {
        this.params = params;
        this.servers = new ArrayList<>(servers);
        this.proxy = proxy;
        this.headerChain = new ElectrumHeaderChain(params, headersFile);
    }

    /**
     * Makes every connection go through Tor: until Tor's proxy is there, nothing is connected
     * (so the servers never see this computer's address).
     */
    public void setTorOnly(boolean torOnly) {
        this.torOnly = torOnly;
    }

    /**
     * Connects to servers until there are {@link #CONNECTIONS} (or none are left to try), then
     * brings the checked headers up to date from all of them.
     *
     * @throws ElectrumException if no server can be reached, or none has a chain that passes the checks
     */
    public synchronized void refresh() throws ElectrumException {
        clients.removeIf(ElectrumClient::isClosed);
        InetSocketAddress tor = proxy.get();
        if (torOnly && tor == null) throw new ElectrumException("Waiting for Tor to start");
        List<ElectrumServer> candidates = new ArrayList<>(servers);
        Collections.shuffle(candidates);
        for (ElectrumServer server : candidates) {
            if (clients.size() >= CONNECTIONS) break;
            if (refused.contains(server) || clients.stream().anyMatch(client -> client.getServer().equals(server))) continue;
            try {
                clients.add(ElectrumClient.connect(server, tor));
            } catch (ElectrumException e) {
                log.info("{}", e.getMessage());
            }
        }
        if (clients.isEmpty()) throw new ElectrumException("Couldn't reach any " + params.getDisplayName() + " server");
        List<ElectrumServer> failed = headerChain.sync(new ArrayList<>(clients));
        for (ElectrumServer server : failed) {
            refused.add(server);
            clients.removeIf(client -> {
                if (!client.getServer().equals(server)) return false;
                client.close();
                return true;
            });
        }
        if (headerChain.getTipHeight() < 0) throw new ElectrumException("No " + params.getDisplayName() + " server has a chain that passes the checks");
    }

    /**
     * Calls a method on the first server that answers, after a refresh if none is connected.
     */
    public JsonElement call(String method, Object... params) throws ElectrumException {
        ElectrumException last = null;
        for (ElectrumClient client : getClients()) {
            try {
                JsonElement result = client.call(method, params);
                lastAnswered = client.getServer();
                return result;
            } catch (ElectrumException e) {
                if (!client.isClosed()) throw e; // the server answered with an error: asking another one won't help
                last = e;
            }
        }
        refresh();
        if (getClients().isEmpty()) throw last != null ? last : new ElectrumException("No server connected");
        ElectrumClient client = getClients().get(0);
        JsonElement result = client.call(method, params);
        lastAnswered = client.getServer();
        return result;
    }

    /**
     * Calls one method several times on one server, all requests sent together (see
     * {@link ElectrumClient#callAll}), trying another server if the connection breaks.
     */
    public List<JsonElement> callAll(String method, List<Object[]> paramsList) throws ElectrumException {
        if (paramsList.isEmpty()) return List.of();
        ElectrumException last = null;
        for (ElectrumClient client : getClients()) {
            try {
                List<JsonElement> results = client.callAll(method, paramsList);
                lastAnswered = client.getServer();
                return results;
            } catch (ElectrumException e) {
                if (!client.isClosed()) throw e;
                last = e;
            }
        }
        refresh();
        if (getClients().isEmpty()) throw last != null ? last : new ElectrumException("No server connected");
        ElectrumClient client = getClients().get(0);
        List<JsonElement> results = client.callAll(method, paramsList);
        lastAnswered = client.getServer();
        return results;
    }

    /**
     * Stops using the server that answered the last call, as its answer was caught lying (for
     * example, a transaction that isn't the one asked for). Another server takes its place.
     */
    public synchronized void distrustLastAnswered() {
        ElectrumServer server = lastAnswered;
        if (server == null) return;
        log.warn("Not using Electrum server {} any more: it sent an answer that fails the checks", server);
        refused.add(server);
        clients.removeIf(client -> {
            if (!client.getServer().equals(server)) return false;
            client.close();
            return true;
        });
    }

    /**
     * The status of each address's history (a hash the server changes whenever the history
     * changes; missing if it has none). The first time on a connection this subscribes to the
     * address, so the server then tells of changes by itself and later calls don't ask it again.
     */
    public Map<String, String> getStatuses(Collection<String> scripthashes) throws ElectrumException {
        return getStatuses(primary, 0, scripthashes);
    }

    /**
     * The same from a second server, to compare with the first: a server can leave a transaction
     * out of an address's history (and its status), but not all of them in the same way. Null if
     * only one server is connected.
     */
    @Nullable
    public Map<String, String> getSecondStatuses(Collection<String> scripthashes) throws ElectrumException {
        if (getSecondClient() == null) return null;
        return getStatuses(second, 1, scripthashes);
    }

    /**
     * The server {@link #getSecondStatuses} asks, or null if only one is connected.
     */
    @Nullable
    public ElectrumClient getSecondClient() {
        List<ElectrumClient> connected = getClients();
        return connected.size() < 2 ? null : connected.get(1);
    }

    /**
     * Notes that a server just answered, so {@link #distrustLastAnswered} stops using it if the
     * answer fails a check.
     */
    public void noteAnswered(ElectrumClient client) {
        lastAnswered = client.getServer();
    }

    private Map<String, String> getStatuses(Subscription subscription, int index, Collection<String> scripthashes) throws ElectrumException {
        ElectrumClient client;
        List<String> toSubscribe = new ArrayList<>();
        synchronized (this) {
            List<ElectrumClient> connected = getClients();
            if (connected.size() <= index) throw new ElectrumException("No server connected");
            client = connected.get(index);
            if (client != subscription.client) { // a new connection: subscribe to every address again
                subscription.subscribed.clear();
                subscription.statuses.clear();
                subscription.client = client;
                client.setNotificationListener((method, params) -> {
                    if (!"blockchain.scripthash.subscribe".equals(method) || params.size() < 2) return;
                    if (params.get(1).isJsonNull()) subscription.statuses.remove(params.get(0).getAsString());
                    else subscription.statuses.put(params.get(0).getAsString(), params.get(1).getAsString());
                });
            }
            for (String scripthash : scripthashes) if (!subscription.subscribed.contains(scripthash)) toSubscribe.add(scripthash);
        }
        List<Object[]> params = new ArrayList<>();
        for (String scripthash : toSubscribe) params.add(new Object[]{scripthash});
        List<JsonElement> answers = client.callAll("blockchain.scripthash.subscribe", params);
        synchronized (this) {
            lastAnswered = client.getServer();
            for (int i = 0; i < toSubscribe.size(); i++) {
                if (answers.get(i).isJsonNull()) subscription.statuses.remove(toSubscribe.get(i));
                else subscription.statuses.put(toSubscribe.get(i), answers.get(i).getAsString());
                subscription.subscribed.add(toSubscribe.get(i));
            }
            Map<String, String> result = new HashMap<>();
            for (String scripthash : scripthashes) {
                String status = subscription.statuses.get(scripthash);
                if (status != null) result.put(scripthash, status);
            }
            return result;
        }
    }

    public synchronized List<ElectrumClient> getClients() {
        clients.removeIf(ElectrumClient::isClosed);
        return new ArrayList<>(clients);
    }

    /**
     * A transaction's confirmations, checked by its Merkle proof against the checked headers.
     */
    public int getConfirmations(String txid, int height) throws ElectrumException {
        List<ElectrumClient> connected = getClients();
        if (connected.isEmpty()) throw new ElectrumException("No server connected");
        return headerChain.getConfirmations(connected.get(0), txid, height);
    }

    /**
     * Fetches the headers of these blocks older than the checkpoint (see
     * {@link ElectrumHeaderChain#fetchOldHeaders}).
     */
    public void fetchOldHeaders(Collection<Integer> heights) throws ElectrumException {
        List<ElectrumClient> connected = getClients();
        if (connected.isEmpty()) throw new ElectrumException("No server connected");
        lastAnswered = connected.get(0).getServer();
        headerChain.fetchOldHeaders(connected.get(0), heights);
    }

    public synchronized void close() {
        clients.forEach(ElectrumClient::close);
        clients.clear();
    }
}
