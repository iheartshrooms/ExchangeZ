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
 * An unspent transparent output tracked by the node's wallet, from listunspent.
 */
@Value
public class BtczUnspentOutput {
    String txid;
    int vout;
    @Nullable
    String address;
    String scriptPubKey;
    @Nullable
    String redeemScript;
    BigInteger amount; // atomic units
    long confirmations;
    boolean spendable;
    boolean coinbase; // a mining reward, which on mainnet can only be spent to a shielded address

    public BtczOutpoint toOutpoint() {
        return new BtczOutpoint(txid, vout);
    }

    public BtczPrevOutput toPrevOutput() {
        return new BtczPrevOutput(txid, vout, scriptPubKey, redeemScript, amount);
    }
}
