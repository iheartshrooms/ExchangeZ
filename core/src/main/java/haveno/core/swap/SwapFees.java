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

import haveno.core.btcz.BtczFees;
import haveno.core.btcz.BtczTradeRules;
import haveno.core.btcz.BtczTradeRules.PaymentGroup;
import haveno.core.monetary.Price;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import java.math.BigDecimal;
import java.math.BigInteger;
import lombok.Value;

/**
 * What an atomic swap costs one trader, for its offer and trade screens, so every fee is shown
 * before and during the swap (decided for ExchangeZ). Amounts are in each coin's smallest units:
 * BitcoinZ zatoshis, or the swap coin's satoshis.
 *
 * Network fees on the swap coin are estimates from the trader's node: each transaction a swap
 * makes there (a lock, a claim, a bond going into escrow) is counted as one swap spend
 * (SwapNodeService.getSwapSpendFee()), and the bond's share of the escrow payout at most two of
 * them, as when the trader's bond is the payout's only one. On BitcoinZ each transaction costs
 * BtczFees.DEFAULT_FEE.
 */
@Value
public class SwapFees {

    // a bond whose payout fee share is more than this part of it gets a warning offering BTCZ instead
    public static final int SMALL_BOND_FEE_PERCENT = 10;

    String bondCoin;
    BigInteger tradeFee; // in the bond's coin
    BigInteger bond; // in the bond's coin, returned when the swap completes
    BigInteger bondNetworkFee; // putting the bond into escrow and this trader's share of paying it back, in the bond's coin
    long swapCoinNetworkFee; // the buyer's lock, or the seller's claim (taken from the coins claimed)
    BigInteger btczNetworkFee; // the seller's lock, or the buyer's claim (taken from the coins claimed)

    /**
     * The BTCZ a swap trader's ExchangeZ wallet must hold: the BTCZ they sell, if they sell it,
     * and their bond and trade fee when the bond is in BTCZ. A bond in BTC or LTC comes from
     * that coin's node instead.
     *
     * @param bondAndFee the trader's bond plus trade fee, in BTCZ
     */
    public static BigInteger getBtczToFund(boolean btczSeller, BigInteger tradeAmount, String bondCoin, BigInteger bondAndFee) {
        BigInteger total = btczSeller ? tradeAmount : BigInteger.ZERO;
        if (bondCoin == null || AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(bondCoin)) total = total.add(bondAndFee);
        return total;
    }

    /**
     * Whether the bond is in the swap coin and its network fees could eat more than
     * SMALL_BOND_FEE_PERCENT of it, so BTCZ is the better coin for it.
     */
    public boolean isSmallBond() {
        if (AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(bondCoin) || bond.signum() <= 0) return false;
        return bondNetworkFee.multiply(BigInteger.valueOf(100)).compareTo(bond.multiply(BigInteger.valueOf(SMALL_BOND_FEE_PERCENT))) > 0;
    }

    /**
     * The fees one trader pays in a swap.
     *
     * @param btczBuyer whether the trader buys BTCZ (locks the swap coin, claims the BTCZ)
     * @param maker whether the trader made the offer (pays the maker fee, none for swaps)
     * @param tradeAmount the trade's BTCZ amount
     * @param price the price of BTCZ in the swap coin
     * @param bondCoin "BTCZ" or the swap coin
     * @param swapSpendFee the swap coin node's estimate for one swap spend
     * @param usdPerBtcz for the fee limits in US dollars
     */
    public static SwapFees estimate(boolean btczBuyer, boolean maker, BigInteger tradeAmount, Price price, String bondCoin, long swapSpendFee, BigDecimal usdPerBtcz) {
        boolean bondInBtcz = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(bondCoin);
        BtczTradeRules.TradeFees fees = BtczTradeRules.getTradeFees(tradeAmount, PaymentGroup.SWAP, false, usdPerBtcz);
        BigInteger tradeFee = maker ? fees.getMakerFee() : fees.getTakerFee();
        BigInteger bond = BtczTradeRules.getSecurityDeposit(tradeAmount, PaymentGroup.SWAP, btczBuyer, false, usdPerBtcz);
        BigInteger bondNetworkFee;
        if (bondInBtcz) {
            bondNetworkFee = BtczFees.DEFAULT_FEE.multiply(BigInteger.TWO);
        } else {
            tradeFee = SwapAmounts.toCoinPayment(tradeFee, price);
            bond = SwapAmounts.toCoin(bond, price);
            bondNetworkFee = BigInteger.valueOf(swapSpendFee * 3);
        }
        return new SwapFees(bondCoin, tradeFee, bond, bondNetworkFee, swapSpendFee, BtczFees.DEFAULT_FEE);
    }
}
