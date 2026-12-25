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

package haveno.core.practice;

import haveno.proto.grpc.ConfirmPaymentReceivedRequest;
import haveno.proto.grpc.ConfirmPaymentSentRequest;
import haveno.proto.grpc.CreatePaymentAccountRequest;
import haveno.proto.grpc.DisputesGrpc;
import haveno.proto.grpc.GetDisputesRequest;
import haveno.proto.grpc.GetMyOffersRequest;
import haveno.proto.grpc.GetOffersRequest;
import haveno.proto.grpc.GetPaymentAccountFormRequest;
import haveno.proto.grpc.GetPaymentAccountsRequest;
import haveno.proto.grpc.GetTradesRequest;
import haveno.proto.grpc.OfferInfo;
import haveno.proto.grpc.OffersGrpc;
import haveno.proto.grpc.OpenDisputeRequest;
import haveno.proto.grpc.PaymentAccountsGrpc;
import haveno.proto.grpc.PostOfferRequest;
import haveno.proto.grpc.SendChatMessageRequest;
import haveno.proto.grpc.SendDisputeChatMessageRequest;
import haveno.proto.grpc.TakeOfferRequest;
import haveno.proto.grpc.TradeInfo;
import haveno.proto.grpc.TradesGrpc;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import protobuf.PaymentAccount;
import protobuf.PaymentAccountForm;
import protobuf.PaymentAccountFormField;

/**
 * ExchangeZ: a robot trader of practice mode. It keeps buy and sell offers up, takes the
 * trader's offers, and plays its part in each trade through its app's API, the way a person
 * would through the screens: it says hello in the trade chat, "pays" (nothing moves: the
 * payment is pretend) and confirms payments, each after a short wait so the trader can follow
 * along. Depending on the practice setting (RobotBehaviour), it may also behave badly in a trade
 * (RobotMisdeed), so the trader sees what a dispute is like, and it opens a dispute itself when
 * the trader does not do their part in time.
 */
@Slf4j
public class PracticeRobot {

    // what the robot trades: a payment method and currency it has an account for
    record Market(String paymentMethodId, String currencyCode, String accountName) {
    }

    static final String SWAP = "ATOMIC_SWAP";
    static final List<Market> MARKETS = List.of(
            new Market("ZELLE", "USD", "Robot Zelle"),
            new Market(SWAP, "BTC", "Robot Bitcoin swaps"),
            new Market(SWAP, "LTC", "Robot Litecoin swaps"));
    static final BigInteger ATOMIC_UNITS = BigInteger.TEN.pow(8);
    static final BigInteger OFFER_AMOUNT = BigInteger.valueOf(100_000).multiply(ATOMIC_UNITS);
    static final long STEP_WAIT_MS = TimeUnit.SECONDS.toMillis(20); // how long the robot "thinks" before each step
    static final long TAKE_RETRY_MS = TimeUnit.MINUTES.toMillis(1); // how long before taking an offer again after it failed

    private final PracticeHelperApp app;
    private final Supplier<RobotBehaviour> behaviour;
    private final List<Market> markets; // the markets it trades in: swaps behave well and settle themselves, so not when two robots trade for disputes
    private final boolean makesOffers; // false for the second robot when practicing as the arbitrator: it only takes the first one's offers
    // what the robot on the other side of a trade chose to do badly, when two robots trade with each other
    private final BiFunction<PracticeRobot, String, Optional<RobotMisdeed>> otherRobotsMisdeed;
    private final File misdeedsFile;
    private final Random random = new Random();
    private final Map<String, RobotMisdeed> misdeeds = new HashMap<>(); // trade id → what the robot does badly in it
    private final Map<String, Boolean> robotIsBuyer = new HashMap<>(); // trade id → whether the robot buys BTCZ in it
    private final Map<String, String> accountIds = new HashMap<>(); // market key → payment account id
    private final Map<String, Long> firstSeen = new HashMap<>(); // offer or trade step → when the robot first saw it
    private final Set<String> done = new HashSet<>(); // offers taken and trade steps done

    public PracticeRobot(PracticeHelperApp app, Supplier<RobotBehaviour> behaviour, boolean makesOffers, boolean swaps,
                         BiFunction<PracticeRobot, String, Optional<RobotMisdeed>> otherRobotsMisdeed) {
        this.app = app;
        this.markets = swaps ? MARKETS : MARKETS.stream().filter(market -> !SWAP.equals(market.paymentMethodId())).toList();
        this.behaviour = behaviour;
        this.makesOffers = makesOffers;
        this.otherRobotsMisdeed = otherRobotsMisdeed;
        this.misdeedsFile = new File(app.getDir(), "trades.properties");
        loadMisdeeds();
    }

