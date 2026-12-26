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

package haveno.core.trade;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.Hash;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.core.api.CoreCoinWalletsService;
import haveno.core.api.CoreDisputesService;
import haveno.core.api.CoreNotificationService;
import haveno.core.api.XmrConnectionService;
import haveno.core.btcz.model.BtczPrevOutput;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.core.api.model.OfferInfo;
import haveno.core.api.model.TradeInfo;
import haveno.core.locale.Res;
import haveno.core.network.MessageState;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferPayload;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.PaymentAccountFactory;
import haveno.core.payment.payload.CustomPaymentMethodAccountPayload;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.payment.payload.ZelleAccountPayload;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.SupportType;
import haveno.core.support.dispute.messages.DisputeClosedMessage;
import haveno.core.support.dispute.DisputeResult;
import haveno.core.support.dispute.DisputeResult.Winner;
import haveno.core.swap.script.SwapSpend;
import haveno.core.trade.messages.CancelTradeMessage;
import haveno.core.trade.messages.DepositResponse;
import haveno.core.trade.messages.DepositsConfirmedMessage;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.messages.PaymentReceivedMessage;
import haveno.core.trade.messages.PaymentSentMessage;
import haveno.core.trade.messages.TradeMessage;
import haveno.core.trade.protocol.ArbitratorProtocol;
import haveno.core.trade.protocol.BuyerProtocol;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.trade.protocol.SellerProtocol;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.trade.protocol.TradePeer.CancelState;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.trade.protocol.tasks.ArbitratorSendDisputeOpenedMessageToBuyer;
import haveno.core.trade.protocol.tasks.ArbitratorSendDisputeOpenedMessageToSeller;
import haveno.core.trade.protocol.tasks.BuyerSendPaymentSentMessageToSeller;
import haveno.core.trade.protocol.tasks.ProcessPaymentReceivedMessage;
import haveno.core.trade.protocol.tasks.SellerSendPaymentReceivedMessageToArbitrator;
import haveno.core.trade.protocol.tasks.SellerSendPaymentReceivedMessageToBuyer;
import haveno.core.trade.protocol.tasks.SendMailboxMessageTask;
import haveno.core.trade.protocol.tasks.TradeTask;
import haveno.core.util.JsonUtil;
import haveno.core.xmr.wallet.XmrWalletBase;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.AckMessageSourceType;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.SendMailboxMessageListener;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.BtczReservedFundsList;
import haveno.core.btcz.BtczReservedFundsService;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczReservedFunds;
import haveno.common.config.Config;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.common.persistence.PersistenceManager;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.BtczTradeService;
import haveno.core.monetary.Price;
import haveno.core.offer.OfferPayload;
import haveno.core.payment.AtomicSwapAccount;
import haveno.core.proto.CoreProtoResolver;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.core.swap.SwapAmounts;
import haveno.core.swap.SwapPeerData;
import haveno.core.swap.SwapProgress;
import haveno.core.btcz.BtczFees;
import haveno.core.swap.script.SwapEscrowPayout;
import haveno.core.swap.SwapPayoutOffer;
import haveno.core.monetary.Volume;
import haveno.core.swap.script.SwapSecret;
import haveno.core.swap.script.SwapScript;
import haveno.core.swap.script.SwapChain;
import haveno.core.swap.SwapLock;
import haveno.core.swap.SwapSecrets;
import haveno.core.swap.SwapTradeService;
import haveno.core.swap.script.SwapEscrow;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import haveno.core.swap.SwapFees;
import haveno.core.btcz.BtczAmounts;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.network.p2p.network.CloseConnectionReason;
import haveno.network.p2p.network.Connection;
import haveno.network.p2p.network.NetworkNode;
import javafx.beans.property.SimpleObjectProperty;
import monero.common.MoneroError;
import monero.common.MoneroRpcConnection;
import monero.daemon.model.MoneroKeyImage;
import monero.wallet.MoneroWallet;
import monero.wallet.model.MoneroCheckTx;
import monero.wallet.model.MoneroDestination;
import monero.wallet.model.MoneroIncomingTransfer;
import monero.wallet.model.MoneroMultisigSignResult;
import monero.wallet.model.MoneroOutgoingTransfer;
import monero.wallet.model.MoneroOutputWallet;
import monero.wallet.model.MoneroTxSet;
import monero.wallet.model.MoneroTxWallet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

