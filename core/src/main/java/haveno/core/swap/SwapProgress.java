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

package haveno.core.swap;

import java.util.List;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * Where an atomic swap stands, for the trade screen: the buyer of BTCZ locks the swap coin, the
 * seller locks BTCZ, the buyer claims the BTCZ (revealing the secret), the seller claims the swap
 * coin, and then the trade bonds are paid back.
 */
@Value
public class SwapProgress {

    public enum Move {
        BUYER_LOCK, SELLER_LOCK, BUYER_CLAIM, SELLER_CLAIM, BONDS_RETURNED
    }

    public enum Status {
        WAITING, // an earlier move comes first
        IN_PROGRESS, // this move is next, or sent and not yet confirmed
        DONE,
        REFUNDED // a lock its owner took back, so the swap did not happen
    }

    @Value
    public static class Step {
        Move move;
        Status status;
        String coin; // the coin this move sends
        long amount; // in the coin's smallest units, 0 if not known yet
        @Nullable
        String txid; // when this trader knows it
        @Nullable
        Long blocksLeft; // a lock not yet claimed: blocks until its owner can take it back
        long blockSeconds; // the coin's average block time
        @Nullable
        Long feePaid; // the network fee this trader paid for the move, in the coin's smallest units
        boolean mine; // this trader makes the move
    }

    List<Step> steps;
    boolean buyer; // this trader buys BTCZ (and locks the swap coin)
    String swapCoin; // BTC or LTC
    @Nullable
    String waitReason; // what the swap last waited for, in plain words, if anything

    public Step getStep(Move move) {
        return steps.stream().filter(step -> step.getMove() == move).findFirst().orElseThrow();
    }

    /**
     * Whether a lock was taken back, so the swap did not happen.
     */
    public boolean isRefunded() {
        return steps.stream().anyMatch(step -> step.getStatus() == Status.REFUNDED);
    }
}
