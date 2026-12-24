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

import haveno.core.payment.payload.PaymentMethod;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Objects;
import lombok.Value;

/**
 * ExchangeZ's trade fees, security deposits, penalties and trade size limits, as published
 * in the ExchangeZ fee document. Amounts are BTCZ atomic units (8 decimals). Limits set in US
 * dollars are converted to BTCZ with the market price the caller passes in, in US dollars per
 * BTCZ.
 *
 * Rounding always favors the rule: minimums round up, maximums round down.
 */
public final class BtczTradeRules {

    /**
     * Payment methods grouped by how risky they are, which sets fees, deposits and limits.
     */
    public enum PaymentGroup {
        CRYPTO,          // payment in another cryptocurrency
        CASH,            // cash in person or by mail
        MONEY_TRANSFER,  // money transfer services
        BANK_AND_APPS,   // bank transfers, payment apps and every other method
        SWAP;            // atomic swaps inside ExchangeZ, both coins locked on their chains

        // swaps count as crypto trades for deposits and size limits
        public boolean isCrypto() {
            return this == CRYPTO || this == SWAP;
        }

        public boolean isSwap() {
            return this == SWAP;
        }
    }

    // trade fees, as shares of the trade amount
    public static final BigDecimal MAKER_FEE_PCT = new BigDecimal("0.001");
    // atomic swaps inside ExchangeZ: no maker fee, so posting swap offers costs nothing (decided for ExchangeZ)
    public static final BigDecimal MAKER_FEE_PCT_EXCHANGEZ_CRYPTO = BigDecimal.ZERO;
    public static final BigDecimal TAKER_FEE_PCT_FIAT = new BigDecimal("0.015");
    public static final BigDecimal TAKER_FEE_PCT_CRYPTO = new BigDecimal("0.005");
    // for atomic swaps inside ExchangeZ (fee document: "Crypto within ExchangeZ")
    public static final BigDecimal TAKER_FEE_PCT_EXCHANGEZ_CRYPTO = new BigDecimal("0.002");

    // limits on the maker and taker fees together, in US dollars
    public static final BigDecimal MIN_TOTAL_FEE_USD = new BigDecimal("0.05");
    public static final BigDecimal MAX_TOTAL_FEE_USD = new BigDecimal("7");

    // who receives trade fees
    public static final BigDecimal FEE_SHARE_ARBITRATOR = new BigDecimal("0.85"); // the rest goes to the float fund

    // security deposits, as shares of the trade amount
    public static final BigDecimal DEPOSIT_PCT_CRYPTO = new BigDecimal("0.15");
    public static final BigDecimal DEPOSIT_PCT_FIAT_BUYER = new BigDecimal("0.30");
    public static final BigDecimal DEPOSIT_PCT_FIAT_SELLER = new BigDecimal("0.15");
    public static final BigDecimal MIN_DEPOSIT_USD = BigDecimal.ONE;
    // a swap trade bond in Bitcoin must cover Bitcoin's network fee when it is paid back from escrow, even when Bitcoin is busy (decided for ExchangeZ)
    public static final BigDecimal MIN_BTC_BOND_USD = BigDecimal.TEN;

    // penalty for backing out or cheating before a trade starts
    public static final BigDecimal PENALTY_PCT_OF_DEPOSIT = new BigDecimal("0.25");
    public static final BigDecimal PENALTY_SHARE_ARBITRATOR = new BigDecimal("0.025"); // the rest goes to the float fund

    // trade size limits, in US dollars
    public static final BigDecimal MIN_TRADE_USD = BigDecimal.ONE;
    public static final BigDecimal MAX_TRADE_USD_CRYPTO = new BigDecimal("2000");
    public static final BigDecimal MAX_TRADE_USD_CASH = new BigDecimal("1000");
    public static final BigDecimal MAX_TRADE_USD_MONEY_TRANSFER = new BigDecimal("500");
    public static final BigDecimal MAX_TRADE_USD_BANK_AND_APPS = new BigDecimal("250");
    public static final BigDecimal MAX_TRADE_USD_NO_DEPOSIT = new BigDecimal("50"); // private crypto offers only

    // share of the maximum allowed for buyers paying with chargeback risk (banks, apps) until
    // their payment account has been signed for two months
    public static final BigDecimal NEW_ACCOUNT_LIMIT_PCT = new BigDecimal("0.5");

