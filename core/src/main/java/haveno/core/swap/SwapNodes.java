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

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The nodes of the swap coins, one per coin, whether or not the user has set one up.
 */
public class SwapNodes {

    private final Map<SwapCoin, SwapNodeService> nodes = new EnumMap<>(SwapCoin.class);

    public SwapNodes(List<SwapNodeService> services) {
        for (SwapNodeService service : services) nodes.put(service.getCoin(), service);
    }

    public SwapNodeService get(SwapCoin coin) {
        return nodes.get(coin);
    }

    /**
     * The nodes the user has set up, in coin order.
     */
    public List<SwapNodeService> getConfigured() {
        List<SwapNodeService> configured = new ArrayList<>();
        for (SwapNodeService service : nodes.values()) {
            if (service.isConfigured()) configured.add(service);
        }
        return Collections.unmodifiableList(configured);
    }

    public void start() {
        start(false);
    }

    /**
     * ExchangeZ: starts checking the nodes; with holdNodes, the nodes the app runs wait for
     * releaseNodes(), so they don't sync alongside the BitcoinZ node's sync.
     */
    public void start(boolean holdNodes) {
        for (SwapNodeService service : nodes.values()) service.start(holdNodes);
    }

    public void releaseNodes() {
        for (SwapNodeService service : nodes.values()) service.releaseNode();
    }

    public void requestNodeStops() {
        for (SwapNodeService service : nodes.values()) service.requestNodeStop();
    }

    public void shutDown() {
        for (SwapNodeService service : nodes.values()) service.shutDown();
    }
}