    private static String key(Market market) {
        return market.paymentMethodId() + "/" + market.currencyCode();
    }

    /**
     * Makes the robot's payment accounts, if it has none yet.
     */
    void setUpAccounts() {
        PaymentAccountsGrpc.PaymentAccountsBlockingStub accounts = app.withPassword(PaymentAccountsGrpc.newBlockingStub(app.getChannel()));
        for (PaymentAccount account : accounts.getPaymentAccounts(GetPaymentAccountsRequest.newBuilder().build()).getPaymentAccountsList()) {
            for (Market market : MARKETS) if (market.accountName().equals(account.getAccountName())) accountIds.put(key(market), account.getId());
        }
        for (Market market : MARKETS) {
            if (accountIds.containsKey(key(market))) continue;
            PaymentAccountForm.Builder form = accounts.getPaymentAccountForm(GetPaymentAccountFormRequest.newBuilder()
                    .setPaymentMethodId(market.paymentMethodId()).build()).getPaymentAccountForm().toBuilder();
            for (int i = 0; i < form.getFieldsCount(); i++) {
                PaymentAccountFormField field = form.getFields(i);
                String value = formValue(field.getId().name(), market);
                if (value != null) form.setFields(i, field.toBuilder().setValue(value));
            }
            PaymentAccount account = accounts.createPaymentAccount(CreatePaymentAccountRequest.newBuilder().setPaymentAccountForm(form.build()).build())
                    .getPaymentAccount();
            accountIds.put(key(market), account.getId());
            log.info("Practice robot made its {} account", market.accountName());
        }
    }

    // made-up details for the robot's payment account form
    static String formValue(String fieldId, Market market) {
        if (fieldId.equals("ACCOUNT_NAME")) return market.accountName();
        if (fieldId.equals("TRADE_CURRENCIES")) return market.currencyCode();
        if (fieldId.contains("EMAIL")) return "robot@practice.invalid";
        if (fieldId.contains("HOLDER_NAME")) return "Practice Robot";
        if (fieldId.equals("COUNTRY")) return "US";
        return null;
    }

    /**
     * One round of the robot's work: offers up, the trader's offers taken, trade steps done.
     */
    void step() {
        if (makesOffers) keepOffersUp();
        List<TradeInfo> open = app.withPassword(TradesGrpc.newBlockingStub(app.getChannel()))
                .getTrades(GetTradesRequest.newBuilder().setCategory(GetTradesRequest.Category.OPEN).build()).getTradesList();
        // a robot taking another robot's offers keeps to a couple of trades at a time, so the practice chain's coins last
        if (makesOffers || open.size() < MAX_OPEN_TRADES_TAKEN) takeTradersOffers();
        for (TradeInfo trade : open) playTrade(trade);
        speakInDisputes();
    }

    static final int MAX_OPEN_TRADES_TAKEN = 2;

    // a buy and a sell offer for each market, at the market price
    private void keepOffersUp() {
        OffersGrpc.OffersBlockingStub offers = app.withPassword(OffersGrpc.newBlockingStub(app.getChannel()));
        List<OfferInfo> mine = offers.getMyOffers(GetMyOffersRequest.newBuilder().build()).getOffersList();
        for (Market market : markets) {
            for (String direction : List.of("BUY", "SELL")) {
                boolean hasOffer = mine.stream().anyMatch(offer -> offer.getDirection().equalsIgnoreCase(direction)
                        && offer.getPaymentAccountId().equals(accountIds.get(key(market))));
                if (hasOffer) continue;
                offers.postOffer(PostOfferRequest.newBuilder()
                        .setCurrencyCode(market.currencyCode())
                        .setDirection(direction)
                        .setUseMarketBasedPrice(true)
                        .setMarketPriceMarginPct(0)
                        .setAmount(OFFER_AMOUNT.longValueExact())
                        .setMinAmount(OFFER_AMOUNT.longValueExact()) // one amount, which the offer list shows in full
                        .setSecurityDepositPct(0.15)
                        .setPaymentAccountId(accountIds.get(key(market)))
                        .build());
                log.info("Practice robot posted a {} offer for {}", direction, key(market));
            }
        }
    }

