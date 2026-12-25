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

/**
 * ExchangeZ: the trade steps a trader can be alerted about, each switchable in the app's settings.
 * Only the event's name is ever sent to the alert service, which words the message itself, so no
 * amounts, addresses, payment details or trade IDs leave the app.
 */
public enum TradeAlertEvent {
    OFFER_TAKEN,          // the trader's offer was taken
    PAYMENT_CAN_BE_SENT,  // the buyer: the trade deposits are confirmed, so the payment can be sent
    PAYMENT_SENT,         // the seller: the buyer marked the payment as sent
    TRADE_COMPLETED,      // the payment was received and the trade is complete
    NEW_MESSAGE,          // a new message in a trade chat or dispute chat
    DISPUTE_OPENED,       // a dispute was opened (for an arbitrator: a new dispute to settle)
    DISPUTE_CLOSED,       // a dispute was closed
    PERIOD_HALF,          // half of a trade's time is used
    PERIOD_OVER,          // a trade's time is up
    TEST                  // the "send a test alert" button

    ;

    /**
     * The events the trader switches on or off one by one (all but the test).
     */
    public static TradeAlertEvent[] switchable() {
        return java.util.Arrays.stream(values()).filter(event -> event != TEST).toArray(TradeAlertEvent[]::new);
    }
}
