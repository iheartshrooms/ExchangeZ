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

package haveno.core.util.validation;

import com.google.inject.Inject;
import haveno.core.monetary.Price;

/**
 * Validates prices that may use all the decimals prices of the base coin keep, such as BitcoinZ
 * prices of a fraction of a cent or of a billionth of a bitcoin.
 */
public class PriceDecimalsValidator extends MonetaryValidator {
    @Override
    public double getMinValue() {
        return Math.pow(10, -Price.getPriceExponent());
    }

    @Override
    public double getMaxValue() {
        return Double.MAX_VALUE;
    }

    @Inject
    public PriceDecimalsValidator() {
    }
}
