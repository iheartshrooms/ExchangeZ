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

import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.ThreadUtils;
import haveno.common.UserThread;
import haveno.core.filter.FilterManager;
import haveno.core.locale.Res;
import haveno.core.offer.Offer;
import haveno.core.payment.payload.AssetAccountPayload;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.trade.ClosedTradableManager;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.SellerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.protocol.SellerProtocol;
import haveno.core.user.AutoConfirmSettings;
import haveno.core.user.Preferences;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javafx.collections.FXCollections;
import javafx.collections.ObservableMap;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: confirms "Payment received" for the seller of BTCZ paid in BTC or LTC (the crypto
 * payment method, not a swap), once the seller's own node for that coin shows the buyer's
 * payment with enough confirmations.
 *
 * Only when the seller switched it on for the coin (Settings → Preferences), the trade is within
 * their limit, there is no dispute, and the buyer gave the payment's transaction ID. The payment
 * must pay at least the trade's amount to the seller's address of the trade, must be newer than
 * the trade, and must not be the proof of another trade. Anything else is never confirmed
 * automatically: the seller is told what didn't match and decides. Only the seller's own node
 * is asked, never a block explorer website.
 *
 * The seller's address is watched (the node's watch-only wallet) from the trade's start, so the
 * payment is found when it arrives.
 */
@Slf4j
@Singleton
public class PaymentAutoConfirmService {

    private static final long POLL_SECONDS = 60;
    private static final long TIME_MARGIN_SECONDS = 2 * 60 * 60; // clocks differ, and a node may see a payment late

    private final TradeManager tradeManager;
    private final ClosedTradableManager closedTradableManager;
    private final Preferences preferences;
    private final SwapNodes swapNodes;
    private final FilterManager filterManager;
    private final Set<String> watched = ConcurrentHashMap.newKeySet();   // "coin address" pairs watched since the app started
    private final Set<String> confirming = ConcurrentHashMap.newKeySet(); // trades being confirmed
    private final ObservableMap<String, String> statuses = FXCollections.observableHashMap(); // per trade, for the seller; user thread
    private volatile boolean started;

    @Inject
    public PaymentAutoConfirmService(TradeManager tradeManager,
                                     ClosedTradableManager closedTradableManager,
                                     Preferences preferences,
                                     SwapNodes swapNodes,
                                     FilterManager filterManager) {
        this.tradeManager = tradeManager;
        this.closedTradableManager = closedTradableManager;
        this.preferences = preferences;
        this.swapNodes = swapNodes;
        this.filterManager = filterManager;
    }

    public synchronized void start() {
        if (started) return;
        started = true;
        UserThread.runPeriodically(() -> ThreadUtils.execute(this::checkTrades, PaymentAutoConfirmService.class.getSimpleName()), POLL_SECONDS);
    }

    /**
     * What the automatic check says about each trade, by trade ID, for the seller's trade
     * screen. Changed on the user thread.
     */
    public ObservableMap<String, String> getStatuses() {
        return statuses;
    }

    /**
     * The coin of a trade the check can confirm: BTC or LTC paid with the crypto payment method.
     */
    public static Optional<SwapCoin> getCoin(Offer offer) {
        if (offer == null || !offer.getPaymentMethod().isBlockchain()) return Optional.empty();
        String code = offer.getCounterCurrencyCode();
        if ("BTC".equals(code)) return Optional.of(SwapCoin.BTC);
        if ("LTC".equals(code)) return Optional.of(SwapCoin.LTC);
        return Optional.empty();
    }

    private void checkTrades() {
        for (Trade trade : new ArrayList<>(tradeManager.getOpenTrades())) {
            try {
                checkTrade(trade);
            } catch (Exception e) {
                log.warn("Automatic payment check of trade {} failed: {}", trade.getShortId(), e.toString());
            }
        }
    }

    private void checkTrade(Trade trade) {
        if (!(trade instanceof SellerTrade) || trade.isPaymentReceived() || trade.isPayoutPublished()) return;
        Optional<SwapCoin> coin = getCoin(trade.getOffer());
        if (coin.isEmpty()) return;
        Optional<AutoConfirmSettings> settings = preferences.findAutoConfirmSettings(coin.get().name());
        if (settings.isEmpty() || !settings.get().isEnabled()) return;
        if (filterManager.getFilter() != null && filterManager.getFilter().isDisableAutoConf()) {
            setStatus(trade, Res.get("autoConfirm.offByNetwork"));
            return;
        }
        SwapNodeService node = swapNodes.get(coin.get());
        String address = getSellerAddress(trade);
        if (node == null || !node.isReady() || address == null) {
            setStatus(trade, Res.get("autoConfirm.nodeNotReady", coin.get().getDisplayName()));
            return;
        }

        // watch the seller's address from the trade's start, so the payment is found when it comes
        String watchKey = coin.get() + " " + address;
        if (!watched.contains(watchKey)) {
            node.watchAddressSince(address, trade.getTakeOfferDate().getTime() / 1000 - TIME_MARGIN_SECONDS);
            watched.add(watchKey);
        }
        if (!trade.isPaymentSentMessageProcessed()) return;
        if (trade.getDisputeState() != Trade.DisputeState.NO_DISPUTE) {
            setStatus(trade, null);
            return;
        }
        String status = check(trade, coin.get(), node, address, settings.get());
        setStatus(trade, status);
    }

