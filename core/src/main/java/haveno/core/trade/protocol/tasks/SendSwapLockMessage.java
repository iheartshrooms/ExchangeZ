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
import haveno.core.trade.messages.SwapLockMessage;
import haveno.network.p2p.mailbox.MailboxMessage;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ atomic swaps: sends this trader's swap lock to another party. The swap steps send it
 * again until that party acknowledges it (SwapTradeService), so a failure here only logs.
 */
@Slf4j
public abstract class SendSwapLockMessage extends SendMailboxMessageTask {
    private SwapLockMessage message;

    public SendSwapLockMessage(TaskRunner<Trade> taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();
            if (getReceiver().isSwapLockMessageAcked() || trade.getSelf().getSwapLock() == null || !trade.getSelf().getSwapLock().isSent()) {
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
            // the same id each time, so a message sent again replaces the earlier one in the mailbox
            String deterministicId = HavenoUtils.getDeterministicId(trade, SwapLockMessage.class, getReceiverNodeAddress());
            message = new SwapLockMessage(trade.getOffer().getId(), processModel.getMyNodeAddress(), deterministicId, trade.getSelf().getSwapLock());
        }
        return message;
    }

    @Override
    protected void setStateSent() {
        log.info("Sent swap lock of {} {} to {}", trade.getClass().getSimpleName(), trade.getShortId(), getReceiverNodeAddress());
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

    // carry on to the next receiver; the swap steps send it again
    @Override
    protected void onFault(String errorMessage, MailboxMessage message) {
        if (isCompleted()) return;
        log.warn("Could not send swap lock of {} {} to {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), getReceiverNodeAddress(), errorMessage);
        complete();
    }
}
