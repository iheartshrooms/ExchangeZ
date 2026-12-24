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

package haveno.core.trade.protocol.tasks;

import haveno.common.taskrunner.TaskRunner;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.swap.SwapTradeService;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.protocol.TradePeer;
import lombok.extern.slf4j.Slf4j;
import monero.daemon.model.MoneroTx;

import java.math.BigInteger;

import org.apache.commons.lang3.exception.ExceptionUtils;

/**
 * Arbitrator verifies reserve tx from maker or taker.
 *
 * The maker reserve tx is only verified here if this arbitrator is not
 * the original offer signer and thus does not have the original reserve tx.
 */
@Slf4j
public class ArbitratorProcessReserveTx extends TradeTask {
    @SuppressWarnings({"unused"})
    public ArbitratorProcessReserveTx(TaskRunner taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();
            Offer offer = trade.getOffer();
            InitTradeRequest request = (InitTradeRequest) processModel.getTradeMessage();
            TradePeer sender = trade.getTradePeer(processModel.getTempTradePeerNodeAddress());
            boolean isFromMaker = sender == trade.getMaker();
            boolean isFromBuyer = isFromMaker ? offer.getDirection() == OfferDirection.BUY : offer.getDirection() == OfferDirection.SELL;
            sender = isFromMaker ? processModel.getMaker() : processModel.getTaker();
            BigInteger securityDeposit = isFromMaker ? isFromBuyer ? offer.getMaxBuyerSecurityDeposit() : offer.getMaxSellerSecurityDeposit() : isFromBuyer ? trade.getBuyerSecurityDepositBeforeMiningFee() : trade.getSellerSecurityDepositBeforeMiningFee();
            sender.setSecurityDeposit(securityDeposit);

            // TODO (woodser): if signer online, should never be called by maker?

            // process reserve tx unless from buyer as taker without deposit
            boolean isFromBuyerAsTakerWithoutDeposit = isFromBuyer && !isFromMaker && trade.hasBuyerAsTakerWithoutDeposit();
            if (BtczOfferService.isBitcoinZ()) {
                if (!isFromBuyerAsTakerWithoutDeposit) verifyBtczReserveTx(request, sender, isFromMaker, isFromBuyer);
                processModel.getTradeManager().requestPersistence();
                complete();
                return;
            }
            if (!isFromBuyerAsTakerWithoutDeposit) {

                // process reserve tx with expected values
                BigInteger penaltyFee = HavenoUtils.multiply(securityDeposit, offer.getPenaltyFeePct());
                BigInteger tradeFee = isFromMaker ? offer.getMaxMakerFee() : trade.getTakerFee();
                BigInteger sendAmount =  isFromBuyer ? BigInteger.ZERO : isFromMaker ? offer.getAmount() : trade.getAmount(); // maker reserve tx is for offer amount
                try {
                    MoneroTx verifiedTx = trade.getXmrWalletService().verifyReserveTx(
                        offer.getId(),
                        penaltyFee,
                        tradeFee,
                        sendAmount,
                        securityDeposit,
                        request.getPayoutAddress(),
                        request.getReserveTxHash(),
                        request.getReserveTxHex(),
                        request.getReserveTxKey(),
                        null);

                    // TODO: it seems a deposit tx had 0 fee once?
                    if (BigInteger.ZERO.equals(verifiedTx.getFee())) {
                        String errorMessage = "Reserve transaction from " + (isFromMaker ? "maker" : "taker") + " has 0 fee for trade " + trade.getId() + ". This should never happen.";
                        log.warn(errorMessage + "\n" + verifiedTx);
                        throw new RuntimeException(errorMessage);
                    }

                    // save reserve tx to model
                    sender.setSecurityDeposit(sender.getSecurityDeposit().subtract(verifiedTx.getFee())); // subtract mining fee from security deposit
                    sender.setReserveTxHash(request.getReserveTxHash());
                    sender.setReserveTxHex(request.getReserveTxHex());
                    sender.setReserveTxKey(request.getReserveTxKey());
                } catch (Exception e) {
                    log.error(ExceptionUtils.getStackTrace(e));
                    throw new RuntimeException("Error processing reserve tx from " + (isFromMaker ? "maker " : "taker ") + processModel.getTempTradePeerNodeAddress() + ", offerId=" + offer.getId() + ": " + e.getMessage());
                }
            }

            // persist trade
            processModel.getTradeManager().requestPersistence();
            complete();
        } catch (Throwable t) {
            failed(t);
        }
    }

    // the maker's reserve tx was checked for the offer, the taker's is checked for the trade amount
    private void verifyBtczReserveTx(InitTradeRequest request, TradePeer sender, boolean isFromMaker, boolean isFromBuyer) {
        Offer offer = trade.getOffer();
        Arbitrator self = processModel.getUser().getRegisteredArbitrator();
        BtczReserveTx reserveTx;
        String coin;
        try {
            coin = getReserveCoin(request, isFromMaker);
            if (isFromMaker) {
                reserveTx = processModel.getOpenOfferManager().getBtczOfferService().verifyReserveTx(offer, self, request.getReserveTxHash(),
                        request.getReserveTxHex(), offer.getOfferPayload().getReserveTxKeyImages(), request.getPayoutAddress());
            } else {
                reserveTx = processModel.getBtczTradeService().verifyTakerReserve(offer.getOfferPayload(), trade.getAmount(), trade.getPrice(), isFromBuyer, self,
                        coin, request.getReserveTxHash(), request.getReserveTxHex(), request.getPayoutAddress());
            }
        } catch (RuntimeException e) {
            throw new RuntimeException("Error processing reserve tx from " + (isFromMaker ? "maker " : "taker ") + processModel.getTempTradePeerNodeAddress() + ", offerId=" + offer.getId() + ": " + e.getMessage(), e);
        }
        sender.setReserveCoin(BtczOfferService.BTCZ.equals(coin) ? null : coin);
        sender.setReserveTxHash(reserveTx.getTxid());
        sender.setReserveTxHex(reserveTx.getHex());
        sender.setReserveTxKeyImages(BtczOfferService.toKeyImages(reserveTx.getInputs(), coin));
        log.info("Verified {} reserve tx {} of the {} of trade {}", coin, reserveTx.getTxid(), isFromMaker ? "maker" : "taker", trade.getShortId());
    }

    // the maker's reserve is in the coin its offer names; a swap taker says which coin its reserve is in
    private String getReserveCoin(InitTradeRequest request, boolean isFromMaker) {
        Offer offer = trade.getOffer();
        if (isFromMaker) return BtczOfferService.getMakerReserveCoin(offer);
        String coin = request.getSwapDepositCoin() == null ? BtczOfferService.BTCZ : request.getSwapDepositCoin();
        if (!SwapTradeService.isSwap(trade)) {
            if (!BtczOfferService.BTCZ.equals(coin)) throw new IllegalArgumentException("Only swap trades take deposits in " + coin);
            return coin;
        }
        BtczOfferService.checkSwapDepositCoin(coin, offer.getCounterCurrencyCode());
        BtczOfferService.checkSwapBond(offer.getOfferPayload(), trade.getAmount(), coin);
        return coin;
    }
}