    // what the check found, after confirming the payment if it all matches
    private String check(Trade trade, SwapCoin coin, SwapNodeService node, String address, AutoConfirmSettings settings) {
        if (trade.getAmount().compareTo(BigInteger.valueOf(settings.getTradeLimit())) > 0) {
            return Res.get("autoConfirm.overLimit", HavenoUtils.formatXmr(settings.getTradeLimit(), true));
        }
        String txId = trade.getCounterCurrencyTxId();
        if (txId == null || txId.isBlank()) return Res.get("autoConfirm.noTxId");
        txId = txId.trim();
        if (isProofOfAnotherTrade(trade, txId)) return Res.get("autoConfirm.usedBefore");
        Optional<JsonObject> found = node.getWatchedTransaction(txId);
        if (found.isEmpty()) return Res.get("autoConfirm.notFound", coin.getDisplayName());
        JsonObject tx = found.get();
        long seen = tx.has("time") ? tx.get("time").getAsLong() : 0;
        long paid = node.getAmountPaidTo(tx.get("hex").getAsString(), address);
        int confirmations = tx.get("confirmations").getAsInt();
        int required = Math.max(settings.getRequiredConfirmations(), getMinConfirmations(coin));
        String mismatch = whyNotConfirmed(coin, trade.getTakeOfferDate().getTime() / 1000, trade.getVolume().getValue(), seen, paid, confirmations, required);
        if (mismatch != null) return mismatch;

        // it all matches: confirm, once
        if (confirming.add(trade.getId())) {
            log.info("Automatic payment check of trade {}: {} pays {} to the seller's address with {} confirmations, confirming payment received",
                    trade.getShortId(), txId, format(paid, coin), confirmations);
            UserThread.execute(() -> ((SellerProtocol) tradeManager.getTradeProtocol(trade)).onPaymentReceived(
                    () -> log.info("Automatically confirmed payment received for trade {}", trade.getShortId()),
                    errorMessage -> {
                        log.warn("Could not confirm payment received for trade {} automatically: {}", trade.getShortId(), errorMessage);
                        confirming.remove(trade.getId());
                        setStatus(trade, Res.get("autoConfirm.failed", errorMessage));
                    }));
        }
        return Res.get("autoConfirm.confirmed", confirmations);
    }

    /**
     * Why a payment the seller's node knows doesn't confirm the trade (yet), or null if it does.
     *
     * @param tradeStart when the trade began, in seconds since 1970
     * @param expected the trade's amount in the coin's smallest units
     * @param seen when the node first saw the payment, in seconds since 1970
     * @param paid what it pays the seller's address, in the coin's smallest units
     */
    @Nullable
    static String whyNotConfirmed(SwapCoin coin, long tradeStart, long expected, long seen, long paid, int confirmations, int required) {
        if (seen < tradeStart - TIME_MARGIN_SECONDS) return Res.get("autoConfirm.tooOld");
        if (paid == 0) return Res.get("autoConfirm.notToYou");
        if (paid < expected) return Res.get("autoConfirm.tooLittle", format(paid, coin), format(expected, coin));
        if (confirmations < required) return Res.get("autoConfirm.waiting", Math.max(0, confirmations), required);
        return null;
    }

    // at least the confirmations swaps wait for on that coin
    public static int getMinConfirmations(SwapCoin coin) {
        return coin == SwapCoin.BTC ? 2 : 6;
    }

    // the same transaction given as proof of another trade, open or closed, can't confirm this one
    private boolean isProofOfAnotherTrade(Trade trade, String txId) {
        List<Trade> trades = new ArrayList<>(tradeManager.getOpenTrades());
        trades.addAll(closedTradableManager.getClosedTrades());
        for (Trade other : trades) {
            if (other.getId().equals(trade.getId())) continue;
            String otherTxId = other.getCounterCurrencyTxId();
            if (otherTxId != null && otherTxId.trim().equalsIgnoreCase(txId)) return true;
        }
        return false;
    }

    @Nullable
    private static String getSellerAddress(Trade trade) {
        PaymentAccountPayload payload = trade.getSeller().getPaymentAccountPayload();
        if (!(payload instanceof AssetAccountPayload)) return null;
        String address = ((AssetAccountPayload) payload).getAddress();
        return address == null || address.isBlank() ? null : address.trim();
    }

    private static String format(long satoshis, SwapCoin coin) {
        return new BigDecimal(satoshis).movePointLeft(8).stripTrailingZeros().toPlainString() + " " + coin.name();
    }

    private void setStatus(Trade trade, @Nullable String status) {
        UserThread.execute(() -> {
            if (status == null) statuses.remove(trade.getId());
            else if (!status.equals(statuses.get(trade.getId()))) {
                if (!statuses.containsKey(trade.getId())) log.info("Automatic payment check of trade {}: {}", trade.getShortId(), status);
                statuses.put(trade.getId(), status);
            }
        });
    }
}
