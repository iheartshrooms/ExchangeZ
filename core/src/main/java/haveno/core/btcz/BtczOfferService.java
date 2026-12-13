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
import haveno.common.config.Config;
import haveno.core.btcz.BtczTradeRules.PaymentGroup;
import haveno.core.btcz.BtczTradeRules.Shares;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.CurrencyUtil;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.network.p2p.NodeAddress;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * The BitcoinZ side of placing an offer: the fees and security deposits an offer must carry,
 * reserving the maker's funds with a reserve transaction whose penalty goes to the float fund
 * and the arbitrator, and the arbitrator's check of that transaction before signing the offer.
 *
 * Limits set in US dollars (the $0.05 to $7 fee range, the $1 deposit minimum and the trade
 * size limits) need a price both maker and arbitrator agree on, so they are not checked here yet.
 */
@Slf4j
public class BtczOfferService {

    // key in an arbitrator's extra data holding the BitcoinZ address that receives its share of penalties
    public static final String ARBITRATOR_PAYOUT_ADDRESS_KEY = "btczPayoutAddress";

    // the arbitrator only signs an offer whose reserved funds are confirmed
    public static final int MIN_RESERVE_CONFIRMATIONS = 1;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BtczWalletService walletService;
    private final BtczReservedFundsService reservedFundsService;
    private final String floatFundAddressOption;

    public BtczOfferService(BtczWalletService walletService,
                            BtczReservedFundsService reservedFundsService,
                            String floatFundAddressOption) {
        this.walletService = walletService;
        this.reservedFundsService = reservedFundsService;
        this.floatFundAddressOption = floatFundAddressOption == null ? "" : floatFundAddressOption.trim();
    }

    /**
     * Whether this app trades BitcoinZ rather than Monero.
     */
    public static boolean isBitcoinZ() {
        return !Config.baseCurrencyNetwork().isMonero();
    }

    // ------------------------------- offer rules -------------------------------

    // fees and deposits depend only on whether the other side of the trade is a crypto currency
    private static PaymentGroup getFeeGroup(String counterCurrencyCode) {
        return CurrencyUtil.isCryptoCurrency(counterCurrencyCode) ? PaymentGroup.CRYPTO : PaymentGroup.BANK_AND_APPS;
    }

    /**
     * The maker's fee rate. In a no-deposit offer the maker pays the taker's fee too.
     */
    public static double getMakerFeePct(String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        if (noDepositOffer) return BtczTradeRules.MAKER_FEE_PCT.add(BtczTradeRules.getTakerFeePct(group)).doubleValue();
        return BtczTradeRules.MAKER_FEE_PCT.doubleValue();
    }

    public static double getTakerFeePct(String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        return noDepositOffer ? 0d : BtczTradeRules.getTakerFeePct(group).doubleValue();
    }

    public static double getBuyerSecurityDepositPct(String counterCurrencyCode, boolean noDepositOffer) {
        PaymentGroup group = getFeeGroup(counterCurrencyCode);
        checkNoDepositAllowed(group, noDepositOffer);
        return BtczTradeRules.getSecurityDepositPct(group, true, noDepositOffer).doubleValue();
    }

    public static double getSellerSecurityDepositPct(String counterCurrencyCode) {
        return BtczTradeRules.getSecurityDepositPct(getFeeGroup(counterCurrencyCode), false, false).doubleValue();
    }

    private static void checkNoDepositAllowed(PaymentGroup group, boolean noDepositOffer) {
        if (noDepositOffer && !group.isCrypto()) throw new IllegalArgumentException("Offers without a buyer deposit are only allowed for crypto trades");
    }

