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
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.SwapPayoutMessage;
import haveno.core.trade.protocol.TradePeer;
import haveno.network.p2p.mailbox.MailboxMessage;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ atomic swaps: the seller sends the buyer the deposits' payouts it signed. The swap
 * steps send it again until the buyer acknowledges it (SwapTradeService), so a failure only logs.
 */
@Slf4j
public class SendSwapPayoutMessageToBuyer extends SendMailboxMessageTask {
    private SwapPayoutMessage message;

    public SendSwapPayoutMessageToBuyer(TaskRunner<Trade> taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected TradePeer getReceiver() {
        return trade.getBuyer();
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();
            if (processModel.isSwapPayoutMessageAcked() || processModel.getSwapPayoutOffer() == null) {
                if (!isCompleted()) complete();
                return;
            }
            super.run();
        } catch (Throwable t) {
            failed(t);
        }
    }

    @Override
    protected MailboxMessage getMailboxMessage(String tradeId) {
        if (message == null) {
            String deterministicId = HavenoUtils.getDeterministicId(trade, SwapPayoutMessage.class, getReceiverNodeAddress());
            message = new SwapPayoutMessage(trade.getOffer().getId(), processModel.getMyNodeAddress(), deterministicId, processModel.getSwapPayoutOffer());
        }
        return message;
    }

    @Override
    protected void setStateSent() {
        log.info("Sent the deposits' payouts of {} {} to the buyer", trade.getClass().getSimpleName(), trade.getShortId());
    }

    @Override
    protected void setStateArrived() {
    }

    @Override
    protected void setStateStoredInMailbox() {
    }

    @Override
    protected void setStateFault() {
    }

    @Override
    protected void onFault(String errorMessage, MailboxMessage message) {
        if (isCompleted()) return;
        log.warn("Could not send the deposits' payouts of {} {} to the buyer: {}", trade.getClass().getSimpleName(), trade.getShortId(), errorMessage);
        complete();
    }
}
