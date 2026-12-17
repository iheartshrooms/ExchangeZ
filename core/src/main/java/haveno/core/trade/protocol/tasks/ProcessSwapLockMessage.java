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
import haveno.core.trade.Trade;
import haveno.core.trade.messages.SwapLockMessage;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.util.Validator;
import lombok.extern.slf4j.Slf4j;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * ExchangeZ atomic swaps: keeps the other trader's swap lock, checked for its role. Whether the
 * coins are really locked is checked on the chain before relying on it (SwapTradeService).
 */
@Slf4j
public class ProcessSwapLockMessage extends TradeTask {

    public ProcessSwapLockMessage(TaskRunner<Trade> taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();
            SwapLockMessage message = (SwapLockMessage) processModel.getTradeMessage();
            checkNotNull(message);
            Validator.checkTradeId(processModel.getOfferId(), message);
            TradePeer sender = trade.getTradePeer(processModel.getTempTradePeerNodeAddress());
            if (sender == null || sender == trade.getArbitrator()) throw new IllegalArgumentException("Swap lock not from the buyer or seller");
            processModel.getSwapTradeService().applyPeerLock(trade, sender, message.getSwapLock());
            processModel.getTradeManager().requestPersistence();
            complete();
        } catch (Throwable t) {
            failed(t);
        }
    }
}
