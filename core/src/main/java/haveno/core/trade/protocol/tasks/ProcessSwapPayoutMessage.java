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
import haveno.core.trade.messages.SwapPayoutMessage;
import haveno.core.util.Validator;
import lombok.extern.slf4j.Slf4j;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * ExchangeZ atomic swaps: the buyer keeps the deposits' payouts the seller signed. They are
 * checked against the trade, signed and broadcast once the buyer's own claim confirms (SwapTradeService).
 */
@Slf4j
public class ProcessSwapPayoutMessage extends TradeTask {

    public ProcessSwapPayoutMessage(TaskRunner<Trade> taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();
            SwapPayoutMessage message = (SwapPayoutMessage) processModel.getTradeMessage();
            checkNotNull(message);
            Validator.checkTradeId(processModel.getOfferId(), message);
            if (!trade.isBuyer()) throw new IllegalArgumentException("Only the buyer takes the deposits' payouts");
            if (trade.getTradePeer(processModel.getTempTradePeerNodeAddress()) != trade.getSeller()) throw new IllegalArgumentException("The deposits' payouts are not from the seller");
            processModel.getSwapTradeService().applyPayoutOffer(trade, message.getPayoutOffer());
            processModel.getTradeManager().requestPersistence();
            complete();
        } catch (Throwable t) {
            failed(t);
        }
    }
}
