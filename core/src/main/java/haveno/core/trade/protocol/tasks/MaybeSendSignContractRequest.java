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

import haveno.common.app.Version;
import haveno.common.taskrunner.TaskRunner;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.model.BtczDepositTx;
import haveno.core.offer.OpenOffer;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.swap.SwapDepositTx;
import haveno.core.swap.SwapTradeService;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.BuyerTrade;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.MakerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.SignContractRequest;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.network.p2p.SendDirectMessageListener;
import lombok.extern.slf4j.Slf4j;
import monero.common.MoneroRpcConnection;
import monero.wallet.model.MoneroTxWallet;

import java.math.BigInteger;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

// TODO (woodser): separate classes for deposit tx creation and contract request, or combine into ProcessInitMultisigRequest
@Slf4j
public class MaybeSendSignContractRequest extends TradeTask {

    private boolean ack1 = false; // TODO (woodser) these represent onArrived(), not the ack
    private boolean ack2 = false;

    @SuppressWarnings({"unused"})
    public MaybeSendSignContractRequest(TaskRunner taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();

            // skip if arbitrator
            if (trade instanceof ArbitratorTrade) {
                complete();
                return;
            }

            // skip if multisig wallet not complete
            if (processModel.getMultisigAddress() == null) {
                complete();
                return;
            }

            // skip if deposit tx already created
            if (BtczOfferService.isBitcoinZ() ? trade.getSelf().getDepositTxHash() != null : trade.getSelf().getDepositTx() != null) {
                complete();
                return;
            }

            // initialize progress steps
            trade.addInitProgressStep();

            // create deposit tx and freeze inputs, or on BitcoinZ sign a deposit spending the reserved outputs
            MoneroTxWallet depositTx = null;
            SwapDepositTx btczDepositTx = null;
            if (BtczOfferService.isBitcoinZ()) {
                if (SwapTradeService.isSwap(trade)) btczDepositTx = createSwapDeposit();
                else if (!trade.isBuyerAsTakerWithoutDeposit()) btczDepositTx = createBtczDeposit();
                trade.addInitProgressStep();
            } else synchronized (HavenoUtils.xmrWalletService.getWalletLock()) {

                // check for timeout
                if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while getting lock to create deposit tx, tradeId=" + trade.getShortId());
                trade.startProtocolTimeout();

                // collect info
                Integer subaddressIndex = null;
                boolean reserveExactAmount = false;
                if (trade instanceof MakerTrade) {
                    Optional<OpenOffer> openOffer = processModel.getOpenOfferManager().getOpenOffer(trade.getId());
                    if (openOffer.isPresent()) {
                        reserveExactAmount = openOffer.get().isReserveExactAmount();
                        subaddressIndex = model.getXmrWalletService().getAddressEntry(trade.getId(), XmrAddressEntry.Context.OFFER_FUNDING).map(XmrAddressEntry::getSubaddressIndex).orElse(null); // prefer the offer's funding subaddress like the reserve tx
                    } else {
                        throw new RuntimeException("Cannot request contract signature because open offer has been removed for " + trade.getClass().getSimpleName() + " " + trade.getShortId());
                    }
                }

                // thaw reserved outputs
                trade.getXmrWalletService().thawOutputs(trade.getSelf().getReserveTxKeyImages());

                // attempt creating deposit tx
                if (!trade.isBuyerAsTakerWithoutDeposit()) {
                    try {
                        synchronized (HavenoUtils.getWalletFunctionLock()) {
                            for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                                MoneroRpcConnection sourceConnection = trade.getXmrConnectionService().getConnection();
                                try {
                                    depositTx = trade.getXmrWalletService().createDepositTx(trade, reserveExactAmount, subaddressIndex);
                                } catch (Exception e) {
                                    log.warn("Error creating deposit tx, tradeId={}, attempt={}/{}, error={}", trade.getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                                    trade.getXmrWalletService().handleMainWalletError(e, sourceConnection, i + 1);
                                    if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating deposit tx, tradeId=" + trade.getShortId());
                                    if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                                    HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                                }
                
                                // check for timeout
                                if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating deposit tx, tradeId=" + trade.getShortId());
                                if (depositTx != null) break;
                            }
                        }
                    } catch (Exception e) {
    
                        // thaw deposit inputs
                        if (depositTx != null) {
                            trade.getXmrWalletService().thawOutputs(HavenoUtils.getInputKeyImages(depositTx));
                            trade.getSelf().setReserveTxKeyImages(null);
                        }
    
                        // re-freeze maker offer inputs
                        if (trade instanceof MakerTrade) {
                            trade.getXmrWalletService().freezeOutputs(trade.getOffer().getOfferPayload().getReserveTxKeyImages());
                        }
    
                        throw e;
                    }
                }

                // record ownership before reconciliation can inspect the freshly frozen inputs
                if (depositTx != null) trade.getSelf().setReserveTxKeyImages(HavenoUtils.getInputKeyImages(depositTx));

                // keep the offer's reserve frozen if deposit creation selected different inputs
                if (trade instanceof MakerTrade) trade.getXmrWalletService().freezeOutputs(trade.getOffer().getOfferPayload().getReserveTxKeyImages());

                // reset protocol timeout
                trade.addInitProgressStep();
            }

            // update trade state
            if (BtczOfferService.isBitcoinZ()) getOrCreateBtczPayoutAddress();
            else trade.getSelf().setPayoutAddressString(trade.getXmrWalletService().getOrCreateAddressEntry(trade.getOffer().getId(), XmrAddressEntry.Context.TRADE_PAYOUT).getAddressString()); // TODO (woodser): allow custom payout address?
            trade.getSelf().setPaymentAccountPayload(trade.getProcessModel().getPaymentAccountPayload(trade.getSelf().getPaymentAccountId()));
            trade.getSelf().setPaymentAccountPayloadHash(trade.getSelf().getPaymentAccountPayload().getHash());
            BigInteger securityDeposit = BtczOfferService.isBitcoinZ() ?
                    BtczOfferService.getSecurityDeposit(trade.getOffer().getOfferPayload(), trade.getAmount(), trade instanceof BuyerTrade) : // ExchangeZ's fixed deposit
                    trade instanceof BuyerTrade ? trade.getBuyerSecurityDepositBeforeMiningFee() : trade.getSellerSecurityDepositBeforeMiningFee();
            if (btczDepositTx != null) {
                trade.getSelf().setSecurityDeposit(securityDeposit); // the network fee is paid on top of the escrow
                trade.getSelf().setDepositTxHash(btczDepositTx.getTxid());
                trade.getSelf().setDepositTxFee(BigInteger.valueOf(btczDepositTx.getFee())); // in the deposit coin's smallest units
                trade.getSelf().setDepositTxHex(btczDepositTx.getHex());
                trade.getSelf().setDepositTxKey(null);
            } else if (depositTx == null) {
                trade.getSelf().setSecurityDeposit(securityDeposit);
            } else {
                trade.getSelf().setSecurityDeposit(securityDeposit.subtract(depositTx.getFee()));
                trade.getSelf().setDepositTx(depositTx);
                trade.getSelf().setDepositTxHash(depositTx.getHash());
                trade.getSelf().setDepositTxFee(depositTx.getFee());
                trade.getSelf().setDepositTxHex(depositTx.getFullHex());
                trade.getSelf().setDepositTxKey(depositTx.getKey());
            }

            // maker signs deposit hash nonce to avoid challenge protocol
            byte[] sig = null;
            String depositTxHash = trade.getSelf().getDepositTxHash();
            if (trade instanceof MakerTrade) {
                sig = HavenoUtils.sign(processModel.getP2PService().getKeyRing(), depositTxHash);
            }

            // create request for peer and arbitrator to sign contract
            SignContractRequest request = new SignContractRequest(
                    trade.getOffer().getId(),
                    UUID.randomUUID().toString(),
                    Version.getP2PMessageVersion(),
                    new Date().getTime(),
                    trade.getProcessModel().getAccountId(),
                    trade.getSelf().getPaymentAccountPayload().getHash(),
                    trade.getSelf().getPayoutAddressString(),
                    depositTxHash,
                    sig);

            // send request to trading peer
            processModel.getP2PService().sendEncryptedDirectMessage(trade.getTradePeer().getNodeAddress(), trade.getTradePeer().getPubKeyRing(), request, new SendDirectMessageListener() {
                @Override
                public void onArrived() {
                    log.info("{} arrived: trading peer={}; offerId={}; uid={}", request.getClass().getSimpleName(), trade.getTradePeer().getNodeAddress(), trade.getId(), request.getUid());
                    ack1 = true;
                    if (ack1 && ack2) completeAux();
                }
                @Override
                public void onFault(String errorMessage) {
                    log.error("Sending {} failed: uid={}; peer={}; error={}", request.getClass().getSimpleName(), trade.getTradePeer().getNodeAddress(), trade.getId(), errorMessage);
                    appendToErrorMessage("Sending message failed: message=" + request + "\nerrorMessage=" + errorMessage);
                    failed();
                }
            });

            // send request to arbitrator
            processModel.getP2PService().sendEncryptedDirectMessage(trade.getArbitrator().getNodeAddress(), trade.getArbitrator().getPubKeyRing(), request, new SendDirectMessageListener() {
                @Override
                public void onArrived() {
                    log.info("{} arrived: trading peer={}; offerId={}; uid={}", request.getClass().getSimpleName(), trade.getArbitrator().getNodeAddress(), trade.getId());
                    ack2 = true;
                    if (ack1 && ack2) completeAux();
                }
                @Override
                public void onFault(String errorMessage) {
                    log.error("Sending {} failed: uid={}; peer={}; error={}", request.getClass().getSimpleName(), trade.getArbitrator().getNodeAddress(), trade.getId(), errorMessage);
                    appendToErrorMessage("Sending message failed: message=" + request + "\nerrorMessage=" + errorMessage);
                    failed();
                }
            });
        } catch (Throwable t) {
          failed(t);
        }
    }

    private SwapDepositTx createBtczDeposit() {
        if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating deposit tx, tradeId=" + trade.getShortId());
        trade.startProtocolTimeout();
        Arbitrator arbitrator = processModel.getArbitratorRegistration(trade.getArbitrator().getNodeAddress());
        BtczDepositTx deposit = processModel.getBtczTradeService().createDeposit(trade.getOffer().getOfferPayload(), trade.getAmount(), trade instanceof BuyerTrade,
                trade instanceof MakerTrade, BtczOfferService.toOutpoints(trade.getSelf().getReserveTxKeyImages()), processModel.getMultisigAddress(), arbitrator);
        return new SwapDepositTx(deposit.getTxid(), deposit.getHex(), deposit.getFee().longValueExact());
    }

    // a swap trader's deposit, of its security deposit and fee, into the escrow on its deposit coin's chain, spending its reserved coins
    private SwapDepositTx createSwapDeposit() {
        if (isTimedOut()) throw new RuntimeException("Trade protocol has timed out while creating deposit tx, tradeId=" + trade.getShortId());
        trade.startProtocolTimeout();
        Arbitrator arbitrator = processModel.getArbitratorRegistration(trade.getArbitrator().getNodeAddress());
        String coin = SwapTradeService.getDepositCoin(trade.getSelf());

        // the escrow on the swap coin is watched whichever coin this trader deposits in, so this app sees the other deposit there
        String swapEscrowAddress = SwapTradeService.hasSwapCoinDeposit(trade) ? processModel.getSwapTradeService().watchDepositEscrow(trade) : null;
        String escrowAddress = BtczOfferService.BTCZ.equals(coin) ? processModel.getMultisigAddress() : swapEscrowAddress;
        SwapDepositTx deposit = processModel.getBtczTradeService().createSwapDeposit(trade.getOffer().getOfferPayload(), trade.getAmount(), trade.getPrice(),
                trade instanceof BuyerTrade, trade instanceof MakerTrade, coin, BtczOfferService.toOutpoints(trade.getSelf().getReserveTxKeyImages()),
                escrowAddress, arbitrator);
        log.info("Created {} deposit {} into escrow {} for {} {}", coin, deposit.getTxid(), escrowAddress, trade.getClass().getSimpleName(), trade.getShortId());
        return deposit;
    }

    private void completeAux() {
        trade.setState(Trade.State.CONTRACT_SIGNATURE_REQUESTED);
        trade.addInitProgressStep();
        processModel.getTradeManager().requestPersistence();
        complete();
    }

    private boolean isTimedOut() {
        return !processModel.getTradeManager().hasOpenTrade(trade);
    }
}
