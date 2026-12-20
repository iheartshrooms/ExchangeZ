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

package haveno.core.btcz;

import javax.annotation.Nullable;

/**
 * ExchangeZ: holds the BitcoinZ node the app runs for the user, or nothing if the user runs
 * their own, so it can be injected either way.
 */
public class BtczManagedNodeHolder {

    @Nullable
    private final BtczManagedNode node;

    public BtczManagedNodeHolder(@Nullable BtczManagedNode node) {
        this.node = node;
    }

    @Nullable
    public BtczManagedNode get() {
        return node;
    }
}
