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

package haveno.common.config;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import lombok.Getter;

/**
 * A coin the app can hold and trade, with the size of its smallest unit.
 *
 * Amounts are counted in each coin's own smallest unit ("atomic units"): 12 decimals for
 * Monero, 8 for BitcoinZ. Price calculations work in 8-decimal units (centineros), so a
 * coin's decimals cannot be fewer than 8.
 *
 * Prices of 1 coin are stored with the coin's price decimals. Monero uses 8, like Haveno.
 * BitcoinZ uses 14: one BTCZ is worth about a third of a billionth of a bitcoin, which is 0
 * at 8 decimals, while 14 still fits prices of up to 92,233 per BTCZ in a 64-bit number.
 */
public enum TradeCoin {
    XMR("XMR", "Monero", 12, 8),
    BTCZ("BTCZ", "BitcoinZ", 8, 14);

    private static final int CENTINEROS_DECIMALS = 8;

    @Getter
    private final String code;
    @Getter
    private final String coinName;
    @Getter
    private final int decimals;
    @Getter
    private final BigInteger atomicUnitsPerCoin;
    @Getter
    private final long centinerosMultiplier; // atomic units per centinero
    @Getter
    private final int priceDecimals; // decimals of prices of 1 coin, in any currency

    TradeCoin(String code, String coinName, int decimals, int priceDecimals) {
        if (decimals < CENTINEROS_DECIMALS) throw new IllegalArgumentException("A coin needs at least " + CENTINEROS_DECIMALS + " decimals");
        this.code = code;
        this.coinName = coinName;
        this.decimals = decimals;
        this.atomicUnitsPerCoin = BigInteger.TEN.pow(decimals);
        this.centinerosMultiplier = BigInteger.TEN.pow(decimals - CENTINEROS_DECIMALS).longValueExact();
        this.priceDecimals = priceDecimals;
    }

    /**
     * Converts whole coins to atomic units, rounding half up.
     */
    public BigInteger toAtomicUnits(double coins) {
        return new BigDecimal(coins).multiply(new BigDecimal(atomicUnitsPerCoin)).setScale(0, RoundingMode.HALF_UP).toBigInteger();
    }

    public double toCoins(BigInteger atomicUnits) {
        return new BigDecimal(atomicUnits).divide(new BigDecimal(atomicUnitsPerCoin), decimals, RoundingMode.HALF_UP).doubleValue();
    }
}
