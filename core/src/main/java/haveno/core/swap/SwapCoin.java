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

import com.google.gson.JsonElement;
import haveno.common.config.Config;
import haveno.core.swap.script.SwapChain;
import haveno.core.trade.Trade;
import java.math.BigDecimal;

/**
 * The coins ExchangeZ trades for BTCZ in built-in atomic swaps. Their nodes speak the same RPC
 * as Bitcoin Core.
 */
public enum SwapCoin {
    BTC("Bitcoin", 2),
    LTC("Litecoin", 6);

    private final String displayName;
    private final int lockConfirmations;

    SwapCoin(String displayName, int lockConfirmations) {
        this.displayName = displayName;
        this.lockConfirmations = lockConfirmations;
    }

    /**
     * The coin's name, as in "Bitcoin node".
     */
    public String getDisplayName() {
        return displayName;
    }

    /**
     * The confirmations a swap lock on this coin's chain needs before the BTCZ side locks.
     */
    public int getLockConfirmations() {
        return lockConfirmations;
    }

    /**
     * The chain name the node reports in getblockchaininfo on the given BitcoinZ network: test
     * builds use the coin's testnet or regtest, never its mainnet.
     */
    /**
     * The chain's target time between blocks, in seconds: 10 minutes for Bitcoin, 2.5 for Litecoin.
     */
    public long getBlockSeconds() {
        return this == BTC ? 600 : 150;
    }

    public SwapChain getChain() {
        return SwapChain.valueOf(name());
    }

    /**
     * A deposit's confirmations on this coin's chain counted as BitcoinZ confirmations, so a
     * trade's deposit rules (confirmed at 1, unlocked at 5, finalized at 10) take about as long on
     * each chain: lockConfirmations of this coin count as 5 BitcoinZ confirmations (2 Bitcoin, or
     * 6 Litecoin, confirmations, decided for ExchangeZ's swap locks), and a confirmed deposit
     * counts as at least 1. Negative (an unknown transaction) stays as it is.
     */
    public long toBtczConfirmations(long confirmations) {
        if (confirmations <= 0) return confirmations;
        return Math.max(1, confirmations * Trade.BTCZ_DEPOSIT_CONFIRMATIONS / lockConfirmations);
    }

    public String getExpectedChain(String btczNetwork) {
        if (Config.BTCZ_MAINNET.equals(btczNetwork)) return "main";
        if (Config.BTCZ_TESTNET.equals(btczNetwork)) return "test";
        return "regtest";
    }

    /**
     * The coin's 8-decimal amount, as a string for the node's RPC, from its smallest units.
     */
    public static String toCoinString(long satoshis) {
        if (satoshis < 0) throw new IllegalArgumentException("Negative amount: " + satoshis);
        return BigDecimal.valueOf(satoshis, 8).toPlainString();
    }

    /**
     * The coin's smallest units from an 8-decimal amount the node returned.
     */
    public static long toSatoshis(JsonElement amount) {
        return amount.getAsBigDecimal().movePointRight(8).longValueExact();
    }
}