    // the trader's offers in the robot's markets, taken after a short wait
    private void takeTradersOffers() {
        OffersGrpc.OffersBlockingStub offers = app.withPassword(OffersGrpc.newBlockingStub(app.getChannel()));
        for (Market market : markets) {
            for (String direction : List.of("BUY", "SELL")) {
                for (OfferInfo offer : offers.getOffers(GetOffersRequest.newBuilder().setDirection(direction).setCurrencyCode(market.currencyCode()).build())
                        .getOffersList()) {
                    if (offer.getIsMyOffer() || !offer.getPaymentMethodId().equals(market.paymentMethodId()) || done.contains("take " + offer.getId())) continue;
                    if (!waited("take " + offer.getId())) continue;
                    done.add("take " + offer.getId());
                    try {
                        app.withPassword(TradesGrpc.newBlockingStub(app.getChannel())).takeOffer(TakeOfferRequest.newBuilder()
                                .setOfferId(offer.getId())
                                .setPaymentAccountId(accountIds.get(key(market)))
                                .setAmount(offer.getAmount())
                                .setOfferPayloadHash(offer.getOfferPayloadHash())
                                .build());
                        log.info("Practice robot took offer {}", offer.getId());
                    } catch (RuntimeException e) {
                        log.info("Practice robot could not take offer {}: {}", offer.getId(), e.getMessage());
                        // e.g. its coins are set aside for its own offers until more arrive: it tries again after a wait
                        done.remove("take " + offer.getId());
                        firstSeen.put("take " + offer.getId(), System.currentTimeMillis() + TAKE_RETRY_MS - STEP_WAIT_MS);
                    }
                }
            }
        }
    }

    // the robot's part in a trade, each step once and after a short wait, unless it chose to behave badly in it
    private void playTrade(TradeInfo trade) {
        String id = trade.getTradeId();
        boolean buyer = trade.getRole().toLowerCase(Locale.ROOT).contains("buyer");
        TradesGrpc.TradesBlockingStub trades = app.withPassword(TradesGrpc.newBlockingStub(app.getChannel()));

        // an atomic swap moves along by itself (locks, claims), so the robot only says hello
        if (SWAP.equals(trade.getOffer().getPaymentMethodId())) {
            if (trade.getIsDepositsPublished() && once("hello " + id)) {
                chat(trades, id, "Hi! I'm a practice robot. This is an atomic swap: both apps lock and claim the coins by themselves,"
                        + " so just watch the steps. Nothing is real, and the " + trade.getOffer().getCounterCurrencyCode() + " side is simulated.");
            }
            return;
        }
        RobotMisdeed misdeed = chooseMisdeed(id, buyer);
        if (trade.getIsDepositsPublished() && once("hello " + id)) {
            chat(trades, id, "Hi! I'm a practice robot. Nothing in this trade is real, so take your time and look around.");
        }
        boolean pays = misdeed == RobotMisdeed.NONE || misdeed == RobotMisdeed.SENT_WITHOUT_PAYING || misdeed == RobotMisdeed.PAYS_TOO_LITTLE;
        if (buyer && pays && trade.getIsDepositsUnlocked() && trade.getHasValidDepositAmounts() && !trade.getIsPaymentSent()
                && waited("pay " + id) && !done.contains("pay " + id)) {
            trades.confirmPaymentSent(ConfirmPaymentSentRequest.newBuilder().setTradeId(id).build());
            done.add("pay " + id);
            String amount = misdeed == RobotMisdeed.PAYS_TOO_LITTLE ? half(trade.getTradeVolume()) : trade.getTradeVolume();
            chat(trades, id, "I've sent " + amount + " " + trade.getOffer().getCounterCurrencyCode()
                    + ". (Practice: nothing really moved. In a real trade, this is when you check that the payment arrived.)");
            log.info("Practice robot marked payment sent for trade {}", id);
        }
        // a robot seller knows whether another robot really paid it, and does not confirm a payment that is missing or short
        Optional<RobotMisdeed> otherMisdeed = otherRobotsMisdeed.apply(this, id);
        boolean notPaid = otherMisdeed.isPresent() && (otherMisdeed.get() == RobotMisdeed.SENT_WITHOUT_PAYING || otherMisdeed.get() == RobotMisdeed.PAYS_TOO_LITTLE);
        if (!buyer && misdeed == RobotMisdeed.NONE && notPaid && trade.getIsPaymentSent() && !trade.getIsPaymentReceived()
                && "NO_DISPUTE".equals(trade.getDisputeState()) && waited("confirm " + id) && once("short " + id)) {
            chat(trades, id, otherMisdeed.get() == RobotMisdeed.PAYS_TOO_LITTLE
                    ? "Only half of the payment arrived, so I can't confirm it. I'm opening a dispute."
                    : "Nothing has arrived in my account, so I can't confirm the payment. I'm opening a dispute.");
            openDispute(id);
        }
        if (!buyer && misdeed == RobotMisdeed.NONE && !notPaid && trade.getIsPaymentSent() && !trade.getIsPaymentReceived()
                && waited("confirm " + id) && !done.contains("confirm " + id)) {
            trades.confirmPaymentReceived(ConfirmPaymentReceivedRequest.newBuilder().setTradeId(id).build());
            done.add("confirm " + id);
            chat(trades, id, "Got your payment, thanks! Your BTCZ is on its way.");
            log.info("Practice robot confirmed the payment of trade {}", id);
        }

        // a robot that did its part opens a dispute once the trade period is over and the trader has not done theirs
        boolean traderLate = buyer ? trade.getIsPaymentSent() && !trade.getIsPaymentReceived() : trade.getIsDepositsUnlocked() && !trade.getIsPaymentSent();
        if (misdeed == RobotMisdeed.NONE && traderLate && "TRADE_PERIOD_OVER".equals(trade.getPeriodState())
                && "NO_DISPUTE".equals(trade.getDisputeState()) && !trade.getIsPayoutPublished() && once("dispute " + id)) {
            chat(trades, id, buyer ? "The trade period is over and you haven't confirmed my payment, so I'm opening a dispute."
                    : "The trade period is over and I haven't been paid, so I'm opening a dispute.");
            openDispute(id);
        }
    }

