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

package haveno.core.btcz.wallet;

import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * A wallet that can reserve funds with a reserve transaction: the BitcoinZ wallet, or the app
 * wallet on a swap coin's node, where a swap trader's security deposit can be. Amounts are in
 * the coin's smallest units.
 */
public interface ReserveWallet {

    /**
     * The coin's code: BTCZ, BTC or LTC.
     */
    String getCoinCode();

    /**
     * Whether the node can be used now.
     */
    boolean isUsable();

    /**
     * Builds and signs a reserve transaction, without broadcasting it, and locks the outputs it spends.
     *
     * @param reserveAmount the least amount that must come back to the return address
     * @param penaltyOutputs addresses and amounts paid if the penalty is applied
     * @param returnAddress this wallet's own address that receives the reserved funds back
     */
    BtczReserveTx createReserveTransaction(BigInteger reserveAmount, Map<String, BigInteger> penaltyOutputs, String returnAddress);

    void lockOutputs(Collection<BtczOutpoint> outputs);

    void unlockOutputs(Collection<BtczOutpoint> outputs);

    List<BtczOutpoint> listLockedOutputs();

    /**
     * Which of the given outputs are spent, counting spends waiting in the mempool, or do not exist.
     */
    List<BtczOutpoint> getSpentOutputs(Collection<BtczOutpoint> outputs);
}
