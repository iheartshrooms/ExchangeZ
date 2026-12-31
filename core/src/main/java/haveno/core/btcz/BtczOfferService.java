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
import com.google.gson.JsonObject;
import haveno.common.config.BaseCurrencyNetwork;
import haveno.common.config.Config;
import haveno.core.btcz.BtczTradeRules.PaymentGroup;
import haveno.core.btcz.BtczTradeRules.Shares;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczReservedFunds;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.CurrencyUtil;
import haveno.core.monetary.Price;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferPayload;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.swap.SwapAmounts;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.core.trade.HavenoUtils;
import haveno.network.p2p.NodeAddress;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * The BitcoinZ side of placing an offer: the fees and security deposits an offer must carry,
 * reserving the maker's funds with a reserve transaction whose penalty goes to the float fund
 * and the arbitrator, and the arbitrator's check of that transaction before signing the offer.
 *
 * Limits set in US dollars (the $0.05 to $7 fee range, the $1 deposit minimum and the trade
 * size limits) use the BTCZ price in US dollars that the maker saved in the offer (its reference
 * price), so maker, arbitrator and taker all work out the same amounts. The arbitrator only signs
 * an offer whose reference price is within 10% of its own current price.
 */
@Slf4j
public class BtczOfferService {

    // the code of BitcoinZ as a deposit or reserve coin, beside the swap coins BTC and LTC
    public static final String BTCZ = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ;

    // key in an arbitrator's extra data holding the BitcoinZ address that receives its share of penalties
    public static final String ARBITRATOR_PAYOUT_ADDRESS_KEY = "btczPayoutAddress";

    // the arbitrator only signs an offer whose reserved funds are confirmed
    public static final int MIN_RESERVE_CONFIRMATIONS = 1;

    // key in an offer's extra data holding the BTCZ price in US dollars its dollar limits use
    public static final String REFERENCE_PRICE_KEY = "btczUsdPrice";

    // how far an offer's reference price may be from the arbitrator's current price
    public static final BigDecimal MAX_REFERENCE_PRICE_DEVIATION = new BigDecimal("0.10");

    // oldest BTCZ price offers may use, as the price server keeps serving its last price for up to 24 hours
    public static final long MAX_USD_PRICE_AGE_MS = 24 * 60 * 60 * 1000L;

    // gives the latest BTCZ price in US dollars from the price servers, or null if none is recent
    private static final AtomicReference<Supplier<BigDecimal>> USD_PRICE_SOURCE = new AtomicReference<>(() -> null);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BtczWalletService walletService;
    private final BtczReservedFundsService reservedFundsService;
    private final String floatFundAddressOption;
    @Nullable
    private final SwapNodes swapNodes;
    private final Map<String, String> swapFloatFundAddressOptions = new HashMap<>();

    public BtczOfferService(BtczWalletService walletService,
                            BtczReservedFundsService reservedFundsService,
                            String floatFundAddressOption) {
        this(walletService, reservedFundsService, floatFundAddressOption, null, Map.of());
    }

    /**
     * @param swapFloatFundAddressOptions the float fund's address for each swap coin (BTC, LTC), as set by options
     */
    public BtczOfferService(BtczWalletService walletService,
                            BtczReservedFundsService reservedFundsService,
                            String floatFundAddressOption,
                            @Nullable SwapNodes swapNodes,
                            Map<String, String> swapFloatFundAddressOptions) {
        this.walletService = walletService;
        this.reservedFundsService = reservedFundsService;
        this.floatFundAddressOption = floatFundAddressOption == null ? "" : floatFundAddressOption.trim();
        this.swapNodes = swapNodes;
        swapFloatFundAddressOptions.forEach((coin, address) -> {
            if (address != null && !address.trim().isEmpty()) this.swapFloatFundAddressOptions.put(coin, address.trim());
        });
    }

    /**
     * Whether this app trades BitcoinZ rather than Monero.
     */
    public static boolean isBitcoinZ() {
        return !Config.baseCurrencyNetwork().isMonero();
    }

    // ------------------------------- offer rules -------------------------------

    // fees and deposits depend on whether the trade is a swap, and else only on whether the other side of the trade is a crypto currency
    private static PaymentGroup getFeeGroup(String paymentMethodId, String counterCurrencyCode) {
        if (PaymentMethod.ATOMIC_SWAP_ID.equals(paymentMethodId)) return PaymentGroup.SWAP;
        return CurrencyUtil.isCryptoCurrency(counterCurrencyCode) ? PaymentGroup.CRYPTO : PaymentGroup.BANK_AND_APPS;
    }

