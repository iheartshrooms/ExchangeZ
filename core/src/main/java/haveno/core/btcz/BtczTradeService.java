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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haveno.core.btcz.model.BtczDepositTx;
import haveno.core.btcz.model.BtczMultisigAddress;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczPrevOutput;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczSignResult;
import haveno.core.btcz.model.BtczUnspentOutput;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.rpc.BtczRpcException;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.monetary.Price;
import haveno.core.offer.OfferPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.swap.SwapAmounts;
import haveno.core.swap.SwapDepositTx;
import haveno.core.swap.SwapNodeService;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * The BitcoinZ transactions of a trade: the 2-of-3 escrow of buyer, seller and arbitrator,
 * each trader's deposit into it, and the payout from it.
 *
 * Each trader deposits from the outputs they reserved for the trade. The seller locks the
 * trade amount plus their security deposit, the buyer their security deposit, and each pays
 * their trade fee (85% to the arbitrator, 15% to the float fund) in the same transaction. The
 * arbitrator checks both deposits against its own node before broadcasting them together.
 *
 * Amounts come from the offer and its reference price (see BtczOfferService), so every party
 * works out the same numbers.
 */
@Slf4j
public class BtczTradeService {

    // the escrow needs 2 of its 3 keys (buyer, seller, arbitrator) to pay out
    public static final int ESCROW_REQUIRED_SIGNATURES = 2;

    // the arbitrator only accepts deposits from confirmed reserved outputs
    public static final int MIN_DEPOSIT_INPUT_CONFIRMATIONS = 1;

    // how many recent wallet transactions findEscrowSpend() looks through
    private static final int ESCROW_SPEND_SEARCH_DEPTH = 500;

    // confirmations coins sent to an escrow beyond its deposits need before a dispute payout spends them, as for the deposits
    public static final int EXTRA_ESCROW_OUTPUT_CONFIRMATIONS = 5;

    private final BtczWalletService walletService;
    private final BtczOfferService offerService;

    public BtczTradeService(BtczWalletService walletService, BtczOfferService offerService) {
        this.walletService = walletService;
        this.offerService = offerService;
    }

    // ------------------------------- amounts -------------------------------

    /**
     * What a trader locks in escrow: the buyer their security deposit, the seller the trade
     * amount plus their security deposit.
     */
    public static BigInteger getEscrowAmount(OfferPayload offer, BigInteger tradeAmount, boolean isBuyer) {
        BigInteger securityDeposit = BtczOfferService.getSecurityDeposit(offer, tradeAmount, isBuyer);
        return isBuyer ? securityDeposit : tradeAmount.add(securityDeposit);
    }

    /**
     * A trader's trade fee for a trade of an offer, within the $0.05 to $7 range for both fees together.
     */
    public static BigInteger getTradeFee(OfferPayload offer, BigInteger tradeAmount, boolean isMaker) {
        return isMaker ? BtczOfferService.getMakerFee(offer, tradeAmount) : BtczOfferService.getTakerFee(offer, tradeAmount);
    }

    /**
     * Where a trader's trade fee goes: 85% to the trade's arbitrator, 15% to the float fund.
     * Empty if the trader pays no fee.
     */
    public Map<String, BigInteger> getTradeFeeOutputs(BigInteger tradeFee, Arbitrator arbitrator) {
        if (tradeFee.signum() == 0) return Map.of();
        String arbitratorAddress = BtczOfferService.getArbitratorPayoutAddress(arbitrator);
        if (arbitratorAddress == null) throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no BitcoinZ address");
        return offerService.getTradeFeeOutputs(tradeFee, arbitratorAddress);
    }

    /**
     * The payout when a trade completes: the buyer gets the trade amount and their security
     * deposit back, the seller their security deposit, and they share the network fee, the
     * buyer paying any odd atomic unit.
     */
    public static Map<String, BigInteger> getPayoutOutputs(OfferPayload offer,
                                                           BigInteger tradeAmount,
                                                           String buyerAddress,
                                                           String sellerAddress,
                                                           BigInteger networkFee) {
        if (buyerAddress.equals(sellerAddress)) throw new IllegalArgumentException("Buyer and seller payout addresses must differ");
        BigInteger sellerFeeShare = networkFee.divide(BigInteger.TWO);
        BigInteger buyerFeeShare = networkFee.subtract(sellerFeeShare);
        Map<String, BigInteger> outputs = new LinkedHashMap<>();
        outputs.put(buyerAddress, tradeAmount.add(BtczOfferService.getSecurityDeposit(offer, tradeAmount, true)).subtract(buyerFeeShare));
        outputs.put(sellerAddress, BtczOfferService.getSecurityDeposit(offer, tradeAmount, false).subtract(sellerFeeShare));
        return outputs;
    }

    // ------------------------------- taker's reserve -------------------------------

