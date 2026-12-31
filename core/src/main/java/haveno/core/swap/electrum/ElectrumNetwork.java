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
import java.util.Collections;
import java.util.List;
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
    private final List<ElectrumClient> clients = new ArrayList<>();
    private final List<ElectrumServer> refused = new ArrayList<>();
    @Nullable
    private volatile ElectrumServer lastAnswered;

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
     * Connects to servers until there are {@link #CONNECTIONS} (or none are left to try), then
     * brings the checked headers up to date from all of them.
     *
     * @throws ElectrumException if no server can be reached, or none has a chain that passes the checks
     */
    public synchronized void refresh() throws ElectrumException {
        clients.removeIf(ElectrumClient::isClosed);
        List<ElectrumServer> candidates = new ArrayList<>(servers);
        Collections.shuffle(candidates);
        for (ElectrumServer server : candidates) {
            if (clients.size() >= CONNECTIONS) break;
            if (refused.contains(server) || clients.stream().anyMatch(client -> client.getServer().equals(server))) continue;
            try {
                clients.add(ElectrumClient.connect(server, proxy.get()));
            } catch (ElectrumException e) {
                log.info("{}", e.getMessage());
            }
        }
        if (clients.isEmpty()) throw new ElectrumException("Couldn't reach any " + params.getCoin().getDisplayName() + " server");
        List<ElectrumServer> failed = headerChain.sync(new ArrayList<>(clients));
        for (ElectrumServer server : failed) {
            refused.add(server);
            clients.removeIf(client -> {
                if (!client.getServer().equals(server)) return false;
                client.close();
                return true;
            });
        }
        if (headerChain.getTipHeight() < 0) throw new ElectrumException("No " + params.getCoin().getDisplayName() + " server has a chain that passes the checks");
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

    public synchronized void close() {
        clients.forEach(ElectrumClient::close);
        clients.clear();
    }
}
