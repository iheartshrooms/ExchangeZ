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
package haveno.core.notifications.tradealerts;

import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.dispute.arbitration.ArbitrationManager;
import haveno.core.support.messages.ChatMessage;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.user.Preferences;
import haveno.network.Socks5ProxyProvider;
import haveno.network.http.HttpClientImpl;
import haveno.network.http.HttpException;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: trade alerts. Every few seconds it looks at the open trades and their disputes, and
 * when one reaches a step the trader wants to hear about (TradeAlertEvent) while they are away
 * from the app, it alerts them: with a notification on this computer (through the desktop
 * handler) and, if they have an alert code, with a Telegram or Discord message sent by the alert
 * service on the project website.
 *
 * The alert service is reached through Tor, so it never sees the trader's IP address, and it is
 * told only the code and the event's name. Steps a trade reached before the app started are not
 * alerted again. If the alert service can't be reached, the alert is missed and the trade is not
 * affected.
 */
@Slf4j
@Singleton
public class TradeAlertService {

    private static final long CHECK_SECONDS = 5;
    private static final long MESSAGE_ALERT_GAP_MS = TimeUnit.MINUTES.toMillis(1); // one alert for a burst of chat messages

    private final TradeManager tradeManager;
    private final ArbitrationManager arbitrationManager;
    private final Socks5ProxyProvider socks5ProxyProvider;
    private final Config config;
    private final TradeAlertSettings settings;
    private final ExecutorService sender = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "TradeAlertService");
        thread.setDaemon(true);
        return thread;
    });

    // what each trade had reached when last looked at, and how many messages its chats had from others
    private final Map<String, Set<TradeAlertEvent>> reached = new HashMap<>();
    private final Map<String, Integer> incomingMessages = new HashMap<>();
    private final Map<String, Long> lastMessageAlert = new HashMap<>();
    private boolean started;
    @Nullable
    private BiConsumer<TradeAlertEvent, String> desktopHandler; // shows a notification on this computer: the event and the trade's short ID
    private BooleanSupplier userAway = () -> true; // the desktop app tells whether the trader is away from its window

    @Inject
    public TradeAlertService(TradeManager tradeManager, ArbitrationManager arbitrationManager, Socks5ProxyProvider socks5ProxyProvider,
                             Config config, Preferences preferences) {
        this.tradeManager = tradeManager;
        this.arbitrationManager = arbitrationManager;
        this.socks5ProxyProvider = socks5ProxyProvider;
        this.config = config;
        this.settings = new TradeAlertSettings(preferences);
    }

    public TradeAlertSettings getSettings() {
        return settings;
    }

    public void setDesktopHandler(@Nullable BiConsumer<TradeAlertEvent, String> desktopHandler) {
        this.desktopHandler = desktopHandler;
    }

    public void setUserAway(BooleanSupplier userAway) {
        this.userAway = userAway;
    }

    /**
     * Starts looking at the trades, once the trades and disputes are loaded. What they already
     * reached is noted without alerting.
     */
    public void onAllServicesInitialized() {
        if (tradeManager.tradesInitializedProperty().get()) start();
        else tradeManager.tradesInitializedProperty().addListener((observable, oldValue, initialized) -> {
            if (initialized) start();
        });
    }

    // only once the saved trades are loaded, so none of them counts as new
    private void start() {
        UserThread.execute(() -> {
            if (started) return;
            started = true;
            check(false);
            UserThread.runPeriodically(() -> check(true), CHECK_SECONDS);
        });
    }

    // on the user thread
    private void check(boolean alert) {
        List<Trade> trades;
        try {
            trades = new ArrayList<>(tradeManager.getObservableList());
        } catch (RuntimeException e) {
            return; // the list changed while copied; next time
        }
        long now = System.currentTimeMillis();
        for (Trade trade : trades) {
            String id = trade.getId();
            Set<TradeAlertEvent> previous = reached.get(id);
            Set<TradeAlertEvent> current = reachedSteps(trade, now);
            reached.put(id, current);
            int messages = countIncomingMessages(trade);
            Integer previousMessages = incomingMessages.put(id, messages);
            boolean known = previous != null;
            if (!alert) continue;
            // a trade first seen now (just taken or started) alerts what it has reached; a known one only what is new
            for (TradeAlertEvent event : current) {
                if (known && previous.contains(event)) continue;
                if (!stillCurrent(event, trade)) continue;
                alert(event, trade.getShortId());
            }
            if (known && previousMessages != null && messages > previousMessages && now - lastMessageAlert.getOrDefault(id, 0L) > MESSAGE_ALERT_GAP_MS) {
                lastMessageAlert.put(id, now);
                alert(TradeAlertEvent.NEW_MESSAGE, trade.getShortId());
            }
        }
    }

    /**
     * The steps a trade has reached that the trader may be alerted about.
     */
    Set<TradeAlertEvent> reachedSteps(Trade trade, long now) {
        Set<TradeAlertEvent> steps = EnumSet.noneOf(TradeAlertEvent.class);
        Optional<Dispute> dispute = findDispute(trade);
        if (trade.isArbitrator()) {
            // an arbitrator hears of disputes only: a new one to settle (two traders' copies count once)
            if (dispute.isPresent()) steps.add(TradeAlertEvent.DISPUTE_OPENED);
            return steps;
        }
        if (trade.isMaker()) steps.add(TradeAlertEvent.OFFER_TAKEN);
        Trade.Phase phase = trade.getPhase();
        boolean payoutPublished = trade.isPayoutPublished();
        if (trade.isBuyer() && trade.isDepositsPublished() && !trade.isCancelSigned()
                && (phase.ordinal() >= Trade.Phase.DEPOSITS_FINALIZED.ordinal() || trade.isRecommendedWaitOver()))
            steps.add(TradeAlertEvent.PAYMENT_CAN_BE_SENT);
        if (trade.isSeller() && phase.ordinal() >= Trade.Phase.PAYMENT_SENT.ordinal()) steps.add(TradeAlertEvent.PAYMENT_SENT);
        Trade.DisputeState disputeState = trade.getDisputeState();
        // a trade settled in a dispute is told as the dispute closing, not twice
        if (payoutPublished && !trade.isCanceled() && disputeState != Trade.DisputeState.DISPUTE_CLOSED) steps.add(TradeAlertEvent.TRADE_COMPLETED);
        if (dispute.isPresent() && !dispute.get().isOpener() && disputeState != Trade.DisputeState.NO_DISPUTE) steps.add(TradeAlertEvent.DISPUTE_OPENED);
        if (disputeState == Trade.DisputeState.DISPUTE_CLOSED) steps.add(TradeAlertEvent.DISPUTE_CLOSED);
        boolean running = trade.isDepositsPublished() && !payoutPublished && phase.ordinal() < Trade.Phase.PAYMENT_RECEIVED.ordinal();
        if (running && trade.getHalfTradePeriodDate() != null && now >= trade.getHalfTradePeriodDate().getTime()) steps.add(TradeAlertEvent.PERIOD_HALF);
        if (running && trade.getMaxTradePeriodDate() != null && now >= trade.getMaxTradePeriodDate().getTime()) steps.add(TradeAlertEvent.PERIOD_OVER);
        return steps;
    }

    // a step reached long after the moment it matters (e.g. the buyer already paid) is not worth an alert
    private static boolean stillCurrent(TradeAlertEvent event, Trade trade) {
        switch (event) {
            case PAYMENT_CAN_BE_SENT:
                return trade.getPhase().ordinal() < Trade.Phase.PAYMENT_SENT.ordinal();
            case PAYMENT_SENT:
                return !trade.isPayoutPublished();
            case PERIOD_HALF:
                return !trade.getPhase().equals(Trade.Phase.PAYMENT_RECEIVED) && System.currentTimeMillis() < trade.getMaxTradePeriodDate().getTime();
            default:
                return true;
        }
    }

    private Optional<Dispute> findDispute(Trade trade) {
        try {
            return arbitrationManager.findDispute(trade.getId());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    // chat messages from the other side: the trade partner, or the arbitrator; for an arbitrator, the traders
    private int countIncomingMessages(Trade trade) {
        int count = 0;
        if (!trade.isArbitrator()) {
            synchronized (trade.getChatMessages()) {
                for (ChatMessage message : trade.getChatMessages()) {
                    if (!message.isSystemMessage() && message.isSenderIsTrader() == trade.isMaker()) count++;
                }
            }
        }
        try {
            for (Dispute dispute : new ArrayList<>(arbitrationManager.getDisputesAsObservableList())) {
                if (!dispute.getTradeId().equals(trade.getId())) continue;
                boolean agent = arbitrationManager.isAgent(dispute);
                for (ChatMessage message : new ArrayList<>(dispute.getChatMessages())) {
                    if (!message.isSystemMessage() && message.isSenderIsTrader() == agent) count++;
                }
            }
        } catch (RuntimeException e) {
            log.debug("Could not count dispute messages: {}", e.getMessage());
        }
        return count;
    }

    private void alert(TradeAlertEvent event, String shortTradeId) {
        if (!settings.isEnabled() || !settings.isOn(event) || !userAway.getAsBoolean()) return;
        log.info("Trade alert {} for trade {}", event, shortTradeId);
        if (settings.isDesktop() && desktopHandler != null) desktopHandler.accept(event, shortTradeId);
        String code = settings.getCode();
        if (TradeAlertSettings.isValidCode(code)) send(code, event);
    }

    /**
     * Sends a test alert to the code (on Telegram or Discord), and shows one on this computer if
     * alerts on it are on. Completes with null when the alert service took it, else with what went
     * wrong, in plain words.
     */
    public CompletableFuture<String> sendTest(@Nullable String code) {
        if (settings.isDesktop() && desktopHandler != null) desktopHandler.accept(TradeAlertEvent.TEST, "");
        if (!TradeAlertSettings.isValidCode(code)) return CompletableFuture.completedFuture(null);
        return send(code, TradeAlertEvent.TEST);
    }

    private CompletableFuture<String> send(String code, TradeAlertEvent event) {
        CompletableFuture<String> result = new CompletableFuture<>();
        boolean localService = isLocalService(config.tradeAlertServiceUrl);
        if (config.practice && !localService) {
            // practice trades are pretend: no message that looks like a real trade's, and practice runs without Tor
            result.complete("practice");
            return result;
        }
        sender.execute(() -> {
            // never without Tor (unless the service is on this computer, for testing): the service must not see the
            // trader's address together with their code
            if (!localService && socks5ProxyProvider.getSocks5Proxy() == null) {
                log.info("Not sending the {} alert: Tor is not ready", event);
                result.complete("unreachable");
                return;
            }
            HttpClientImpl client = new HttpClientImpl(socks5ProxyProvider);
            client.setBaseUrl(config.tradeAlertServiceUrl + "alert.php");
            JsonObject body = new JsonObject();
            body.addProperty("code", code.trim());
            body.addProperty("event", event.name());
            try {
                client.post(body.toString(), "Content-Type", "application/json");
                result.complete(null);
            } catch (Exception e) {
                HttpException refused = findHttpException(e);
                if (refused != null) {
                    log.info("The alert service refused the {} alert: HTTP {}", event, refused.getResponseCode());
                    result.complete(describe(refused.getResponseCode()));
                } else {
                    log.info("Could not reach the alert service for the {} alert: {}", event, e.getMessage());
                    result.complete("unreachable");
                }
            } finally {
                client.shutDown();
            }
        });
        return result;
    }

    // an alert service on this computer, as used for testing
    static boolean isLocalService(String url) {
        try {
            String host = URI.create(url).getHost();
            return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // the client wraps the service's answer in other exceptions
    @Nullable
    private static HttpException findHttpException(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpException) return (HttpException) cause;
        }
        return null;
    }

    private static String describe(int responseCode) {
        switch (responseCode) {
            case 404:
                return "unknownCode";
            case 429:
                return "tooMany";
            case 502:
                return "notDelivered";
            default:
                return "unreachable";
        }
    }
}
