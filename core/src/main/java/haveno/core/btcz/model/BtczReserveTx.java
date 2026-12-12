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
import lombok.Value;

/**
 * A signed but unbroadcast transaction that proves an offer maker or taker holds the funds
 * they are offering to trade (the BitcoinZ counterpart of Haveno's Monero reserve tx).
 *
 * It spends the reserved outputs, pays the penalty outputs, and returns everything else to
 * the trader's own return address. As long as its inputs stay unspent, the arbitrator can
 * broadcast it to apply the penalty; once the trader spends them in a trade or cancels the
 * offer, it can no longer be mined.
 */
@Value
public class BtczReserveTx {
    String txid;
    String hex;
    List<BtczOutpoint> inputs;
    BigInteger inputAmount; // atomic units
    Map<String, BigInteger> penaltyOutputs; // address to atomic units
    String returnAddress;
    BigInteger returnAmount; // atomic units
    BigInteger fee; // atomic units
}
