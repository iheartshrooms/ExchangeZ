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

import java.util.List;
import lombok.Value;

/**
 * The result of signing a raw transaction, from signrawtransaction.
 *
 * A multisig spend is complete only once enough parties have signed. Until then,
 * the partly signed hex is passed to the next signer.
 */
@Value
public class BtczSignResult {
    String hex;
    boolean complete;
    List<String> errors;
}
