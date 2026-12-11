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

package haveno.core.btcz.model;

import javax.annotation.Nullable;
import lombok.Value;

/**
 * The app's view of its BitcoinZ node at one moment, from BtczConnectionService.
 */
@Value
public class BtczNodeStatus {

    public enum State {
        NOT_CONFIGURED, // no RPC password set, so the app does not use a BitcoinZ node
        CONNECTING,     // not checked yet
        STARTING,       // the node answered but is still loading
        SYNCING,        // connected, still downloading blocks
        SYNCED,         // connected and up to date
        WRONG_NETWORK,  // the node is on a different network than the btczNetwork setting
        OFFLINE,        // the node could not be reached
        ERROR           // the node refused the request, e.g. a wrong RPC password
    }

    public static final BtczNodeStatus NOT_CONFIGURED = new BtczNodeStatus(State.NOT_CONFIGURED, null, null);
    public static final BtczNodeStatus CONNECTING = new BtczNodeStatus(State.CONNECTING, null, null);

    State state;
    @Nullable
    BtczChainInfo chainInfo; // set when SYNCING or SYNCED
    @Nullable
    String message; // the problem, when WRONG_NETWORK, OFFLINE or ERROR

    public boolean isUsable() {
        return state == State.SYNCED;
    }
}