    /**
     * The maker's fee rate. In a no-deposit offer the maker pays the taker's fee too.
     */
    public static double getMakerFeePct(String paymentMethodId, String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(paymentMethodId, counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        if (noDepositOffer) return BtczTradeRules.getMakerFeePct(group).add(BtczTradeRules.getTakerFeePct(group)).doubleValue();
        return BtczTradeRules.getMakerFeePct(group).doubleValue();
    }

    public static double getTakerFeePct(String paymentMethodId, String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(paymentMethodId, counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        return noDepositOffer ? 0d : BtczTradeRules.getTakerFeePct(group).doubleValue();
    }

    public static double getBuyerSecurityDepositPct(String paymentMethodId, String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(paymentMethodId, counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        return BtczTradeRules.getSecurityDepositPct(group, true, noDepositOffer).doubleValue();
    }

    public static double getSellerSecurityDepositPct(String paymentMethodId, String counterCurrencyCode) {
        return BtczTradeRules.getSecurityDepositPct(getFeeGroup(paymentMethodId, counterCurrencyCode), false, false).doubleValue();
    }

    private static void checkNoDepositAllowed(PaymentGroup group, boolean noDepositOffer) {
        if (noDepositOffer && !BtczTradeRules.allowsNoDeposit(group)) {
            throw new IllegalArgumentException("Offers without a buyer trade bond are not allowed");
        }
    }

    // ------------------------------- atomic swaps -------------------------------

    /**
     * The coin the maker's security deposit is in, for a swap offer: "BTCZ" or the swap's other coin.
     */
    public static String getMakerSwapDepositCoin(OfferPayload offer) {
        Map<String, String> extraData = offer.getExtraDataMap();
        String coin = extraData == null ? null : extraData.get(OfferPayload.SWAP_DEPOSIT_COIN);
        return coin == null || coin.isEmpty() ? AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ : coin;
    }

    /**
     * Checks a swap deposit coin: BTCZ, or the swap's other coin.
     *
     * @throws IllegalArgumentException if it is neither
     */
    public static void checkSwapDepositCoin(String depositCoin, String counterCurrencyCode) {
        if (!AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(depositCoin) && !counterCurrencyCode.equals(depositCoin)) {
            throw new IllegalArgumentException("A swap deposit must be in BTCZ or " + counterCurrencyCode + ", not " + depositCoin);
        }
    }

    /**
     * The coin an offer's reserve transaction is in: the maker's security deposit coin for a swap
     * offer (BTCZ, BTC or LTC), else BTCZ.
     */
    public static String getMakerReserveCoin(Offer offer) {
        return PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId()) ? getMakerSwapDepositCoin(offer.getOfferPayload()) : BTCZ;
    }

    /**
     * The price of BTCZ in the maker's deposit coin that a swap offer's reserve uses, saved when
     * the offer was made, or null if the offer has none.
     */
    @Nullable
    public static Price getSwapDepositRate(OfferPayload offer) {
        Map<String, String> extraData = offer.getExtraDataMap();
        String value = extraData == null ? null : extraData.get(OfferPayload.SWAP_DEPOSIT_RATE);
        if (value == null || value.isEmpty()) return null;
        try {
            long rate = Long.parseLong(value);
            return rate > 0 ? Price.valueOf(offer.getCounterCurrencyCode(), rate) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Checks that a swap offer whose reserve is in the swap coin saved a price for it within 10%
     * of the offer's price now, as the dollar reference price is checked.
     *
     * @throws IllegalArgumentException if it did not
     */
    public static void checkSwapDepositRate(Offer offer) {
        Price rate = getSwapDepositRate(offer.getOfferPayload());
        if (rate == null) throw new IllegalArgumentException("Swap offer " + offer.getId() + " has no price for its " + getMakerReserveCoin(offer) + " deposit");
        Price current = offer.getPrice();
        if (current == null || current.getValue() <= 0) throw new IllegalArgumentException("No current " + offer.getCounterCurrencyCode() + " price to check the swap deposit price against");
        BigDecimal deviation = BigDecimal.valueOf(rate.getValue() - current.getValue()).abs().divide(BigDecimal.valueOf(current.getValue()), 8, RoundingMode.HALF_UP);
        if (deviation.compareTo(MAX_REFERENCE_PRICE_DEVIATION) > 0) {
            throw new IllegalArgumentException("Swap offer's deposit price differs from the current price by more than "
                    + MAX_REFERENCE_PRICE_DEVIATION.movePointRight(2).stripTrailingZeros().toPlainString() + "%");
        }
    }

    /**
     * The penalty an offer's reserve transaction pays, in its reserve coin.
     */
    public static BigInteger getMakerReservePenalty(Offer offer) {
        String coin = getMakerReserveCoin(offer);
        if (BTCZ.equals(coin)) return getMakerPenalty(offer);
        return SwapAmounts.toCoinPayment(getMakerPenalty(offer), getRequiredSwapDepositRate(offer));
    }

    /**
     * The least an offer's reserve transaction must return to the maker, in its reserve coin. For
     * a swap that is the maker's security deposit and fee less the penalty: the coins a swap
     * trades are not reserved, since they go into a swap lock (6d-4), not the escrow.
     */
    public static BigInteger getMakerReserveAmount(Offer offer) {
        if (!PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) return getMinReturnAmount(offer);
        BigInteger securityDeposit = offer.getDirection() == OfferDirection.BUY ? offer.getMaxBuyerSecurityDeposit() : offer.getMaxSellerSecurityDeposit();
        String coin = getMakerReserveCoin(offer);
        if (BTCZ.equals(coin)) return securityDeposit.add(offer.getMaxMakerFee()).subtract(getMakerPenalty(offer));
        Price rate = getRequiredSwapDepositRate(offer);
        return SwapAmounts.toCoin(securityDeposit, rate).add(SwapAmounts.toCoinPayment(offer.getMaxMakerFee(), rate)).subtract(getMakerReservePenalty(offer));
    }

    private static Price getRequiredSwapDepositRate(Offer offer) {
        Price rate = getSwapDepositRate(offer.getOfferPayload());
        if (rate == null) throw new IllegalArgumentException("Swap offer " + offer.getId() + " has no price for its " + getMakerReserveCoin(offer) + " deposit");
        return rate;
    }

    /**
     * The node of a swap coin, which must be ready.
     *
     * @throws IllegalStateException if it is not set up or not ready
     */
    /**
     * Added to an arbitrator's refusal to sign an offer when another arbitrator could sign it, so
     * the maker's app asks another one instead of giving up on the offer.
     */
    public static final String TRY_ANOTHER_ARBITRATOR = "[try another arbitrator]";

    /**
     * A swap coin of the offer (the maker's deposit coin or the coin swapped) that this app reaches
     * through public servers, which can't check deposits as an arbitrator must, or null if none.
     */
    @Nullable
    public String getSwapCoinOnPublicServers(Offer offer) {
        if (swapNodes == null || !PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) return null;
        for (String coin : new String[]{getMakerReserveCoin(offer), offer.getCounterCurrencyCode()}) {
            if (BTCZ.equals(coin)) continue;
            SwapNodeService node;
            try {
                node = swapNodes.get(SwapCoin.valueOf(coin));
            } catch (IllegalArgumentException e) {
                continue; // not a swap coin
            }
            if (node != null && node.getPublicServers() != null) return node.getCoin().getDisplayName();
        }
        return null;
    }

    public SwapNodeService getReadySwapNode(String coin) {
        SwapNodeService node = swapNodes == null ? null : swapNodes.get(SwapCoin.valueOf(coin));
        if (node == null || !node.isConfigured()) throw new IllegalStateException("No " + coin + " node is set up, which a deposit in " + coin + " needs");
        if (!node.isReady()) throw new IllegalStateException(node.getCoin().getDisplayName() + " node is not ready");
        return node;
    }

    /**
     * Checks that an offer carries ExchangeZ's fee rates, security deposits and penalty, and
     * that an offer without a buyer deposit is a private crypto offer.
     *
     * @throws IllegalArgumentException describing the first broken rule
     */
    public static void checkOfferRules(Offer offer) {
        String currencyCode = offer.getCounterCurrencyCode();
        String paymentMethodId = offer.getPaymentMethodId();
        boolean noDepositOffer = offer.hasBuyerAsTakerWithoutDeposit();
        if (noDepositOffer && !offer.isPrivateOffer()) throw new IllegalArgumentException("Offers without a buyer deposit must be private");
        checkPct("maker fee", getMakerFeePct(paymentMethodId, currencyCode, noDepositOffer), offer.getMakerFeePct());
        checkPct("taker fee", getTakerFeePct(paymentMethodId, currencyCode, noDepositOffer), offer.getTakerFeePct());
        checkPct("buyer security deposit", getBuyerSecurityDepositPct(paymentMethodId, currencyCode, noDepositOffer), offer.getBuyerSecurityDepositPct());
        checkPct("seller security deposit", getSellerSecurityDepositPct(paymentMethodId, currencyCode), offer.getSellerSecurityDepositPct());
        if (PaymentMethod.ATOMIC_SWAP_ID.equals(paymentMethodId)) checkSwapDepositCoin(getMakerSwapDepositCoin(offer.getOfferPayload()), currencyCode);
        checkPct("penalty", BtczTradeRules.PENALTY_PCT_OF_DEPOSIT.doubleValue(), offer.getPenaltyFeePct());
    }

    /**
     * Checks the dollar-based rules of an offer using its reference price: the offer's amount
     * and minimum amount must be between $1 and the payment method's maximum.
     *
     * @throws IllegalArgumentException describing the first broken rule
     */
    public static void checkOfferLimits(OfferPayload offer) {
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) throw new IllegalArgumentException("Offer has no valid BTCZ reference price");
        PaymentGroup group = BtczTradeRules.getPaymentGroup(offer.getPaymentMethodId());
        boolean noDepositOffer = offer.isBuyerAsTakerWithoutDeposit();
        boolean privateOffer = offer.isPrivateOffer();
        BtczTradeRules.checkTrade(BigInteger.valueOf(offer.getAmount()), group, noDepositOffer, privateOffer, referencePrice);
        BtczTradeRules.checkTrade(BigInteger.valueOf(offer.getMinAmount()), group, noDepositOffer, privateOffer, referencePrice);
        if (PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) {
            BtczTradeRules.checkSwapBond(BigInteger.valueOf(offer.getMinAmount()), getMakerSwapDepositCoin(offer), referencePrice);
        }
    }

    /**
     * Checks that a swap trade is big enough for a trader's trade bond coin, at the offer's
     * reference price, as the taker and the arbitrator do when the offer is taken.
     *
     * @throws IllegalArgumentException if it is not
     */
    public static void checkSwapBond(OfferPayload offer, BigInteger tradeAmount, String bondCoin) {
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) throw new IllegalArgumentException("Offer has no valid BTCZ reference price");
        BtczTradeRules.checkSwapBond(tradeAmount, bondCoin, referencePrice);
    }

    /**
     * Checks that an offer's reference price is within 10% of the current price from the price servers.
     *
     * @throws IllegalArgumentException if it is not, or if there is no current price to compare with
     */
    public static void checkReferencePriceIsCurrent(OfferPayload offer) {
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) throw new IllegalArgumentException("Offer has no valid BTCZ reference price");
        BigDecimal currentPrice = getCurrentUsdPrice();
        if (currentPrice == null) throw new IllegalArgumentException("No current BTCZ price to check the offer's reference price against");
        BigDecimal deviation = referencePrice.subtract(currentPrice).abs().divide(currentPrice, 8, RoundingMode.HALF_UP);
        if (deviation.compareTo(MAX_REFERENCE_PRICE_DEVIATION) > 0) {
            throw new IllegalArgumentException("Offer's BTCZ reference price $" + referencePrice.toPlainString() + " differs from the current price $"
                    + currentPrice.toPlainString() + " by more than " + MAX_REFERENCE_PRICE_DEVIATION.movePointRight(2).stripTrailingZeros().toPlainString() + "%");
        }
    }

    private static void checkPct(String name, double expected, double actual) {
        if (expected != actual) throw new IllegalArgumentException("Wrong " + name + " percent: expected " + expected + " but got " + actual);
    }

    /**
     * The penalty paid from the maker's security deposit if they back out or cheat.
     */
    public static BigInteger getMakerPenalty(Offer offer) {
        BigInteger securityDeposit = offer.getDirection() == OfferDirection.BUY ? offer.getMaxBuyerSecurityDeposit() : offer.getMaxSellerSecurityDeposit();
        return BtczTradeRules.getPenalty(securityDeposit);
    }

    /**
     * The least amount the reserve transaction must return to the maker: everything the offer
     * needs except the penalty, which the transaction pays out instead.
     */
    public static BigInteger getMinReturnAmount(Offer offer) {
        return offer.getAmountNeeded().subtract(getMakerPenalty(offer));
    }

    // ------------------------------- dollar amounts -------------------------------

    /**
     * Sets where the current BTCZ price in US dollars comes from: a function giving the latest
     * price from the price servers, or null if none is recent.
     */
    public static void setUsdPriceSource(Supplier<BigDecimal> usdPriceSource) {
        USD_PRICE_SOURCE.set(usdPriceSource);
    }

    /**
     * The latest BTCZ price in US dollars from the price servers, or null if none is recent.
     */
    @Nullable
    public static BigDecimal getCurrentUsdPrice() {
        BigDecimal price = USD_PRICE_SOURCE.get().get();
        return price == null || price.signum() <= 0 ? null : price;
    }

    /**
     * The BTCZ price in US dollars the maker saved in an offer, or null if missing or invalid.
     */
    @Nullable
    public static BigDecimal getReferencePrice(OfferPayload offer) {
        Map<String, String> extraData = offer.getExtraDataMap();
        String value = extraData == null ? null : extraData.get(REFERENCE_PRICE_KEY);
        if (value == null) return null;
        try {
            BigDecimal price = new BigDecimal(value);
            return price.signum() > 0 ? price : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The maker's fee for a trade of an offer, within the $0.05 to $7 range for both fees together.
     * Without a reference price only the fee rate applies.
     */
    public static BigInteger getMakerFee(OfferPayload offer, BigInteger tradeAmount) {
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) return HavenoUtils.multiply(tradeAmount, offer.getMakerFeePct());
        return getTradeFees(offer, tradeAmount, referencePrice).getMakerFee();
    }

    public static BigInteger getTakerFee(OfferPayload offer, BigInteger tradeAmount) {
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) return HavenoUtils.multiply(tradeAmount, offer.getTakerFeePct());
        return getTradeFees(offer, tradeAmount, referencePrice).getTakerFee();
    }

    private static BtczTradeRules.TradeFees getTradeFees(OfferPayload offer, BigInteger tradeAmount, BigDecimal referencePrice) {
        return BtczTradeRules.getTradeFees(tradeAmount, BtczTradeRules.getPaymentGroup(offer.getPaymentMethodId()), offer.isBuyerAsTakerWithoutDeposit(), referencePrice);
    }

    /**
     * A trader's security deposit for a trade of an offer: its share of the amount, at least $1.
     * Without a reference price only the share applies.
     */
    public static BigInteger getSecurityDeposit(OfferPayload offer, BigInteger tradeAmount, boolean isBuyer) {
        double pct = isBuyer ? offer.getBuyerSecurityDepositPct() : offer.getSellerSecurityDepositPct();
        BigDecimal referencePrice = getReferencePrice(offer);
        if (referencePrice == null) return HavenoUtils.multiply(tradeAmount, pct);
        PaymentGroup group = BtczTradeRules.getPaymentGroup(offer.getPaymentMethodId());
        return BtczTradeRules.getSecurityDeposit(tradeAmount, group, isBuyer, isBuyer && offer.isBuyerAsTakerWithoutDeposit(), referencePrice);
    }

    /**
     * The largest trade allowed with a payment method at the current price, or zero without a current price.
     */
    public static BigInteger getMaxTradeAmount(String paymentMethodId, boolean noDepositOffer) {
        BigDecimal currentPrice = getCurrentUsdPrice();
        if (currentPrice == null) return BigInteger.ZERO;
        PaymentGroup group = BtczTradeRules.getPaymentGroup(paymentMethodId);
        if (noDepositOffer && !group.isCrypto()) return BigInteger.ZERO;
        return BtczTradeRules.getMaxTradeAmount(group, noDepositOffer, currentPrice);
    }

    /**
     * The smallest trade allowed ($1) at the current price, or null without a current price.
     */
    @Nullable
    public static BigInteger getMinTradeAmount() {
        BigDecimal currentPrice = getCurrentUsdPrice();
        return currentPrice == null ? null : BtczTradeRules.getMinTradeAmount(currentPrice);
    }

    // ------------------------------- addresses -------------------------------

    /**
     * The float fund's address: the fund's published address on mainnet, else the one set with
     * the btczFloatFundAddress option.
     *
     * @throws IllegalStateException if this network has no float fund address
     */
    public String getFloatFundAddress() {
        // on mainnet always the fund's published address: a changed setting would only make every offer and deposit fail
        if (Config.baseCurrencyNetwork().isMainnet()) return BtczTradeRules.FLOAT_FUND_ADDRESS_MAINNET;
        if (!floatFundAddressOption.isEmpty()) return floatFundAddressOption;
        throw new IllegalStateException("No float fund address is set for " + Config.baseCurrencyNetwork() + ": start the app with --" + Config.BTCZ_FLOAT_FUND_ADDRESS);
    }

    /**
     * The BitcoinZ address an arbitrator registered for its share of penalties, if any.
     */
    @Nullable
    public static String getArbitratorPayoutAddress(@Nullable Arbitrator arbitrator) {
        return getArbitratorPayoutAddress(arbitrator, BTCZ);
    }

    /**
     * The address an arbitrator registered for its share of fees and penalties in a coin: BTCZ,
     * or a swap coin (BTC, LTC) for swap traders whose security deposit is in that coin. Null if
     * it registered none, as an arbitrator without that coin's node does.
     */
    @Nullable
    public static String getArbitratorPayoutAddress(@Nullable Arbitrator arbitrator, String coin) {
        if (arbitrator == null || arbitrator.getExtraDataMap() == null) return null;
        String address = arbitrator.getExtraDataMap().get(getArbitratorPayoutAddressKey(coin));
        return address == null || address.isEmpty() ? null : address;
    }

    // key in an arbitrator's extra data holding its address in a coin: btczPayoutAddress, btcPayoutAddress or ltcPayoutAddress
    static String getArbitratorPayoutAddressKey(String coin) {
        return BTCZ.equals(coin) ? ARBITRATOR_PAYOUT_ADDRESS_KEY : coin.toLowerCase(Locale.ROOT) + "PayoutAddress";
    }

    /**
     * The float fund's address in a coin: BTCZ, or a swap coin: the fund's published address on
     * BitcoinZ mainnet, else the one set with the btcFloatFundAddress or ltcFloatFundAddress option.
     *
     * @throws IllegalStateException if none is set
     */
    public String getFloatFundAddress(String coin) {
        if (BTCZ.equals(coin)) return getFloatFundAddress();
        String address = null;
        if (Config.baseCurrencyNetwork() == BaseCurrencyNetwork.BTCZ_MAINNET) {
            if ("BTC".equals(coin)) address = BtczTradeRules.BTC_FLOAT_FUND_ADDRESS_MAINNET;
            if ("LTC".equals(coin)) address = BtczTradeRules.LTC_FLOAT_FUND_ADDRESS_MAINNET;
        } else {
            address = swapFloatFundAddressOptions.get(coin);
        }
        if (address == null) {
            throw new IllegalStateException("No float fund address is set for " + coin + ", which swap fees and penalties in " + coin
                    + " need: start the app with --" + coin.toLowerCase(Locale.ROOT) + "FloatFundAddress");
        }
        return address;
    }

    /**
     * Whether an arbitrator registered a valid BitcoinZ address, so offers can pay it its share of penalties.
     */
    public boolean hasValidPayoutAddress(@Nullable Arbitrator arbitrator) {
        String address = getArbitratorPayoutAddress(arbitrator);
        try {
            return address != null && walletService.isValidAddress(address);
        } catch (RuntimeException e) {
            log.warn("Could not check the BitcoinZ address of arbitrator {}: {}", arbitrator.getNodeAddress(), e.getMessage());
            return false;
        }
    }

    /**
     * Extra data for a new arbitrator registration: a new address in this wallet for its
     * share of penalties, or null when trading Monero.
     */
    @Nullable
    public Map<String, String> createArbitratorExtraData() {
        if (!isBitcoinZ()) return null;
        Map<String, String> extraData = new HashMap<>();
        extraData.put(ARBITRATOR_PAYOUT_ADDRESS_KEY, walletService.getNewAddress());

        // with a swap coin's node, the arbitrator can take swap trades whose deposits are in that coin
        if (swapNodes != null) {
            for (SwapNodeService node : swapNodes.getConfigured()) {
                if (node.getPublicServers() != null) {
                    log.info("{} is reached through public servers, which can't check deposits, so this arbitrator takes no swap deposits in {}",
                            node.getCoin().getDisplayName(), node.getCoinCode());
                    continue;
                }
                if (node.isReady()) extraData.put(getArbitratorPayoutAddressKey(node.getCoinCode()), node.getNewAddress());
                else log.warn("{} node is not ready, so this arbitrator registers no {} address and takes no swap deposits in {}",
                        node.getCoin().getDisplayName(), node.getCoinCode(), node.getCoinCode());
            }
        }
        return extraData;
    }

    /**
     * Where a penalty goes: 2.5% to the arbitrator and the rest to the float fund. A share
     * too small to send (dust) is added to the other share instead.
     */
    public Map<String, BigInteger> getPenaltyOutputs(BigInteger penalty, String arbitratorAddress) {
        return getPenaltyOutputs(penalty, arbitratorAddress, BTCZ);
    }

    /**
     * Where a penalty in a coin goes, as getPenaltyOutputs(BigInteger, String) for BTCZ.
     */
    public Map<String, BigInteger> getPenaltyOutputs(BigInteger penalty, String arbitratorAddress, String coin) {
        return toOutputs(BtczTradeRules.splitPenalty(penalty), arbitratorAddress, coin);
    }

    /**
     * Where a trade fee goes: 85% to the arbitrator and the rest to the float fund. A share
     * too small to send (dust) is added to the other share instead.
     */
    public Map<String, BigInteger> getTradeFeeOutputs(BigInteger tradeFee, String arbitratorAddress) {
        return getTradeFeeOutputs(tradeFee, arbitratorAddress, BTCZ);
    }

    /**
     * Where a trade fee in a coin goes, as getTradeFeeOutputs(BigInteger, String) for BTCZ.
     */
    public Map<String, BigInteger> getTradeFeeOutputs(BigInteger tradeFee, String arbitratorAddress, String coin) {
        return toOutputs(BtczTradeRules.splitTradeFee(tradeFee), arbitratorAddress, coin);
    }

    private Map<String, BigInteger> toOutputs(Shares shares, String arbitratorAddress, String coin) {
        BigInteger arbitratorShare = shares.getArbitrator();
        BigInteger floatFundShare = shares.getFloatFund();

        // a share too small to send goes to the other one; if both are, the larger share takes the whole amount
        if (isDust(arbitratorShare, coin) && isDust(floatFundShare, coin)) {
            if (arbitratorShare.compareTo(floatFundShare) >= 0) {
                arbitratorShare = arbitratorShare.add(floatFundShare);
                floatFundShare = BigInteger.ZERO;
            } else {
                floatFundShare = floatFundShare.add(arbitratorShare);
                arbitratorShare = BigInteger.ZERO;
            }
        } else if (isDust(arbitratorShare, coin)) {
            floatFundShare = floatFundShare.add(arbitratorShare);
            arbitratorShare = BigInteger.ZERO;
        } else if (isDust(floatFundShare, coin)) {
            arbitratorShare = arbitratorShare.add(floatFundShare);
            floatFundShare = BigInteger.ZERO;
        }
        Map<String, BigInteger> outputs = new LinkedHashMap<>();
        addOutput(outputs, getFloatFundAddress(coin), floatFundShare);
        addOutput(outputs, arbitratorAddress, arbitratorShare);
        return outputs;
    }

    private static boolean isDust(BigInteger amount, String coin) {
        return BTCZ.equals(coin) ? BtczFees.isDust(amount) : SwapAmounts.isDust(amount);
    }

    private static void addOutput(Map<String, BigInteger> outputs, String address, BigInteger amount) {
        if (amount.signum() > 0) outputs.merge(address, amount, BigInteger::add);
    }

    // ------------------------------- maker -------------------------------

    /**
     * Reserves the maker's funds for an offer to be signed by the given arbitrator: a signed
     * reserve transaction, kept unsent, that pays the penalty to the float fund and the
     * arbitrator and returns the rest to a new address in this wallet.
     */
    public BtczReserveTx reserve(Offer offer, Arbitrator arbitrator) {
        String coin = getMakerReserveCoin(offer);
        String arbitratorAddress = getArbitratorPayoutAddress(arbitrator, coin);
        if (arbitratorAddress == null) throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no " + coin + " address");
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(getMakerReservePenalty(offer), arbitratorAddress, coin);
        String returnAddress = BTCZ.equals(coin) ? walletService.getNewAddress() : getReadySwapNode(coin).getNewAddress();
        return reservedFundsService.reserve(offer.getId(), coin, getMakerReserveAmount(offer), penaltyOutputs, returnAddress);
    }

    /**
     * Reserves funds under an id, for example a taker's funds for a trade: a signed reserve
     * transaction, kept unsent, that pays the given penalty outputs and returns at least
     * minReturnAmount to the return address.
     */
    public BtczReserveTx reserveFunds(String id, BigInteger minReturnAmount, Map<String, BigInteger> penaltyOutputs, String returnAddress) {
        return reservedFundsService.reserve(id, minReturnAmount, penaltyOutputs, returnAddress);
    }

    /**
     * Reserves funds in a coin (BTCZ, or a swap coin) under an id, as reserveFunds() does in BTCZ.
     */
    public BtczReserveTx reserveFunds(String id, String coin, BigInteger minReturnAmount, Map<String, BigInteger> penaltyOutputs, String returnAddress) {
        return reservedFundsService.reserve(id, coin, minReturnAmount, penaltyOutputs, returnAddress);
    }

    /**
     * Releases the funds reserved for an offer, if any, so the wallet can spend them again.
     */
    public void release(String offerId) {
        reservedFundsService.release(offerId);
    }

    /**
     * Signs an offer's BitcoinZ reserve again if a network upgrade has made its signatures invalid.
     *
     * @see BtczReservedFundsService#signAgainIfStale(String)
     */
    /**
     * Lets a copy of an offer, with another payment method, share the funds reserved for the offer.
     */
    public void shareReserve(String sourceOfferId, String offerId) {
        reservedFundsService.share(sourceOfferId, offerId);
    }

    /**
     * Why an offer can't share the funds reserved for another offer, or null if it can: both must
     * set aside the same amount in the same coin, with the same penalty, so one reserve
     * transaction is valid for both (e.g. Zelle and Cash App, or a BTC and an LTC swap selling
     * BTCZ; not a bank transfer and a crypto payment, whose deposits differ).
     */
    @Nullable
    public static String whyCantShareReserve(Offer sourceOffer, Offer offer) {
        if (sourceOffer.getDirection() != offer.getDirection()) return "it buys where the other sells";
        if (!getMakerReserveCoin(sourceOffer).equals(getMakerReserveCoin(offer))) {
            return "its trade bond is in " + getMakerReserveCoin(offer) + " instead of " + getMakerReserveCoin(sourceOffer);
        }
        if (!getMakerReserveAmount(sourceOffer).equals(getMakerReserveAmount(offer))
                || !getMakerReservePenalty(sourceOffer).equals(getMakerReservePenalty(offer))) {
            return "it needs a different trade bond or trade fee, so a different amount set aside";
        }
        return null;
    }

    public Optional<BtczReservedFunds> signReserveAgainIfStale(String offerId) {
        return reservedFundsService.signAgainIfStale(offerId);
    }

    public boolean hasReservedFunds(String offerId) {
        return reservedFundsService.getReservedFunds(offerId).isPresent();
    }

    /**
     * Picks a random arbitrator that registered a valid BitcoinZ address.
     *
     * @param excluded node addresses of arbitrators not to pick, or null
     * @return the arbitrator, or null if none can be picked
     */
    @Nullable
    public Arbitrator pickArbitrator(Collection<Arbitrator> arbitrators, @Nullable Set<NodeAddress> excluded) {
        List<Arbitrator> candidates = new ArrayList<>();
        for (Arbitrator arbitrator : arbitrators) {
            if (excluded != null && excluded.contains(arbitrator.getNodeAddress())) continue;
            if (hasValidPayoutAddress(arbitrator)) candidates.add(arbitrator);
        }
        return candidates.isEmpty() ? null : candidates.get(RANDOM.nextInt(candidates.size()));
    }

    /**
     * Picks a random arbitrator for an offer: one with a valid BitcoinZ address and, for a swap
     * offer, an address in the maker's deposit coin. Among those, one that also has an address in
     * the swap coin is preferred, so a taker can deposit in either coin.
     */
    @Nullable
    public Arbitrator pickArbitrator(Offer offer, Collection<Arbitrator> arbitrators, @Nullable Set<NodeAddress> excluded) {
        if (!PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) return pickArbitrator(arbitrators, excluded);
        String makerCoin = getMakerReserveCoin(offer);
        List<Arbitrator> candidates = new ArrayList<>();
        List<Arbitrator> preferred = new ArrayList<>();
        for (Arbitrator arbitrator : arbitrators) {
            if (excluded != null && excluded.contains(arbitrator.getNodeAddress())) continue;
            if (!hasValidPayoutAddress(arbitrator) || getArbitratorPayoutAddress(arbitrator, makerCoin) == null) continue;
            candidates.add(arbitrator);
            if (getArbitratorPayoutAddress(arbitrator, offer.getCounterCurrencyCode()) != null) preferred.add(arbitrator);
        }
        List<Arbitrator> pool = preferred.isEmpty() ? candidates : preferred;
        return pool.isEmpty() ? null : pool.get(RANDOM.nextInt(pool.size()));
    }

    /**
     * Finds the arbitrator a reserve transaction pays its share of the penalty to, so the same
     * arbitrator can sign the offer again.
     */
    @Nullable
    public Arbitrator findPaidArbitrator(String reserveTxHex, Collection<Arbitrator> arbitrators) {
        return findPaidArbitrator(reserveTxHex, BTCZ, arbitrators);
    }

    /**
     * Finds the arbitrator a reserve transaction in a coin pays its share of the penalty to.
     */
    @Nullable
    public Arbitrator findPaidArbitrator(String reserveTxHex, String coin, Collection<Arbitrator> arbitrators) {
        if (!BTCZ.equals(coin)) {
            Set<String> addresses = new HashSet<>(getReadySwapNode(coin).getOutputAddresses(reserveTxHex));
            for (Arbitrator arbitrator : arbitrators) {
                String address = getArbitratorPayoutAddress(arbitrator, coin);
                if (address != null && addresses.contains(address)) return arbitrator;
            }
            return null;
        }
        Set<String> addresses = getOutputAddresses(reserveTxHex);
        for (Arbitrator arbitrator : arbitrators) {
            String address = getArbitratorPayoutAddress(arbitrator);
            if (address != null && addresses.contains(address)) return arbitrator;
        }
        return null;
    }

    /**
     * The address in this wallet that a reserve transaction returns the maker's funds to.
     */
    public String getReturnAddress(String reserveTxHex) {
        return getReturnAddress(reserveTxHex, BTCZ);
    }

    /**
     * The address of this app's wallet in a coin that a reserve transaction in that coin returns funds to.
     */
    public String getReturnAddress(String reserveTxHex, String coin) {
        if (!BTCZ.equals(coin)) {
            SwapNodeService node = getReadySwapNode(coin);
            for (String address : node.getOutputAddresses(reserveTxHex)) {
                if (node.isMine(address)) return address;
            }
            throw new IllegalArgumentException("The " + coin + " reserve tx returns no funds to this app's wallet");
        }
        for (String address : getOutputAddresses(reserveTxHex)) {
            if (walletService.isMine(address)) return address;
        }
        throw new IllegalArgumentException("The reserve tx returns no funds to this wallet");
    }

    private Set<String> getOutputAddresses(String txHex) {
        Set<String> addresses = new LinkedHashSet<>();
        JsonObject tx = walletService.decodeRawTransaction(txHex);
        for (JsonElement output : tx.getAsJsonArray("vout")) {
            JsonObject script = output.getAsJsonObject().getAsJsonObject("scriptPubKey");
            if (!script.has("addresses")) continue;
            for (JsonElement address : script.getAsJsonArray("addresses")) addresses.add(address.getAsString());
        }
        return addresses;
    }

    /**
     * The address to fund offers at: an address of this wallet that has not received coins yet.
     */
    public String getFundingAddress() {
        return walletService.getUnusedReceiveAddress();
    }

    /**
     * The wallet's confirmed coins that are not reserved for other offers.
     */
    public BigInteger getAvailableBalance() {
        return walletService.getAvailableBalance();
    }

    /**
     * Enough funds to reserve an offer: everything it needs plus the reserve transaction's fee.
     */
    public boolean hasEnoughFunds(Offer offer) {
        if (!PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) {
            return walletService.getAvailableBalance().compareTo(offer.getAmountNeeded().add(BtczFees.DEFAULT_FEE)) >= 0;
        }

        // a swap needs the deposit and fee in the deposit coin, and the coins it trades in the coin they are locked in
        Map<String, BigInteger> needed = new HashMap<>();
        String reserveCoin = getMakerReserveCoin(offer);
        needed.merge(reserveCoin, getMakerReserveAmount(offer).add(getMakerReservePenalty(offer)), BigInteger::add);
        if (offer.getDirection() == OfferDirection.SELL) needed.merge(BTCZ, offer.getAmount(), BigInteger::add);
        else needed.merge(offer.getCounterCurrencyCode(), BigInteger.valueOf(offer.getVolume().getValue()), BigInteger::add);
        for (Map.Entry<String, BigInteger> need : needed.entrySet()) {
            if (BTCZ.equals(need.getKey())) {
                if (walletService.getAvailableBalance().compareTo(need.getValue().add(BtczFees.DEFAULT_FEE)) < 0) return false;
            } else {
                SwapNodeService node = swapNodes == null ? null : swapNodes.get(SwapCoin.valueOf(need.getKey()));
                if (node == null || !node.isReady()) return false;
                if (BigInteger.valueOf(node.getAvailableBalance()).compareTo(need.getValue().add(SWAP_FEE_MARGIN)) < 0) return false;
            }
        }
        return true;
    }

    // left over in a swap coin for the network fees of its reserve transaction and swap lock
    private static final BigInteger SWAP_FEE_MARGIN = BigInteger.valueOf(10_000);

    // ------------------------------- arbitrator -------------------------------

    /**
     * Checks a maker's reserve transaction before this arbitrator signs their offer: it must
     * spend confirmed, unspent funds of the maker, pay the offer's penalty to the float fund
     * and to this arbitrator's registered address, and return the rest to the maker.
     *
     * @param registeredArbitrator this node's arbitrator registration
     * @param reserveTxKeyImages the outputs the offer claims to reserve, as given by toKeyImages()
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczReserveTx verifyReserveTx(Offer offer,
                                         Arbitrator registeredArbitrator,
                                         String reserveTxHash,
                                         String reserveTxHex,
                                         List<String> reserveTxKeyImages,
                                         String returnAddress) {
        String coin = getMakerReserveCoin(offer);
        String arbitratorAddress = getArbitratorPayoutAddress(registeredArbitrator, coin);
        if (arbitratorAddress == null) {
            if (BTCZ.equals(coin)) throw new IllegalStateException("This arbitrator registered no BitcoinZ address, so it cannot sign BitcoinZ offers");
            throw new IllegalArgumentException("This arbitrator registered no " + coin + " address, so it cannot sign swap offers with a deposit in " + coin);
        }
        BtczReserveTx reserveTx;
        Map<String, BigInteger> penaltyOutputs;
        if (BTCZ.equals(coin)) {
            penaltyOutputs = getPenaltyOutputs(getMakerReservePenalty(offer), arbitratorAddress);
            reserveTx = walletService.verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress, getMakerReserveAmount(offer), MIN_RESERVE_CONFIRMATIONS);
        } else {
            checkSwapDepositRate(offer);
            penaltyOutputs = getPenaltyOutputs(getMakerReservePenalty(offer), arbitratorAddress, coin);
            reserveTx = getReadySwapNode(coin).verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress, getMakerReserveAmount(offer), MIN_RESERVE_CONFIRMATIONS);
        }
        if (!reserveTx.getTxid().equalsIgnoreCase(reserveTxHash)) {
            throw new IllegalArgumentException("Reserve tx id " + reserveTx.getTxid() + " does not match the claimed id " + reserveTxHash);
        }
        if (reserveTxKeyImages == null || !toKeyImageSet(reserveTxKeyImages).equals(toKeyImageSet(toKeyImages(reserveTx.getInputs(), coin)))) {
            throw new IllegalArgumentException("The offer's reserved outputs do not match the reserve tx inputs");
        }
        log.info("Verified {} reserve tx {} for offer {}: penalty outputs {}, returns {} to {}",
                coin, reserveTx.getTxid(), offer.getId(), penaltyOutputs, BtczAmounts.format(reserveTx.getReturnAmount()), returnAddress);
        return reserveTx;
    }

    /**
     * Broadcasts a trader's reserve transaction as their penalty, on whichever chain it is in:
     * BitcoinZ, or a swap coin's chain for a swap trader whose deposit is in that coin, which
     * this app's node of that coin accepts.
     *
     * @return the coin and the transaction id, as "BTC:txid", or just the id on BitcoinZ
     * @throws IllegalArgumentException if no node takes it
     */
    public String broadcastReserveTx(String reserveTxHex) {
        // BitcoinZ transactions are Zcash version 4 transactions, whose header reads 04000080
        if (reserveTxHex.toLowerCase(Locale.ROOT).startsWith("04000080")) return walletService.sendRawTransaction(reserveTxHex);
        List<String> reasons = new ArrayList<>();
        if (swapNodes != null) {
            for (SwapNodeService node : swapNodes.getConfigured()) {
                if (!node.isReady()) {
                    reasons.add(node.getCoin().getDisplayName() + " node is not ready");
                    continue;
                }
                String reason = node.testAccept(reserveTxHex);
                if (reason == null) return node.getCoinCode() + ":" + node.broadcast(reserveTxHex);
                reasons.add(node.getCoin().getDisplayName() + " node: " + reason);
            }
        }
        throw new IllegalArgumentException("No node accepts the reserve tx" + (reasons.isEmpty() ? " (no Bitcoin or Litecoin node is set up)" : ": " + String.join("; ", reasons)));
    }

    // ------------------------------- reserved outputs as key images -------------------------------

    /**
     * Offers list the outputs their reserve transaction spends in the field Monero uses for key
     * images, written as "txid:vout".
     */
    public static List<String> toKeyImages(Collection<BtczOutpoint> outpoints) {
        return toKeyImages(outpoints, BTCZ);
    }

    /**
     * Reserved outputs in a coin as "key images": "txid:vout" for BTCZ, and with the coin in
     * front ("BTC:txid:vout") for a swap coin, so whoever checks them asks the right node.
     */
    public static List<String> toKeyImages(Collection<BtczOutpoint> outpoints, String coin) {
        String prefix = BTCZ.equals(coin) ? "" : coin + ":";
        List<String> keyImages = new ArrayList<>();
        for (BtczOutpoint outpoint : outpoints) keyImages.add(prefix + outpoint.getTxid().toLowerCase() + ":" + outpoint.getVout());
        return keyImages;
    }

    /**
     * The coin of a reserved output's "key image": BTCZ, or the swap coin in front of it.
     */
    public static String getKeyImageCoin(String keyImage) {
        int first = keyImage.indexOf(':');
        return first >= 0 && keyImage.indexOf(':', first + 1) >= 0 ? keyImage.substring(0, first) : BTCZ;
    }

    /**
     * Which of the given reserved outputs ("txid:vout", see toKeyImages()) are spent, counting
     * spends waiting in the mempool, or do not exist.
     */
    public Set<String> getSpentKeyImages(Collection<String> keyImages) {
        Map<String, Map<BtczOutpoint, String>> byCoin = new LinkedHashMap<>();
        for (String keyImage : keyImages) byCoin.computeIfAbsent(getKeyImageCoin(keyImage), coin -> new LinkedHashMap<>()).put(toOutpoint(keyImage), keyImage);
        Set<String> spent = new HashSet<>();
        for (Map.Entry<String, Map<BtczOutpoint, String>> coinOutpoints : byCoin.entrySet()) {
            Map<BtczOutpoint, String> outpoints = coinOutpoints.getValue();
            List<BtczOutpoint> spentOutpoints;
            if (BTCZ.equals(coinOutpoints.getKey())) {
                spentOutpoints = walletService.getSpentOutputs(outpoints.keySet());
            } else {
                // without that coin's node, this app cannot tell, and takes such offers' funds as unspent
                SwapNodeService node = getSwapNodeOrNull(coinOutpoints.getKey());
                if (node == null || !node.isReady()) continue;
                spentOutpoints = node.getSpentOutputs(outpoints.keySet());
            }
            for (BtczOutpoint outpoint : spentOutpoints) spent.add(outpoints.get(outpoint));
        }
        return spent;
    }

    @Nullable
    private SwapNodeService getSwapNodeOrNull(String coin) {
        if (swapNodes == null) return null;
        try {
            return swapNodes.get(SwapCoin.valueOf(coin));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The outputs that reserved-output "key images" ("txid:vout") refer to.
     */
    public static List<BtczOutpoint> toOutpoints(Collection<String> keyImages) {
        List<BtczOutpoint> outpoints = new ArrayList<>();
        for (String keyImage : keyImages) outpoints.add(toOutpoint(keyImage));
        return outpoints;
    }

    private static BtczOutpoint toOutpoint(String keyImage) {
        if (!BTCZ.equals(getKeyImageCoin(keyImage))) keyImage = keyImage.substring(keyImage.indexOf(':') + 1);
        int colon = keyImage.lastIndexOf(':');
        if (colon <= 0) throw new IllegalArgumentException("Not a reserved output: " + keyImage);
        return new BtczOutpoint(keyImage.substring(0, colon), Integer.parseInt(keyImage.substring(colon + 1)));
    }

    private static Set<String> toKeyImageSet(Collection<String> keyImages) {
        Set<String> set = new HashSet<>();
        for (String keyImage : keyImages) set.add(keyImage.toLowerCase());
        return set;
    }
}
