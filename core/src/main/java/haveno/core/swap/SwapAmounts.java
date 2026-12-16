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

package haveno.core.swap;

import haveno.core.monetary.Price;
import java.math.BigInteger;

/**
 * Amounts of a swap trader's security deposit, trade fee and penalty when they are paid in the
 * swap's other coin (Bitcoin or Litecoin) instead of BitcoinZ: the BitcoinZ amounts ExchangeZ's
 * rules give, converted at a price of BTCZ in that coin, in its smallest units.
 */
public final class SwapAmounts {

    /**
     * The smallest output Bitcoin and Litecoin nodes relay: 546 of the coin's smallest units,
     * Bitcoin Core's limit for a legacy output (SegWit outputs may be a little smaller). A fee or
     * penalty that converts to less is raised to it, so it can be paid at all.
     */
    public static final BigInteger DUST_LIMIT = BigInteger.valueOf(546);

    private SwapAmounts() {
    }

    /**
     * A BitcoinZ amount in the swap coin at a price of BTCZ in that coin, as a trade's volume is.
     */
    public static BigInteger toCoin(BigInteger btczAmount, Price price) {
        if (btczAmount.signum() < 0) throw new IllegalArgumentException("Negative amount: " + btczAmount);
        if (btczAmount.signum() == 0) return BigInteger.ZERO;
        if (price == null || price.getValue() <= 0) throw new IllegalArgumentException("No price to convert " + btczAmount + " with");
        return BigInteger.valueOf(price.getVolumeByAmount(btczAmount).getValue());
    }

    /**
     * A fee or penalty in the swap coin: the converted amount, raised to the dust limit if it is
     * smaller, or zero if there is none.
     */
    public static BigInteger toCoinPayment(BigInteger btczAmount, Price price) {
        BigInteger amount = toCoin(btczAmount, price);
        return btczAmount.signum() > 0 && isDust(amount) ? DUST_LIMIT : amount;
    }

    public static boolean isDust(BigInteger amount) {
        return amount.compareTo(DUST_LIMIT) < 0;
    }
}