    private void openDispute(String tradeId) {
        try {
            app.withPassword(DisputesGrpc.newBlockingStub(app.getChannel())).openDispute(OpenDisputeRequest.newBuilder().setTradeId(tradeId).build());
            log.info("Practice robot opened a dispute for trade {}", tradeId);
        } catch (RuntimeException e) {
            log.info("Practice robot could not open a dispute for trade {}: {}", tradeId, e.getMessage());
        }
    }

    // once per dispute, the robot tells the arbitrator its side, the way traders do: honestly if it kept to the rules
    private void speakInDisputes() {
        DisputesGrpc.DisputesBlockingStub disputes = app.withPassword(DisputesGrpc.newBlockingStub(app.getChannel()));
        for (protobuf.Dispute dispute : disputes.getDisputes(GetDisputesRequest.newBuilder().build()).getDisputesList()) {
            String tradeId = dispute.getTradeId();
            Optional<Boolean> buyer = isBuyer(tradeId);
            if (dispute.getIsClosed() || buyer.isEmpty() || !waited("speak " + tradeId)) continue;
            String statement = disputeStatement(buyer.get(), getMisdeed(tradeId).orElse(RobotMisdeed.NONE),
                    otherRobotsMisdeed.apply(this, tradeId).orElse(RobotMisdeed.NONE));
            if (statement == null || !once("speak " + tradeId)) continue;
            try {
                disputes.sendDisputeChatMessage(SendDisputeChatMessageRequest.newBuilder().setDisputeId(dispute.getId()).setMessage(statement).build());
            } catch (RuntimeException e) {
                log.info("Practice robot could not speak in the dispute of trade {}: {}", tradeId, e.getMessage());
            }
        }
    }

    /**
     * What a robot tells the arbitrator in a dispute, or null if it stays silent (as a trader who
     * stopped answering does).
     */
    @Nullable
    static String disputeStatement(boolean buyer, RobotMisdeed mine, RobotMisdeed theirs) {
        switch (mine) {
            case SENT_WITHOUT_PAYING:
                return "I paid right away, I don't know why they say nothing arrived. I don't have a screenshot right now.";
            case PAYS_TOO_LITTLE:
                return "I sent the payment. I think that was the right amount.";
            case NEVER_PAYS:
            case NEVER_CONFIRMS:
            case STOPS_ANSWERING:
                return null;
            default:
                break;
        }
        if (buyer) {
            if (theirs == RobotMisdeed.NEVER_CONFIRMS || theirs == RobotMisdeed.STOPS_ANSWERING) {
                return "I paid the full amount when the trade started, and marked it sent."
                        + " Here is my payment confirmation: ZL-" + Math.abs(buyerProofNumber()) + ". The seller never confirmed it.";
            }
            return "I paid the full amount and marked it sent. Here is my payment confirmation: ZL-" + Math.abs(buyerProofNumber()) + ".";
        }
        if (theirs == RobotMisdeed.PAYS_TOO_LITTLE) {
            return "Only half of the trade's amount arrived in my account, so I did not confirm the payment."
                    + " (Practice: a real trader would attach a screenshot of their account showing the payment.)";
        }
        if (theirs == RobotMisdeed.SENT_WITHOUT_PAYING || theirs == RobotMisdeed.NEVER_PAYS) {
            return "No payment arrived. I checked my account for the whole trade period and there is nothing from the buyer."
                    + " (Practice: a real trader would attach a screenshot of their account.)";
        }
        return "I'm still waiting for the other trader. I'm here if you need anything from me.";
    }

