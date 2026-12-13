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
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * A trader's signed deposit into a trade's 2-of-3 escrow, which the arbitrator broadcasts
 * together with the other trader's deposit.
 *
 * It spends the outputs the trader reserved for the trade, pays the escrow amount to the
 * escrow address and the trade fee to the arbitrator and the float fund, and returns the rest
 * to the trader.
 */
@Value
public class BtczDepositTx {
    String txid;
    String hex;
    List<BtczOutpoint> inputs;
    BigInteger inputAmount; // atomic units
    String escrowAddress;
    BigInteger escrowAmount; // atomic units
    Map<String, BigInteger> tradeFeeOutputs; // address to atomic units
    @Nullable
    String changeAddress; // null if the change was too small to send
    BigInteger changeAmount; // atomic units
    BigInteger fee; // network fee, atomic units
}