    // community float fund, which receives 15% of trade fees and 97.5% of penalties
    public static final String FLOAT_FUND_ADDRESS_MAINNET = "t1TKz2viDESNkHNUx8rnnaLUJFQVTZ6s8iv";

    // the float fund's addresses for its share of swap fees and penalties paid in a swap coin
    public static final String BTC_FLOAT_FUND_ADDRESS_MAINNET = "bc1qheckg0240nz5zrnj85wcnm5szmfqgs980n99fl";
    public static final String LTC_FLOAT_FUND_ADDRESS_MAINNET = "ltc1qum972nh0t0awfmvpddepryu9v3e4lvyam67nxy";

    private static final BigDecimal ATOMIC_UNITS_PER_BTCZ = BigDecimal.TEN.pow(BtczAmounts.DECIMALS);

    private BtczTradeRules() {
    }

    @Value
    public static class TradeFees {
        BigInteger makerFee;
        BigInteger takerFee;

        public BigInteger getTotal() {
            return makerFee.add(takerFee);
        }
    }

    @Value
    public static class Shares {
        BigInteger arbitrator;
        BigInteger floatFund;
    }

    public static PaymentGroup getPaymentGroup(String paymentMethodId) {
        Objects.requireNonNull(paymentMethodId);
        switch (paymentMethodId) {
        case PaymentMethod.BLOCK_CHAINS_ID:
        case PaymentMethod.BLOCK_CHAINS_INSTANT_ID:
            return PaymentGroup.CRYPTO;
        case PaymentMethod.ATOMIC_SWAP_ID:
            return PaymentGroup.SWAP;
        case PaymentMethod.F2F_ID:
        case PaymentMethod.PAY_BY_MAIL_ID:
            return PaymentGroup.CASH;
        case PaymentMethod.MONEY_GRAM_ID:
        case PaymentMethod.WESTERN_UNION_ID:
            return PaymentGroup.MONEY_TRANSFER;
        default:
            // cash deposits and cash at ATMs go through a bank, so they count as bank payments
            return PaymentGroup.BANK_AND_APPS;
        }
    }

    // ------------------------------- trade fees -------------------------------

    public static BigDecimal getMakerFeePct(PaymentGroup group) {
        return group.isSwap() ? MAKER_FEE_PCT_EXCHANGEZ_CRYPTO : MAKER_FEE_PCT;
    }

    public static BigDecimal getTakerFeePct(PaymentGroup group) {
        if (group.isSwap()) return TAKER_FEE_PCT_EXCHANGEZ_CRYPTO;
        return group.isCrypto() ? TAKER_FEE_PCT_CRYPTO : TAKER_FEE_PCT_FIAT;
    }

    /**
     * Maker and taker fees for a trade. The two fees together are kept between $0.05 and $7;
     * when a limit applies, it is split between maker and taker in proportion to their rates.
     * In a no-deposit offer the maker pays both fees.
     *
     * @throws IllegalArgumentException if a no-deposit offer is not a crypto trade
     */
    public static TradeFees getTradeFees(BigInteger tradeAmount, PaymentGroup group, boolean noDepositOffer, BigDecimal usdPerBtcz) {
        checkTradeAmount(tradeAmount);
        if (noDepositOffer && !allowsNoDeposit(group)) throw new IllegalArgumentException("No-deposit offers are only allowed for crypto trades outside swaps");
        BigDecimal makerPct = getMakerFeePct(group);
        BigDecimal takerPct = getTakerFeePct(group);
        BigInteger makerFee = percentOf(tradeAmount, makerPct);
        BigInteger takerFee = percentOf(tradeAmount, takerPct);
        BigInteger total = makerFee.add(takerFee);
        BigInteger minTotal = usdToBtcz(MIN_TOTAL_FEE_USD, usdPerBtcz, RoundingMode.CEILING);
        BigInteger maxTotal = usdToBtcz(MAX_TOTAL_FEE_USD, usdPerBtcz, RoundingMode.FLOOR);
        BigInteger limited = total.max(minTotal).min(maxTotal);
        if (!limited.equals(total)) {
            makerFee = new BigDecimal(limited).multiply(makerPct).divide(makerPct.add(takerPct), 0, RoundingMode.FLOOR).toBigIntegerExact();
            takerFee = limited.subtract(makerFee);
        }
        return noDepositOffer ? new TradeFees(makerFee.add(takerFee), BigInteger.ZERO) : new TradeFees(makerFee, takerFee);
    }