    // a made-up payment confirmation number for a robot's proof
    private static long buyerProofNumber() {
        return new Random().nextInt(900000) + 100000;
    }

    // decided once per trade, when the robot first sees it, and kept so the robot arbitrator knows it too
    private synchronized RobotMisdeed chooseMisdeed(String tradeId, boolean buyer) {
        RobotMisdeed known = misdeeds.get(tradeId);
        if (known != null) return known;
        RobotMisdeed misdeed = RobotMisdeed.NONE;
        // when two robots trade, only one of them behaves badly in a trade, so the arbitrator has a clear case
        boolean otherMisbehaves = otherRobotsMisdeed.apply(this, tradeId).map(other -> other != RobotMisdeed.NONE).orElse(false);
        if (!otherMisbehaves && behaviour.get().goesBadly(random.nextInt(1000))) {
            List<RobotMisdeed> choices = RobotMisdeed.forRole(buyer);
            misdeed = choices.get(random.nextInt(choices.size()));
        }
        misdeeds.put(tradeId, misdeed);
        robotIsBuyer.put(tradeId, buyer);
        saveMisdeeds();
        if (misdeed != RobotMisdeed.NONE) log.info("Practice robot will behave badly in trade {}: {}", tradeId, misdeed);
        return misdeed;
    }

    static String half(String amount) {
        try {
            BigDecimal value = new BigDecimal(amount.replace(",", ""));
            return value.divide(BigDecimal.valueOf(2), Math.max(2, value.scale()), RoundingMode.DOWN).toPlainString();
        } catch (NumberFormatException e) {
            return "half of " + amount;
        }
    }

    /**
     * What the robot chose to do badly in a trade, if it is in that trade.
     */
    public synchronized Optional<RobotMisdeed> getMisdeed(String tradeId) {
        return Optional.ofNullable(misdeeds.get(tradeId));
    }

    /**
     * Whether the robot is the buyer in a trade, if it is in that trade.
     */
    public synchronized Optional<Boolean> isBuyer(String tradeId) {
        return Optional.ofNullable(robotIsBuyer.get(tradeId));
    }

    private void loadMisdeeds() {
        Properties saved = new Properties();
        try (InputStream in = Files.newInputStream(misdeedsFile.toPath())) {
            saved.load(in);
        } catch (IOException e) {
            return;
        }
        for (String tradeId : saved.stringPropertyNames()) {
            String[] parts = saved.getProperty(tradeId).split(",");
            if (parts.length != 2) continue;
            try {
                misdeeds.put(tradeId, RobotMisdeed.valueOf(parts[0]));
                robotIsBuyer.put(tradeId, "buyer".equals(parts[1]));
            } catch (IllegalArgumentException e) {
                log.info("Practice robot skips a saved trade it does not understand: {}", tradeId);
            }
        }
    }

    private void saveMisdeeds() {
        Properties saved = new Properties();
        for (Map.Entry<String, RobotMisdeed> entry : misdeeds.entrySet()) {
            saved.setProperty(entry.getKey(), entry.getValue().name() + "," + (robotIsBuyer.get(entry.getKey()) ? "buyer" : "seller"));
        }
        try (OutputStream out = Files.newOutputStream(misdeedsFile.toPath())) {
            saved.store(out, "what the practice robot chose to do in each trade");
        } catch (IOException e) {
            log.warn("Practice robot could not save its trades: {}", e.getMessage());
        }
    }

    private void chat(TradesGrpc.TradesBlockingStub trades, String tradeId, String message) {
        try {
            trades.sendChatMessage(SendChatMessageRequest.newBuilder().setTradeId(tradeId).setMessage(message).build());
        } catch (RuntimeException e) {
            log.info("Practice robot could not chat in trade {}: {}", tradeId, e.getMessage());
        }
    }

    // true once the robot has seen this step for its wait time
    private boolean waited(String step) {
        long now = System.currentTimeMillis();
        return now - firstSeen.computeIfAbsent(step, s -> now) >= STEP_WAIT_MS;
    }

    // true the first time only
    private boolean once(String step) {
        return done.add(step);
    }
}