import javax.crypto.SecretKey;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import static haveno.core.trade.Trade.BTCZ_DEPOSIT_CONFIRMATIONS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class TradeTest {

    private static final long AMOUNT = 1000;
    private static final long BUYER_DEPOSIT = 150;

    @BeforeEach
    public void setup() {
        Version.setBaseCryptoNetworkId(1);
    }

    @Test
    public void testArbitratedBuyerGain() {
        assertEquals(BigInteger.valueOf(AMOUNT), mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 1)).getArbitratedBuyerGain());
        assertEquals(BigInteger.ZERO, mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).getArbitratedBuyerGain());
        assertNull(mockTrade(true, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).getArbitratedBuyerGain()); // seller confirmed payment
        assertNull(mockTrade(false, mockDispute(null, 0, 1)).getArbitratedBuyerGain()); // ticket closed without a ruling
        assertNull(mockTrade(false).getArbitratedBuyerGain());
    }

    @Test
    public void testLatestRulingAmongTickets() {
        Dispute noRuling = mock(Dispute.class);
        when(noRuling.getDisputeResultProperty()).thenReturn(new SimpleObjectProperty<>());
        Trade trade = mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 2), mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1), noRuling);
        assertEquals(BigInteger.valueOf(AMOUNT), trade.getArbitratedBuyerGain());
        trade = mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1), mockDispute(null, 0, 2)); // later ticket closed without a ruling
        assertEquals(BigInteger.ZERO, trade.getArbitratedBuyerGain());
    }

    @Test
    public void testShouldPublishTradeStatistics() {
        assertTrue(mockTrade(true).shouldPublishTradeStatistics()); // seller confirmed payment
        assertTrue(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT - 1, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT, 1)).shouldPublishTradeStatistics()); // buyer gets all without a seller deposit
        assertFalse(mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false).shouldPublishTradeStatistics());
    }

    @Test
    public void testPeerPaymentAccountPayloadMustBeOfContractPaymentMethod() throws Exception {
        assertPeerPaymentAccountRejected(new ZelleAccountPayload(PaymentMethod.ZELLE_ID, "id"), PaymentMethod.REVOLUT_ID);
    }

    @Test
    public void testPeerPaymentAccountPayloadTypeMustMatchContractMethod() throws Exception {
        assertPeerPaymentAccountRejected(new ZelleAccountPayload(PaymentMethod.REVOLUT_ID, "id"), PaymentMethod.REVOLUT_ID);
    }

    @Test
    public void testCustomPeerPaymentAccountPayloadMustBeForCustomOffer() throws Exception {
        assertPeerPaymentAccountRejected(new CustomPaymentMethodAccountPayload(PaymentMethod.CUSTOM_ID, "id"), PaymentMethod.CUSTOM_ID);
    }

    @Test
    public void testMatchingPeerPaymentAccountPayloads() throws Exception {
        for (PaymentMethod method : List.of(PaymentMethod.ZELLE, PaymentMethod.REVOLUT, PaymentMethod.SEPA,
                PaymentMethod.SEPA_INSTANT, PaymentMethod.BLOCK_CHAINS, PaymentMethod.BLOCK_CHAINS_INSTANT,
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.OK_PAY_ID),
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.POPMONEY_ID),
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.CHASE_QUICK_PAY_ID))) {
            PaymentAccount account = PaymentAccountFactory.getPaymentAccount(method);
            account.init();
            PaymentAccountPayload payload = account.getPaymentAccountPayload();
            for (boolean maker : List.of(true, false)) {
                Trade trade = tradeWithPeerPaymentAccount(maker, payload, method.getId());
                if (maker && method == PaymentMethod.SEPA_INSTANT) when(trade.getContract().getMakerPaymentMethodId()).thenReturn(PaymentMethod.SEPA_ID);
                if (!maker && method == PaymentMethod.SEPA) when(trade.getContract().getTakerPaymentMethodId()).thenReturn(PaymentMethod.SEPA_INSTANT_ID);
                trade.decryptPeerPaymentAccountPayload(trade.getTradePeer().getPaymentAccountKey());
                assertEquals(payload.toProtoMessage(), trade.getTradePeer().getPaymentAccountPayload().toProtoMessage());
                assertTrue(trade.getProcessModel().getPaymentAccountDecryptedProperty().get());
            }
        }
    }

    @Test
    public void testPaymentSentDeliveryCallbacksPreserveAcknowledgment() {
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            Trade trade = newTrade(false);
            trade.setState(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG);
            trade.getSeller().setPaymentSentMessageState(MessageState.ACKNOWLEDGED);
            List<Runnable> callbacks = new BuyerSendPaymentSentMessageToSeller(null, trade) {
                List<Runnable> deliveryCallbacks() {
                    return List.of(this::setStateSent, this::setStateArrived, this::setStateStoredInMailbox, this::setStateFault);
                }
            }.deliveryCallbacks();
            for (Runnable callback : callbacks) {
                callback.run();
                assertEquals(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG, trade.getState());
                assertTrue(trade.getSeller().isPaymentSentMessageAcked());
            }

            // an ack which landed while a delivery callback set the state is applied again
            for (Trade.State state : List.of(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG,
                    Trade.State.BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG, Trade.State.BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG)) {
                for (Runnable callback : callbacks) {
                    trade.setState(state);
                    callback.run();
                    assertEquals(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG, trade.getState());
                }
            }

            // an explicit negative acknowledgment still permits a retry
            trade.getSeller().setPaymentSentMessageState(MessageState.NACKED);
            assertEquals(MessageState.NACKED, trade.getSeller().getPaymentSentMessageStateProperty().get());
            trade.setState(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            callbacks.get(1).run();
            assertEquals(Trade.State.BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG, trade.getState());
            assertEquals(MessageState.ARRIVED, trade.getSeller().getPaymentSentMessageStateProperty().get());

            // a resend stored in the mailbox replaces an arrival which was not acked
            callbacks.get(2).run();
            assertEquals(Trade.State.BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG, trade.getState());
            assertEquals(MessageState.STORED_IN_MAILBOX, trade.getSeller().getPaymentSentMessageStateProperty().get());
        }
    }

    @Test
    public void testPaymentSentAcknowledgmentDuringDeliveryCallback() throws Exception {
        TradePeer peer = new TradePeer();
        CountDownLatch deliveryRead = new CountDownLatch(1);
        CountDownLatch releaseDelivery = new CountDownLatch(1);
        AtomicBoolean firstRead = new AtomicBoolean(true);
        peer.setPaymentSentMessageStateProperty(new SimpleObjectProperty<>(MessageState.SENT) {
            @Override
            public MessageState get() {
                MessageState value = super.get();
                if (firstRead.getAndSet(false)) {
                    deliveryRead.countDown();
                    try {
                        assertTrue(releaseDelivery.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                return value;
            }
        });
        CompletableFuture<Void> delivery = CompletableFuture.runAsync(() -> peer.setPaymentSentMessageState(MessageState.ARRIVED));
        FutureTask<Void> acknowledgment = new FutureTask<>(() -> peer.setPaymentSentMessageState(MessageState.ACKNOWLEDGED), null);
        Thread acknowledging = new Thread(acknowledgment);
        try {
            assertTrue(deliveryRead.await(10, TimeUnit.SECONDS));
            acknowledging.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (acknowledging.getState() != Thread.State.BLOCKED && acknowledging.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(acknowledging.getState() == Thread.State.BLOCKED || !acknowledging.isAlive());
        } finally {
            releaseDelivery.countDown();
            acknowledging.join(10_000);
            delivery.get(10, TimeUnit.SECONDS);
        }
        acknowledgment.get(10, TimeUnit.SECONDS);
        assertTrue(peer.isPaymentSentMessageAcked());
    }

    @Test
    public void testPaymentSentRetryPreservesFailedSendState() {
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            Trade trade = fundedTrade(false);
            trade.getSeller().setPaymentAccountPayload(new ZelleAccountPayload(PaymentMethod.ZELLE_ID, "id"));
            trade.setState(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            ErrorMessageHandler error = mock(ErrorMessageHandler.class);
            new BuyerProtocol((BuyerTrade) trade).onPaymentSent(mock(ResultHandler.class), error);
            verify(error, never()).handleErrorMessage(anyString());
            assertEquals(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG, trade.getState());
        }
    }

    @Test
    public void testArbitratorSendsDisputeOpenedMessageToContractAddress() {
        NodeAddress buyerAddress = new NodeAddress("buyer.onion", 9999);
        NodeAddress sellerAddress = new NodeAddress("seller.onion", 9999);
        Trade trade = mock(Trade.class);
        Contract contract = mock(Contract.class);
        when(contract.getBuyerNodeAddress()).thenReturn(buyerAddress);
        when(contract.getSellerNodeAddress()).thenReturn(sellerAddress);
        when(trade.getContract()).thenReturn(contract);

        // the trade's stored addresses of the traders differ from the contract's
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        buyer.setNodeAddress(new NodeAddress("moved.onion", 9999));
        seller.setNodeAddress(new NodeAddress("moved.onion", 9998));
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        assertEquals(buyerAddress, new ArbitratorSendDisputeOpenedMessageToBuyer(null, trade) {
            NodeAddress receiverAddress() {
                return getReceiverNodeAddress();
            }
        }.receiverAddress());
        assertEquals(sellerAddress, new ArbitratorSendDisputeOpenedMessageToSeller(null, trade) {
            NodeAddress receiverAddress() {
                return getReceiverNodeAddress();
            }
        }.receiverAddress());
    }

    @Test
    public void testPaymentMessagesRequireTheSigningTrader() throws Exception {
        Trade trade = newTrade(false);
        ArbitratorTrade arbitrator = new ArbitratorTrade(trade.getOffer(), trade.getAmount(), 1, trade.getXmrWalletService(),
                trade.getProcessModel(), "uid", null, null, null, null);
        var encryptionKey = Encryption.generateKeyPair().getPublic();
        var buyerKey = Sig.generateKeyPair().getPublic();
        var sellerKey = Sig.generateKeyPair().getPublic();
        arbitrator.getBuyer().setPubKeyRing(new PubKeyRing(buyerKey, encryptionKey));
        arbitrator.getSeller().setPubKeyRing(new PubKeyRing(sellerKey, encryptionKey));
        ArbitratorProtocol protocol = new ArbitratorProtocol(arbitrator);
        DecryptedMessageWithPubKey envelope = mock(DecryptedMessageWithPubKey.class);
        when(envelope.getSignaturePubKey()).thenReturn(buyerKey);
        when(envelope.getNetworkEnvelope()).thenReturn(mock(PaymentReceivedMessage.class));
        assertFalse(protocol.isPubKeyValid(envelope));
        when(envelope.getSignaturePubKey()).thenReturn(sellerKey);
        assertTrue(protocol.isPubKeyValid(envelope));
        when(envelope.getNetworkEnvelope()).thenReturn(mock(PaymentSentMessage.class));
        assertFalse(protocol.isPubKeyValid(envelope));
        when(envelope.getSignaturePubKey()).thenReturn(buyerKey);
        assertTrue(protocol.isPubKeyValid(envelope));
    }

    @Test
    public void testEarlyPaymentReceivedMessageDoesNotLatchTrade() {
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class)) {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            });
            var sellerKey = Sig.generateKeyPair();
            PaymentReceivedMessage message = new PaymentReceivedMessage("trade-id", new NodeAddress("seller.onion", 9999), "uid", null, null, null, false, null, null, null, null);
            message.setSellerSignature(HavenoUtils.sign(sellerKey.getPrivate(), JsonUtil.objectToJsonWithBuyerSignature(message)));
            Trade trade = mock(BuyerTrade.class, RETURNS_DEEP_STUBS);
            when(trade.getId()).thenReturn("trade-id");
            when(trade.getProcessModel().getOfferId()).thenReturn("trade-id");
            when(trade.getLock()).thenReturn(new Object());
            when(trade.isInitialized()).thenReturn(true);
            when(trade.isBuyer()).thenReturn(true);
            when(trade.getContractHash()).thenReturn(null);
            when(trade.getSeller().getPubKeyRing()).thenReturn(new PubKeyRing(sellerKey.getPublic(), Encryption.generateKeyPair().getPublic()));
            when(trade.getSeller().getPaymentReceivedMessage()).thenReturn(message);
            doAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            }).when(trade).persistNow(any());
            TestProtocol protocol = new TestProtocol(trade);

            // a message which arrives before the buyer confirmed the payment is ignored, and the trade can be latched again
            when(trade.getPhase()).thenReturn(Trade.Phase.DEPOSITS_UNLOCKED);
            protocol.receive(message);
            InOrder order = inOrder(trade);
            order.verify(trade).awaitInitialized();
            order.verify(trade).getPhase();
            verify(trade.getProcessModel(), never()).setTradeMessage(any());
            protocol.complete(message.getSenderNodeAddress(), mock(DepositResponse.class));
        }
    }

    @Test
    public void testOnlyBuyerSignsUnsignedPayoutWithoutPaymentSentMessage() throws Exception {
        Trade trade = mock(Trade.class, RETURNS_DEEP_STUBS);
        PaymentReceivedMessage message = mock(PaymentReceivedMessage.class);
        when(message.getUnsignedPayoutTxHex()).thenReturn("unsigned");
        ProcessPaymentReceivedMessage task = new ProcessPaymentReceivedMessage(null, trade);
        var process = ProcessPaymentReceivedMessage.class.getDeclaredMethod("processPayoutTx", PaymentReceivedMessage.class);
        process.setAccessible(true);
        when(trade.isArbitrator()).thenReturn(true);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        process.invoke(task, message);
        when(trade.getPayoutTxHex()).thenReturn("cached");
        process.invoke(task, message);
        verify(trade, never()).processPayoutTx(any(), anyBoolean(), anyBoolean());
        when(message.getSignedPayoutTxHex()).thenReturn("signed");
        process.invoke(task, message);
        verify(trade).processPayoutTx("signed", false, true);

        when(trade.isArbitrator()).thenReturn(false);
        when(trade.isBuyer()).thenReturn(true);
        when(trade.getPayoutTxHex()).thenReturn(null);
        when(message.getSignedPayoutTxHex()).thenReturn(null);
        process.invoke(task, message);
        verify(trade).processPayoutTx("unsigned", true, true);
    }

    @Test
    public void testSellerSignatureAuthorizesArbitratorForExactPayout() throws Exception {
        Trade seller = newTrade(true);
        var sellerKey = Sig.generateKeyPair();
        var buyerKey = Sig.generateKeyPair();
        var encryptionKey = Encryption.generateKeyPair().getPublic();
        var provider = mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS);
        when(provider.getP2PService().getAddress()).thenReturn(new NodeAddress("seller:1000"));
        when(provider.getP2PService().getKeyRing().getSignatureKeyPair()).thenReturn(sellerKey);
        seller.getProcessModel().applyTransient(provider, mock(TradeManager.class), seller.getOffer());
        seller.setContractHash(Hash.getSha256Hash("contract"));
        seller.getSelf().setUnsignedPayoutTxHex("unsigned");
        seller.getArbitrator().setNodeAddress(new NodeAddress("arbitrator:1001"));
        seller.getBuyer().setNodeAddress(new NodeAddress("buyer:1002"));
        Trade buyer = newTrade(false);
        var buyerProvider = mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS);
        when(buyerProvider.getP2PService().getAddress()).thenReturn(new NodeAddress("buyer:1002"));
        when(buyerProvider.getP2PService().getKeyRing().getSignatureKeyPair()).thenReturn(buyerKey);
        buyer.getProcessModel().applyTransient(buyerProvider, mock(TradeManager.class), buyer.getOffer());
        buyer.setContractHash(seller.getContractHash());
        buyer.getSeller().setNodeAddress(new NodeAddress("seller:1000"));
        new BuyerSendPaymentSentMessageToSeller(null, buyer) {
            void compose() { getMailboxMessage(buyer.getId()); }
        }.compose();
        PaymentSentMessage sent = buyer.getSeller().getPaymentSentMessage();
        seller.getBuyer().setPaymentSentMessage(sent);

        new SellerSendPaymentReceivedMessageToBuyer(null, seller) {
            void compose() { getMailboxMessage(seller.getId()); }
        }.compose();
        new SellerSendPaymentReceivedMessageToArbitrator(null, seller) {
            void compose() { getMailboxMessage(seller.getId()); }
        }.compose();
        PaymentReceivedMessage buyerReceipt = seller.getBuyer().getPaymentReceivedMessage();
        var saved = (protobuf.TradePeer) seller.getArbitrator().toProtoMessage();
        PaymentReceivedMessage receipt = TradePeer.fromProto(saved, null).getPaymentReceivedMessage();

        Trade arbitrator = mock(ArbitratorTrade.class, RETURNS_DEEP_STUBS);
        when(arbitrator.getId()).thenReturn(receipt.getOfferId());
        when(arbitrator.isArbitrator()).thenReturn(true);
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(arbitrator.getContractHash()).thenReturn(seller.getContractHash());
        when(arbitrator.getSeller().getPubKeyRing()).thenReturn(new PubKeyRing(sellerKey.getPublic(), encryptionKey));
        when(arbitrator.getBuyer().getPubKeyRing()).thenReturn(new PubKeyRing(buyerKey.getPublic(), encryptionKey));
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, receipt);
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, buyerReceipt);
        ProcessPaymentReceivedMessage task = new ProcessPaymentReceivedMessage(null, arbitrator);
        var process = ProcessPaymentReceivedMessage.class.getDeclaredMethod("processPayoutTx", PaymentReceivedMessage.class);
        process.setAccessible(true);

        // the signatures are valid only for the contract and the exact message
        when(arbitrator.getContractHash()).thenReturn(Hash.getSha256Hash("other contract"));
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentSentMessage(arbitrator, sent));
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentReceivedMessage(arbitrator, receipt));
        process.invoke(task, receipt);
        when(arbitrator.getContractHash()).thenReturn(seller.getContractHash());
        var changed = saved.getPaymentReceivedMessage().toBuilder().setUnsignedPayoutTxHex("other payout").build();
        PaymentReceivedMessage other = PaymentReceivedMessage.fromProto(changed, Version.getP2PMessageVersion());
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentReceivedMessage(arbitrator, other));
        process.invoke(task, other);

        // a signature over the message alone, as made before v1.15, is still valid but lets no arbitrator sign
        PaymentSentMessage legacy = new PaymentSentMessage(seller.getId(), sent.getSenderNodeAddress(), null, null, "legacy", null, null, null, null);
        legacy.setBuyerSignature(HavenoUtils.sign(buyerKey.getPrivate(), JsonUtil.objectToJson(legacy)));
        HavenoUtils.verifyPaymentSentMessage(arbitrator, legacy);
        String otherAsJson = JsonUtil.objectToJsonWithBuyerSignature(other);
        assertTrue(otherAsJson.contains("buyerSignature") && !JsonUtil.objectToJson(other).contains("buyerSignature"));
        other.setSellerSignature(HavenoUtils.sign(sellerKey.getPrivate(), otherAsJson));
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, other);
        process.invoke(task, other);

        // the arbitrator signs only without a dispute or cached payout and with the buyer's payment sent message
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        process.invoke(task, receipt);
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(arbitrator.getPayoutTxHex()).thenReturn("cached");
        process.invoke(task, receipt);
        when(arbitrator.getPayoutTxHex()).thenReturn(null);
        process.invoke(task, buyerReceipt);
        verify(arbitrator, never()).processPayoutTx(any(), anyBoolean(), anyBoolean());
        process.invoke(task, receipt);
        verify(arbitrator).processPayoutTx("unsigned", true, true);
    }

    @Test
    public void testFundsBeyondDepositsDoNotBlockPayout() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        BigInteger deposits = trade.getBuyer().getDepositTx().getIncomingAmount().add(trade.getSeller().getDepositTx().getIncomingAmount());
        BigInteger fee = BigInteger.TEN;
        BigInteger buyerAmount = BigInteger.valueOf(AMOUNT);
        BigInteger sellerAmount = deposits.subtract(buyerAmount).subtract(fee);
        MoneroTxWallet payoutTx = mock(MoneroTxWallet.class);
        when(payoutTx.getUnlockTime()).thenReturn(BigInteger.ZERO);
        when(payoutTx.getChangeAmount()).thenReturn(BigInteger.ZERO);
        when(payoutTx.getOutputSum()).thenReturn(buyerAmount.add(sellerAmount));
        when(payoutTx.getFee()).thenReturn(fee);
        var verifyPayoutTx = Trade.class.getDeclaredMethod("verifyPayoutTx", MoneroTxWallet.class, BigInteger.class, BigInteger.class, BigInteger.class, BigInteger.class);
        verifyPayoutTx.setAccessible(true);

        // funds which no deposit sent are not part of the trade
        BigInteger buyerDeposit = trade.getBuyer().getDepositTx().getIncomingAmount();
        BigInteger sellerDeposit = trade.getSeller().getDepositTx().getIncomingAmount();
        BigInteger extra = BigInteger.valueOf(1000000);
        when(wallet.getUnlockedBalance()).thenReturn(deposits.add(extra));
        doReturn(List.of(output("buyer", buyerDeposit), output("seller", sellerDeposit), output("extra", extra))).when(wallet).getOutputs();
        verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount);

        // the payout must still release the deposits, which are read from the wallet and not from the trade's deposit txs
        trade.getSeller().setDepositTx(null);
        doReturn(List.of(output("buyer", buyerDeposit), output("seller", sellerDeposit.add(extra)))).when(wallet).getOutputs();
        InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount));
        assertTrue(e.getCause() instanceof IllegalArgumentException);

        // a dropped deposit leaves the balance of the other, so the payout is not held to the dropped amount
        doReturn(List.of(output("buyer", buyerDeposit), output("extra", extra))).when(wallet).getOutputs();
        verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount);
    }

    @Test
    public void testMultisigImportIsNeededOnlyForDeposits() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        when(wallet.isMultisigImportNeeded()).thenReturn(true);
        var isNeeded = Trade.class.getDeclaredMethod("isMultisigImportNeededForDeposits");
        isNeeded.setAccessible(true);

        // the deposits need the import
        doReturn(List.of(output("buyer", false), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // only one deposit has it
        doReturn(List.of(output("buyer", true), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // funds which no deposit sent do not need it
        doReturn(List.of(output("buyer", true), output("seller", true), output("extra", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));

        // a deposit of two outputs needs it for both
        doReturn(List.of(output("buyer", true), output("buyer", false), output("seller", true))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // a deposit which the chain dropped has no output to import
        doReturn(List.of(output("buyer", true), output("extra", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));

        // a deposit's output needs it before the trade's deposit tx is updated
        trade.getSeller().setDepositTx(null);
        doReturn(List.of(output("buyer", true), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // the buyer as taker without a deposit has no deposit output
        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(true);
        doReturn(List.of(output("buyer", false), output("seller", true))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));
        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(false);

        // the wallet does not ask for an import
        when(wallet.isMultisigImportNeeded()).thenReturn(false);
        doReturn(List.of(output("buyer", false), output("seller", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));
    }

    // a multisig wallet knows an output's key image once the multisig info of its outputs is imported
    private static MoneroOutputWallet output(String txHash, boolean imported) {
        MoneroOutputWallet output = mock(MoneroOutputWallet.class);
        when(output.getTx()).thenReturn(new MoneroTxWallet().setHash(txHash));
        when(output.getKeyImage()).thenReturn(imported ? new MoneroKeyImage("ki_" + txHash) : null);
        return output;
    }

    private static MoneroOutputWallet output(String txHash, BigInteger amount) {
        MoneroOutputWallet output = output(txHash, true);
        when(output.getAmount()).thenReturn(amount);
        return output;
    }

    @Test
    public void testDepositReceiptsBeforeRelayAndAfterUnlock() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        trade.getProcessModel().setMultisigAddress("multisig");
        for (TradePeer trader : List.of(trade.getBuyer(), trade.getSeller())) {
            String hash = trader.getDepositTxHash();
            MoneroCheckTx check = new MoneroCheckTx();
            check.setIsGood(true);
            check.setInTxPool(true);
            check.setReceivedAmount(trader.getDepositTx().getIncomingAmount());
            when(wallet.getTxProof(hash, "multisig", "")).thenReturn("proof-" + hash);
            when(wallet.checkTxProof(hash, "multisig", "", "proof-" + hash)).thenReturn(check);
        }
        trade.verifyDepositsBeforeRelay();
        assertTrue(trade.hasValidDepositAmounts());
        MoneroCheckTx receipt = wallet.checkTxProof("buyer", "multisig", "", "proof-buyer");
        receipt.setIsGood(false);
        assertThrows(IllegalArgumentException.class, trade::verifyDepositsBeforeRelay);
        receipt.setIsGood(true);
        receipt.setReceivedAmount(BigInteger.TEN);
        assertThrows(IllegalArgumentException.class, trade::verifyDepositsBeforeRelay);
        trade.getBuyer().setSecurityDeposit(BigInteger.TEN); // already overwritten before upgrading
        trade.getBuyer().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.TEN);
        assertFalse(trade.hasValidDepositAmounts());
        var poll = Trade.class.getDeclaredMethod("setDepositTxs", List.class, boolean.class);
        poll.setAccessible(true);
        trade.setErrorMessage("Earlier error");
        poll.invoke(trade, List.of(trade.getMakerDepositTx(), trade.getTakerDepositTx()), true);
        assertTrue(trade.isDepositsUnlocked());
        assertTrue(trade.isCancelPermitted());
        assertTrue(trade.getErrorMessage().startsWith("Invalid deposit amounts"));
        assertTrue(trade.getErrorMessage().contains("Earlier error"));
        String warning = trade.getErrorMessage();
        poll.invoke(trade, List.of(trade.getMakerDepositTx(), trade.getTakerDepositTx()), true);
        assertEquals(warning, trade.getErrorMessage());

        trade.setState(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
        ErrorMessageHandler error = mock(ErrorMessageHandler.class);
        new SellerProtocol((SellerTrade) trade).onPaymentReceived(mock(ResultHandler.class), error);
        verify(error).handleErrorMessage(anyString());
        assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());

        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(true);
        trade.getBuyer().setDepositTx(null);
        trade.verifyDepositsBeforeRelay();
        assertTrue(trade.hasValidDepositAmounts());
        trade.getSeller().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.valueOf(AMOUNT));
        assertFalse(trade.hasValidDepositAmounts());
    }

    @Test
    public void testRefusedMultisigHexDoesNotBlockImportOfOtherPeer() throws Exception {
        Trade trade = fundedTrade(true);
        trade.setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        setField(XmrWalletBase.class, trade, "xmrConnectionService", mock(XmrConnectionService.class));
        trade.getBuyer().setUpdatedMultisigHex("refused");
        trade.getArbitrator().setUpdatedMultisigHex("valid");

        // the wallet refuses every hex of an import if it cannot authenticate one of them
        when(wallet.importMultisigHex(any(), anyBoolean())).thenAnswer(invocation -> {
            if (((List<?>) invocation.getArgument(0)).contains("refused")) throw new MoneroError("Error calling import_multisig: Failed to authenticate ciphertext");
            return 2;
        });
        var doImportMultisigHex = Trade.class.getDeclaredMethod("doImportMultisigHex", boolean.class, Long.class);
        doImportMultisigHex.setAccessible(true);
        doImportMultisigHex.invoke(trade, true, null);
        verify(wallet).importMultisigHex(List.of("valid"), false);

        // the other hex must complete the import of the deposits, whatever an output which no deposit sent still needs
        when(wallet.isMultisigImportNeeded()).thenReturn(true);
        doReturn(List.of(output("seller", true), output("buyer", false))).when(wallet).getOutputs();
        assertTrue(assertThrows(InvocationTargetException.class, () -> doImportMultisigHex.invoke(trade, true, null)).getCause() instanceof MoneroError);
        doReturn(List.of(output("seller", true), output("buyer", true), output("extra", false))).when(wallet).getOutputs();
        doImportMultisigHex.invoke(trade, true, null);
        when(wallet.isMultisigImportNeeded()).thenReturn(false);

        // with no other hex to import, the wallet's error is thrown as before
        trade.getArbitrator().setUpdatedMultisigHex(null);
        assertTrue(assertThrows(InvocationTargetException.class, () -> doImportMultisigHex.invoke(trade, true, null)).getCause() instanceof MoneroError);
    }

    @Test
    public void testTradeInfoReportsDepositAmountsSeparatelyFromUnlock() {
        Res.setup();
        Trade trade = fundedTrade(false);
        trade.setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
        Offer offer = trade.getOffer();
        when(offer.getShortId()).thenReturn("offer");
        when(offer.getCounterCurrencyCode()).thenReturn("USD");
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.ZELLE);
        when(offer.getMakerFee(trade.getAmount())).thenReturn(BigInteger.ZERO);
        when(offer.getTakerFee(trade.getAmount())).thenReturn(BigInteger.ZERO);
        OfferInfo offerInfo = OfferInfo.fromProto(haveno.proto.grpc.OfferInfo.getDefaultInstance());
        try (MockedStatic<OfferInfo> offers = mockStatic(OfferInfo.class)) {
            offers.when(() -> OfferInfo.toOfferInfo(offer, false)).thenReturn(offerInfo);
            assertTrue(TradeInfo.toTradeInfo(trade).toProtoMessage().getHasValidDepositAmounts());

            trade.getSeller().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.valueOf(AMOUNT));
            var info = TradeInfo.toTradeInfo(trade).toProtoMessage();
            assertTrue(info.getIsDepositsUnlocked());
            assertFalse(info.getHasValidDepositAmounts());

            trade.getSeller().setDepositTx(null);
            assertFalse(TradeInfo.toTradeInfo(trade).toProtoMessage().getHasValidDepositAmounts());
        }
    }

    @Test
    public void testSellerRecoversMissingDepositsBeforeConfirmingPayment() {
        for (boolean shortDeposit : new boolean[]{false, true}) {
            try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class)) {
                SellerTrade trade = spy((SellerTrade) fundedTrade(true));
                trade.setState(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
                MoneroTxWallet deposit = trade.getMakerDepositTx();
                trade.getMaker().setDepositTx(null);
                if (shortDeposit) deposit.getIncomingTransfers().get(0).setAmount(BigInteger.TEN);
                doNothing().when(trade).updateWallet();
                doAnswer(invocation -> {
                    trade.getMaker().setDepositTx(deposit);
                    return null;
                }).when(trade).recoverIfMissingWalletData();

                ErrorMessageHandler error = mock(ErrorMessageHandler.class);
                new SellerProtocol(trade).onPaymentReceived(mock(ResultHandler.class), error);
                ArgumentCaptor<Runnable> recovery = ArgumentCaptor.forClass(Runnable.class);
                threads.verify(() -> ThreadUtils.execute(recovery.capture(), eq("offer")));
                assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());
                recovery.getValue().run();
                InOrder order = inOrder(trade);
                order.verify(trade).updateWallet();
                order.verify(trade).recoverIfMissingWalletData();
                if (shortDeposit) {
                    verify(error).handleErrorMessage(anyString());
                    assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());
                } else {
                    verify(error, never()).handleErrorMessage(anyString());
                    assertEquals(Trade.State.SELLER_CONFIRMED_PAYMENT_RECEIPT, trade.getState());
                }
            }
        }
    }

    @Test
    public void testCancelRequests() {
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        assertTrue(seller.canRequestCancel(buyer));
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(seller.canRequestCancel(buyer)); // repeated request
        seller.setCancelState(CancelState.DECLINED);
        assertFalse(seller.canRequestCancel(buyer)); // request after a decline
        assertTrue(buyer.canRequestCancel(seller));
        buyer.setCancelState(CancelState.REQUESTED);
        assertTrue(seller.canRequestCancel(buyer)); // agrees to the buyer's request
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(seller.canRequestCancel(buyer));
        assertFalse(buyer.canRequestCancel(seller));
    }

    @Test
    public void testCanceled() {
        Trade trade = mockTrade(false);
        TradePeer seller = new TradePeer();
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(trade.isCancelPermitted()).thenCallRealMethod();
        when(trade.isCancelAgreed()).thenCallRealMethod();
        when(trade.isCanceled()).thenCallRealMethod();
        assertFalse(trade.isCanceled()); // payout without a request to cancel
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertFalse(trade.isCanceled()); // only the seller's request creates a payout tx
        trade.getBuyer().setCancelState(CancelState.UNDEFINED);
        seller.setCancelState(CancelState.DECLINED);
        assertTrue(trade.isCanceled()); // a decline cannot revoke an already delivered payout tx
        when(trade.isSeller()).thenReturn(false);
        assertFalse(trade.isCanceled()); // the buyer discarded the payout tx on declining
        when(trade.isSeller()).thenReturn(true);
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCanceled()); // the seller's earlier payout tx can still be published
        trade.getBuyer().setCancelState(CancelState.UNDEFINED);
        seller.setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCanceled());
        when(trade.isSeller()).thenReturn(false);
        assertTrue(trade.isCanceled()); // the buyer can publish the seller's payout tx
        when(trade.isSeller()).thenReturn(true);
        assertFalse(trade.isCancelPermitted()); // payout is published
        assertFalse(trade.shouldPublishTradeStatistics());
        when(trade.isPaymentMarkedSent()).thenReturn(true);
        assertFalse(trade.isCanceled()); // payout after the payment was marked sent
        when(trade.isPaymentMarkedSent()).thenReturn(false);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        assertTrue(trade.isCanceled()); // opening a dispute cannot revoke a cancel payout

        // traders can agree to cancel until the payment is marked sent, a dispute opens or the payout is published
        when(trade.isPayoutPublished()).thenReturn(false);
        assertFalse(trade.isCancelPermitted());
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        assertTrue(trade.isCancelPermitted());
        assertFalse(trade.isCancelAgreed()); // buyer has not asked
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCancelAgreed());
        when(trade.isPaymentMarkedSent()).thenReturn(true);
        assertFalse(trade.isCancelPermitted());
        assertFalse(trade.isCancelAgreed());
        when(trade.isPaymentMarkedSent()).thenReturn(false);
        when(trade.getPaymentSentDate()).thenReturn(1L);
        assertFalse(trade.isCancelPermitted()); // payment was marked sent before the state was reset
        when(trade.isPayoutPublished()).thenReturn(true);
        assertFalse(trade.isCanceled()); // so its payout is not a cancel
    }

    @Test
    public void testCancelPayoutWhileDisputeOpens() {
        Dispute dispute = mockDispute(null, 0, 1); // a ticket can close without a ruling
        Trade trade = mockTrade(false, dispute);
        TradePeer seller = new TradePeer();
        seller.setSecurityDeposit(BigInteger.valueOf(BUYER_DEPOSIT));
        seller.setCancelState(CancelState.REQUESTED);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        when(trade.getDisputeResult()).thenCallRealMethod();
        when(trade.isCanceled()).thenCallRealMethod();
        when(trade.getOptionalAmount()).thenReturn(Optional.of(BigInteger.valueOf(AMOUNT)));
        MoneroTxWallet payout = new MoneroTxWallet().setFee(BigInteger.TEN).setIsConfirmed(false);
        doCallRealMethod().when(trade).setPayoutTx(payout);

        trade.setPayoutTx(payout);
        assertTrue(trade.isCanceled());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT - 5), trade.getBuyer().getPayoutAmount());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5), seller.getPayoutAmount());
        assertEquals(BigInteger.ZERO, ClosedTradableUtil.getTotalAmount(List.of(trade)));

        // an arbitrator's payout can be observed before its ruling arrives
        DisputeResult ruling = mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 2).getDisputeResultProperty().get();
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(BUYER_DEPOSIT));
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.BUYER_AND_SELLER);
        dispute.getDisputeResultProperty().set(ruling);
        trade.setPayoutTx(payout);
        assertFalse(trade.isCanceled());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5), trade.getBuyer().getPayoutAmount());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT - 5), seller.getPayoutAmount());
        assertEquals(BigInteger.valueOf(AMOUNT), ClosedTradableUtil.getTotalAmount(List.of(trade)));

        // a mirrored ticket without a result must not hide the ruling
        Dispute noRuling = mockDispute(null, 0, 3);
        when(trade.getDisputes()).thenReturn(List.of(dispute, noRuling));
        assertFalse(trade.isCanceled());
    }

    @Test
    public void testCancelActionable() {
        Trade trade = mockTrade(false);
        TradePeer seller = new TradePeer();
        TradePeer buyer = trade.getBuyer();
        when(trade.getSelf()).thenReturn(seller);
        when(trade.getTradePeer()).thenReturn(buyer);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(trade.isPayoutPublished()).thenReturn(false);
        when(trade.isDepositsUnlocked()).thenReturn(true);
        when(trade.isCancelPermitted()).thenCallRealMethod();
        when(trade.isCancelActionable()).thenCallRealMethod();
        assertFalse(trade.isCancelActionable()); // the peer has not asked
        buyer.setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCancelActionable()); // the peer's request can be answered
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(trade.isCancelActionable()); // the seller agreed and waits for the buyer
        when(trade.isBuyer()).thenReturn(true);
        assertTrue(trade.isCancelActionable()); // the buyer completes an agreed cancel
        when(trade.isDepositsUnlocked()).thenReturn(false);
        assertFalse(trade.isCancelActionable());
    }

    @Test
    public void testSignedCancelKeepsBuyerPolling() {
        Trade trade = mockTrade(false);
        when(trade.isIdling()).thenCallRealMethod();
        when(trade.walletExistsNoSync()).thenReturn(true);
        when(trade.isPayoutPublished()).thenReturn(false);
        when(trade.isDepositsUnlocked()).thenReturn(true);
        when(trade.isDepositsFinalized()).thenReturn(true);
        when(trade.isBuyer()).thenReturn(true);
        when(trade.isSeller()).thenReturn(false);
        when(trade.isCancelSigned()).thenCallRealMethod();
        assertTrue(trade.isIdling());
        trade.getBuyer().setCancelPayoutTxHex("signed-cancel");
        assertFalse(trade.isIdling()); // the daemon may have accepted a broadcast which returned an error
        when(trade.isPayoutUnlocked()).thenReturn(true);
        assertTrue(trade.isIdling());
    }

    @Test
    public void testCancelSubmissionFailureKeepsOnlyPotentiallyPublishedHex() throws Exception {
        for (boolean previouslySigned : List.of(false, true)) {
            for (String error : List.of("Failed to parse multisig tx data.", "Not enough signers signed this transaction.", "Transaction was rejected by daemon")) {
                try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> utils = mockStatic(HavenoUtils.class, CALLS_REAL_METHODS)) {
                    utils.when(() -> HavenoUtils.waitFor(anyLong())).thenAnswer(invocation -> null); // skip the delay between attempts
                    MoneroWallet wallet = fixture.prepareCancelWallet();
                    if (previouslySigned) fixture.self.setCancelPayoutTxHex("signed-cancel");
                    when(wallet.submitMultisigTxHex("signed-cancel")).thenThrow(new MoneroError(error));

                    boolean isRejected = error.contains("was rejected");
                    RuntimeException e = assertThrows(RuntimeException.class, () -> fixture.trade.processCancelPayoutTx("cancel-payout"));
                    assertEquals(!isRejected, e instanceof IllegalArgumentException);
                    boolean mayBePublished = previouslySigned || isRejected;
                    assertEquals(mayBePublished ? "signed-cancel" : null, fixture.self.getCancelPayoutTxHex());
                    assertEquals(mayBePublished, fixture.trade.isCancelSigned()); // only an unsubmitted cancel can release the payment guard
                    InOrder order = inOrder(fixture.manager, wallet);
                    order.verify(fixture.manager).persistNowAndWait();
                    order.verify(wallet).submitMultisigTxHex("signed-cancel");
                    verify(wallet, times(isRejected ? TradeProtocol.MAX_ATTEMPTS : 1)).submitMultisigTxHex("signed-cancel"); // a rejected cancel is submitted again
                    verify(wallet, times(previouslySigned ? 0 : 1)).signMultisigTxHex("cancel-payout");
                }
            }
        }
    }

    @Test
    public void testRejectedCancelIsSubmittedAgainThroughOtherConnections() throws Exception {
        try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> utils = mockStatic(HavenoUtils.class, CALLS_REAL_METHODS)) {
            utils.when(() -> HavenoUtils.waitFor(anyLong())).thenAnswer(invocation -> null); // skip the delay between attempts
            MoneroWallet wallet = fixture.prepareCancelWallet();
            MoneroRpcConnection connection = new MoneroRpcConnection("http://localhost:18081");
            when(fixture.connectionService.getConnection()).thenReturn(connection);
            when(fixture.connectionService.isConnected()).thenReturn(true);
            when(wallet.getDaemonConnection()).thenReturn(connection);
            MoneroError rejection = new MoneroError("Transaction was rejected by daemon");
            when(wallet.submitMultisigTxHex("signed-cancel")).thenThrow(rejection, rejection).thenReturn(List.of("cancel-tx"));

            fixture.trade.processCancelPayoutTx("cancel-payout");
            verify(wallet, times(3)).submitMultisigTxHex("signed-cancel");
            verify(wallet).signMultisigTxHex("cancel-payout"); // the same signed payout tx is submitted each time
            verify(fixture.connectionService).requestConnectionSwitch(connection, fixture.trade, true);
            verify(fixture.trade).setPayoutState(Trade.PayoutState.PAYOUT_PUBLISHED);
            assertEquals("signed-cancel", fixture.self.getCancelPayoutTxHex());
        }
    }

    @Test
    public void testCancelPayoutIsNotSubmittedIfPersistenceFails() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            MoneroWallet wallet = fixture.prepareCancelWallet();
            CompletionException failure = new CompletionException(new IllegalStateException("disk unavailable"));
            doThrow(failure).when(fixture.manager).persistNowAndWait();

            IllegalStateException error = assertThrows(IllegalStateException.class, () -> fixture.trade.processCancelPayoutTx("cancel-payout"));
            assertSame(failure, error.getCause());
            assertEquals("signed-cancel", fixture.self.getCancelPayoutTxHex());
            assertTrue(fixture.trade.isCancelSigned());
            verify(fixture.manager).persistNowAndWait();
            verify(wallet).signMultisigTxHex("cancel-payout");
            verify(wallet, never()).submitMultisigTxHex(anyString());
        }
    }

    @Test
    public void testCancelRequestPersistsBeforeSending() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState()); // not requested until the message can be sent
                return fixture.payout;
            });
            doAnswer(invocation -> {
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                return null;
            }).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            InOrder order = inOrder(fixture.manager, fixture.mailbox);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
        }
    }

    @Test
    public void testCancelRequestDoesNotSendIfPersistenceFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(errorHandler).handleErrorMessage(anyString());
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
        }
    }

    @Test
    public void testCancelStateIsPersisted() {
        for (CancelState state : CancelState.values()) {
            TradePeer peer = new TradePeer();
            peer.setCancelState(state);
            assertEquals(state, TradePeer.fromProto((protobuf.TradePeer) peer.toProtoMessage(), null).getCancelState());
        }
    }

    @Test
    public void testCancelDeclineAnswersOnceApplied() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isBuyer()).thenReturn(true);
            when(fixture.trade.isSeller()).thenReturn(false);
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler); // the peer has not asked
            verify(errorHandler).handleErrorMessage(anyString());

            // a decline which cannot be kept leaves the request and its payout tx to answer
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "request", false, "cancel-payout", "multisig"));
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler);
            verify(errorHandler).handleErrorMessage("disk unavailable");
            verify(resultHandler, never()).handleResult();
            assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
            assertEquals("cancel-payout", fixture.peer.getCancelPayoutTxHex());
            assertNull(fixture.self.getCancelTradeMessage());

            doNothing().when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler);
            verify(resultHandler).handleResult();
            assertEquals(CancelState.DECLINED, fixture.peer.getCancelState());
            assertNull(fixture.peer.getCancelPayoutTxHex());
            assertTrue(fixture.self.getCancelTradeMessage().isDeclined());
        }
    }

    @Test
    public void testFailedCancelRequestKeepsPendingDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.receive();
            fixture.protocol.onCancelDeclined(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage decline = fixture.self.getCancelTradeMessage();
            assertTrue(decline.isDeclined());

            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            assertEquals(decline, fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(decline), any());
        }
    }

    @Test
    public void testCancelSucceedsIfPersistingCompletionNoticeFails() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            MoneroWallet wallet = fixture.prepareCancelWallet();
            fixture.peer.setCancelState(CancelState.REQUESTED);
            fixture.peer.setCancelPayoutTxHex("cancel-payout");
            when(wallet.submitMultisigTxHex("signed-cancel")).thenAnswer(invocation -> {
                when(fixture.trade.isPayoutPublished()).thenReturn(true);
                return List.of("cancel-tx");
            });
            doAnswer(invocation -> null).doThrow(new IllegalStateException("disk unavailable"))
                    .when(fixture.manager).persistNowAndWait();
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);

            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            InOrder order = inOrder(fixture.manager, wallet, resultHandler);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(wallet).submitMultisigTxHex("signed-cancel");
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(resultHandler).handleResult();
            verify(errorHandler, never()).handleErrorMessage(any());
            assertTrue(fixture.trade.isPayoutPublished());
            assertTrue(fixture.trade.isCancelSigned());
        }
    }

    @Test
    public void testCancelIsOnlyConfirmedForCancelPayout() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.prepareCancelWallet();
            fixture.peer.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.isPayoutPublished()).thenReturn(true); // e.g. after the buyer paid and the seller confirmed
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);

            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            verify(resultHandler, never()).handleResult();
            verify(errorHandler).handleErrorMessage(any());
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());

            when(fixture.trade.isCanceled()).thenReturn(true);
            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            verify(resultHandler).handleResult();
        }
    }

    @Test
    public void testCancelRequestSurvivesUncertainDelivery() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onFault("not sufficiently broadcast");
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
            verify(errorHandler).handleErrorMessage(anyString());

            // the buyer can receive the request and publish without its completion notice arriving
            when(fixture.trade.getBuyer()).thenReturn(fixture.peer);
            when(fixture.trade.getSeller()).thenReturn(fixture.self);
            when(fixture.trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
            when(fixture.trade.isPayoutPublished()).thenReturn(true);
            when(fixture.trade.isCanceled()).thenCallRealMethod();
            assertEquals(CancelState.UNDEFINED, fixture.peer.getCancelState());
            assertTrue(fixture.trade.isCanceled());
        }
    }

    @Test
    public void testCancelRequestRollsBackIfPayoutCreationFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.createCancelPayoutTx()).thenThrow(new IllegalStateException("wallet unavailable"));
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(errorHandler).handleErrorMessage(anyString());
        }
    }

    @Test
    public void testCancelMessageIsResentUntilAcked() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.peer.setCancelState(CancelState.REQUESTED);
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onFault("no connections");
                return null;
            }).doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onArrived();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            verify(errorHandler).handleErrorMessage(anyString());
            assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();

            // the agreement is sent again after a fault, and after it arrived without an ack
            fixture.resend();
            fixture.resend();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            assertEquals(List.of(2L, 4L, 8L), fixture.resendDelayMins);

            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), sent.getUid(), "trade-id", true, null));
            assertNull(fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageStoredInMailboxIsResentUntilAcked() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onStoredInMailbox();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ResultHandler resultHandler = mock(ResultHandler.class);
            fixture.protocol.onCancelRequested(resultHandler, mock(ErrorMessageHandler.class));
            verify(resultHandler).handleResult();
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();
            assertNotNull(sent);
            assertEquals(sent, TradePeer.fromProto((protobuf.TradePeer) fixture.self.toProtoMessage(), null).getCancelTradeMessage());
            assertEquals(SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX, fixture.resendDelayMins.get(fixture.resendDelayMins.size() - 1));
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), sent.getUid(), "trade-id", true, null));
            assertNull(fixture.self.getCancelTradeMessage());
            assertTrue(fixture.resends.isEmpty());
        }
    }

    @Test
    public void testRejectedAckDoesNotInterruptTradeCompletion() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new RejectedExecutionException()).when(fixture.manager).sendAckMessage(any(), any(), any(), eq(true), any(), any());
            DepositResponse response = mock(DepositResponse.class);
            DepositsConfirmedMessage confirmed = mock(DepositsConfirmedMessage.class);
            fixture.protocol.complete(fixture.peer.getNodeAddress(), response);
            fixture.protocol.complete(fixture.peer.getNodeAddress(), confirmed);
            verify(fixture.manager).sendAckMessage(any(), any(), eq(response), eq(true), any(), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(confirmed), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(confirmed);
        }
    }

    @Test
    public void testPeerNodeAddressIsFixed() {
        try (CancelFixture fixture = new CancelFixture()) {
            NodeAddress peerAddress = fixture.peer.getNodeAddress();
            NodeAddress otherAddress = new NodeAddress("other.onion", 9999);

            // a direct message which arrives from another address is handled at the peer's address
            fixture.receiveDirect(fixture.message, otherAddress);
            verify(fixture.manager).sendAckMessage(eq(peerAddress), any(), eq(fixture.message), eq(true), any(), any());

            // as is a mailbox message which names another address
            CancelTradeMessage named = new CancelTradeMessage("trade-id", otherAddress, "uid2", false, null, "multisig");
            fixture.receive(named);
            verify(fixture.manager).sendAckMessage(eq(peerAddress), any(), eq(named), eq(true), any(), any());
            assertEquals(peerAddress, fixture.peer.getNodeAddress());
        }
    }

    @Test
    public void testLoadedTradeHasPeerNodeAddressesOfContract() {
        PubKeyRing pubKeyRing = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        NodeAddress buyerAddress = new NodeAddress("buyer.onion", 9999);
        NodeAddress arbitratorAddress = new NodeAddress("arbitrator.onion", 9999);
        NodeAddress ownAddress = new NodeAddress("own.onion", 9999);
        NodeAddress movedAddress = new NodeAddress("moved.onion", 9999);
        protobuf.Contract contract = protobuf.Contract.newBuilder()
                .setOfferPayload(protobuf.OfferPayload.newBuilder().setPubKeyRing(pubKeyRing.toProtoMessage()))
                .setBuyerNodeAddress(buyerAddress.toProtoMessage())
                .setSellerNodeAddress(new NodeAddress("seller.onion", 9999).toProtoMessage())
                .setArbitratorNodeAddress(arbitratorAddress.toProtoMessage())
                .setMakerPubKeyRing(pubKeyRing.toProtoMessage())
                .setTakerPubKeyRing(pubKeyRing.toProtoMessage())
                .build();

        // the peers' addresses are the contract's, the node's own is kept
        Trade trade = newTrade(true);
        trade.getBuyer().setNodeAddress(movedAddress);
        trade.getArbitrator().setNodeAddress(movedAddress);
        trade.getSeller().setNodeAddress(ownAddress);
        Trade.fromProto(trade, protobuf.Trade.newBuilder()
                .setState(Trade.State.toProtoMessage(trade.getState()))
                .setPayoutState(Trade.PayoutState.toProtoMessage(trade.getPayoutState()))
                .setDisputeState(Trade.DisputeState.toProtoMessage(trade.getDisputeState()))
                .setPeriodState(Trade.TradePeriodState.toProtoMessage(trade.getPeriodState()))
                .setContract(contract)
                .build(), null);
        assertEquals(buyerAddress, trade.getBuyer().getNodeAddress());
        assertEquals(arbitratorAddress, trade.getArbitrator().getNodeAddress());
        assertEquals(ownAddress, trade.getSeller().getNodeAddress());
    }

    @Test
    public void testCancelRetriesAreBounded() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            for (int i = 0; i < TradeProtocol.MAX_CANCEL_RESEND_ATTEMPTS + 5; i++) fixture.resend();
            assertTrue(fixture.resendDelayMins.stream().allMatch(delay -> delay > 0 && delay <= SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX));
            verify(fixture.mailbox, times(TradeProtocol.MAX_CANCEL_RESEND_ATTEMPTS + 1)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testInitTradeRequestNackFailsOnlyTheTradeWhichSentTheRequest() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isTaker()).thenReturn(true);
            when(fixture.trade.getMaker()).thenReturn(fixture.peer);
            when(fixture.trade.getPhase()).thenReturn(Trade.Phase.INIT);
            when(fixture.trade.getProcessModel().getInitTradeRequestUids()).thenCallRealMethod();
            fixture.trade.getProcessModel().getInitTradeRequestUids().add("sent");

            // a nack of a request of an earlier take of the offer leaves the trade as it is, as does one which names no request
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), "earlier", "trade-id", false, "price out of tolerance"));
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), null, "trade-id", false, "unnamed"));
            verify(fixture.trade, never()).setErrorMessage(any());

            // a nack of the request which the trade sent fails it
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), "sent", "trade-id", false, "offer taken"));
            verify(fixture.trade).setErrorMessage("offer taken");
        }
    }

    @Test
    public void testCancelRetryUsesFreshConnectionAfterArrivalWithoutAck() {
        try (CancelFixture fixture = new CancelFixture()) {
            NetworkNode network = fixture.trade.getProcessModel().getP2PService().getNetworkNode();
            Connection other = mock(Connection.class);
            when(other.getPeersNodeAddressOptional()).thenReturn(Optional.of(new NodeAddress("other.onion", 9999)));
            when(network.getAllConnections()).thenReturn(Set.of(other));
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onArrived();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            verify(network, never()).closeConnections(any(), any());
            fixture.resend();
            verify(network).closeConnections(fixture.peer.getNodeAddress(), CloseConnectionReason.NO_ACK_RECEIVED);

            // sending needs another connection, so keep the trade peer's connection if it is the only one
            when(other.getPeersNodeAddressOptional()).thenReturn(Optional.of(fixture.peer.getNodeAddress()));
            fixture.resend();
            verify(network).closeConnections(any(), any());
        }
    }

    @Test
    public void testCancelPayoutRecoversAfterTemporaryWalletFailures() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            int[] attempts = {0};
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                if (++attempts[0] <= TradeProtocol.MAX_ATTEMPTS) throw new IllegalStateException("wallet unavailable");
                return fixture.payout;
            });
            for (int i = 0; i <= TradeProtocol.MAX_ATTEMPTS; i++) fixture.receive();
            verify(fixture.trade, times(TradeProtocol.MAX_ATTEMPTS + 1)).createCancelPayoutTx();
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
        }
    }

    @Test
    public void testOldCancelDeliveryDoesNotStopLatestMessage() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage first = fixture.self.getCancelTradeMessage();
            ArgumentCaptor<SendMailboxMessageListener> listener = ArgumentCaptor.forClass(SendMailboxMessageListener.class);
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), eq(first), listener.capture());
            fixture.receive();
            CancelTradeMessage latest = fixture.self.getCancelTradeMessage();
            assertFalse(first.getUid().equals(latest.getUid()));
            listener.getValue().onStoredInMailbox();
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), first.getUid(), "trade-id", true, null));
            assertEquals(latest, fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(latest), any());
        }
    }

    @Test
    public void testStaleCancelDeclineCannotUndoAgreement() {
        for (boolean restart : List.of(false, true)) {
            try (CancelFixture fixture = new CancelFixture()) {
                fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                CancelTradeMessage decline = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null);
                fixture.receive(decline);
                assertEquals(CancelState.DECLINED, fixture.self.getCancelState());

                // the peer changes their mind and asks, then this trader agrees
                fixture.receive();
                fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                CancelTradeMessage agreement = fixture.self.getCancelTradeMessage();
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());

                // an earlier decline can arrive again, including after the processed uid is lost on restart
                TestProtocol protocol = restart ? new TestProtocol(fixture.trade) : fixture.protocol;
                DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
                when(decrypted.getNetworkEnvelope()).thenReturn(decline);
                protocol.onMailboxMessageAdded(decrypted, fixture.peer.getNodeAddress());
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                assertEquals(agreement, fixture.self.getCancelTradeMessage());
                verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(decline), eq(true), any(), any());
                protocol.onRestart();
                verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(agreement), any());
            }
        }
    }

    @Test
    public void testDeclinedCancelRequestIsNotAppliedAgain() {
        for (boolean isBuyer : List.of(false, true)) {
            for (boolean agrees : List.of(false, true)) {
                try (CancelFixture fixture = new CancelFixture()) {
                    when(fixture.trade.isBuyer()).thenReturn(isBuyer);
                    when(fixture.trade.isSeller()).thenReturn(!isBuyer);
                    CancelTradeMessage request = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "request", false, isBuyer ? "cancel-payout" : null, "multisig");

                    // this trader declines the peer's request, then asks
                    fixture.receive(request);
                    fixture.protocol.onCancelDeclined(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                    fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                    assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());

                    // a late copy of the declined request is no agreement, also after a restart
                    TestProtocol protocol = new TestProtocol(fixture.trade);
                    fixture.receive(protocol, request);
                    assertEquals(CancelState.DECLINED, fixture.peer.getCancelState());
                    assertNull(fixture.peer.getCancelPayoutTxHex());
                    verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(request), eq(true), any(), any());
                    verify(fixture.trade, times(isBuyer ? 0 : 1)).createCancelPayoutTx();

                    // the peer's answer still applies
                    fixture.receive(protocol, new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "answer", !agrees, agrees && isBuyer ? "cancel-payout-2" : null, null));
                    CancelState answer = agrees ? CancelState.REQUESTED : CancelState.DECLINED;
                    assertEquals(answer, fixture.self.getCancelState());
                    assertEquals(answer, fixture.peer.getCancelState());
                    assertEquals(agrees && isBuyer ? "cancel-payout-2" : null, fixture.peer.getCancelPayoutTxHex());
                    verify(fixture.trade, times(isBuyer ? 0 : agrees ? 2 : 1)).createCancelPayoutTx();
                }
            }
        }
    }

    @Test
    public void testCancelRequestIsNotAppliedAgainAfterNewerRequest() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            CancelTradeMessage older = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "older", false, null, "multisig-1");
            CancelTradeMessage newer = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "newer", false, null, "multisig-2");

            // late copies keep the newer multisig data and use none of the seller's attempts
            for (CancelTradeMessage message : List.of(older, newer, older, newer, older)) fixture.receive(message);
            assertEquals("multisig-2", fixture.peer.getUpdatedMultisigHex());
            verify(fixture.trade, times(2)).createCancelPayoutTx();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());
        }
    }

    @Test
    public void testProcessedCancelMessagesArePersistedAndBounded() {
        TradePeer maker = mock(TradePeer.class);
        PubKeyRing pubKeyRing = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        ProcessModel processModel = new ProcessModel("trade-id", "account", pubKeyRing, new TradePeer(), maker, new TradePeer());
        when(maker.toProtoMessage()).thenReturn(new TradePeer().toProtoMessage());
        for (int i = 0; i < 100; i++) processModel.setCancelMessageProcessed("uid-" + i);
        ProcessModel restored = ProcessModel.fromProto(processModel.toProtoMessage(), null);
        assertEquals(processModel.getProcessedCancelMessageUids(), restored.getProcessedCancelMessageUids());
        assertTrue(restored.isCancelMessageProcessed("uid-99"));
        assertFalse(restored.isCancelMessageProcessed("uid-0"));

        // a uid recorded while the traders are serialized is not kept without what its message changed
        when(maker.toProtoMessage()).thenAnswer(invocation -> {
            processModel.setCancelMessageProcessed("late");
            return new TradePeer().toProtoMessage();
        });
        assertFalse(processModel.toProtoMessage().getProcessedCancelMessageUidsList().contains("late"));
        assertTrue(processModel.toProtoMessage().getProcessedCancelMessageUidsList().contains("late"));
    }

    @Test
    public void testCancelMessageIsResentAfterRestartWhileItStands() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();
            assertEquals(sent, TradePeer.fromProto((protobuf.TradePeer) fixture.self.toProtoMessage(), null).getCancelTradeMessage());
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());

            // not once the peer declined the request or the trade can no longer be canceled
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null));
            assertEquals(CancelState.DECLINED, fixture.self.getCancelState());
            fixture.protocol.onRestart();
            fixture.self.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageIsAckedOnceProcessed() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.createCancelPayoutTx()).thenThrow(new IllegalStateException("wallet unavailable")).thenReturn(fixture.payout);
            fixture.receive();
            verify(fixture.manager, never()).sendAckMessage(any(), any(), any(), anyBoolean(), any(), any());
            verify(fixture.mailbox, never()).removeMailboxMsg(any());

            // the peer's next send is processed and acked, and a repeat is only acked
            fixture.receive();
            fixture.receive();
            verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox, times(2)).removeMailboxMsg(fixture.message);
            verify(fixture.trade, times(2)).createCancelPayoutTx();
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageIsAckedIfPayoutIsPublishedWhileCreatingAnother() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            boolean[] published = {false};
            when(fixture.trade.isPayoutPublished()).thenAnswer(invocation -> published[0]);
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                published[0] = true; // seen by the poll after the wallet fails to spend the outputs again
                throw new RuntimeException("payout tx is already published");
            });
            fixture.receive();
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelRequestPersistsBeforeRemovingMailboxMessage() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
                assertTrue(fixture.trade.getProcessModel().isCancelMessageProcessed(fixture.message.getUid()));
                return null;
            }).when(fixture.manager).persistNowAndWait();
            fixture.receive();
            InOrder order = inOrder(fixture.manager, fixture.mailbox);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            order.verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelRequestRemainsInMailboxIfPersistenceFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            assertThrows(IllegalStateException.class, fixture::receive);
            verify(fixture.manager, never()).sendAckMessage(any(), any(), any(), anyBoolean(), any(), any());
            verify(fixture.mailbox, never()).removeMailboxMsg(any());

            // the peer's next send is saved before it is acked
            doNothing().when(fixture.manager).persistNowAndWait();
            fixture.receive();
            InOrder order = inOrder(fixture.manager);
            order.verify(fixture.manager, times(2)).persistNowAndWait();
            order.verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
        }
    }

    @Test
    public void testIgnoredCancelMessagesAreNotPersisted() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.receive();
            fixture.receive(); // a repeat is only acked
            verify(fixture.manager).persistNowAndWait();
            verify(fixture.manager, times(2)).sendAckMessage(any(), any(), any(), eq(true), any(), any());

            // requests to cancel a trade which cannot be canceled are declined once, saving only the decline and its request
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            for (int i = 0; i < 3; i++) fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-" + i, false, null, "multisig"));
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
            verify(fixture.manager, times(3)).persistNowAndWait();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());

            // an arbitrator has no trade peer to cancel with
            when(fixture.trade.getTradePeer()).thenReturn(null);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-3", false, null, "multisig"));
            verify(fixture.manager, times(3)).persistNowAndWait();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());
        }
    }

    @Test
    public void testIneligibleCancelRequestGetsDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.receive();
            ArgumentCaptor<CancelTradeMessage> reply = ArgumentCaptor.forClass(CancelTradeMessage.class);
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), reply.capture(), any());
            assertTrue(reply.getValue().isDeclined());
            assertEquals(CancelState.UNDEFINED, fixture.peer.getCancelState());

            // unlike a request, the decline is sent again while the trade cannot be canceled
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(reply.getValue()), any());
        }
    }

    @Test
    public void testIneligibleCancelDeclineDoesNotGetAnotherDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null));
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testPublishedCancelDoesNotGetDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            when(fixture.trade.isPayoutPublished()).thenReturn(true);
            fixture.receive();
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelResendsRemainBoundedWithNewMultisigData() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            for (int i = 0; i <= TradeProtocol.MAX_ATTEMPTS; i++) {
                fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-" + i, false, null, "multisig-" + i));
            }
            verify(fixture.trade, times(TradeProtocol.MAX_ATTEMPTS)).createCancelPayoutTx();
            verify(fixture.manager, times(TradeProtocol.MAX_ATTEMPTS)).sendAckMessage(any(), any(), any(), eq(true), any(), any()); // the unanswered request stays for a restart
        }
    }

    @Test
    public void testCancelMessagesNotifyOnce() {
        try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> sounds = mockStatic(HavenoUtils.class)) {
            when(fixture.trade.isDepositsUnlocked()).thenReturn(false); // the peer's wallet can see the unlock first
            fixture.receive();
            fixture.receive(); // a repeated request is no news
            sounds.verify(HavenoUtils::playChimeSound);
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Requested", "The buyer has asked to cancel the trade");

            // a seller who asked waits for the buyer, who can complete the cancel once the seller agrees
            fixture.self.setCancelState(CancelState.REQUESTED);
            fixture.peer.setCancelState(CancelState.UNDEFINED);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "ask", false, null, "multisig"));
            sounds.verify(HavenoUtils::playChimeSound);
            fixture.peer.setCancelState(CancelState.UNDEFINED);
            when(fixture.trade.isSeller()).thenReturn(false);
            when(fixture.trade.isBuyer()).thenReturn(true);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "agree", false, "cancel-payout", "multisig"));
            sounds.verify(HavenoUtils::playChimeSound, times(2));
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Agreed", "The seller has agreed to cancel the trade");

            fixture.peer.setCancelState(CancelState.UNDEFINED);
            for (int i = 0; i < 2; i++) fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline-" + i, true, null, null));
            assertEquals(CancelState.DECLINED, fixture.self.getCancelState());
            sounds.verify(HavenoUtils::playChimeSound, times(3));
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Declined", "The seller has declined to cancel the trade");
            verify(fixture.notifications, times(3)).sendTradeNotification(any(), anyString(), anyString());
        }
    }

    @Test
    public void testFailedCancelNotificationKeepsMessageProcessed() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new NullPointerException("no volume")).when(fixture.notifications).sendTradeNotification(any(), anyString(), anyString());
            fixture.receive();
            assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    private static class CancelFixture implements AutoCloseable {
        private final Trade trade = mock(Trade.class);
        private final TradePeer self = new TradePeer();
        private final TradePeer peer = new TradePeer();
        private final TradeManager manager = mock(TradeManager.class);
        private final MailboxMessageService mailbox = mock(MailboxMessageService.class);
        private final CancelTradeMessage message = new CancelTradeMessage("trade-id", new NodeAddress("peer.onion", 9999), "uid", false, null, "multisig");
        private final MoneroTxWallet payout = mock(MoneroTxWallet.class, RETURNS_DEEP_STUBS);
        private final MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
        private final MockedStatic<UserThread> timers = mockStatic(UserThread.class);
        private final CoreNotificationService notifications = mock(CoreNotificationService.class);
        private final CoreNotificationService originalNotifications = HavenoUtils.notificationService;
        private final XmrConnectionService connectionService = mock(XmrConnectionService.class);
        private final List<Runnable> resends = new ArrayList<>();
        private final List<Long> resendDelayMins = new ArrayList<>();
        private final TestProtocol protocol;

        private CancelFixture() {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            });
            timers.when(() -> UserThread.runAfter(any(Runnable.class), anyLong(), eq(TimeUnit.MINUTES))).thenAnswer(invocation -> {
                Runnable resend = invocation.getArgument(0, Runnable.class);
                resends.add(resend);
                resendDelayMins.add(invocation.getArgument(1, Long.class));
                Timer timer = mock(Timer.class);
                doAnswer(ignored -> resends.remove(resend)).when(timer).stop();
                return timer;
            });
            ProcessModel process = mock(ProcessModel.class, withSettings().useConstructor("trade-id", "account", mock(PubKeyRing.class)).defaultAnswer(RETURNS_DEEP_STUBS));
            when(process.isCancelMessageProcessed(anyString())).thenCallRealMethod();
            doCallRealMethod().when(process).setCancelMessageProcessed(anyString());
            when(process.getTradeManager()).thenReturn(manager);
            when(process.getP2PService().getMailboxMessageService()).thenReturn(mailbox);
            when(process.getMyNodeAddress()).thenReturn(new NodeAddress("self.onion", 9999));
            when(trade.getProcessModel()).thenReturn(process);
            when(trade.getId()).thenReturn("trade-id");
            when(trade.getLock()).thenReturn(new Object());
            when(trade.getSelf()).thenReturn(self);
            when(trade.getArbitrator()).thenReturn(new TradePeer());
            when(trade.getTradePeer()).thenReturn(peer);
            when(trade.getTradePeer(message.getSenderNodeAddress())).thenReturn(peer);
            when(trade.getVerifiedTradePeer(any())).thenReturn(peer);
            peer.setNodeAddress(message.getSenderNodeAddress());
            peer.setPubKeyRing(mock(PubKeyRing.class));
            when(trade.getBuyer()).thenReturn(peer);
            when(trade.isDepositRequested()).thenReturn(true);
            when(trade.isSeller()).thenReturn(true);
            when(trade.isInitialized()).thenReturn(true);
            when(trade.isCancelPermitted()).thenReturn(true);
            when(trade.isCancelActionable()).thenCallRealMethod();
            when(trade.isDepositsUnlocked()).thenReturn(true);
            HavenoUtils.notificationService = notifications;
            when(payout.getTxSet().getMultisigTxHex()).thenReturn("cancel-payout");
            when(trade.createCancelPayoutTx()).thenReturn(payout);
            protocol = new TestProtocol(trade);
        }

        private MoneroWallet prepareCancelWallet() throws Exception {
            MoneroWallet wallet = mock(MoneroWallet.class);
            XmrWalletService walletService = mock(XmrWalletService.class);
            setField(XmrWalletBase.class, trade, "wallet", wallet);
            setField(XmrWalletBase.class, trade, "walletLock", new Object());
            setField(XmrWalletBase.class, trade, "xmrConnectionService", connectionService);
            setField(Trade.class, trade, "pollLock", new Object());
            setField(Trade.class, trade, "xmrWalletService", walletService);
            setField(Trade.class, trade, "processModel", trade.getProcessModel());
            when(trade.getWallet()).thenReturn(wallet);
            when(trade.isBuyer()).thenReturn(true);
            when(trade.isSeller()).thenReturn(false);
            when(trade.getBuyer()).thenReturn(self);
            when(trade.getSeller()).thenReturn(peer);
            self.setDepositTx(new MoneroTxWallet().setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(BigInteger.valueOf(BUYER_DEPOSIT)))));
            peer.setDepositTx(new MoneroTxWallet().setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT)))));
            Contract contract = mock(Contract.class);
            when(contract.getBuyerPayoutAddressString()).thenReturn("buyer-address");
            when(contract.getSellerPayoutAddressString()).thenReturn("seller-address");
            when(trade.getContract()).thenReturn(contract);
            MoneroTxWallet tx = new MoneroTxWallet().setFee(BigInteger.TEN).setWeight(100L)
                    .setUnlockTime(BigInteger.ZERO).setChangeAmount(BigInteger.ZERO)
                    .setOutputSum(BigInteger.valueOf(BUYER_DEPOSIT * 2 + AMOUNT - 10))
                    .setOutgoingTransfer(new MoneroOutgoingTransfer().setDestinations(List.of(
                            new MoneroDestination("buyer-address", BigInteger.valueOf(BUYER_DEPOSIT - 5)),
                            new MoneroDestination("seller-address", BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5)))));
            MoneroTxSet txSet = new MoneroTxSet().setTxs(List.of(tx));
            when(wallet.describeTxSet(any())).thenReturn(txSet);
            when(wallet.describeMultisigTxSet("signed-cancel")).thenReturn(txSet);
            MoneroMultisigSignResult signed = new MoneroMultisigSignResult();
            signed.setSignedMultisigTxHex("signed-cancel");
            when(wallet.signMultisigTxHex("cancel-payout")).thenReturn(signed);
            when(wallet.getUnlockedBalance()).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT * 2 + AMOUNT));
            when(walletService.getFeeEstimate(100L)).thenReturn(BigInteger.TEN);
            when(trade.isCancelSigned()).thenCallRealMethod();
            doCallRealMethod().when(trade).processCancelPayoutTx(anyString());
            return wallet;
        }

        // runs the next scheduled resend
        private void resend() {
            if (!resends.isEmpty()) resends.remove(0).run();
        }

        private void receive() {
            receive(message);
        }

        private void receive(NetworkEnvelope received) {
            receive(protocol, received);
        }

        private void receive(TradeProtocol protocol, NetworkEnvelope received) {
            DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
            when(decrypted.getNetworkEnvelope()).thenReturn(received);
            protocol.onMailboxMessageAdded(decrypted, peer.getNodeAddress());
        }

        private void receiveDirect(NetworkEnvelope received, NodeAddress deliverer) {
            DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
            when(decrypted.getNetworkEnvelope()).thenReturn(received);
            protocol.onDirectMessage(decrypted, deliverer);
        }

        @Override
        public void close() {
            HavenoUtils.notificationService = originalNotifications;
            timers.close();
            threads.close();
        }
    }

    private static void setField(Class<?> type, Object target, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static class TestProtocol extends TradeProtocol {

        private TestProtocol(Trade trade) {
            super(trade);
        }

        @Override
        public Class<? extends TradeTask>[] getDepositsConfirmedTasks() {
            return null;
        }

        private void complete(NodeAddress sender, TradeMessage message) {
            latchTrade();
            handleTaskRunnerSuccess(sender, message);
        }

        private void receive(PaymentReceivedMessage message) {
            handle(message, message.getSenderNodeAddress());
        }

        private void onRestart() {
            onInitializeAfterMailboxMessages();
        }
    }

    private static void assertPeerPaymentAccountRejected(PaymentAccountPayload payload, String method) throws Exception {
        for (boolean maker : List.of(true, false)) {
            Trade trade = tradeWithPeerPaymentAccount(maker, payload, method);
            RuntimeException e = assertThrows(RuntimeException.class, () -> trade.decryptPeerPaymentAccountPayload(trade.getTradePeer().getPaymentAccountKey()));
            assertTrue(e.getCause() instanceof IllegalArgumentException, String.valueOf(e.getCause()));
            assertNull(trade.getTradePeer().getPaymentAccountPayload());
            assertFalse(trade.getProcessModel().getPaymentAccountDecryptedProperty().get());
        }
    }

    private static Trade tradeWithPeerPaymentAccount(boolean maker, PaymentAccountPayload payload, String method) throws Exception {
        Trade trade = newTrade(maker);
        SecretKey key = Encryption.generateSecretKey(256);
        trade.getTradePeer().setPaymentAccountKey(key.getEncoded());
        trade.getTradePeer().setEncryptedPaymentAccountPayload(Encryption.encrypt(payload.toProtoMessage().toByteArray(), key));
        Contract contract = mock(Contract.class);
        when(contract.getMakerPaymentAccountPayloadHash()).thenReturn(payload.getHash());
        when(contract.getTakerPaymentAccountPayloadHash()).thenReturn(payload.getHash());
        when(contract.getMakerPaymentMethodId()).thenReturn(method);
        when(contract.getTakerPaymentMethodId()).thenReturn(method);
        trade.setContract(contract);
        return trade;
    }

    @Test
    public void testAtomicSwapTradesMakeCheckAndKeepSwapData() {
        // a buyer taking a swap offer for BTC, depositing in BTC, from a maker depositing in BTCZ
        Offer offer = mock(Offer.class);
        OfferPayload payload = mock(OfferPayload.class);
        when(offer.getId()).thenReturn("offer");
        when(offer.getDirection()).thenReturn(OfferDirection.SELL);
        when(offer.getOfferPayload()).thenReturn(payload);
        when(offer.getCounterCurrencyCode()).thenReturn("BTC");
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        when(payload.getExtraDataMap()).thenReturn(Map.of(OfferPayload.SWAP_DEPOSIT_COIN, "BTCZ"));
        ProcessModel processModel = new ProcessModel("offer", "account", null);
        processModel.applyTransient(null, mock(TradeManager.class), offer);
        Trade trade = new BuyerAsTakerTrade(offer, BigInteger.valueOf(AMOUNT), 1, mock(XmrWalletService.class), processModel, "uid", null, null, null, null);
        trade.getSelf().setPaymentAccountId("swap account");
        assertTrue(SwapTradeService.isSwap(trade));

        AtomicSwapAccount account = new AtomicSwapAccount();
        account.init();
        account.setDepositCoin("BTC");
        User user = mock(User.class);
        when(user.getPaymentAccount("swap account")).thenReturn(account);
        SwapNodeService node = mock(SwapNodeService.class);
        when(node.getCoin()).thenReturn(SwapCoin.BTC);
        SwapNodes nodes = new SwapNodes(List.of(node));
        BtczWalletService payoutWallet = mock(BtczWalletService.class);
        when(payoutWallet.getNewAddress()).thenReturn("t1buyer");
        when(node.getNewAddress()).thenReturn("bcrt1qbuyer");
        SwapTradeService service = new SwapTradeService(nodes, user, payoutWallet);

        // the taker's trade bond coin is the one on its payment method until it reserves its funds, then the one reserved in
        assertEquals("BTC", service.getOwnDepositCoin(trade));
        trade.getSelf().setReserveTxHash("reserve");
        trade.getSelf().setReserveCoin("BTC");
        account.setDepositCoin("BTCZ"); // picked for another trade since
        assertEquals("BTC", service.getOwnDepositCoin(trade));
        trade.getSelf().setReserveCoin(null);
        assertEquals("BTCZ", service.getOwnDepositCoin(trade));
        trade.getSelf().setReserveTxHash(null);
        account.setDepositCoin("BTC");

        // without a ready Bitcoin node the buyer cannot start
        assertThrows(IllegalStateException.class, () -> service.prepareSelf(trade));
        when(node.isConfigured()).thenReturn(true);
        when(node.isReady()).thenReturn(true);

        SwapPeerData own = service.prepareSelf(trade);
        assertNotNull(own.getSwapPubKey());
        assertNotNull(own.getSecretHash());
        assertEquals("BTC", own.getDepositCoin());
        assertEquals(own, service.prepareSelf(trade)); // made once
        assertTrue(SwapTradeService.ownSecretMatches(trade));
        assertTrue(SwapTradeService.isDepositOnSwapChain(trade, trade.getBuyer()));

        // the keys and secret survive a save
        assertEquals(processModel.getSwapSecrets(), SwapSecrets.fromProto(processModel.getSwapSecrets().toProtoMessage()));
        assertEquals(own, TradePeer.fromProto((protobuf.TradePeer) trade.getBuyer().toProtoMessage(), new CoreProtoResolver()).getSwapPeerData());

        // with payout addresses of its own in the settings, a trade started afterwards pays them, and watches them so it sees the payments
        Preferences preferences = mock(Preferences.class);
        when(preferences.getSwapPayoutAddress("BTCZ")).thenReturn("t1mine");
        when(preferences.getSwapPayoutAddress("BTC")).thenReturn("bcrt1qmine");
        when(payoutWallet.isValidAddress("t1mine")).thenReturn(true);
        when(node.isValidAddress("bcrt1qmine")).thenReturn(true);
        service.setPreferences(preferences);
        trade.getSelf().setSwapPeerData(null);
        SwapPeerData withOwnAddresses = service.prepareSelf(trade);
        assertEquals("t1mine", withOwnAddresses.getAddress("BTCZ"));
        assertEquals("bcrt1qmine", withOwnAddresses.getAddress("BTC"));
        verify(payoutWallet).watchAddress("t1mine");
        verify(node).watchAddress("bcrt1qmine");
        // an address not valid on this network falls back to the app's wallet
        when(node.isValidAddress("bcrt1qmine")).thenReturn(false);
        trade.getSelf().setSwapPeerData(null);
        assertEquals("bcrt1qbuyer", service.prepareSelf(trade).getAddress("BTC"));
        service.setPreferences(null);
        trade.getSelf().setSwapPeerData(own);

        // each party's data is checked for its role
        String key = Utils.HEX.encode(new ECKey().getPubKey());
        String hash = own.getSecretHash();
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getArbitrator(), new SwapPeerData(key, key, null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getSeller(), new SwapPeerData(key, key, hash, "BTCZ")));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getSeller(), new SwapPeerData(key, key, null, "BTC", "t1a", "bcrt1qa"))); // not the offer's
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getSeller(), new SwapPeerData("02ab", key, null, "BTCZ", "t1a", "bcrt1qa")));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getSeller(), new SwapPeerData(key, key, null, "BTCZ"))); // no payout addresses
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getArbitrator(), new SwapPeerData(null, key, null, null, "t1a", "bcrt1qa")));
        assertNull(SwapTradeService.getDepositEscrow(trade));
        SwapPeerData seller = new SwapPeerData(key, Utils.HEX.encode(new ECKey().getPubKey()), null, "BTCZ", "t1seller", "bcrt1qseller");
        service.applyPeerData(trade, trade.getSeller(), seller);
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerData(trade, trade.getSeller(), new SwapPeerData(key, key, null, "BTCZ", "t1seller", "bcrt1qseller"))); // changed
        service.applyPeerData(trade, trade.getArbitrator(), new SwapPeerData(null, Utils.HEX.encode(new ECKey().getPubKey()), null, null));
        assertFalse(SwapTradeService.isDepositOnSwapChain(trade, trade.getSeller()));

        // all three build the same deposit escrow
        SwapEscrow escrow = SwapTradeService.getDepositEscrow(trade);
        assertNotNull(escrow);
        assertTrue(escrow.hasKey(Utils.HEX.decode(own.getEscrowPubKey())));
        assertEquals("t1buyer", own.getAddress("BTCZ")); // own payout addresses, for dispute payouts
        assertEquals("bcrt1qbuyer", own.getAddress("BTC"));
        assertEquals("bcrt1qseller", trade.getSeller().getSwapPeerData().getAddress("BTC"));
        assertTrue(escrow.hasKey(Utils.HEX.decode(seller.getEscrowPubKey())));
        assertTrue(Arrays.equals(SwapTradeService.getSecretHash(trade), Utils.HEX.decode(hash)));
    }

    @Test
    public void testSwapCoinReservesAreKeptOnTheirNode() {
        BtczWalletService btczWallet = mock(BtczWalletService.class);
        BtczConnectionService btczConnection = mock(BtczConnectionService.class, RETURNS_DEEP_STUBS);
        when(btczConnection.getStatus().isUsable()).thenReturn(true);
        SwapNodeService btcNode = mock(SwapNodeService.class);
        when(btcNode.getCoin()).thenReturn(SwapCoin.BTC);
        when(btcNode.getCoinCode()).thenReturn("BTC");
        when(btcNode.isUsable()).thenReturn(true);
        BtczOutpoint input = new BtczOutpoint("aa", 0);
        when(btcNode.createReserveTransaction(any(), any(), any())).thenReturn(new BtczReserveTx("txid", "hex", List.of(input), BigInteger.TEN,
                Map.of(), "bcrt1qme", BigInteger.ONE, BigInteger.ONE));
        BtczReservedFundsService service = new BtczReservedFundsService(btczWallet, new BtczReservedFundsList(mock(PersistenceManager.class)), btczConnection,
                new SwapNodes(List.of(btcNode)), Duration.ofSeconds(1));

        // a swap trader's reserve in BTC is made on the Bitcoin node and saved with its coin
        service.reserve("offer", "BTC", BigInteger.ONE, Map.of(), "bcrt1qme");
        verify(btczWallet, never()).createReserveTransaction(any(), any(), any());
        assertEquals("BTC", service.getReservedFunds("offer").get().getCoin());
        assertEquals("BTC", BtczReservedFunds.fromProto(service.getReservedFunds("offer").get().toProtoMessage()).getCoin());
        assertThrows(IllegalArgumentException.class, () -> service.reserve("other", "LTC", BigInteger.ONE, Map.of(), "ltc1qme"));

        // a lock the Bitcoin node forgot is made again there, not on BitcoinZ
        when(btcNode.getSpentOutputs(any())).thenReturn(List.of());
        when(btcNode.listLockedOutputs()).thenReturn(List.of());
        assertEquals(1, service.restoreLocks());
        verify(btcNode).lockOutputs(List.of(input));
        verify(btczWallet, never()).lockOutputs(any());

        // spent funds are reported, and releasing unlocks them on the Bitcoin node
        List<String> spent = new ArrayList<>();
        service.addSpentFundsListener(spent::add);
        when(btcNode.getSpentOutputs(any())).thenReturn(List.of(input));
        service.restoreLocks();
        assertEquals(List.of("offer"), spent);
        service.release("offer");
        verify(btcNode).unlockOutputs(List.of(input));
        assertTrue(service.getReservedFunds("offer").isEmpty());
    }

    @Test
    public void testSwapDepositsCountAndPayOnTheirCoinsChain() {
        // a deposit's confirmations count as BitcoinZ ones taking about as long: 2 Bitcoin or 6 Litecoin count as 5
        assertEquals(2, SwapCoin.BTC.toBtczConfirmations(1));
        assertEquals(BTCZ_DEPOSIT_CONFIRMATIONS, SwapCoin.BTC.toBtczConfirmations(2));
        assertEquals(10, SwapCoin.BTC.toBtczConfirmations(4)); // ExchangeZ finalizes deposits at 10
        assertEquals(1, SwapCoin.LTC.toBtczConfirmations(1)); // a confirmed deposit counts as confirmed
        assertEquals(BTCZ_DEPOSIT_CONFIRMATIONS, SwapCoin.LTC.toBtczConfirmations(6));
        assertEquals(10, SwapCoin.LTC.toBtczConfirmations(12));
        assertEquals(0, SwapCoin.BTC.toBtczConfirmations(0));
        assertEquals(-1, SwapCoin.BTC.toBtczConfirmations(-1));

        // a trader's deposit coin: as the arbitrator recorded it, else as the trader said, else BTCZ
        TradePeer peer = new TradePeer();
        assertEquals("BTCZ", SwapTradeService.getDepositCoin(peer));
        String key = Utils.HEX.encode(new ECKey().getPubKey());
        peer.setSwapPeerData(new SwapPeerData(key, key, null, "BTC"));
        assertEquals("BTC", SwapTradeService.getDepositCoin(peer));
        peer.setReserveCoin("LTC");
        assertEquals("LTC", SwapTradeService.getDepositCoin(peer));

        // the escrow holds the security deposit alone, in the deposit coin at the trade price
        OfferPayload offer = mock(OfferPayload.class);
        when(offer.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        when(offer.getBuyerSecurityDepositPct()).thenReturn(0.15);
        when(offer.getSellerSecurityDepositPct()).thenReturn(0.15);
        BigInteger oneCoin = BigInteger.TEN.pow(HavenoUtils.getAtomicUnitExponent());
        BigInteger tradeAmount = oneCoin.multiply(BigInteger.valueOf(5_000));
        Price price = Price.parse("BTC", "0.00000027");
        BigInteger deposit = BtczOfferService.getSecurityDeposit(offer, tradeAmount, false);
        assertEquals(deposit, BtczTradeService.getSwapEscrowAmount(offer, tradeAmount, price, false, "BTCZ"));
        assertEquals(BigInteger.valueOf(20_250), BtczTradeService.getSwapEscrowAmount(offer, tradeAmount, price, false, "BTC")); // 750 coins at 0.00000027
        assertEquals(SwapAmounts.toCoin(deposit, price), BtczTradeService.getSwapEscrowAmount(offer, tradeAmount, price, false, "BTC"));
        assertTrue(BtczTradeService.getSwapEscrowAmount(offer, tradeAmount, price, false, "BTCZ").compareTo(BtczTradeService.getEscrowAmount(offer, tradeAmount, false)) < 0);
    }

    @Test
    public void testSwapLocksAreMadeAndCheckedForEachRole() {
        // a BTC swap of 400,000 BTCZ for 10,800 satoshis between a buyer and a seller who shared their swap data
        Trade trade = mock(Trade.class);
        Offer offer = mock(Offer.class);
        OfferPayload payload = mock(OfferPayload.class);
        when(trade.getOffer()).thenReturn(offer);
        when(offer.getOfferPayload()).thenReturn(payload);
        when(offer.getCounterCurrencyCode()).thenReturn("BTC");
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        when(trade.getAmount()).thenReturn(BigInteger.valueOf(40_000_000_000_000L));
        when(trade.getVolume()).thenReturn(Volume.parse("0.000108", "BTC"));
        ECKey buyerKey = new ECKey();
        ECKey sellerKey = new ECKey();
        byte[] secret = SwapSecret.create();
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        TradePeer arbitrator = new TradePeer();
        buyer.setSwapPeerData(new SwapPeerData(Utils.HEX.encode(buyerKey.getPubKey()), Utils.HEX.encode(new ECKey().getPubKey()),
                Utils.HEX.encode(SwapSecret.hash(secret)), "BTC"));
        seller.setSwapPeerData(new SwapPeerData(Utils.HEX.encode(sellerKey.getPubKey()), Utils.HEX.encode(new ECKey().getPubKey()), null, "BTCZ"));
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getArbitrator()).thenReturn(arbitrator);

        // the deadlines: 24 hours of Bitcoin (or Litecoin) blocks for the buyer, 6 hours of BitcoinZ blocks for the seller
        assertEquals(144, SwapTradeService.toBlocks(SwapTradeService.BUYER_LOCK_TIME, SwapCoin.BTC.getBlockSeconds()));
        assertEquals(576, SwapTradeService.toBlocks(SwapTradeService.BUYER_LOCK_TIME, SwapCoin.LTC.getBlockSeconds()));
        assertEquals(144, SwapTradeService.toBlocks(SwapTradeService.SELLER_LOCK_TIME, SwapTradeService.BTCZ_BLOCK_SECONDS));

        // the buyer's lock pays the seller with the secret and refunds the buyer; the seller's lock the other way round
        SwapScript buyerLock = SwapTradeService.getBuyerLockScript(trade, 176);
        SwapScript sellerLock = SwapTradeService.getSellerLockScript(trade, 351);
        assertArrayEquals(sellerKey.getPubKey(), buyerLock.getClaimPubKey());
        assertArrayEquals(buyerKey.getPubKey(), buyerLock.getRefundPubKey());
        assertArrayEquals(buyerKey.getPubKey(), sellerLock.getClaimPubKey());
        assertArrayEquals(sellerKey.getPubKey(), sellerLock.getRefundPubKey());
        assertArrayEquals(SwapSecret.hash(secret), buyerLock.getSecretHash());
        assertArrayEquals(buyerLock.getSecretHash(), sellerLock.getSecretHash());

        // a BitcoinZ signature commits to the network upgrade: a claim signs the same under the same
        // upgrade and differently under a new one, so one signed before an upgrade is signed again
        byte[] payTo = Utils.HEX.decode("76a914" + "11".repeat(20) + "88ac");
        String lockTxid = "bb".repeat(32);
        String claim = SwapSpend.createClaim(SwapChain.BTCZ, sellerLock, lockTxid, 0, 40_000_000_000_000L, payTo, 10_000, buyerKey, secret, 0x76b809bbL);
        assertEquals(claim, SwapSpend.createClaim(SwapChain.BTCZ, sellerLock, lockTxid, 0, 40_000_000_000_000L, payTo, 10_000, buyerKey, secret, 0x76b809bbL));
        assertNotEquals(claim, SwapSpend.createClaim(SwapChain.BTCZ, sellerLock, lockTxid, 0, 40_000_000_000_000L, payTo, 10_000, buyerKey, secret, 0xe9ff75a6L));

        // the seller reads the secret from the buyer's claim, also from a valid claim made by other software with other
        // items or another true value than OP_1 (e.g. OP_2), so a buyer can't hide the secret from the seller's app
        byte[] signature = new byte[71];
        assertArrayEquals(secret, SwapSpend.findSecret(sellerLock, List.of(signature, secret, new byte[] {1}, sellerLock.getScript())));
        assertArrayEquals(secret, SwapSpend.findSecret(sellerLock, List.of(signature, secret, new byte[] {2}, sellerLock.getScript())));
        assertArrayEquals(secret, SwapSpend.findSecret(sellerLock, List.of(new byte[] {7}, signature, secret, new byte[] {1}, sellerLock.getScript())));
        assertNull(SwapSpend.findSecret(sellerLock, List.of(signature, new byte[0], sellerLock.getScript()))); // a refund
        assertNull(SwapSpend.findSecret(sellerLock, List.of(signature, SwapSecret.create(), new byte[] {1}, sellerLock.getScript())));
        // every push opcode a node accepts in an input script is read
        byte[] script = new byte[] {0x00, 0x4f, 0x51, 0x52, 0x60, 0x02, 0x0a, 0x0b, 0x4c, 0x01, 0x0c, 0x4d, 0x01, 0x00, 0x0d, 0x4e, 0x01, 0x00, 0x00, 0x00, 0x0e};
        List<byte[]> pushes = SwapScript.parsePushes(script);
        assertEquals(9, pushes.size());
        assertArrayEquals(new byte[0], pushes.get(0));
        assertArrayEquals(new byte[] {(byte) 0x81}, pushes.get(1));
        assertArrayEquals(new byte[] {1}, pushes.get(2));
        assertArrayEquals(new byte[] {2}, pushes.get(3));
        assertArrayEquals(new byte[] {16}, pushes.get(4));
        assertArrayEquals(new byte[] {0x0a, 0x0b}, pushes.get(5));
        assertArrayEquals(new byte[] {0x0c}, pushes.get(6));
        assertArrayEquals(new byte[] {0x0d}, pushes.get(7));
        assertArrayEquals(new byte[] {0x0e}, pushes.get(8));
        assertThrows(IllegalArgumentException.class, () -> SwapScript.parsePushes(new byte[] {(byte) 0xac})); // OP_CHECKSIG isn't a push
        assertThrows(IllegalArgumentException.class, () -> SwapScript.parsePushes(new byte[] {0x4d, 0x05, 0x00, 0x01})); // runs past the end

        // a trader's lock is kept if it fits its role, and cannot change
        SwapTradeService service = new SwapTradeService(new SwapNodes(List.of()), mock(User.class));
        String txid = "aa".repeat(32);
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, buyer, new SwapLock("BTCZ", txid, 1, 10_800, 176)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, buyer, new SwapLock("BTC", txid, 1, 10_799, 176)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, buyer, new SwapLock("BTC", null, 1, 10_800, 176)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, seller, new SwapLock("BTC", txid, 1, 40_000_000_000_000L, 351)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, seller, new SwapLock("BTCZ", txid, 1, 39_999_999_999_999L, 351)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, arbitrator, new SwapLock("BTCZ", txid, 1, 40_000_000_000_000L, 351)));
        SwapLock lock = new SwapLock("BTC", txid, 1, 10_800, 176);
        service.applyPeerLock(trade, buyer, lock);
        assertEquals(lock, buyer.getSwapLock());
        service.applyPeerLock(trade, buyer, lock);
        assertThrows(IllegalArgumentException.class, () -> service.applyPeerLock(trade, buyer, new SwapLock("BTC", txid, 1, 10_800, 177)));

        // the lock is saved with the trader, pending until sent
        TradePeer restored = TradePeer.fromProto((protobuf.TradePeer) withLock(SwapLock.pending("BTC", 10_800, 176)).toProtoMessage(), new CoreProtoResolver());
        assertFalse(restored.getSwapLock().isSent());
        assertEquals(lock, TradePeer.fromProto((protobuf.TradePeer) withLock(lock).toProtoMessage(), new CoreProtoResolver()).getSwapLock());

        // the seller locks BTCZ only once the buyer's lock is on the chain, as agreed, with 2 confirmations
        SwapNodeService node = mock(SwapNodeService.class);
        assertNotNull(SwapTradeService.checkBuyerLock(trade, node, lock)); // not on the chain
        when(node.getTxOut(txid, 1)).thenReturn(txOut(buyerLock.getScriptPubKey(SwapChain.BTC), "0.000108", 1));
        assertTrue(SwapTradeService.checkBuyerLock(trade, node, lock).contains("1 of 2 confirmations"));
        when(node.getTxOut(txid, 1)).thenReturn(txOut(buyerLock.getScriptPubKey(SwapChain.BTC), "0.000108", 2));
        assertNull(SwapTradeService.checkBuyerLock(trade, node, lock));
        when(node.getTxOut(txid, 1)).thenReturn(txOut(buyerLock.getScriptPubKey(SwapChain.BTC), "0.00010799", 6));
        assertTrue(SwapTradeService.checkBuyerLock(trade, node, lock).contains("less than"));
        byte[] otherLock = SwapTradeService.getBuyerLockScript(trade, 177).getScriptPubKey(SwapChain.BTC);
        when(node.getTxOut(txid, 1)).thenReturn(txOut(otherLock, "0.000108", 6));
        assertTrue(SwapTradeService.checkBuyerLock(trade, node, lock).contains("does not pay"));

        // the buyer claims the seller's BTCZ lock only once it is on the chain, as agreed, with 10 confirmations
        SwapLock btczLock = new SwapLock("BTCZ", "bb".repeat(32), 0, 40_000_000_000_000L, 351);
        byte[] sellerLockScript = sellerLock.getScriptPubKey(SwapChain.BTCZ);
        assertNotNull(SwapTradeService.checkSellerLock(trade, null, btczLock));
        assertTrue(SwapTradeService.checkSellerLock(trade, txOut(sellerLockScript, "400000", 9), btczLock).contains("9 of 10 confirmations"));
        assertNull(SwapTradeService.checkSellerLock(trade, txOut(sellerLockScript, "400000", 10), btczLock));
        assertTrue(SwapTradeService.checkSellerLock(trade, txOut(sellerLockScript, "399999.99999999", 10), btczLock).contains("less than"));
        assertTrue(SwapTradeService.checkSellerLock(trade, txOut(buyerLock.getScriptPubKey(SwapChain.BTCZ), "400000", 10), btczLock).contains("does not pay"));
        assertEquals(12, SwapTradeService.BUYER_CLAIM_MIN_BLOCKS_LEFT); // about 30 minutes of BitcoinZ blocks before the seller's refund

        // a claim is saved with the trader before it is broadcast
        TradePeer claimer = new TradePeer();
        claimer.setSwapClaimTxId("cc".repeat(32));
        claimer.setSwapClaimTxHex("0400008085202f89");
        TradePeer restoredClaimer = TradePeer.fromProto((protobuf.TradePeer) claimer.toProtoMessage(), new CoreProtoResolver());
        assertEquals(claimer.getSwapClaimTxId(), restoredClaimer.getSwapClaimTxId());
        assertEquals(claimer.getSwapClaimTxHex(), restoredClaimer.getSwapClaimTxHex());

        // so is a refund
        claimer.setSwapRefundTxId("dd".repeat(32));
        claimer.setSwapRefundTxHex("02000000");
        TradePeer restoredRefunder = TradePeer.fromProto((protobuf.TradePeer) claimer.toProtoMessage(), new CoreProtoResolver());
        assertEquals(claimer.getSwapRefundTxId(), restoredRefunder.getSwapRefundTxId());
        assertEquals(claimer.getSwapRefundTxHex(), restoredRefunder.getSwapRefundTxHex());

        // a lock counts as settled only once its trader's claim or refund has confirmed, not when it is sent, since a
        // sent claim or refund can still lose the race to the other trader's spend
        TradePeer locker = withLock(lock);
        Trade lockerTrade = mock(Trade.class);
        when(lockerTrade.getOffer()).thenReturn(offer);
        when(lockerTrade.getSelf()).thenReturn(locker);
        assertTrue(SwapTradeService.hasUnsettledLock(lockerTrade));
        locker.setSwapClaimTxId("cc".repeat(32));
        assertTrue(SwapTradeService.hasUnsettledLock(lockerTrade));
        locker.setSwapSettled(true);
        assertFalse(SwapTradeService.hasUnsettledLock(lockerTrade));
        assertTrue(TradePeer.fromProto((protobuf.TradePeer) locker.toProtoMessage(), new CoreProtoResolver()).isSwapSettled());
    }

    @Test
    public void testSwapDepositsArePaidBackAsBothSidesBuildThem() {
        // a BTC swap, both deposits in BTC: the maker buys BTCZ, the taker sells it, 1,000 coins at 0.00000027
        Trade trade = mock(Trade.class);
        Offer offer = mock(Offer.class);
        OfferPayload payload = mock(OfferPayload.class);
        Contract contract = mock(Contract.class);
        when(trade.getOffer()).thenReturn(offer);
        when(offer.getOfferPayload()).thenReturn(payload);
        when(offer.getCounterCurrencyCode()).thenReturn("BTC");
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        when(payload.getBuyerSecurityDepositPct()).thenReturn(0.15);
        when(payload.getSellerSecurityDepositPct()).thenReturn(0.15);
        when(trade.getAmount()).thenReturn(BigInteger.TEN.pow(HavenoUtils.getAtomicUnitExponent()).multiply(BigInteger.valueOf(1000)));
        when(trade.getPrice()).thenReturn(Price.parse("BTC", "0.00000027"));
        when(trade.getContract()).thenReturn(contract);
        when(contract.getBuyerPayoutAddressString()).thenReturn("bcrt1qbuyer");
        when(contract.getSellerPayoutAddressString()).thenReturn("bcrt1qseller");
        ECKey buyerEscrowKey = new ECKey();
        ECKey sellerEscrowKey = new ECKey();
        ECKey arbitratorEscrowKey = new ECKey();
        String key = Utils.HEX.encode(new ECKey().getPubKey());
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        TradePeer arbitrator = new TradePeer();
        buyer.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(buyerEscrowKey.getPubKey()), Utils.HEX.encode(SwapSecret.hash(SwapSecret.create())), "BTC"));
        seller.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(sellerEscrowKey.getPubKey()), null, "BTC"));
        arbitrator.setSwapPeerData(new SwapPeerData(null, Utils.HEX.encode(arbitratorEscrowKey.getPubKey()), null, null));
        buyer.setDepositTxHash("aa".repeat(32));
        buyer.setDepositTxHex("buyerdeposit");
        seller.setDepositTxHash("bb".repeat(32));
        seller.setDepositTxHex("sellerdeposit");
        when(trade.getMaker()).thenReturn(buyer);
        when(trade.getTaker()).thenReturn(seller);
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getArbitrator()).thenReturn(arbitrator);

        // each deposit pays 4,050 satoshis into the escrow
        byte[] escrowScript = SwapTradeService.getDepositEscrow(trade).getScriptPubKey();
        SwapNodeService node = mock(SwapNodeService.class);
        when(node.decodeTransaction("buyerdeposit")).thenReturn(depositTx(escrowScript, 1));
        when(node.decodeTransaction("sellerdeposit")).thenReturn(depositTx(escrowScript, 0));
        when(node.getScriptPubKey("bcrt1qbuyer")).thenReturn(new byte[] {0, 20, 1});
        when(node.getScriptPubKey("bcrt1qseller")).thenReturn(new byte[] {0, 20, 2});
        assertEquals(List.of(buyer, seller), SwapTradeService.getDepositors(trade, "BTC"));
        assertEquals(List.of(), SwapTradeService.getDepositors(trade, "BTCZ"));

        // the seller signs the payout; the buyer builds the same one from the trade and the fee, so the seller's signatures fit it
        SwapTradeService service = new SwapTradeService(new SwapNodes(List.of()), mock(User.class));
        SwapEscrowPayout sellerPayout = service.getSwapCoinPayout(trade, node, 1_203);
        assertEquals(1_203, sellerPayout.getFee()); // 8,100 in, each trader its deposit less its share of the fee
        List<byte[]> sellerSignatures = sellerPayout.sign(sellerEscrowKey);
        SwapEscrowPayout buyerPayout = service.getSwapCoinPayout(trade, node, 1_203);
        assertTrue(buyerPayout.verify(sellerEscrowKey.getPubKey(), sellerSignatures));
        assertFalse(service.getSwapCoinPayout(trade, node, 1_204).verify(sellerEscrowKey.getPubKey(), sellerSignatures));
        assertNotNull(buyerPayout.complete(Map.of(buyerEscrowKey.getPubKey(), buyerPayout.sign(buyerEscrowKey), sellerEscrowKey.getPubKey(), sellerSignatures)));

        // a payout fee that leaves a deposit too little to send is refused
        assertThrows(IllegalStateException.class, () -> service.getSwapCoinPayout(trade, node, 7_100));

        // the buyer keeps the seller's payouts only if they fit the deposits' coins
        ProcessModel processModel = new ProcessModel("offer", "account", null);
        when(trade.getProcessModel()).thenReturn(processModel);
        assertThrows(IllegalArgumentException.class, () -> service.applyPayoutOffer(trade, new SwapPayoutOffer("btczpayout", 1_203, sellerSignatures)));
        assertThrows(IllegalArgumentException.class, () -> service.applyPayoutOffer(trade, new SwapPayoutOffer(null, 1_203, List.of())));
        SwapPayoutOffer payoutOffer = new SwapPayoutOffer(null, 1_203, sellerSignatures);
        service.applyPayoutOffer(trade, payoutOffer);
        assertTrue(payoutOffer.sameAs(processModel.getSwapPayoutOffer()));
        assertTrue(payoutOffer.sameAs(SwapPayoutOffer.fromProto(payoutOffer.toProtoMessage())));

        // with both deposits in BTCZ, the BitcoinZ escrow pays each its deposit back less half the fee
        buyer.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(buyerEscrowKey.getPubKey()), Utils.HEX.encode(SwapSecret.hash(SwapSecret.create())), "BTCZ"));
        seller.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(sellerEscrowKey.getPubKey()), null, "BTCZ"));
        BigInteger deposit = BtczOfferService.getSecurityDeposit(payload, trade.getAmount(), true);
        BigInteger halfFee = BtczFees.DEFAULT_FEE.divide(BigInteger.TWO);
        assertEquals(Map.of("bcrt1qbuyer", deposit.subtract(halfFee), "bcrt1qseller", deposit.subtract(halfFee)), SwapTradeService.getBtczPayoutOutputs(trade));

        // a trader's returned bond goes to its address in its swap data, its own if it set one in the settings
        buyer.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(buyerEscrowKey.getPubKey()), Utils.HEX.encode(SwapSecret.hash(SwapSecret.create())), "BTCZ", "t1buyerown", "bcrt1qbuyerown"));
        seller.setSwapPeerData(new SwapPeerData(key, Utils.HEX.encode(sellerEscrowKey.getPubKey()), null, "BTCZ", "t1sellerown", "bcrt1qsellerown"));
        assertEquals(Map.of("t1buyerown", deposit.subtract(halfFee), "t1sellerown", deposit.subtract(halfFee)), SwapTradeService.getBtczPayoutOutputs(trade));
    }

    @Test
    public void testCoinWalletsForTheApi() {
        BtczWalletService btczWallet = mock(BtczWalletService.class);
        BtczConnectionService btczConnection = mock(BtczConnectionService.class);
        BtczNodeStatus synced = new BtczNodeStatus(BtczNodeStatus.State.SYNCED, new BtczChainInfo("regtest", 207, 207, 1), null);
        when(btczConnection.getStatus()).thenReturn(synced);
        when(btczConnection.isConfigured()).thenReturn(true);
        SwapNodeService btcNode = mock(SwapNodeService.class);
        when(btcNode.getCoin()).thenReturn(SwapCoin.BTC);
        when(btcNode.isConfigured()).thenReturn(true);
        when(btcNode.isReady()).thenReturn(true);
        when(btcNode.getStatus()).thenReturn(synced);
        when(btcNode.getWalletName()).thenReturn("savings");
        Preferences preferences = mock(Preferences.class);
        CoreCoinWalletsService wallets = new CoreCoinWalletsService(btczWallet, btczConnection, new SwapNodes(List.of(btcNode)), preferences);

        // only on BitcoinZ networks
        assertThrows(IllegalStateException.class, () -> wallets.getBalance("BTCZ"));
        try (MockedStatic<BtczOfferService> offers = mockStatic(BtczOfferService.class, CALLS_REAL_METHODS)) {
            offers.when(BtczOfferService::isBitcoinZ).thenReturn(true);

            // what is confirmed but not spendable is reserved for offers and trades
            when(btczWallet.getAvailableBalance()).thenReturn(BigInteger.valueOf(700));
            when(btczWallet.getBalance(1)).thenReturn(BigInteger.valueOf(1_000));
            when(btczWallet.getUnconfirmedBalance()).thenReturn(BigInteger.valueOf(50));
            assertEquals(new CoreCoinWalletsService.CoinBalance("BTCZ", BigInteger.valueOf(700), BigInteger.valueOf(50), BigInteger.valueOf(300)), wallets.getBalance(null));
            when(btcNode.getAvailableBalance()).thenReturn(900L);
            when(btcNode.getReservedBalance()).thenReturn(200L);
            when(btcNode.getPendingBalance()).thenReturn(10L);
            assertEquals(new CoreCoinWalletsService.CoinBalance("BTC", BigInteger.valueOf(700), BigInteger.valueOf(10), BigInteger.valueOf(200)), wallets.getBalance("btc"));
            assertThrows(IllegalArgumentException.class, () -> wallets.getBalance("DOGE"));
            assertThrows(IllegalStateException.class, () -> wallets.getBalance("LTC")); // no Litecoin node

            // newest transactions first
            BtczWalletTx older = new BtczWalletTx("aa", "receive", "t1a", BigInteger.ONE, null, 2, 100);
            BtczWalletTx newer = new BtczWalletTx("bb", "receive", "t1b", BigInteger.TWO, null, 1, 200);
            when(btczWallet.listTransactions(20, 0, false)).thenReturn(List.of(older, newer));
            assertEquals(List.of(newer, older), wallets.getTransactions("BTCZ", 20));
            assertThrows(IllegalArgumentException.class, () -> wallets.getTransactions("BTCZ", 0));

            // sending BTCZ: never more than is available, and a dry run sends nothing
            when(btczWallet.isValidAddress("t1to")).thenReturn(true);
            assertThrows(IllegalArgumentException.class, () -> wallets.send("BTCZ", "t1to", BigInteger.valueOf(701), false, false));
            assertThrows(IllegalArgumentException.class, () -> wallets.send("BTCZ", "t1to", BigInteger.ONE, true, false));
            assertEquals(new CoreCoinWalletsService.SentCoins(null, BigInteger.valueOf(500), null), wallets.send("BTCZ", "t1to", BigInteger.valueOf(500), false, true));
            verify(btczWallet, never()).send(anyString(), any());
            when(btczWallet.send("t1to", BigInteger.valueOf(500))).thenReturn("cc");
            when(btczWallet.getWalletTxFee("cc")).thenReturn(BigInteger.valueOf(10));
            assertEquals(new CoreCoinWalletsService.SentCoins("cc", BigInteger.valueOf(500), BigInteger.TEN), wallets.send("BTCZ", "t1to", BigInteger.valueOf(500), false, false));
            // sending all: the receiver gets what is left after the fee
            when(btczWallet.sendAll("t1to")).thenReturn("dd");
            when(btczWallet.getWalletTxFee("dd")).thenReturn(BigInteger.valueOf(10));
            assertEquals(new CoreCoinWalletsService.SentCoins("dd", BigInteger.valueOf(690), BigInteger.TEN), wallets.send("BTCZ", "t1to", null, true, false));

            // sending Bitcoin: a dry run shows the node's fee without broadcasting
            SwapNodeService.PreparedSend payment = new SwapNodeService.PreparedSend("bcrt1qto", 500, 141, "hex");
            when(btcNode.prepareSend("bcrt1qto", 500, false)).thenReturn(payment);
            assertEquals(new CoreCoinWalletsService.SentCoins(null, BigInteger.valueOf(500), BigInteger.valueOf(141)), wallets.send("BTC", "bcrt1qto", BigInteger.valueOf(500), false, true));
            verify(btcNode, never()).send(any());

            // node statuses, with the wallet a Bitcoin node uses
            List<CoreCoinWalletsService.NodeInfo> statuses = wallets.getNodeStatuses();
            assertEquals(new CoreCoinWalletsService.NodeInfo("BTCZ", true, "SYNCED", 207, 207, null, null), statuses.get(0));
            assertEquals(new CoreCoinWalletsService.NodeInfo("BTC", true, "SYNCED", 207, 207, null, "savings"), statuses.get(1));

            // a payout address is checked before it is saved; an empty one goes back to the app's wallet
            when(btcNode.isValidAddress("bcrt1qmine")).thenReturn(true);
            wallets.setSwapPayoutAddress("btc", " bcrt1qmine ");
            verify(preferences).setSwapPayoutAddress("BTC", "bcrt1qmine");
            assertThrows(IllegalArgumentException.class, () -> wallets.setSwapPayoutAddress("BTC", "nope"));
            wallets.setSwapPayoutAddress("BTC", "");
            verify(preferences).setSwapPayoutAddress("BTC", null);

            // wallet backups: BitcoinZ into its node's export folder, Bitcoin into the chosen folder
            when(btczWallet.backupWallet("btczwallet20261218203000")).thenReturn("/node/backups/btczwallet20261218203000");
            List<CoreCoinWalletsService.WalletBackup> backups = wallets.backupNodeWallets("/home/me/backups", "20261218-203000");
            assertEquals(new CoreCoinWalletsService.WalletBackup("BTCZ", "/node/backups/btczwallet20261218203000", null), backups.get(0));
            assertEquals(new CoreCoinWalletsService.WalletBackup("BTC", new File("/home/me/backups", "btc-wallet-savings-20261218203000.dat").getPath(), null), backups.get(1));
            verify(btcNode).backupWallet(new File("/home/me/backups", "btc-wallet-savings-20261218203000.dat").getPath());
            // a BitcoinZ node without exportdir says how to fix it; without a folder, Bitcoin is not backed up
            when(btczWallet.backupWallet(anyString())).thenThrow(new IllegalStateException("Cannot backup wallet until the -exportdir option has been set"));
            backups = wallets.backupNodeWallets(null, "1");
            assertNull(backups.get(0).getPath());
            assertTrue(backups.get(0).getProblem().contains("exportdir=<a folder>"));
            assertNull(backups.get(1).getPath());
        }
    }

    @Test
    public void testSwapNodeWalletChoice() {
        BtczRpcConfig rpc = new BtczRpcConfig("127.0.0.1", 18443, "user", "password");

        // the app's own wallet unless the trader names one already on the node
        SwapNodeService own = new SwapNodeService(SwapCoin.BTC, rpc, Config.BTCZ_REGTEST, Duration.ofSeconds(10), null);
        assertEquals(SwapNodeService.WALLET, own.getWalletName());
        assertFalse(own.isExistingWallet());
        assertEquals(SwapNodeService.WALLET, new SwapNodeService(SwapCoin.BTC, rpc, Config.BTCZ_REGTEST, Duration.ofSeconds(10), " ").getWalletName());
        SwapNodeService existing = new SwapNodeService(SwapCoin.LTC, rpc, Config.BTCZ_REGTEST, Duration.ofSeconds(10), " savings ");
        assertEquals("savings", existing.getWalletName());
        assertTrue(existing.isExistingWallet());

        // the watch-only wallet holds no keys, so it cannot hold the trader's coins
        assertThrows(IllegalArgumentException.class, () -> new SwapNodeService(SwapCoin.BTC, rpc, Config.BTCZ_REGTEST, Duration.ofSeconds(10), SwapNodeService.WATCH_WALLET));
    }

    @Test
    public void testSwapProgressShownToTheSeller() {
        Offer offer = mock(Offer.class);
        OfferPayload payload = mock(OfferPayload.class);
        when(offer.getOfferPayload()).thenReturn(payload);
        when(offer.getCounterCurrencyCode()).thenReturn("BTC");
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        seller.setReserveTxHash("reserve");
        seller.setReserveCoin("BTC");
        Trade trade = mock(SellerAsTakerTrade.class);
        when(trade.getId()).thenReturn("trade");
        when(trade.getOffer()).thenReturn(offer);
        when(trade.isBuyer()).thenReturn(false);
        when(trade.getSelf()).thenReturn(seller);
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getAmount()).thenReturn(BigInteger.valueOf(40_000_000_000_000L));
        when(trade.getProcessModel()).thenReturn(mock(ProcessModel.class));
        when(trade.isDepositsUnlocked()).thenReturn(true);
        BtczWalletService wallet = mock(BtczWalletService.class);
        when(wallet.getHeight()).thenReturn(1_000L);
        when(wallet.getWalletTxFee(anyString())).thenReturn(BigInteger.valueOf(1_721));
        when(wallet.getTxOut(anyString(), any(Integer.class))).thenReturn(new JsonObject());
        // no Bitcoin node: the details it gives are left out
        SwapTradeService service = new SwapTradeService(new SwapNodes(List.of()), mock(User.class), wallet);

        // the buyer locks first
        SwapProgress progress = service.getProgress(trade);
        assertFalse(progress.isBuyer());
        assertEquals("BTC", progress.getSwapCoin());
        assertEquals(SwapProgress.Status.IN_PROGRESS, progress.getStep(SwapProgress.Move.BUYER_LOCK).getStatus());
        assertEquals(SwapProgress.Status.WAITING, progress.getStep(SwapProgress.Move.SELLER_LOCK).getStatus());
        assertTrue(progress.getStep(SwapProgress.Move.SELLER_LOCK).isMine());

        buyer.setSwapLock(SwapLock.pending("BTC", 10_800, 500).sent("aa".repeat(32), 0));
        progress = service.getProgress(trade);
        assertEquals(SwapProgress.Status.DONE, progress.getStep(SwapProgress.Move.BUYER_LOCK).getStatus());
        assertEquals("aa".repeat(32), progress.getStep(SwapProgress.Move.BUYER_LOCK).getTxid());
        assertNull(progress.getStep(SwapProgress.Move.BUYER_LOCK).getBlocksLeft());
        assertEquals(SwapProgress.Status.IN_PROGRESS, progress.getStep(SwapProgress.Move.SELLER_LOCK).getStatus());

        // the seller's own lock shows how long until it goes back, and the fee it paid
        seller.setSwapLock(SwapLock.pending("BTCZ", 40_000_000_000_000L, 1_144).sent("bb".repeat(32), 1));
        progress = service.getProgress(trade);
        SwapProgress.Step sellerLock = progress.getStep(SwapProgress.Move.SELLER_LOCK);
        assertEquals(SwapProgress.Status.DONE, sellerLock.getStatus());
        assertEquals(144L, sellerLock.getBlocksLeft());
        assertEquals(1_721L, sellerLock.getFeePaid());
        assertEquals(SwapProgress.Status.IN_PROGRESS, progress.getStep(SwapProgress.Move.BUYER_CLAIM).getStatus());

        // its lock spent, not by its refund, means the buyer claimed it
        when(wallet.getTxOut(anyString(), any(Integer.class))).thenReturn(null);
        progress = service.getProgress(trade);
        assertEquals(SwapProgress.Status.DONE, progress.getStep(SwapProgress.Move.BUYER_CLAIM).getStatus());
        assertNull(progress.getStep(SwapProgress.Move.SELLER_LOCK).getBlocksLeft());
        assertEquals(SwapProgress.Status.IN_PROGRESS, progress.getStep(SwapProgress.Move.SELLER_CLAIM).getStatus());

        seller.setSwapClaimTxId("cc".repeat(32));
        progress = service.getProgress(trade);
        assertEquals(SwapProgress.Status.DONE, progress.getStep(SwapProgress.Move.SELLER_CLAIM).getStatus());
        assertEquals(SwapProgress.Status.IN_PROGRESS, progress.getStep(SwapProgress.Move.BONDS_RETURNED).getStatus());
        assertEquals("BTC", progress.getStep(SwapProgress.Move.BONDS_RETURNED).getCoin());
        when(trade.isPayoutPublished()).thenReturn(true);
        assertEquals(SwapProgress.Status.DONE, service.getProgress(trade).getStep(SwapProgress.Move.BONDS_RETURNED).getStatus());

        // a lock taken back by its owner means the swap did not happen
        seller.setSwapClaimTxId(null);
        seller.setSwapRefundTxId("dd".repeat(32));
        when(trade.isPayoutPublished()).thenReturn(false);
        progress = service.getProgress(trade);
        assertEquals(SwapProgress.Status.REFUNDED, progress.getStep(SwapProgress.Move.SELLER_LOCK).getStatus());
        assertTrue(progress.isRefunded());
    }

    @Test
    public void testSwapBtczToFund() {
        BigInteger amount = BigInteger.valueOf(100_000_00000000L);
        BigInteger bondAndFee = BigInteger.valueOf(42_857_00000000L);

        // a BTCZ seller funds the BTCZ they sell, plus a BTCZ bond and fee
        assertEquals(amount.add(bondAndFee), SwapFees.getBtczToFund(true, amount, "BTCZ", bondAndFee));
        assertEquals(amount.add(bondAndFee), SwapFees.getBtczToFund(true, amount, null, bondAndFee));
        // with the bond in BTC, only the BTCZ they sell
        assertEquals(amount, SwapFees.getBtczToFund(true, amount, "BTC", bondAndFee));

        // a BTCZ buyer funds only a BTCZ bond and fee, and nothing with the bond in LTC
        assertEquals(bondAndFee, SwapFees.getBtczToFund(false, amount, "BTCZ", bondAndFee));
        assertEquals(BigInteger.ZERO, SwapFees.getBtczToFund(false, amount, "LTC", bondAndFee));
    }

    @Test
    public void testSwapFeesShownToATrader() {
        BigDecimal usdPerBtcz = new BigDecimal("0.00003");
        BigInteger amount = BtczAmounts.toAtomicUnits(new BigDecimal("3000000")); // $90
        Price price = Price.parse("BTC", "0.00000027");

        // a BTCZ buyer taking the offer with its bond in BTCZ: 0.2% taker fee, 15% bond, BitcoinZ fees for the bond and its claim, Bitcoin's for its lock
        SwapFees fees = SwapFees.estimate(true, false, amount, price, "BTCZ", 400, usdPerBtcz);
        assertEquals(BtczAmounts.toAtomicUnits(new BigDecimal("6000")), fees.getTradeFee());
        assertEquals(BtczAmounts.toAtomicUnits(new BigDecimal("450000")), fees.getBond());
        assertEquals(BtczFees.DEFAULT_FEE.multiply(BigInteger.TWO), fees.getBondNetworkFee());
        assertEquals(400, fees.getSwapCoinNetworkFee());
        assertEquals(BtczFees.DEFAULT_FEE, fees.getBtczNetworkFee());
        assertFalse(fees.isSmallBond());

        // the maker pays no trade fee
        assertEquals(BigInteger.ZERO, SwapFees.estimate(false, true, amount, price, "BTCZ", 400, usdPerBtcz).getTradeFee());

        // with its bond in Bitcoin, fee and bond are converted, and the bond's three Bitcoin transactions are counted
        fees = SwapFees.estimate(true, false, amount, price, "BTC", 400, usdPerBtcz);
        assertEquals(SwapAmounts.toCoinPayment(BtczAmounts.toAtomicUnits(new BigDecimal("6000")), price), fees.getTradeFee());
        assertEquals(SwapAmounts.toCoin(BtczAmounts.toAtomicUnits(new BigDecimal("450000")), price), fees.getBond());
        assertEquals(BigInteger.valueOf(1200), fees.getBondNetworkFee());

        // a bond whose fees would take more than 10% of it is small, so BTCZ is offered instead
        long justUnder = fees.getBond().longValueExact() / 30;
        assertFalse(SwapFees.estimate(true, false, amount, price, "BTC", justUnder, usdPerBtcz).isSmallBond());
        assertTrue(SwapFees.estimate(true, false, amount, price, "BTC", justUnder + 1, usdPerBtcz).isSmallBond());
    }

    @Test
    public void testSwapDisputeRulingsSplitEachEscrowInProportion() {
        Trade trade = mock(Trade.class);
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        String key = Utils.HEX.encode(new ECKey().getPubKey());
        buyer.setSwapPeerData(new SwapPeerData(key, key, null, "BTC", "t1buyer", "bcrt1qbuyer"));
        seller.setSwapPeerData(new SwapPeerData(key, key, null, "BTC", "t1seller", "bcrt1qseller"));
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);

        // the ruling gives the buyer 3 parts in 4 of the deposits, the fee split evenly
        DisputeResult ruling = new DisputeResult("tradeId", 0);
        ruling.setBuyerPayoutAmountBeforeCost(BigInteger.valueOf(300));
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(100));
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.BUYER_AND_SELLER);
        assertEquals(Map.of("bcrt1qbuyer", 5_475L, "bcrt1qseller", 1_425L), SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));
        assertEquals(Map.of("t1buyer", 74_999_500L, "t1seller", 24_999_500L), SwapTradeService.getDisputePayoutOutputs(trade, "BTCZ", 100_000_000, 1_000, ruling));

        // the side the ruling names pays the fee
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.BUYER_ONLY);
        assertEquals(Map.of("bcrt1qbuyer", 4_875L, "bcrt1qseller", 2_025L), SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.SELLER_ONLY);
        assertEquals(Map.of("bcrt1qbuyer", 6_075L, "bcrt1qseller", 825L), SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));

        // a share too small to send goes to the other trader
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.BUYER_AND_SELLER);
        ruling.setBuyerPayoutAmountBeforeCost(BigInteger.valueOf(390));
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(10));
        assertEquals(Map.of("bcrt1qbuyer", 6_900L), SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));

        // all to one side, which pays the whole fee
        ruling.setBuyerPayoutAmountBeforeCost(BigInteger.ZERO);
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(400));
        assertEquals(Map.of("bcrt1qseller", 6_900L), SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));

        // a ruling paying nothing, or a trader without an address, is refused
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.ZERO);
        assertThrows(IllegalArgumentException.class, () -> SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(400));
        seller.setSwapPeerData(new SwapPeerData(key, key, null, "BTC"));
        assertThrows(IllegalStateException.class, () -> SwapTradeService.getDisputePayoutOutputs(trade, "BTC", 8_100, 1_200, ruling));

        // a ruling for one side of a swap gives it both deposits: the trader who did not hold up its end loses its deposit
        assertEquals(CoreDisputesService.PayoutSuggestion.BUYER_GETS_ALL, CoreDisputesService.toSwapPayoutSuggestion(CoreDisputesService.PayoutSuggestion.BUYER_GETS_TRADE_AMOUNT));
        assertEquals(CoreDisputesService.PayoutSuggestion.SELLER_GETS_ALL, CoreDisputesService.toSwapPayoutSuggestion(CoreDisputesService.PayoutSuggestion.SELLER_GETS_TRADE_AMOUNT));
        assertEquals(CoreDisputesService.PayoutSuggestion.CUSTOM, CoreDisputesService.toSwapPayoutSuggestion(CoreDisputesService.PayoutSuggestion.CUSTOM));

        // a trader whose lock is out keeps watching the chains, and cannot complete the trade, until its claim or refund confirms
        Offer offer = mock(Offer.class);
        OfferPayload payload = mock(OfferPayload.class);
        when(trade.getOffer()).thenReturn(offer);
        when(offer.getOfferPayload()).thenReturn(payload);
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ATOMIC_SWAP_ID);
        when(trade.getSelf()).thenReturn(buyer);
        assertFalse(SwapTradeService.hasUnsettledLock(trade));
        buyer.setSwapLock(SwapLock.pending("BTC", 10_800, 500));
        assertFalse(SwapTradeService.hasUnsettledLock(trade)); // not out yet
        buyer.setSwapLock(buyer.getSwapLock().sent("cc".repeat(32), 0));
        assertTrue(SwapTradeService.hasUnsettledLock(trade));
        buyer.setSwapRefundTxId("dd".repeat(32));
        assertTrue(SwapTradeService.hasUnsettledLock(trade)); // sent, not yet confirmed
        buyer.setSwapSettled(true);
        assertFalse(SwapTradeService.hasUnsettledLock(trade));

        // the arbitrator's payouts travel with its ruling
        DisputeClosedMessage message = new DisputeClosedMessage(ruling, new NodeAddress("arbitrator.onion", 9999), "uid", SupportType.ARBITRATION, null, null, false);
        assertFalse(message.hasPayout());
        SwapPayoutOffer payouts = new SwapPayoutOffer("btczpayout", 1_200, List.of(new byte[] {1, 2}));
        message.setSwapPayoutOffer(payouts);
        message = DisputeClosedMessage.fromProto(message.toProtoNetworkEnvelope().getDisputeClosedMessage(), "1");
        assertTrue(message.hasPayout());
        assertTrue(payouts.sameAs(message.getSwapPayoutOffer()));
    }

    // a deposit paying 4,050 satoshis to the escrow at the given output
    private static JsonObject depositTx(byte[] escrowScript, int escrowVout) {
        JsonArray vout = new JsonArray();
        for (int i = 0; i <= escrowVout; i++) {
            JsonObject output = new JsonObject();
            output.addProperty("value", new BigDecimal(i == escrowVout ? "0.0000405" : "0.001"));
            JsonObject script = new JsonObject();
            script.addProperty("hex", i == escrowVout ? Utils.HEX.encode(escrowScript) : "0014abcd");
            output.add("scriptPubKey", script);
            vout.add(output);
        }
        JsonObject tx = new JsonObject();
        tx.add("vout", vout);
        return tx;
    }

    private static TradePeer withLock(SwapLock lock) {
        TradePeer peer = new TradePeer();
        peer.setSwapLock(lock);
        return peer;
    }

    private static JsonObject txOut(byte[] scriptPubKey, String value, long confirmations) {
        JsonObject txOut = new JsonObject();
        txOut.addProperty("value", new BigDecimal(value));
        txOut.addProperty("confirmations", confirmations);
        JsonObject script = new JsonObject();
        script.addProperty("hex", Utils.HEX.encode(scriptPubKey));
        txOut.add("scriptPubKey", script);
        return txOut;
    }

    private static Trade fundedTrade(boolean maker) {
        Trade trade = newTrade(maker);
        OfferPayload payload = mock(OfferPayload.class);
        when(trade.getOffer().getOfferPayload()).thenReturn(payload);
        when(payload.getBuyerSecurityDepositForTradeAmount(trade.getAmount())).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT));
        when(payload.getSellerSecurityDepositForTradeAmount(trade.getAmount())).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT));
        for (TradePeer trader : List.of(trade.getBuyer(), trade.getSeller())) {
            boolean buyer = trader == trade.getBuyer();
            BigInteger received = BigInteger.valueOf((buyer ? 0 : AMOUNT) + BUYER_DEPOSIT - 10);
            trader.setDepositTxHash(buyer ? "buyer" : "seller");
            trader.setDepositTxFee(BigInteger.TEN);
            trader.setDepositTx(new MoneroTxWallet().setHash(trader.getDepositTxHash()).setFee(BigInteger.TEN)
                    .setIsConfirmed(true).setIsFailed(false).setNumConfirmations(20L)
                    .setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(received))));
        }
        return trade;
    }

    @Test
    public void testBitcoinZDepositsMustPayTheirEscrowAmounts() throws Exception {
        new Config("--" + Config.BASE_CURRENCY_NETWORK + "=BTCZ_LOCAL");
        try (MockedStatic<BtczTradeService> rules = mockStatic(BtczTradeService.class)) {
            Trade trade = newTrade(true);
            OfferPayload payload = mock(OfferPayload.class);
            when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.ZELLE_ID);
            when(trade.getOffer().getOfferPayload()).thenReturn(payload);
            BtczTradeService tradeService = mock(BtczTradeService.class);
            ProcessModelServiceProvider provider = mock(ProcessModelServiceProvider.class);
            when(provider.getBtczTradeService()).thenReturn(tradeService);
            trade.getProcessModel().applyTransient(provider, mock(TradeManager.class), trade.getOffer());
            trade.getProcessModel().setMultisigAddress("t2escrow");
            rules.when(() -> BtczTradeService.getEscrowAmount(any(), eq(BigInteger.valueOf(AMOUNT)), eq(true))).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT));
            rules.when(() -> BtczTradeService.getEscrowAmount(any(), eq(BigInteger.valueOf(AMOUNT)), eq(false))).thenReturn(BigInteger.valueOf(AMOUNT + BUYER_DEPOSIT));

            // not checked before the deposits are published
            assertFalse(trade.hasValidDepositAmounts());
            trade.getMaker().setDepositTxHash("sellerDeposit");
            trade.getTaker().setDepositTxHash("buyerDeposit");
            trade.setState(Trade.State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS);

            // a deposit short of its escrow amount is refused, as seen by this trader's own node
            when(tradeService.getDepositEscrowOutputs(List.of("sellerDeposit"), "t2escrow", 0))
                    .thenReturn(List.of(new BtczPrevOutput("sellerDeposit", 0, "a9", null, BigInteger.valueOf(AMOUNT + BUYER_DEPOSIT - 1))));
            when(tradeService.getDepositEscrowOutputs(List.of("buyerDeposit"), "t2escrow", 0))
                    .thenReturn(List.of(new BtczPrevOutput("buyerDeposit", 0, "a9", null, BigInteger.valueOf(BUYER_DEPOSIT))));
            assertFalse(trade.hasValidDepositAmounts());

            // checked again a little later, and kept once the deposits pay in full
            when(tradeService.getDepositEscrowOutputs(List.of("sellerDeposit"), "t2escrow", 0))
                    .thenReturn(List.of(new BtczPrevOutput("sellerDeposit", 0, "a9", null, BigInteger.valueOf(AMOUNT + BUYER_DEPOSIT))));
            assertFalse(trade.hasValidDepositAmounts()); // checked moments ago
            Field checkedMs = Trade.class.getDeclaredField("btczDepositAmountsCheckedMs");
            checkedMs.setAccessible(true);
            checkedMs.setLong(trade, 0L);
            assertTrue(trade.hasValidDepositAmounts());
            when(tradeService.getDepositEscrowOutputs(any(), any(), anyInt())).thenThrow(new IllegalStateException("node down"));
            assertTrue(trade.hasValidDepositAmounts());
        } finally {
            new Config();
        }
    }

    private static Trade newTrade(boolean maker) {
        Offer offer = mock(Offer.class);
        when(offer.getId()).thenReturn("offer");
        when(offer.getDirection()).thenReturn(OfferDirection.SELL);
        ProcessModel processModel = new ProcessModel("offer", "account", null);
        processModel.applyTransient(null, mock(TradeManager.class), offer);
        XmrWalletService walletService = mock(XmrWalletService.class);
        return maker ? new SellerAsMakerTrade(offer, BigInteger.valueOf(AMOUNT), 1, walletService, processModel, "uid", null, null, null, null)
                : new BuyerAsTakerTrade(offer, BigInteger.valueOf(AMOUNT), 1, walletService, processModel, "uid", null, null, null, null);
    }

    private static Trade mockTrade(boolean isPaymentReceived, Dispute... disputes) {
        TradePeer buyer = new TradePeer();
        buyer.setSecurityDeposit(BigInteger.valueOf(BUYER_DEPOSIT));
        Offer offer = mock(Offer.class, RETURNS_DEEP_STUBS);
        Trade trade = mock(Trade.class);
        when(trade.isPayoutPublished()).thenReturn(true);
        when(trade.isPaymentReceived()).thenReturn(isPaymentReceived);
        when(trade.isSeller()).thenReturn(true);
        when(trade.getOffer()).thenReturn(offer);
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getAmount()).thenReturn(BigInteger.valueOf(AMOUNT));
        when(trade.getDisputes()).thenReturn(List.of(disputes));
        when(trade.getArbitratedBuyerGain()).thenCallRealMethod();
        when(trade.shouldPublishTradeStatistics()).thenCallRealMethod();
        return trade;
    }

    private static Dispute mockDispute(Winner winner, long buyerPayoutAmount, long closeDate) {
        DisputeResult disputeResult = new DisputeResult("tradeId", 0);
        disputeResult.setWinner(winner);
        disputeResult.setBuyerPayoutAmountBeforeCost(BigInteger.valueOf(buyerPayoutAmount));
        disputeResult.setCloseDate(new Date(closeDate));
        Dispute dispute = mock(Dispute.class);
        when(dispute.getDisputeResultProperty()).thenReturn(new SimpleObjectProperty<>(disputeResult));
        return dispute;
    }

    @Test
    public void testBitcoinZDepositAddressIsNeverAnEscrow() {
        // the node's address list holds the trades' escrow (script) addresses too, unused by this wallet's own count
        BtczRpcClient rpc = mock(BtczRpcClient.class);
        JsonArray received = new JsonArray();
        for (String address : List.of("t2EscrowOfATrade", "tmOwnUnusedKey")) {
            JsonObject entry = new JsonObject();
            entry.addProperty("address", address);
            entry.addProperty("amount", 0);
            entry.add("txids", new JsonArray());
            received.add(entry);
        }
        when(rpc.call("listreceivedbyaddress", 0, true, false)).thenReturn(received);
        JsonObject escrow = new JsonObject();
        escrow.addProperty("isvalid", true);
        escrow.addProperty("ismine", true);
        escrow.addProperty("isscript", true);
        JsonObject key = new JsonObject();
        key.addProperty("isvalid", true);
        key.addProperty("ismine", true);
        key.addProperty("isscript", false);
        when(rpc.call("validateaddress", "t2EscrowOfATrade")).thenReturn(escrow);
        when(rpc.call("validateaddress", "tmOwnUnusedKey")).thenReturn(key);
        BtczWalletService wallet = new BtczWalletService(rpc, BtczWalletService.CHAIN_REGTEST);
        assertEquals("tmOwnUnusedKey", wallet.getUnusedReceiveAddress());

        // with only an escrow unused, the wallet makes a new key address
        when(rpc.call("validateaddress", "tmOwnUnusedKey")).thenReturn(escrow);
        when(rpc.call("getnewaddress")).thenReturn(new JsonPrimitive("tmNewKey"));
        assertEquals("tmNewKey", wallet.getUnusedReceiveAddress());
    }
}