    /**
     * Checks that an offer carries ExchangeZ's fee rates, security deposits and penalty, and
     * that an offer without a buyer deposit is a private crypto offer.
     *
     * @throws IllegalArgumentException describing the first broken rule
     */
    public static void checkOfferRules(Offer offer) {
        String currencyCode = offer.getCounterCurrencyCode();
        boolean noDepositOffer = offer.hasBuyerAsTakerWithoutDeposit();
        if (noDepositOffer && !offer.isPrivateOffer()) throw new IllegalArgumentException("Offers without a buyer deposit must be private");
        checkPct("maker fee", getMakerFeePct(currencyCode, noDepositOffer), offer.getMakerFeePct());
        checkPct("taker fee", getTakerFeePct(currencyCode, noDepositOffer), offer.getTakerFeePct());
        checkPct("buyer security deposit", getBuyerSecurityDepositPct(currencyCode, noDepositOffer), offer.getBuyerSecurityDepositPct());
        checkPct("seller security deposit", getSellerSecurityDepositPct(currencyCode), offer.getSellerSecurityDepositPct());
        checkPct("penalty", BtczTradeRules.PENALTY_PCT_OF_DEPOSIT.doubleValue(), offer.getPenaltyFeePct());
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

    // ------------------------------- addresses -------------------------------

    /**
     * The float fund's address: set with the btczFloatFundAddress option, or the fund's
     * published address on mainnet.
     *
     * @throws IllegalStateException if this network has no float fund address
     */
    public String getFloatFundAddress() {
        if (!floatFundAddressOption.isEmpty()) return floatFundAddressOption;
        if (Config.baseCurrencyNetwork().isMainnet()) return BtczTradeRules.FLOAT_FUND_ADDRESS_MAINNET;
        throw new IllegalStateException("No float fund address is set for " + Config.baseCurrencyNetwork() + ": start the app with --" + Config.BTCZ_FLOAT_FUND_ADDRESS);
    }

    /**
     * The BitcoinZ address an arbitrator registered for its share of penalties, if any.
     */
    @Nullable
    public static String getArbitratorPayoutAddress(@Nullable Arbitrator arbitrator) {
        if (arbitrator == null || arbitrator.getExtraDataMap() == null) return null;
        String address = arbitrator.getExtraDataMap().get(ARBITRATOR_PAYOUT_ADDRESS_KEY);
        return address == null || address.isEmpty() ? null : address;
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
        return extraData;
    }

    /**
     * Where a penalty goes: 2.5% to the arbitrator and the rest to the float fund. A share
     * too small to send (dust) is added to the other share instead.
     */
    public Map<String, BigInteger> getPenaltyOutputs(BigInteger penalty, String arbitratorAddress) {
        Shares shares = BtczTradeRules.splitPenalty(penalty);
        BigInteger arbitratorShare = shares.getArbitrator();
        BigInteger floatFundShare = shares.getFloatFund();
        if (BtczFees.isDust(arbitratorShare)) {
            floatFundShare = floatFundShare.add(arbitratorShare);
            arbitratorShare = BigInteger.ZERO;
        } else if (BtczFees.isDust(floatFundShare)) {
            arbitratorShare = arbitratorShare.add(floatFundShare);
            floatFundShare = BigInteger.ZERO;
        }
        Map<String, BigInteger> outputs = new LinkedHashMap<>();
        addOutput(outputs, getFloatFundAddress(), floatFundShare);
        addOutput(outputs, arbitratorAddress, arbitratorShare);
        return outputs;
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
        String arbitratorAddress = getArbitratorPayoutAddress(arbitrator);
        if (arbitratorAddress == null) throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no BitcoinZ address");
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(getMakerPenalty(offer), arbitratorAddress);
        String returnAddress = walletService.getNewAddress();
        return reservedFundsService.reserve(offer.getId(), getMinReturnAmount(offer), penaltyOutputs, returnAddress);
    }

    /**
     * Releases the funds reserved for an offer, if any, so the wallet can spend them again.
     */
    public void release(String offerId) {
        reservedFundsService.release(offerId);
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
     * Finds the arbitrator a reserve transaction pays its share of the penalty to, so the same
     * arbitrator can sign the offer again.
     */
    @Nullable
    public Arbitrator findPaidArbitrator(String reserveTxHex, Collection<Arbitrator> arbitrators) {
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
     * Enough funds to reserve an offer: everything it needs plus the reserve transaction's fee.
     */
    public boolean hasEnoughFunds(Offer offer) {
        return walletService.getAvailableBalance().compareTo(offer.getAmountNeeded().add(BtczFees.DEFAULT_FEE)) >= 0;
    }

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
        String arbitratorAddress = getArbitratorPayoutAddress(registeredArbitrator);
        if (arbitratorAddress == null) throw new IllegalStateException("This arbitrator registered no BitcoinZ address, so it cannot sign BitcoinZ offers");
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(getMakerPenalty(offer), arbitratorAddress);
        BtczReserveTx reserveTx = walletService.verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress,
                getMinReturnAmount(offer), MIN_RESERVE_CONFIRMATIONS);
        if (!reserveTx.getTxid().equalsIgnoreCase(reserveTxHash)) {
            throw new IllegalArgumentException("Reserve tx id " + reserveTx.getTxid() + " does not match the claimed id " + reserveTxHash);
        }
        if (reserveTxKeyImages == null || !toKeyImageSet(reserveTxKeyImages).equals(toKeyImageSet(toKeyImages(reserveTx.getInputs())))) {
            throw new IllegalArgumentException("The offer's reserved outputs do not match the reserve tx inputs");
        }
        log.info("Verified BitcoinZ reserve tx {} for offer {}: penalty outputs {}, returns {} to {}",
                reserveTx.getTxid(), offer.getId(), penaltyOutputs, BtczAmounts.format(reserveTx.getReturnAmount()), returnAddress);
        return reserveTx;
    }

    // ------------------------------- reserved outputs as key images -------------------------------

    /**
     * Offers list the outputs their reserve transaction spends in the field Monero uses for key
     * images, written as "txid:vout".
     */
    public static List<String> toKeyImages(Collection<BtczOutpoint> outpoints) {
        List<String> keyImages = new ArrayList<>();
        for (BtczOutpoint outpoint : outpoints) keyImages.add(outpoint.getTxid().toLowerCase() + ":" + outpoint.getVout());
        return keyImages;
    }

    /**
     * Which of the given reserved outputs ("txid:vout", see toKeyImages()) are spent, counting
     * spends waiting in the mempool, or do not exist.
     */
    public Set<String> getSpentKeyImages(Collection<String> keyImages) {
        Map<BtczOutpoint, String> outpoints = new LinkedHashMap<>();
        for (String keyImage : keyImages) outpoints.put(toOutpoint(keyImage), keyImage);
        Set<String> spent = new HashSet<>();
        for (BtczOutpoint outpoint : walletService.getSpentOutputs(outpoints.keySet())) spent.add(outpoints.get(outpoint));
        return spent;
    }

    private static BtczOutpoint toOutpoint(String keyImage) {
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