    /**
     * The penalty paid from a trader's security deposit if they back out before the trade starts.
     */
    public static BigInteger getTradePenalty(OfferPayload offer, BigInteger tradeAmount, boolean isBuyer) {
        return BtczTradeRules.getPenalty(BtczOfferService.getSecurityDeposit(offer, tradeAmount, isBuyer));
    }

    /**
     * The least a taker's reserve transaction must return to them: their escrow amount and
     * trade fee, less the penalty the reserve transaction pays out instead.
     */
    public static BigInteger getTakerMinReturnAmount(OfferPayload offer, BigInteger tradeAmount, boolean isBuyer) {
        return getEscrowAmount(offer, tradeAmount, isBuyer).add(getTradeFee(offer, tradeAmount, false)).subtract(getTradePenalty(offer, tradeAmount, isBuyer));
    }

    /**
     * Reserves a taker's funds for a trade, with the penalty going to the float fund and the
     * offer's arbitrator, and the rest returning to the given address of this wallet.
     */
    public BtczReserveTx reserveTakerFunds(String tradeId, OfferPayload offer, BigInteger tradeAmount, boolean isBuyer, Arbitrator arbitrator, String returnAddress) {
        return reserveTakerFunds(tradeId, offer, tradeAmount, null, isBuyer, arbitrator, BtczOfferService.BTCZ, returnAddress);
    }

    /**
     * Reserves a taker's funds in a coin: BTCZ, or for a swap taker whose security deposit is in
     * the swap coin, that coin, converted at the trade price.
     *
     * @param tradePrice the trade's price, needed for a reserve in a swap coin
     */
    public BtczReserveTx reserveTakerFunds(String tradeId, OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer,
                                           Arbitrator arbitrator, String coin, String returnAddress) {
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(offer, tradeAmount, tradePrice, isBuyer, arbitrator, coin);

        // a reservation left by an earlier attempt to take this offer is stale, since that attempt has ended
        offerService.release(tradeId);
        return offerService.reserveFunds(tradeId, coin, getTakerReserveAmount(offer, tradeAmount, tradePrice, isBuyer, coin), penaltyOutputs, returnAddress);
    }

    /**
     * The penalty a taker's reserve transaction pays, in its coin.
     */
    public static BigInteger getTakerReservePenalty(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer, String coin) {
        BigInteger penalty = getTradePenalty(offer, tradeAmount, isBuyer);
        return BtczOfferService.BTCZ.equals(coin) ? penalty : SwapAmounts.toCoinPayment(penalty, tradePrice);
    }

