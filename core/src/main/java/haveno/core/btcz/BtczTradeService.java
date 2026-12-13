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

import haveno.core.btcz.model.BtczDepositTx;
import haveno.core.btcz.model.BtczMultisigAddress;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczPrevOutput;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczSignResult;
import haveno.core.btcz.model.BtczUnspentOutput;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.offer.OfferPayload;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(offer, tradeAmount, isBuyer, arbitrator);

        // a reservation left by an earlier attempt to take this offer is stale, since that attempt has ended
        offerService.release(tradeId);
        return offerService.reserveFunds(tradeId, getTakerMinReturnAmount(offer, tradeAmount, isBuyer), penaltyOutputs, returnAddress);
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
        Map<String, BigInteger> penaltyOutputs = getPenaltyOutputs(offer, tradeAmount, isBuyer, arbitrator);
        BtczReserveTx reserveTx = walletService.verifyReserveTransaction(reserveTxHex, penaltyOutputs, returnAddress,
                getTakerMinReturnAmount(offer, tradeAmount, isBuyer), BtczOfferService.MIN_RESERVE_CONFIRMATIONS);
        if (!reserveTx.getTxid().equalsIgnoreCase(reserveTxHash)) {
            throw new IllegalArgumentException("Reserve tx id " + reserveTx.getTxid() + " does not match the claimed id " + reserveTxHash);
        }
        return reserveTx;
    }

    private Map<String, BigInteger> getPenaltyOutputs(OfferPayload offer, BigInteger tradeAmount, boolean isBuyer, Arbitrator arbitrator) {
        String arbitratorAddress = BtczOfferService.getArbitratorPayoutAddress(arbitrator);
        if (arbitratorAddress == null) throw new IllegalArgumentException("Arbitrator " + arbitrator.getNodeAddress() + " has no BitcoinZ address");
        return offerService.getPenaltyOutputs(getTradePenalty(offer, tradeAmount, isBuyer), arbitratorAddress);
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
     * Broadcasts this trader's own deposit again, in case the arbitrator's broadcast did not reach the network.
     */
    public void rebroadcastDeposit(String depositTxHex) {
        walletService.sendRawTransaction(depositTxHex);
    }

    // ------------------------------- payout -------------------------------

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

    private static List<BtczPrevOutput> toPrevOutputs(List<BtczUnspentOutput> outputs) {
        List<BtczPrevOutput> prevOutputs = new ArrayList<>();
        for (BtczUnspentOutput output : outputs) prevOutputs.add(output.toPrevOutput());
        return prevOutputs;
    }
}
