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
import java.util.List;

/**
 * ExchangeZ: what a badly behaving practice robot does in a trade: the problems traders really
 * meet. Each comes with what the robot arbitrator says about it.
 */
public enum RobotMisdeed {
    NONE(true, true, DisputeResult.Reason.OTHER, ""),
    NEVER_PAYS(true, false, DisputeResult.Reason.NO_REPLY,
            "The buyer never paid and never marked the payment sent."),
    SENT_WITHOUT_PAYING(true, false, DisputeResult.Reason.SCAM,
            "The buyer marked the payment sent but never paid. In a real trade, the seller checks their bank account or wallet before confirming, and opens a dispute if nothing arrived."),
    PAYS_TOO_LITTLE(true, false, DisputeResult.Reason.PROTOCOL_VIOLATION,
            "The buyer paid less than the trade's amount. In a real trade, the seller never confirms a payment that is short, and opens a dispute instead."),
    NEVER_CONFIRMS(false, true, DisputeResult.Reason.SELLER_NOT_RESPONDING,
            "The seller got the payment but never confirmed it."),
    STOPS_ANSWERING(true, true, DisputeResult.Reason.NO_REPLY,
            "The robot stopped answering in the middle of the trade.");

    final boolean asBuyer;
    final boolean asSeller;
    final DisputeResult.Reason reason;
    final String explanation;

    RobotMisdeed(boolean asBuyer, boolean asSeller, DisputeResult.Reason reason, String explanation) {
        this.asBuyer = asBuyer;
        this.asSeller = asSeller;
        this.reason = reason;
        this.explanation = explanation;
    }

    /**
     * The misdeeds a robot can commit in the given role.
     */
    static List<RobotMisdeed> forRole(boolean buyer) {
        return List.of(values()).stream().filter(misdeed -> misdeed != NONE && (buyer ? misdeed.asBuyer : misdeed.asSeller)).toList();
    }
}
