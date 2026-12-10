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

import java.math.BigInteger;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * One entry in the wallet's transaction history, from listtransactions.
 *
 * A transaction can appear more than once, e.g. once for what it sent and once for its change.
 */
@Value
public class BtczWalletTx {
    String txid;
    String category; // "send", "receive", "generate", "immature" or "orphan"
    @Nullable
    String address;
    BigInteger amount; // atomic units; negative for sends
    @Nullable
    BigInteger fee; // atomic units; negative, and only reported for sends
    long confirmations;
    long time; // seconds since epoch

    public boolean isIncoming() {
        return amount.signum() > 0;
    }
}