    /**
     * The least a taker's reserve transaction must return to them, in its coin. For a swap that
     * is their security deposit and fee less the penalty: the coins a swap trades go into a swap
     * lock (6d-4), not the escrow, and are not reserved.
     */
    public static BigInteger getTakerReserveAmount(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer, String coin) {
        if (!PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getPaymentMethodId())) {
            if (!BtczOfferService.BTCZ.equals(coin)) throw new IllegalArgumentException("Only swap trades reserve funds in " + coin);
            return getTakerMinReturnAmount(offer, tradeAmount, isBuyer);
        }
        BigInteger securityDeposit = BtczOfferService.getSecurityDeposit(offer, tradeAmount, isBuyer);
        BigInteger tradeFee = getTradeFee(offer, tradeAmount, false);
        if (BtczOfferService.BTCZ.equals(coin)) return securityDeposit.add(tradeFee).subtract(getTradePenalty(offer, tradeAmount, isBuyer));
        return SwapAmounts.toCoin(securityDeposit, tradePrice).add(SwapAmounts.toCoinPayment(tradeFee, tradePrice))
                .subtract(getTakerReservePenalty(offer, tradeAmount, tradePrice, isBuyer, coin));
    }

    /**
     * Frees the outputs a trader reserved for the trade, once its deposit spends them or the trade
     * fails before the deposit is published.
     */
    public void releaseReservedFunds(String tradeId) {
        offerService.release(tradeId);
    }

    /**
     * Checks a taker's reserve transaction, as the arbitrator does before starting the trade.
     *
     * @param arbitrator this node's arbitrator registration
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczReserveTx verifyTakerReserve(OfferPayload offer,
                                            BigInteger tradeAmount,
                                            boolean isBuyer,
                                            Arbitrator arbitrator,
                                            String reserveTxHash,
                                            String reserveTxHex,
                                            String returnAddress) {
        return verifyTakerReserve(offer, tradeAmount, null, isBuyer, arbitrator, BtczOfferService.BTCZ, reserveTxHash, reserveTxHex, returnAddress);
    }

    /**
     * Checks a taker's reserve transaction in a coin: BTCZ, or the swap coin of a swap taker whose
     * security deposit is in it, with amounts at the trade price.
     */
    public BtczReserveTx verifyTakerReserve(OfferPayload offer,
                                            BigInteger tradeAmount,
                                            @Nullable Price tradePrice,
                                            boolean isBuyer,
                                            Arbitrator arbitrator,
                                            String coin,
                                            String reserveTxHash,
                                            String reserveTxHex,
                                            String returnAddress) {
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(offer, tradeAmount, tradePrice, isBuyer, arbitrator, coin);
        BigInteger reserveAmount = getTakerReserveAmount(offer, tradeAmount, tradePrice, isBuyer, coin);
        BtczReserveTx reserveTx = BtczOfferService.BTCZ.equals(coin)
                ? walletService.verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress, reserveAmount, BtczOfferService.MIN_RESERVE_CONFIRMATIONS)
                : offerService.getReadySwapNode(coin).verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress, reserveAmount, BtczOfferService.MIN_RESERVE_CONFIRMATIONS);
        if (!reserveTx.getTxid().equalsIgnoreCase(reserveTxHash)) {
            throw new IllegalArgumentException("Reserve tx id " + reserveTx.getTxid() + " does not match the claimed id " + reserveTxHash);
        }
        return reserveTx;
    }

    private Map<String, BigInteger> getPenaltyOutputs(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer,
                                                      Arbitrator arbitrator, String coin) {
        String arbitratorAddress = BtczOfferService.getArbitratorPayoutAddress(arbitrator, coin);
        if (arbitratorAddress == null) {
            throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no " + (BtczOfferService.BTCZ.equals(coin) ? "BitcoinZ" : coin) + " address");
        }
        return offerService.getPenaltyOutputs(getTakerReservePenalty(offer, tradeAmount, tradePrice, isBuyer, coin), arbitratorAddress, coin);
    }

    // ------------------------------- escrow -------------------------------

    /**
     * A new public key of this wallet, this party's key in a trade's escrow.
     */
    public String getNewEscrowKey() {
        return walletService.getNewPublicKey();
    }

    /**
     * A new address of this wallet, for a trade's payout and the change of its deposit.
     */
    public String getNewAddress() {
        return walletService.getNewAddress();
    }

    public boolean isValidAddress(String address) {
        return walletService.isValidAddress(address);
    }

    /**
     * Sets up a trade's 2-of-3 escrow from the public keys of buyer, seller and arbitrator, in
     * any order, and adds it to this wallet so its node watches the escrow and can sign for it.
     */
    public BtczMultisigAddress addEscrow(Collection<String> publicKeys) {
        if (publicKeys == null || publicKeys.size() != 3) throw new IllegalArgumentException("A trade escrow needs exactly 3 public keys");
        return walletService.addMultisigAddress(ESCROW_REQUIRED_SIGNATURES, publicKeys, false);
    }

    // ------------------------------- deposits -------------------------------

    /**
     * Builds and signs this trader's deposit into the escrow from the outputs they reserved,
     * without broadcasting it. Any change goes to a new address of this wallet.
     */
    public BtczDepositTx createDeposit(OfferPayload offer,
                                       BigInteger tradeAmount,
                                       boolean isBuyer,
                                       boolean isMaker,
                                       List<BtczOutpoint> reservedInputs,
                                       String escrowAddress,
                                       Arbitrator arbitrator) {
        BigInteger escrowAmount = getEscrowAmount(offer, tradeAmount, isBuyer);
        Map<String, BigInteger> feeOutputs = getTradeFeeOutputs(getTradeFee(offer, tradeAmount, isMaker), arbitrator);
        return walletService.createDepositTransaction(reservedInputs, escrowAddress, escrowAmount, feeOutputs, walletService.getNewAddress());
    }

    /**
     * Checks a trader's deposit, as the arbitrator does before broadcasting it: it must spend
     * exactly the outputs the trader reserved and pay exactly their escrow amount and trade fee.
     *
     * @param arbitrator this node's arbitrator registration, whose BitcoinZ address receives its fee share
     * @throws IllegalArgumentException describing the first problem found
     */
    public BtczDepositTx verifyDeposit(OfferPayload offer,
                                       BigInteger tradeAmount,
                                       boolean isBuyer,
                                       boolean isMaker,
                                       Collection<BtczOutpoint> reservedInputs,
                                       String escrowAddress,
                                       Arbitrator arbitrator,
                                       String depositTxHex) {
        BigInteger escrowAmount = getEscrowAmount(offer, tradeAmount, isBuyer);
        Map<String, BigInteger> feeOutputs = getTradeFeeOutputs(getTradeFee(offer, tradeAmount, isMaker), arbitrator);
        return walletService.verifyDepositTransaction(depositTxHex, reservedInputs, escrowAddress, escrowAmount, feeOutputs, MIN_DEPOSIT_INPUT_CONFIRMATIONS);
    }

    // ------------------------------- swap deposits -------------------------------

    /**
     * What a swap trader puts in the escrow on its deposit coin's chain: its security deposit, in
     * that coin at the trade price. The coins the swap trades go into a swap lock instead (6d-4).
     */
    public static BigInteger getSwapEscrowAmount(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer, String coin) {
        BigInteger securityDeposit = BtczOfferService.getSecurityDeposit(offer, tradeAmount, isBuyer);
        return BtczOfferService.BTCZ.equals(coin) ? securityDeposit : SwapAmounts.toCoin(securityDeposit, tradePrice);
    }

    /**
     * Where a swap trader's trade fee goes, in its deposit coin at the trade price: 85% to the
     * arbitrator's address in that coin and 15% to the float fund's, as for BitcoinZ. Empty if
     * the trader pays no fee.
     */
    public Map<String, BigInteger> getSwapTradeFeeOutputs(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isMaker,
                                                          Arbitrator arbitrator, String coin) {
        BigInteger tradeFee = getTradeFee(offer, tradeAmount, isMaker);
        if (tradeFee.signum() == 0) return Map.of();
        if (BtczOfferService.BTCZ.equals(coin)) return getTradeFeeOutputs(tradeFee, arbitrator);
        String arbitratorAddress = BtczOfferService.getArbitratorPayoutAddress(arbitrator, coin);
        if (arbitratorAddress == null) throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no " + coin + " address");
        return offerService.getTradeFeeOutputs(SwapAmounts.toCoinPayment(tradeFee, tradePrice), arbitratorAddress, coin);
    }

    /**
     * Builds and signs a swap trader's deposit on its deposit coin's chain, spending exactly the
     * coins it reserved, without broadcasting it: on BitcoinZ into the trade's BitcoinZ escrow,
     * else into the escrow on the swap coin (SwapTradeService.getDepositEscrow()).
     */
    public SwapDepositTx createSwapDeposit(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer, boolean isMaker,
                                           String coin, List<BtczOutpoint> reservedInputs, String escrowAddress, Arbitrator arbitrator) {
        BigInteger escrowAmount = getSwapEscrowAmount(offer, tradeAmount, tradePrice, isBuyer, coin);
        Map<String, BigInteger> feeOutputs = getSwapTradeFeeOutputs(offer, tradeAmount, tradePrice, isMaker, arbitrator, coin);
        if (BtczOfferService.BTCZ.equals(coin)) {
            BtczDepositTx deposit = walletService.createDepositTransaction(reservedInputs, escrowAddress, escrowAmount, feeOutputs, walletService.getNewAddress());
            return new SwapDepositTx(deposit.getTxid(), deposit.getHex(), deposit.getFee().longValueExact());
        }
        return offerService.getReadySwapNode(coin).createDepositTransaction(reservedInputs, escrowAddress, escrowAmount.longValueExact(), toLongs(feeOutputs));
    }

    /**
     * Checks a swap trader's deposit, as the arbitrator does before broadcasting it: it spends
     * exactly the coins the trader reserved and pays exactly its escrow amount and trade fee, on
     * its deposit coin's chain.
     *
     * @param escrowScriptPubKey the escrow's output script, for a deposit in a swap coin
     * @throws IllegalArgumentException describing the first problem found
     */
    public SwapDepositTx verifySwapDeposit(OfferPayload offer, BigInteger tradeAmount, @Nullable Price tradePrice, boolean isBuyer, boolean isMaker,
                                           String coin, Collection<BtczOutpoint> reservedInputs, String escrowAddress, @Nullable byte[] escrowScriptPubKey,
                                           Arbitrator arbitrator, String depositTxHex) {
        BigInteger escrowAmount = getSwapEscrowAmount(offer, tradeAmount, tradePrice, isBuyer, coin);
        Map<String, BigInteger> feeOutputs = getSwapTradeFeeOutputs(offer, tradeAmount, tradePrice, isMaker, arbitrator, coin);
        if (BtczOfferService.BTCZ.equals(coin)) {
            BtczDepositTx deposit = walletService.verifyDepositTransaction(depositTxHex, reservedInputs, escrowAddress, escrowAmount, feeOutputs, MIN_DEPOSIT_INPUT_CONFIRMATIONS);
            return new SwapDepositTx(deposit.getTxid(), deposit.getHex(), deposit.getFee().longValueExact());
        }
        if (escrowScriptPubKey == null) throw new IllegalArgumentException("No escrow script for a " + coin + " deposit");
        return offerService.getReadySwapNode(coin).verifyDepositTransaction(depositTxHex, reservedInputs, escrowScriptPubKey, escrowAmount.longValueExact(),
                toLongs(feeOutputs), MIN_DEPOSIT_INPUT_CONFIRMATIONS);
    }

    /**
     * The node of a swap coin, which must be ready.
     */
    public SwapNodeService getReadySwapNode(String coin) {
        return offerService.getReadySwapNode(coin);
    }

    private static Map<String, Long> toLongs(Map<String, BigInteger> amounts) {
        Map<String, Long> longs = new LinkedHashMap<>();
        amounts.forEach((address, amount) -> longs.put(address, amount.longValueExact()));
        return longs;
    }

    /**
     * Broadcasts both traders' deposits, as the arbitrator does once it has checked them.
     * A deposit already in the mempool or the chain counts as broadcast.
     *
     * @return the transaction ids
     */
    public List<String> broadcastDeposits(List<BtczDepositTx> deposits) {
        List<String> txids = new ArrayList<>();
        for (BtczDepositTx deposit : deposits) {
            walletService.sendRawTransaction(deposit.getHex());
            txids.add(deposit.getTxid());
        }
        return txids;
    }

    /**
     * Checks that every coin a deposit spends is still unspent (the mempool counts), as the
     * arbitrator does right before broadcasting the two deposits one after the other: if one of
     * them could no longer go through, neither is sent, so no deposit ends up alone in escrow.
     */
    public void checkDepositInputsUnspent(String coin, String depositTxHex) {
        boolean btcz = BtczOfferService.BTCZ.equals(coin);
        SwapNodeService node = btcz ? null : getReadySwapNode(coin);
        JsonObject tx = btcz ? walletService.decodeRawTransaction(depositTxHex) : node.decodeTransaction(depositTxHex);
        for (JsonElement element : tx.getAsJsonArray("vin")) {
            JsonObject input = element.getAsJsonObject();
            String txid = input.get("txid").getAsString();
            int vout = input.get("vout").getAsInt();
            JsonObject output = btcz ? walletService.getTxOut(txid, vout) : node.getTxOut(txid, vout);
            if (output == null) throw new IllegalStateException("The " + coin + " deposit spends " + txid + ":" + vout + ", which is already spent");
        }
    }

    /**
     * Broadcasts this trader's own deposit again, in case the arbitrator's broadcast did not reach the network.
     */
    public void rebroadcastDeposit(String depositTxHex) {
        walletService.sendRawTransaction(depositTxHex);
    }

    // ------------------------------- payout -------------------------------

    /**
     * Whether a payout received from another party is completely and validly signed.
     */
    public boolean isFullySigned(String txHex) {
        return walletService.isFullySigned(txHex);
    }

    /**
     * The escrow's unspent outputs with at least the given confirmations, as this node sees them.
     */
    public List<BtczUnspentOutput> getEscrowOutputs(String escrowAddress, int minConfirmations) {
        return walletService.listUnspent(minConfirmations, List.of(escrowAddress));
    }

    /**
     * Builds a payout spending every confirmed escrow output and signs it with this wallet's
     * escrow key. The result needs one more signature, from the other trader or the arbitrator.
     */
    public BtczSignResult createAndSignPayout(String escrowAddress, Map<String, BigInteger> outputs, BigInteger networkFee) {
        List<BtczUnspentOutput> escrowOutputs = getEscrowOutputs(escrowAddress, 1);
        String unsigned = walletService.createPayoutTransaction(escrowOutputs, outputs, networkFee);
        BtczSignResult signed = walletService.signRawTransaction(unsigned, toPrevOutputs(escrowOutputs));
        if (!signed.getErrors().isEmpty() && signed.getHex().equals(unsigned)) {
            throw new IllegalStateException("Could not sign the payout: " + signed.getErrors());
        }
        return signed;
    }

    /**
     * Checks a payout another party signed, using this node's own view of the escrow, and adds
     * this wallet's signature.
     *
     * @throws IllegalArgumentException if the payout differs from the expected one
     */
    public BtczSignResult checkAndSignPayout(String payoutTxHex, String escrowAddress, Map<String, BigInteger> expectedOutputs, BigInteger networkFee) {
        List<BtczUnspentOutput> escrowOutputs = getEscrowOutputs(escrowAddress, 1);
        List<BtczPrevOutput> prevOutputs = toPrevOutputs(escrowOutputs);
        walletService.checkPayoutTransaction(payoutTxHex, prevOutputs, expectedOutputs, networkFee);
        return walletService.signRawTransaction(payoutTxHex, prevOutputs);
    }

    // ------------------------------- trade progress -------------------------------

    /**
     * The confirmations of a deposit or payout, as this node sees it: 0 if waiting in the
     * mempool, -1 if the node does not know it (not yet received, or dropped by a reorg).
     */
    public long getConfirmations(String txid) {
        return walletService.getConfirmations(txid);
    }

    /**
     * Broadcasts a trader's reserve transaction as their penalty, on BitcoinZ or, for a swap
     * trader whose deposit is in a swap coin, on that coin's chain (see BtczOfferService.broadcastReserveTx()).
     *
     * @return the transaction id, after the coin for a swap coin ("BTC:txid")
     */
    public String broadcastReserveTx(String reserveTxHex) {
        if (reserveTxHex.toLowerCase(Locale.ROOT).startsWith("04000080")) return broadcast(reserveTxHex);
        return offerService.broadcastReserveTx(reserveTxHex);
    }

    /**
     * Broadcasts a signed deposit or payout again, e.g. after a reorg dropped it. A transaction
     * already in the chain counts as broadcast.
     *
     * @return the transaction id
     */
    public String broadcast(String txHex) {
        String txid = getTxid(txHex);
        try {
            walletService.sendRawTransaction(txHex);
        } catch (BtczRpcException e) {
            if (!Objects.equals(e.getRpcErrorCode(), BtczRpcException.RPC_VERIFY_ALREADY_IN_CHAIN)) throw e;
        }
        return txid;
    }

    /**
     * The raw hex of a transaction this node's wallet knows, such as the other trader's deposit.
     */
    public String getTransactionHex(String txid) {
        return walletService.getTransactionHex(txid);
    }

    /**
     * The id of a raw transaction.
     */
    public String getTxid(String txHex) {
        return walletService.decodeRawTransaction(txHex).get("txid").getAsString();
    }

    /**
     * The fewest confirmations among a trade's deposits, or -1 if the node does not know one of them.
     */
    public long getDepositConfirmations(Collection<String> depositTxids) {
        long confirmations = Long.MAX_VALUE;
        for (String txid : depositTxids) confirmations = Math.min(confirmations, walletService.getConfirmations(txid));
        return confirmations;
    }

    /**
     * The time of the block in which all of a trade's deposits reached the given number of
     * confirmations, or null if they have not reached it yet.
     */
    public Long getDepositsConfirmedTime(Collection<String> depositTxids, int confirmations) {
        long fewest = getDepositConfirmations(depositTxids);
        if (fewest < confirmations) return null;
        long height = walletService.getHeight() - fewest + confirmations;
        return walletService.getBlockTime(height);
    }

    /**
     * The height of this node's chain.
     */
    public long getHeight() {
        return walletService.getHeight();
    }

    /**
     * Throws if this app cannot reach its BitcoinZ node.
     */
    public void checkNode() {
        walletService.getHeight();
    }

    // ------------------------------- payout from the deposits -------------------------------

    /**
     * The escrow outputs of a trade's deposits, read from this node's own wallet, which watches
     * the escrow address. Unlike getEscrowOutputs(), they are still found once the payout spends them.
     *
     * @param minConfirmations the confirmations each deposit needs
     * @throws IllegalStateException if a deposit is unknown, has too few confirmations or pays nothing to the escrow
     */
    public List<BtczPrevOutput> getDepositEscrowOutputs(Collection<String> depositTxids, String escrowAddress, int minConfirmations) {
        List<BtczPrevOutput> outputs = new ArrayList<>();
        for (String txid : depositTxids) {
            long confirmations = walletService.getConfirmations(txid);
            if (confirmations < minConfirmations) {
                throw new IllegalStateException("Deposit " + txid + " has " + confirmations + " confirmations but needs " + minConfirmations);
            }
            JsonObject tx = walletService.decodeRawTransaction(walletService.getTransactionHex(txid));
            int found = 0;
            for (JsonElement element : tx.getAsJsonArray("vout")) {
                JsonObject out = element.getAsJsonObject();
                JsonObject script = out.getAsJsonObject("scriptPubKey");
                if (!script.has("addresses") || script.getAsJsonArray("addresses").size() != 1) continue;
                if (!escrowAddress.equals(script.getAsJsonArray("addresses").get(0).getAsString())) continue;
                outputs.add(new BtczPrevOutput(txid, out.get("n").getAsInt(), script.get("hex").getAsString(), null, BtczAmounts.fromJson(out.get("value"))));
                found++;
            }
            if (found == 0) throw new IllegalStateException("Deposit " + txid + " pays nothing to escrow " + escrowAddress);
        }
        return outputs;
    }

    /**
     * A transaction in this node's wallet that spends the escrow, e.g. a payout the other trader
     * already broadcast. Two traders adding their signature to the same arbitrator-signed payout
     * make two versions with different ids, so the second must adopt the first instead of
     * broadcasting its own.
     *
     * @return the spending transaction's hex, if the wallet has one
     */
    public Optional<String> findEscrowSpend(Collection<String> depositTxids, String escrowAddress) {
        Set<String> escrowOutpoints = new HashSet<>();
        for (BtczPrevOutput output : getDepositEscrowOutputs(depositTxids, escrowAddress, 0)) escrowOutpoints.add(output.getTxid() + ":" + output.getVout());
        Set<String> checked = new HashSet<>(depositTxids);
        for (BtczWalletTx walletTx : walletService.listTransactions(ESCROW_SPEND_SEARCH_DEPTH, 0)) {
            if (!checked.add(walletTx.getTxid())) continue;
            String hex = walletService.getTransactionHex(walletTx.getTxid());
            for (JsonElement element : walletService.decodeRawTransaction(hex).getAsJsonArray("vin")) {
                JsonObject in = element.getAsJsonObject();
                if (in.has("txid") && escrowOutpoints.contains(in.get("txid").getAsString() + ":" + in.get("vout").getAsInt())) return Optional.of(hex);
            }
        }
        return Optional.empty();
    }

    /**
     * Builds a payout spending the trade's deposits and signs it with this wallet's escrow key,
     * as the buyer does when marking the payment sent. It needs one more signature.
     */
    public BtczSignResult createAndSignPayout(Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> outputs, BigInteger networkFee) {
        List<BtczPrevOutput> escrowOutputs = getDepositEscrowOutputs(depositTxids, escrowAddress, 1);
        BtczFees.checkFee(networkFee);
        List<BtczOutpoint> inputs = new ArrayList<>();
        for (BtczPrevOutput output : escrowOutputs) inputs.add(new BtczOutpoint(output.getTxid(), output.getVout()));
        String unsigned = walletService.createRawTransaction(inputs, outputs, 0, 0L);
        walletService.checkPayoutTransaction(unsigned, escrowOutputs, outputs, networkFee);
        BtczSignResult signed = walletService.signRawTransaction(unsigned, escrowOutputs);
        if (signed.getHex().equals(unsigned)) throw new IllegalStateException("Could not sign the payout: " + signed.getErrors());
        return signed;
    }

    /**
     * Checks a payout another party signed against this node's own view of the deposits, and
     * adds this wallet's signature, as the seller does when confirming the payment received.
     *
     * @throws IllegalArgumentException if the payout differs from the expected one
     */
    public BtczSignResult checkAndSignPayout(String payoutTxHex, Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> expectedOutputs, BigInteger networkFee) {
        List<BtczPrevOutput> escrowOutputs = getDepositEscrowOutputs(depositTxids, escrowAddress, 1);
        walletService.checkPayoutTransaction(payoutTxHex, escrowOutputs, expectedOutputs, networkFee);
        return walletService.signRawTransaction(payoutTxHex, escrowOutputs);
    }

    // ------------------------------- extra coins in the escrow -------------------------------

    /**
     * Coins sent to a trade's escrow on top of its deposits, e.g. by mistake, that this node sees
     * unspent with at least the given confirmations. Only a dispute payout spends them, when the
     * arbitrator's ruling pays out everything in the escrow.
     */
    public List<BtczPrevOutput> getExtraEscrowOutputs(Collection<String> depositTxids, String escrowAddress, int minConfirmations) {
        Set<String> depositOutpoints = new HashSet<>();
        for (BtczPrevOutput output : getDepositEscrowOutputs(depositTxids, escrowAddress, 0)) depositOutpoints.add(output.getTxid().toLowerCase() + ":" + output.getVout());
        List<BtczPrevOutput> extras = new ArrayList<>();
        for (BtczUnspentOutput output : getEscrowOutputs(escrowAddress, minConfirmations)) {
            BtczPrevOutput prev = output.toPrevOutput();
            if (!depositOutpoints.contains(prev.getTxid().toLowerCase() + ":" + prev.getVout())) extras.add(prev);
        }
        return extras;
    }

    /**
     * Builds a payout spending the trade's deposits and, if the outputs plus fee add up to more
     * than the deposits hold, also every extra escrow output with at least
     * EXTRA_ESCROW_OUTPUT_CONFIRMATIONS, and signs it, as the arbitrator does for a ruling.
     *
     * @throws IllegalArgumentException if the outputs plus fee match neither the deposits nor the deposits and extras
     */
    public BtczSignResult createAndSignDisputePayout(Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> outputs, BigInteger networkFee) {
        BigInteger total = networkFee;
        for (BigInteger amount : outputs.values()) total = total.add(amount);
        BigInteger depositTotal = sum(getDepositEscrowOutputs(depositTxids, escrowAddress, 1));
        if (total.compareTo(depositTotal) <= 0) return createAndSignPayout(depositTxids, escrowAddress, outputs, networkFee);
        List<BtczPrevOutput> extras = getExtraEscrowOutputs(depositTxids, escrowAddress, EXTRA_ESCROW_OUTPUT_CONFIRMATIONS);
        if (!total.equals(depositTotal.add(sum(extras)))) {
            throw new IllegalArgumentException("A dispute payout must pay out the deposits (" + depositTotal + ") or everything in the escrow ("
                    + depositTotal.add(sum(extras)) + "), but pays " + total);
        }
        List<BtczPrevOutput> escrowOutputs = new ArrayList<>(getDepositEscrowOutputs(depositTxids, escrowAddress, 1));
        escrowOutputs.addAll(extras);
        BtczFees.checkFee(networkFee);
        List<BtczOutpoint> inputs = new ArrayList<>();
        for (BtczPrevOutput output : escrowOutputs) inputs.add(new BtczOutpoint(output.getTxid(), output.getVout()));
        String unsigned = walletService.createRawTransaction(inputs, outputs, 0, 0L);
        walletService.checkPayoutTransaction(unsigned, escrowOutputs, outputs, networkFee);
        BtczSignResult signed = walletService.signRawTransaction(unsigned, escrowOutputs);
        if (signed.getHex().equals(unsigned)) throw new IllegalStateException("Could not sign the payout: " + signed.getErrors());
        return signed;
    }

    /**
     * The escrow outputs a dispute payout spends: all of the deposits' escrow outputs, plus any
     * other input the payout has, each checked against this node to pay the escrow and have at
     * least EXTRA_ESCROW_OUTPUT_CONFIRMATIONS. Read from the node's wallet, so they are still
     * found once the payout spends them.
     *
     * @throws IllegalArgumentException if an extra input does not pay the escrow or has too few confirmations
     */
    public List<BtczPrevOutput> getDisputePayoutEscrowOutputs(String payoutTxHex, Collection<String> depositTxids, String escrowAddress) {
        List<BtczPrevOutput> outputs = new ArrayList<>(getDepositEscrowOutputs(depositTxids, escrowAddress, 1));
        Set<String> known = new HashSet<>();
        for (BtczPrevOutput output : outputs) known.add(output.getTxid().toLowerCase() + ":" + output.getVout());
        for (JsonElement element : walletService.decodeRawTransaction(payoutTxHex).getAsJsonArray("vin")) {
            JsonObject in = element.getAsJsonObject();
            if (!in.has("txid")) continue;
            String txid = in.get("txid").getAsString();
            int vout = in.get("vout").getAsInt();
            if (!known.add(txid.toLowerCase() + ":" + vout)) continue;
            long confirmations = walletService.getConfirmations(txid);
            if (confirmations < EXTRA_ESCROW_OUTPUT_CONFIRMATIONS) {
                throw new IllegalArgumentException("Payout spends " + txid + ":" + vout + ", which has " + confirmations + " confirmations but needs " + EXTRA_ESCROW_OUTPUT_CONFIRMATIONS);
            }
            JsonArray vouts = walletService.decodeRawTransaction(walletService.getTransactionHex(txid)).getAsJsonArray("vout");
            if (vout < 0 || vout >= vouts.size()) throw new IllegalArgumentException("Payout spends unknown output " + txid + ":" + vout);
            JsonObject out = vouts.get(vout).getAsJsonObject();
            JsonObject script = out.getAsJsonObject("scriptPubKey");
            if (!script.has("addresses") || script.getAsJsonArray("addresses").size() != 1
                    || !escrowAddress.equals(script.getAsJsonArray("addresses").get(0).getAsString())) {
                throw new IllegalArgumentException("Payout spends " + txid + ":" + vout + ", which does not pay escrow " + escrowAddress);
            }
            outputs.add(new BtczPrevOutput(txid, vout, script.get("hex").getAsString(), null, BtczAmounts.fromJson(out.get("value"))));
        }
        return outputs;
    }

    /**
     * Checks a dispute payout another party signed, which may also spend extra escrow outputs,
     * and adds this wallet's signature.
     *
     * @throws IllegalArgumentException if the payout differs from the expected one
     */
    public BtczSignResult checkAndSignDisputePayout(String payoutTxHex, Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> expectedOutputs, BigInteger networkFee) {
        List<BtczPrevOutput> escrowOutputs = getDisputePayoutEscrowOutputs(payoutTxHex, depositTxids, escrowAddress);
        walletService.checkPayoutTransaction(payoutTxHex, escrowOutputs, expectedOutputs, networkFee);
        return walletService.signRawTransaction(payoutTxHex, escrowOutputs);
    }

    /**
     * Checks a dispute payout without signing it.
     *
     * @throws IllegalArgumentException if the payout differs from the expected one
     */
    public void checkDisputePayout(String payoutTxHex, Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> expectedOutputs, BigInteger networkFee) {
        walletService.checkPayoutTransaction(payoutTxHex, getDisputePayoutEscrowOutputs(payoutTxHex, depositTxids, escrowAddress), expectedOutputs, networkFee);
    }

    private static BigInteger sum(List<BtczPrevOutput> outputs) {
        BigInteger total = BigInteger.ZERO;
        for (BtczPrevOutput output : outputs) total = total.add(output.getAmount());
        return total;
    }

    /**
     * Checks a payout without signing it, as the buyer and arbitrator do with the seller's
     * fully signed payout. The network checks the signatures when it is broadcast.
     *
     * @throws IllegalArgumentException if the payout differs from the expected one
     */
    public void checkPayout(String payoutTxHex, Collection<String> depositTxids, String escrowAddress, Map<String, BigInteger> expectedOutputs, BigInteger networkFee) {
        walletService.checkPayoutTransaction(payoutTxHex, getDepositEscrowOutputs(depositTxids, escrowAddress, 1), expectedOutputs, networkFee);
    }

    private static List<BtczPrevOutput> toPrevOutputs(List<BtczUnspentOutput> outputs) {
        List<BtczPrevOutput> prevOutputs = new ArrayList<>();
        for (BtczUnspentOutput output : outputs) prevOutputs.add(output.toPrevOutput());
        return prevOutputs;
    }
}
