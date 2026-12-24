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
import haveno.core.offer.OfferDirection;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.swap.SwapTradeService;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.TakerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.xmr.model.XmrAddressEntry;
import lombok.extern.slf4j.Slf4j;
import monero.common.MoneroRpcConnection;
import monero.wallet.model.MoneroTxWallet;

import java.math.BigInteger;

@Slf4j
public class TakerReserveTradeFunds extends TradeTask {

    public TakerReserveTradeFunds(TaskRunner taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();

            // taker trade expected
            if (!(trade instanceof TakerTrade)) {
                throw new RuntimeException("Expected taker trade but was " + trade.getClass().getSimpleName() + " " + trade.getShortId() + ". That should never happen.");
            }

            // BitcoinZ reserve tx pays its penalty to the float fund and the offer's arbitrator
            if (BtczOfferService.isBitcoinZ()) {
                if (!trade.isBuyerAsTakerWithoutDeposit()) reserveBtczFunds();
                processModel.getTradeManager().requestPersistence();
                trade.addInitProgressStep();
                complete();
                return;
            }

            // create reserve tx unless deposit not required from buyer as taker
            MoneroTxWallet reserveTx = null;
            if (!trade.isBuyerAsTakerWithoutDeposit()) {

                // collect relevant info
                BigInteger takerFee = trade.getTakerFee();
                BigInteger sendAmount = trade.getOffer().getDirection() == OfferDirection.BUY ? trade.getAmount() : BigInteger.ZERO;
                BigInteger securityDeposit = trade.getSecurityDepositBeforeMiningFee();
                BigInteger penaltyFee = HavenoUtils.multiply(securityDeposit, trade.getOffer().getPenaltyFeePct());
                String returnAddress = trade.getXmrWalletService().getOrCreateAddressEntry(trade.getOffer().getId(), XmrAddressEntry.Context.TRADE_PAYOUT).getAddressString();

                synchronized (HavenoUtils.xmrWalletService.getWalletLock()) {

                    // check for timeout
                    if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while getting lock to create reserve tx, tradeId=" + trade.getShortId());
                    trade.startProtocolTimeout();

                    // attempt creating reserve tx
                    try {
                        synchronized (HavenoUtils.getWalletFunctionLock()) {
                            for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                                MoneroRpcConnection sourceConnection = trade.getXmrConnectionService().getConnection();
                                try {
                                    reserveTx = model.getXmrWalletService().createReserveTx(trade, penaltyFee, takerFee, sendAmount, securityDeposit, returnAddress, false, null);
                                } catch (IllegalStateException e) {
                                    log.warn("Illegal state creating reserve tx, offerId={}, error={}", trade.getShortId(), i + 1, e.getMessage());
                                    throw e;
                                } catch (Exception e) {
                                    log.warn("Error creating reserve tx, tradeId={}, attempt={}/{}, error={}", trade.getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                                    trade.getXmrWalletService().handleMainWalletError(e, sourceConnection, i + 1);
                                    if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating reserve tx, tradeId=" + trade.getShortId());
                                    if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                                    HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                                }
                
                                // check for timeout
                                if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating reserve tx, tradeId=" + trade.getShortId());
                                if (reserveTx != null) break;
                            }
                        }
                    } catch (Exception e) {

                        // reset state
                        model.getXmrWalletService().swapPayoutAddressEntryToAvailable(trade.getId());
                        if (reserveTx != null) {
                            model.getXmrWalletService().thawOutputs(HavenoUtils.getInputKeyImages(reserveTx));
                            trade.getSelf().setReserveTxKeyImages(null);
                        }

                        throw e;
                    }

                    // reset protocol timeout
                    trade.startProtocolTimeout();

                    // update state
                    trade.getSelf().setReserveTxHash(reserveTx.getHash());
                    trade.getSelf().setReserveTxHex(reserveTx.getFullHex());
                    trade.getSelf().setReserveTxKey(reserveTx.getKey());
                    trade.getSelf().setReserveTxKeyImages(HavenoUtils.getInputKeyImages(reserveTx));
                }
            }

            // save process state
            processModel.setReserveTx(reserveTx); // TODO: remove this? how is it used?
            processModel.getTradeManager().requestPersistence();
            trade.addInitProgressStep();
            complete();
        } catch (Throwable t) {
            trade.setErrorMessage("An error occurred.\n" +
                "Error message:\n"
                + t.getMessage());
            failed(t);
        }
    }

    private void reserveBtczFunds() {
        Arbitrator arbitrator = processModel.getArbitratorRegistration(trade.getOffer().getOfferPayload().getArbitratorSigner());

        // a swap taker's reserve is in its security deposit's coin, and its payout address (where the deposit comes back) too
        String coin = SwapTradeService.isSwap(trade) ? processModel.getSwapTradeService().getOwnDepositCoin(trade) : BtczOfferService.BTCZ;
        if (SwapTradeService.isSwap(trade)) {
            BtczOfferService.checkSwapDepositCoin(coin, trade.getOffer().getCounterCurrencyCode());
            BtczOfferService.checkSwapBond(trade.getOffer().getOfferPayload(), trade.getAmount(), coin);
        }
        String returnAddress = BtczOfferService.BTCZ.equals(coin) ? getOrCreateBtczPayoutAddress() : getOrCreateSwapPayoutAddress(coin);
        BtczReserveTx reserveTx = processModel.getBtczTradeService().reserveTakerFunds(trade.getId(), trade.getOffer().getOfferPayload(),
                trade.getAmount(), trade.getPrice(), trade.isBuyer(), arbitrator, coin, returnAddress);
        trade.getSelf().setReserveCoin(BtczOfferService.BTCZ.equals(coin) ? null : coin);
        trade.getSelf().setReserveTxHash(reserveTx.getTxid());
        trade.getSelf().setReserveTxHex(reserveTx.getHex());
        trade.getSelf().setReserveTxKey(null);
        trade.getSelf().setReserveTxKeyImages(BtczOfferService.toKeyImages(reserveTx.getInputs(), coin));
    }

    private String getOrCreateSwapPayoutAddress(String coin) {
        if (trade.getSelf().getPayoutAddressString() == null) {
            trade.getSelf().setPayoutAddressString(processModel.getOpenOfferManager().getBtczOfferService().getReadySwapNode(coin).getNewAddress());
        }
        return trade.getSelf().getPayoutAddressString();
    }

    private boolean isTimedOut() {
        return !processModel.getTradeManager().hasOpenTrade(trade);
    }
}
