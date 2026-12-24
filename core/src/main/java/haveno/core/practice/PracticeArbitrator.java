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

import haveno.core.support.dispute.DisputeResult;
import haveno.proto.grpc.DisputesGrpc;
import haveno.proto.grpc.GetDisputesRequest;
import haveno.proto.grpc.GetTradeRequest;
import haveno.proto.grpc.ResolveDisputeRequest;
import haveno.proto.grpc.SendDisputeChatMessageRequest;
import haveno.proto.grpc.TradeInfo;
import haveno.proto.grpc.TradesGrpc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import protobuf.Dispute;

/**
 * ExchangeZ: the robot arbitrator of practice mode. It settles each dispute a short while after
 * it is opened, from what it knows: whether the robot trader chose to behave badly in that trade
 * (it does, since the practice network runs both), and otherwise who did not do their part. It
 * explains its decision in the dispute chat, and what a real arbitrator would look at.
 */
@Slf4j
public class PracticeArbitrator {

    static final long GREETING_WAIT_MS = TimeUnit.SECONDS.toMillis(5);
    static final long DECISION_WAIT_MS = TimeUnit.SECONDS.toMillis(45);

    private final PracticeHelperApp app;
    private final PracticeRobot robot;
    private final Map<String, Long> firstSeen = new HashMap<>();
    private final Set<String> done = new HashSet<>();

    public PracticeArbitrator(PracticeHelperApp app, PracticeRobot robot) {
        this.app = app;
        this.robot = robot;
    }

    /**
     * One round: greets new disputes and settles those that have waited long enough.
     */
    void step() {
        DisputesGrpc.DisputesBlockingStub disputes = app.withPassword(DisputesGrpc.newBlockingStub(app.getChannel()));
        Map<String, List<Dispute>> byTrade = new LinkedHashMap<>();
        for (Dispute dispute : disputes.getDisputes(GetDisputesRequest.newBuilder().build()).getDisputesList()) {
            if (dispute.getIsClosed()) continue;
            byTrade.computeIfAbsent(dispute.getTradeId(), id -> new ArrayList<>()).add(dispute);
        }
        long now = System.currentTimeMillis();
        for (Map.Entry<String, List<Dispute>> entry : byTrade.entrySet()) {
            String tradeId = entry.getKey();
            long seen = firstSeen.computeIfAbsent(tradeId, id -> now);
            if (now - seen >= GREETING_WAIT_MS && done.add("hello " + tradeId)) {
                chatAll(disputes, entry.getValue(), "Hello, I'm the practice robot arbitrator. I'll look at this trade and decide in about a minute."
                        + " A real arbitrator usually needs longer, and may ask both of you for proof of payment, like a screenshot or a transaction ID.");
            }
            if (now - seen >= DECISION_WAIT_MS && !done.contains("decide " + tradeId)) {
                try {
                    decide(disputes, tradeId, entry.getValue());
                    done.add("decide " + tradeId);
                } catch (RuntimeException e) {
                    log.info("Practice arbitrator could not settle the dispute of trade {} yet: {}", tradeId, e.getMessage());
                }
            }
        }
    }

    private void decide(DisputesGrpc.DisputesBlockingStub disputes, String tradeId, List<Dispute> open) {
        TradeInfo trade = app.withPassword(TradesGrpc.newBlockingStub(app.getChannel())).getTrade(GetTradeRequest.newBuilder().setTradeId(tradeId).build()).getTrade();
        Optional<Boolean> robotBuyer = robot.isBuyer(tradeId);
        RobotMisdeed misdeed = robot.getMisdeed(tradeId).orElse(RobotMisdeed.NONE);
        Decision decision = decideFor(misdeed, robotBuyer.orElse(null), trade.getIsPaymentSent());

        // the trader who broke the rules loses their trade bond to the other, as with a real arbitrator's "gets all"
        long all = trade.getAmount() + trade.getBuyerSecurityDeposit() + trade.getSellerSecurityDeposit();
        ResolveDisputeRequest.Builder request = ResolveDisputeRequest.newBuilder()
                .setTradeId(tradeId)
                .setWinner(decision.buyerWins() ? protobuf.DisputeResult.Winner.BUYER : protobuf.DisputeResult.Winner.SELLER)
                .setReason(protobuf.DisputeResult.Reason.valueOf(decision.reason().name()));
        String message = decision.message() + " The winner gets the trade's BTCZ and both trade bonds: breaking the rules costs a trader their bond.";
        try {
            disputes.resolveDispute(request.setSummaryNotes(message).setCustomPayoutAmount(all).build());
        } catch (RuntimeException e) {
            log.info("Practice arbitrator gives the winner the trade amount, since all of the escrow could not be paid out: {}", e.getMessage());
            message = decision.message() + " The winner gets the trade's BTCZ, and both traders get their trade bonds back.";
            disputes.resolveDispute(request.setSummaryNotes(message).setCustomPayoutAmount(0).build());
        }
        log.info("Practice arbitrator settled the dispute of trade {} for the {}", tradeId, decision.buyerWins() ? "buyer" : "seller");
    }

    record Decision(boolean buyerWins, DisputeResult.Reason reason, String message) {
    }

    /**
     * Who wins a practice dispute and why: the trader who kept to the rules.
     *
     * @param misdeed what the robot chose to do badly in the trade
     * @param robotBuyer whether the robot is the buyer, or null if the robot is not in the trade
     * @param paymentSent whether the buyer marked the payment sent
     */
    static Decision decideFor(RobotMisdeed misdeed, Boolean robotBuyer, boolean paymentSent) {
        if (robotBuyer != null && misdeed != RobotMisdeed.NONE) {
            boolean buyerWins = !robotBuyer;
            return new Decision(buyerWins, misdeed.reason, "Decision: the " + (buyerWins ? "buyer" : "seller") + " (you) wins. "
                    + misdeed.explanation);
        }
        if (paymentSent) {
            return new Decision(true, DisputeResult.Reason.SELLER_NOT_RESPONDING, "Decision: the buyer wins. The buyer paid and marked the payment sent,"
                    + " and the seller did not confirm it in time. In a real trade, the seller confirms as soon as the payment has arrived.");
        }
        return new Decision(false, DisputeResult.Reason.NO_REPLY, "Decision: the seller wins. The buyer did not pay in the trade period."
                + " In a real trade, the buyer pays within the trade period, or asks the seller to cancel the trade.");
    }

    private void chatAll(DisputesGrpc.DisputesBlockingStub disputes, List<Dispute> open, String message) {
        for (Dispute dispute : open) {
            try {
                disputes.sendDisputeChatMessage(SendDisputeChatMessageRequest.newBuilder().setDisputeId(dispute.getId()).setMessage(message).build());
            } catch (RuntimeException e) {
                log.info("Practice arbitrator could not chat in dispute {}: {}", dispute.getId(), e.getMessage());
            }
        }
    }
}
