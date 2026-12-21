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
import haveno.proto.grpc.CreateCryptoCurrencyPaymentAccountRequest;
import haveno.proto.grpc.CreatePaymentAccountRequest;
import haveno.proto.grpc.GetMyOffersRequest;
import haveno.proto.grpc.GetOffersRequest;
import haveno.proto.grpc.GetPaymentAccountFormRequest;
import haveno.proto.grpc.GetPaymentAccountsRequest;
import haveno.proto.grpc.GetTradesRequest;
import haveno.proto.grpc.OfferInfo;
import haveno.proto.grpc.OffersGrpc;
import haveno.proto.grpc.PaymentAccountsGrpc;
import haveno.proto.grpc.PostOfferRequest;
import haveno.proto.grpc.SendChatMessageRequest;
import haveno.proto.grpc.TakeOfferRequest;
import haveno.proto.grpc.TradeInfo;
import haveno.proto.grpc.TradesGrpc;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import protobuf.PaymentAccount;
import protobuf.PaymentAccountForm;
import protobuf.PaymentAccountFormField;

/**
 * ExchangeZ: a robot trader of practice mode. It keeps buy and sell offers up, takes the
 * trader's offers, and plays its part in each trade through its app's API, the way a person
 * would through the screens: it says hello in the trade chat, "pays" (nothing moves: the
 * payment is pretend) and confirms payments, each after a short wait so the trader can follow
 * along.
 */
@Slf4j
public class PracticeRobot {

    // what the robot trades: a payment method and currency it has an account for
    record Market(String paymentMethodId, String currencyCode, String accountName) {
    }

    static final List<Market> MARKETS = List.of(
            new Market("ZELLE", "USD", "Robot Zelle"),
            new Market("BLOCK_CHAINS", "ETH", "Robot Ethereum"));
    static final BigInteger ATOMIC_UNITS = BigInteger.TEN.pow(8);
    static final BigInteger OFFER_AMOUNT = BigInteger.valueOf(100_000).multiply(ATOMIC_UNITS);
    static final long STEP_WAIT_MS = TimeUnit.SECONDS.toMillis(20); // how long the robot "thinks" before each step
    // a made-up Ethereum address in the right format: practice payments in ETH are pretend
    static final String PRACTICE_ETH_ADDRESS = "0x2e1b5dd1c9a3f7c2e85c5a0b1e6d4c3f2a1b0c9d";

    private final PracticeHelperApp app;
    private final Map<String, String> accountIds = new HashMap<>(); // market key → payment account id
    private final Map<String, Long> firstSeen = new HashMap<>(); // offer or trade step → when the robot first saw it
    private final Set<String> done = new HashSet<>(); // offers taken and trade steps done

    public PracticeRobot(PracticeHelperApp app) {
        this.app = app;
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
            PaymentAccount account;
            if ("BLOCK_CHAINS".equals(market.paymentMethodId())) {
                account = accounts.createCryptoCurrencyPaymentAccount(CreateCryptoCurrencyPaymentAccountRequest.newBuilder()
                        .setAccountName(market.accountName()).setCurrencyCode(market.currencyCode()).setAddress(PRACTICE_ETH_ADDRESS).build())
                        .getPaymentAccount();
            } else {
                PaymentAccountForm.Builder form = accounts.getPaymentAccountForm(GetPaymentAccountFormRequest.newBuilder()
                        .setPaymentMethodId(market.paymentMethodId()).build()).getPaymentAccountForm().toBuilder();
                for (int i = 0; i < form.getFieldsCount(); i++) {
                    PaymentAccountFormField field = form.getFields(i);
                    String value = formValue(field.getId().name(), market);
                    if (value != null) form.setFields(i, field.toBuilder().setValue(value));
                }
                account = accounts.createPaymentAccount(CreatePaymentAccountRequest.newBuilder().setPaymentAccountForm(form.build()).build())
                        .getPaymentAccount();
            }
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
        keepOffersUp();
        takeTradersOffers();
        for (TradeInfo trade : app.withPassword(TradesGrpc.newBlockingStub(app.getChannel()))
                .getTrades(GetTradesRequest.newBuilder().setCategory(GetTradesRequest.Category.OPEN).build()).getTradesList()) {
            playTrade(trade);
        }
    }

    // a buy and a sell offer for each market, at the market price
    private void keepOffersUp() {
        OffersGrpc.OffersBlockingStub offers = app.withPassword(OffersGrpc.newBlockingStub(app.getChannel()));
        List<OfferInfo> mine = offers.getMyOffers(GetMyOffersRequest.newBuilder().build()).getOffersList();
        for (Market market : MARKETS) {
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
        for (Market market : MARKETS) {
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
                    }
                }
            }
        }
    }

    // the robot's part in a trade, each step once and after a short wait
    private void playTrade(TradeInfo trade) {
        String id = trade.getTradeId();
        boolean buyer = trade.getRole().toLowerCase(Locale.ROOT).contains("buyer");
        TradesGrpc.TradesBlockingStub trades = app.withPassword(TradesGrpc.newBlockingStub(app.getChannel()));
        if (trade.getIsDepositsPublished() && once("hello " + id)) {
            chat(trades, id, "Hi! I'm a practice robot. Nothing in this trade is real, so take your time and look around.");
        }
        if (buyer && trade.getIsDepositsUnlocked() && trade.getHasValidDepositAmounts() && !trade.getIsPaymentSent()
                && waited("pay " + id) && !done.contains("pay " + id)) {
            trades.confirmPaymentSent(ConfirmPaymentSentRequest.newBuilder().setTradeId(id).build());
            done.add("pay " + id);
            chat(trades, id, "I've sent " + trade.getTradeVolume() + " " + trade.getOffer().getCounterCurrencyCode()
                    + ". (Practice: nothing really moved. In a real trade, this is when you check that the payment arrived.)");
            log.info("Practice robot marked payment sent for trade {}", id);
        }
        if (!buyer && trade.getIsPaymentSent() && !trade.getIsPaymentReceived() && waited("confirm " + id) && !done.contains("confirm " + id)) {
            trades.confirmPaymentReceived(ConfirmPaymentReceivedRequest.newBuilder().setTradeId(id).build());
            done.add("confirm " + id);
            chat(trades, id, "Got your payment, thanks! Your BTCZ is on its way.");
            log.info("Practice robot confirmed the payment of trade {}", id);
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
