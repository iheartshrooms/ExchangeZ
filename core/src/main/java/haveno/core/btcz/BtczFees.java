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

import java.math.BigInteger;

/**
 * BitcoinZ network fee rules, as enforced by bitcoinzd.
 *
 * These are miner fees paid to the network for including a transaction in a block,
 * not trading fees. All values are in atomic units (1 BTCZ = 100,000,000).
 */
public final class BtczFees {

    /**
     * The standard fee for a transaction (ZIP 313): 0.00001 BTCZ. bitcoinzd always relays and
     * mines a transaction paying at least this much, whatever its size (DEFAULT_FEE in
     * src/policy/fees.h and CFeeRate::GetFeeForRelay in src/amount.cpp).
     */
    public static final BigInteger DEFAULT_FEE = BigInteger.valueOf(1_000);

    /**
     * The largest fee bitcoinzd accepts from sendrawtransaction: 0.1 BTCZ. Higher fees are
     * rejected as "absurdly-high-fee" (DEFAULT_TRANSACTION_MAXFEE in src/main.h).
     */
    public static final BigInteger MAX_FEE = BigInteger.valueOf(10_000_000);

    /**
     * Outputs smaller than this are "dust" that nodes refuse to relay. For both P2PKH and
     * P2SH outputs, CTxOut::GetDustThreshold() in src/primitives/transaction.cpp gives 54.
     */
    public static final BigInteger DUST_THRESHOLD = BigInteger.valueOf(54);

    private BtczFees() {
    }

    /**
     * Checks that a fee is at least the standard fee and no more than the node accepts.
     */
    public static void checkFee(BigInteger fee) {
        if (fee == null || fee.compareTo(DEFAULT_FEE) < 0) {
            throw new IllegalArgumentException("Fee must be at least " + DEFAULT_FEE + " atomic units: " + fee);
        }
        if (fee.compareTo(MAX_FEE) > 0) {
            throw new IllegalArgumentException("Fee must be at most " + MAX_FEE + " atomic units: " + fee);
        }
    }

    public static boolean isDust(BigInteger amount) {
        return amount.compareTo(DUST_THRESHOLD) < 0;
    }
}
