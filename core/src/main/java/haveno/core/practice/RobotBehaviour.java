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

/**
 * ExchangeZ: how practice mode's robot traders behave, chosen on the practice banner.
 */
public enum RobotBehaviour {
    PERFECT(0),
    SOMETIMES_BAD(4), // about one trade in four
    ALWAYS_BAD(1);

    private final int oneTradeIn; // 0: never

    RobotBehaviour(int oneTradeIn) {
        this.oneTradeIn = oneTradeIn;
    }

    /**
     * Whether a trade goes badly, given a random number from 0 up.
     */
    boolean goesBadly(int random) {
        return oneTradeIn > 0 && random % oneTradeIn == 0;
    }
}