    /**
     * Splits trade fees between the trade's arbitrator (85%) and the float fund (15%).
     */
    public static Shares splitTradeFee(BigInteger fee) {
        return split(fee, FEE_SHARE_ARBITRATOR);
    }

    // ------------------------------- security deposits -------------------------------

    public static BigDecimal getSecurityDepositPct(PaymentGroup group, boolean isBuyer, boolean noDepositOffer) {
        if (isBuyer && noDepositOffer) return BigDecimal.ZERO;
        if (group.isCrypto()) return DEPOSIT_PCT_CRYPTO;
        return isBuyer ? DEPOSIT_PCT_FIAT_BUYER : DEPOSIT_PCT_FIAT_SELLER;
    }

    /**
     * A trader's security deposit: a fixed share of the trade amount, at least $1, or nothing
     * for the buyer of a no-deposit offer.
     */
    public static BigInteger getSecurityDeposit(BigInteger tradeAmount, PaymentGroup group, boolean isBuyer, boolean noDepositOffer, BigDecimal usdPerBtcz) {
        checkTradeAmount(tradeAmount);
        BigDecimal pct = getSecurityDepositPct(group, isBuyer, noDepositOffer);
        if (pct.signum() == 0) return BigInteger.ZERO;
        BigInteger deposit = new BigDecimal(tradeAmount).multiply(pct).setScale(0, RoundingMode.CEILING).toBigIntegerExact();
        return deposit.max(usdToBtcz(MIN_DEPOSIT_USD, usdPerBtcz, RoundingMode.CEILING));
    }

    // ------------------------------- penalties -------------------------------

    /**
     * The penalty for backing out or cheating before a trade starts: 25% of the security deposit.
     */
    public static BigInteger getPenalty(BigInteger securityDeposit) {
        if (securityDeposit.signum() < 0) throw new IllegalArgumentException("Negative security deposit");
        return new BigDecimal(securityDeposit).multiply(PENALTY_PCT_OF_DEPOSIT).setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
    }

    /**
     * Splits a penalty between the arbitrator (2.5%) and the float fund (97.5%).
     */
    public static Shares splitPenalty(BigInteger penalty) {
        return split(penalty, PENALTY_SHARE_ARBITRATOR);
    }

    // ------------------------------- trade size limits -------------------------------

    public static BigDecimal getMaxTradeUsd(PaymentGroup group, boolean noDepositOffer) {
        if (noDepositOffer) {
            if (!allowsNoDeposit(group)) throw new IllegalArgumentException("No-deposit offers are only allowed for crypto trades outside swaps");
            return MAX_TRADE_USD_NO_DEPOSIT;
        }
        switch (group) {
        case CRYPTO:
        case SWAP:
            return MAX_TRADE_USD_CRYPTO;
        case CASH: return MAX_TRADE_USD_CASH;
        case MONEY_TRANSFER: return MAX_TRADE_USD_MONEY_TRANSFER;
        default: return MAX_TRADE_USD_BANK_AND_APPS;
        }
    }

    public static BigInteger getMinTradeAmount(BigDecimal usdPerBtcz) {
        return usdToBtcz(MIN_TRADE_USD, usdPerBtcz, RoundingMode.CEILING);
    }

    /**
     * The smallest swap trade, in US dollars, whose trade bond can be in the given coin: a bond in
     * Bitcoin (15% of the trade) must be worth at least $10, so the trade at least $67; bonds in
     * BTCZ or Litecoin have no minimum beyond the usual $1.
     */
    public static BigDecimal getMinSwapTradeUsd(String bondCoin) {
        if (!"BTC".equals(bondCoin)) return MIN_TRADE_USD;
        return MIN_BTC_BOND_USD.divide(DEPOSIT_PCT_CRYPTO, 0, RoundingMode.CEILING);
    }

    /**
     * An amount rounded up to whole BTCZ, with thousands separators, for messages about minimums.
     */
    public static String formatWholeBtcz(BigInteger atomicUnits) {
        return String.format(Locale.US, "%,d", new BigDecimal(atomicUnits).movePointLeft(8).setScale(0, RoundingMode.CEILING).toBigIntegerExact());
    }

