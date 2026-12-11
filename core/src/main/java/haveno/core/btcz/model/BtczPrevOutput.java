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
 * Details of an output being spent, which the node needs to sign an input that spends it.
 *
 * The amount is required because BitcoinZ signatures commit to the value of the output being spent.
 * The redeem script is required to spend from a multisig (P2SH) address.
 */
@Value
public class BtczPrevOutput {
    String txid;
    int vout;
    String scriptPubKey;
    @Nullable
    String redeemScript;
    BigInteger amount; // atomic units
}
