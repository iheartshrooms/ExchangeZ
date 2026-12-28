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

package haveno.core.btcz;

import haveno.core.btcz.model.BtczChainInfo;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.OptionalLong;

/**
 * ExchangeZ: how far a node's sync is and roughly how long is left, from how fast it has been
 * going over the last half hour.
 *
 * The progress is the node's own estimate (verificationprogress, which weighs blocks by their
 * transactions, so the busy recent years count for more than the early ones), or blocks out of
 * headers when the node gives none. The time left is shown only after a few minutes of steady
 * progress, and starts over if the progress goes back (the node restarted or rebuilt its chain).
 */
public class SyncEstimate {

    static final long WINDOW_MS = 30 * 60_000L;   // how far back the speed is measured
    static final long MIN_SPAN_MS = 5 * 60_000L;  // how long it watches before guessing

    private final Deque<long[]> samples = new ArrayDeque<>(); // {time, progress in millionths}

    /**
     * The progress from 0 to 1 that this chain info shows.
     */
    public static double progressOf(BtczChainInfo info) {
        if (info.getVerificationProgress() > 0) return Math.min(1, info.getVerificationProgress());
        return info.getHeaders() > 0 ? Math.min(1, (double) info.getBlocks() / info.getHeaders()) : 0;
    }

    /**
     * Notes the progress at a moment.
     */
    public synchronized void add(long nowMs, double progress) {
        long millionths = Math.round(progress * 1_000_000);
        if (!samples.isEmpty() && millionths < samples.peekLast()[1]) samples.clear(); // went back: start over
        samples.addLast(new long[] {nowMs, millionths});
        while (samples.size() > 2 && nowMs - samples.peekFirst()[0] > WINDOW_MS) samples.removeFirst();
    }

    /**
     * Roughly how many milliseconds are left, if it has watched long enough to guess.
     */
    public synchronized OptionalLong remainingMs() {
        if (samples.size() < 2) return OptionalLong.empty();
        long[] first = samples.peekFirst();
        long[] last = samples.peekLast();
        long span = last[0] - first[0];
        long gained = last[1] - first[1];
        if (span < MIN_SPAN_MS || gained <= 0) return OptionalLong.empty();
        double left = 1_000_000 - last[1];
        return OptionalLong.of(Math.round(left * span / gained));
    }
}