    /**
     * Checks that a swap trade is big enough for its trade bond's coin (getMinSwapTradeUsd()).
     *
     * @throws IllegalArgumentException saying what the minimum is and what to do instead
     */
    public static void checkSwapBond(BigInteger tradeAmount, String bondCoin, BigDecimal usdPerBtcz) {
        BigDecimal minUsd = getMinSwapTradeUsd(bondCoin);
        BigInteger min = usdToBtcz(minUsd, usdPerBtcz, RoundingMode.CEILING);
        if (tradeAmount.compareTo(min) < 0) {
            throw new IllegalArgumentException("A trade bond in Bitcoin must be worth at least $" + MIN_BTC_BOND_USD.toPlainString()
                    + ", so it can pay Bitcoin's network fee when it is paid back. With a Bitcoin bond, a swap must be at least $" + minUsd.toPlainString()
                    + " (" + formatWholeBtcz(min) + " BTCZ). Trade a higher amount, or choose BTCZ for your trade bond to trade a smaller amount.");
        }
    }

    public static BigInteger getMaxTradeAmount(PaymentGroup group, boolean noDepositOffer, BigDecimal usdPerBtcz) {
        return usdToBtcz(getMaxTradeUsd(group, noDepositOffer), usdPerBtcz, RoundingMode.FLOOR);
    }

    /**
     * Checks a trade amount against the limits for its payment group. A no-deposit offer must
     * also be a private crypto offer.
     *
     * @throws IllegalArgumentException describing the broken rule
     */
    public static void checkTrade(BigInteger tradeAmount, PaymentGroup group, boolean noDepositOffer, boolean privateOffer, BigDecimal usdPerBtcz) {
        checkTradeAmount(tradeAmount);
        if (noDepositOffer && !privateOffer) throw new IllegalArgumentException("No-deposit offers must be private");
        BigInteger min = getMinTradeAmount(usdPerBtcz);
        BigInteger max = getMaxTradeAmount(group, noDepositOffer, usdPerBtcz);
        if (tradeAmount.compareTo(min) < 0) {
            throw new IllegalArgumentException("Trade amount " + BtczAmounts.format(tradeAmount) + " BTCZ is below the $" + MIN_TRADE_USD
                    + " minimum (" + BtczAmounts.format(min) + " BTCZ)");
        }
        if (tradeAmount.compareTo(max) > 0) {
            throw new IllegalArgumentException("Trade amount " + BtczAmounts.format(tradeAmount) + " BTCZ is above the $"
                    + getMaxTradeUsd(group, noDepositOffer).toPlainString() + " maximum for " + group + " (" + BtczAmounts.format(max) + " BTCZ)");
        }
    }

    // ------------------------------- helpers -------------------------------

    /**
     * Whether offers without a buyer deposit are allowed. Decided for ExchangeZ: never, since a buyer
     * with no trade bond loses nothing by walking away.
     */
    public static boolean allowsNoDeposit(PaymentGroup group) {
        return false;
    }

    /**
     * Converts US dollars to BTCZ atomic units at the given price.
     */
    public static BigInteger usdToBtcz(BigDecimal usd, BigDecimal usdPerBtcz, RoundingMode rounding) {
        if (usdPerBtcz == null || usdPerBtcz.signum() <= 0) throw new IllegalArgumentException("BTCZ price must be positive: " + usdPerBtcz);
        return usd.multiply(ATOMIC_UNITS_PER_BTCZ).divide(usdPerBtcz, 0, rounding).toBigIntegerExact();
    }

    private static BigInteger percentOf(BigInteger amount, BigDecimal pct) {
        return new BigDecimal(amount).multiply(pct).setScale(0, RoundingMode.HALF_UP).toBigIntegerExact();
    }

    private static Shares split(BigInteger amount, BigDecimal arbitratorShare) {
        if (amount.signum() < 0) throw new IllegalArgumentException("Negative amount");
        BigInteger arbitrator = new BigDecimal(amount).multiply(arbitratorShare).setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        return new Shares(arbitrator, amount.subtract(arbitrator));
    }

    private static void checkTradeAmount(BigInteger tradeAmount) {
        BtczAmounts.checkValidAmount(tradeAmount);
        if (tradeAmount.signum() == 0) throw new IllegalArgumentException("Trade amount must be positive");
    }
}
