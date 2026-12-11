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

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Converts between BTCZ amounts as the node reports them (decimal coins, e.g. 1.5)
 * and atomic units (1 BTCZ = 100,000,000 units), which the rest of the app uses.
 *
 * Amounts are never handled as floating point numbers, which would lose precision.
 */
public final class BtczAmounts {

    public static final int DECIMALS = 8;
    public static final BigInteger ATOMIC_UNITS_PER_BTCZ = BigInteger.TEN.pow(DECIMALS);

    // 21 billion BTCZ, the maximum supply
    public static final BigInteger MAX_ATOMIC_UNITS = BigInteger.valueOf(21_000_000_000L).multiply(ATOMIC_UNITS_PER_BTCZ);

    private BtczAmounts() {
    }

    /**
     * Converts a decimal BTCZ amount to atomic units.
     *
     * @throws ArithmeticException if the amount has more than 8 decimal places
     */
    public static BigInteger toAtomicUnits(BigDecimal btcz) {
        return btcz.movePointRight(DECIMALS).toBigIntegerExact();
    }

    public static BigDecimal toBtcz(BigInteger atomicUnits) {
        return new BigDecimal(atomicUnits, DECIMALS);
    }

    /**
     * Formats an amount for display without trailing zeros, e.g. 20.5 or 0.00000192.
     */
    public static String format(BigInteger atomicUnits) {
        if (atomicUnits.signum() == 0) return "0";
        return toBtcz(atomicUnits).stripTrailingZeros().toPlainString();
    }

    /**
     * Reads an amount from a node response without going through a double.
     */
    public static BigInteger fromJson(JsonElement btcz) {
        return toAtomicUnits(btcz.getAsBigDecimal());
    }

    /**
     * Writes an amount in the decimal form the node expects as an RPC parameter.
     * The number is always written in plain notation (0.00000001, never 1E-8).
     */
    public static JsonPrimitive toJson(BigInteger atomicUnits) {
        return new JsonPrimitive(new PlainDecimal(toBtcz(atomicUnits)));
    }

    // a Number whose JSON form is plain decimal notation, since BigDecimal.toString() can use an exponent
    private static final class PlainDecimal extends Number {
        private final BigDecimal value;

        private PlainDecimal(BigDecimal value) {
            this.value = value;
        }

        @Override
        public int intValue() {
            return value.intValue();
        }

        @Override
        public long longValue() {
            return value.longValue();
        }

        @Override
        public float floatValue() {
            return value.floatValue();
        }

        @Override
        public double doubleValue() {
            return value.doubleValue();
        }

        @Override
        public String toString() {
            return value.toPlainString();
        }
    }

    /**
     * Checks that an amount is positive and within the maximum supply.
     */
    public static void checkValidAmount(BigInteger atomicUnits) {
        if (atomicUnits == null || atomicUnits.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive: " + atomicUnits);
        }
        if (atomicUnits.compareTo(MAX_ATOMIC_UNITS) > 0) {
            throw new IllegalArgumentException("Amount exceeds the maximum BTCZ supply: " + atomicUnits);
        }
    }
}
