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

import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReserveTx;
import haveno.core.btcz.model.BtczReservedFunds;
import haveno.core.btcz.wallet.BtczWalletService;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Keeps the BitcoinZ funds behind open offers reserved: the BitcoinZ counterpart of the
 * reserved-funds bookkeeping in OpenOfferManager (fixReservedOutputs()).
 *
 * Reserving builds a reserve transaction (the offer's proof of funds), locks the outputs it
 * spends and saves them with the offer id. bitcoinzd forgets its locks whenever it stops, so
 * every check interval, while the node is usable, this service locks again any reserved
 * output that is not locked, and reports offers whose reserved funds have been spent, which
 * makes their proof of funds invalid.
 *
 * Reserving and releasing call the node, so they must not run on the UI thread.
 */
@Slf4j
public class BtczReservedFundsService {

    private final BtczWalletService walletService;
    private final BtczReservedFundsList reservedFundsList;
    private final BtczConnectionService connectionService;
    private final Duration checkInterval;
    private final Set<BtczOutpoint> pendingUnlocks = ConcurrentHashMap.newKeySet();
    private final Set<String> offerIdsWithSpentFunds = ConcurrentHashMap.newKeySet();
    private final List<Consumer<String>> spentFundsListeners = new CopyOnWriteArrayList<>();
    private ScheduledExecutorService executor;

    public BtczReservedFundsService(BtczWalletService walletService,
                                    BtczReservedFundsList reservedFundsList,
                                    BtczConnectionService connectionService,
                                    Duration checkInterval) {
        this.walletService = Objects.requireNonNull(walletService);
        this.reservedFundsList = Objects.requireNonNull(reservedFundsList);
        this.connectionService = Objects.requireNonNull(connectionService);
        this.checkInterval = Objects.requireNonNull(checkInterval);
    }

    /**
     * Starts checking the reserved funds. Calling it again, or without a configured node, has no effect.
     */
    public synchronized void start() {
        if (executor != null || !connectionService.isConfigured()) return;
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BtczReservedFundsService");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try {
                restoreLocks();
            } catch (RuntimeException e) {
                log.warn("Could not check reserved BitcoinZ funds: {}", e.toString());
            }
        }, 0, checkInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Stops checking, waiting up to 5 seconds for a check in progress to end.
     */
    public synchronized void shutDown() {
        if (executor == null) return;
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) log.warn("Reserved BitcoinZ funds check did not stop within 5 seconds");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor = null;
    }

    /**
     * Reserves funds for an offer: builds its reserve transaction, locks the outputs it spends
     * and saves them, so they stay reserved across restarts.
     *
     * @see BtczWalletService#createReserveTransaction(BigInteger, Map, String)
     * @throws IllegalArgumentException if funds are already reserved for the offer
     */
    public synchronized BtczReserveTx reserve(String offerId,
                                              BigInteger reserveAmount,
                                              Map<String, BigInteger> penaltyOutputs,
                                              String returnAddress) {
        if (offerId == null || offerId.isEmpty()) throw new IllegalArgumentException("No offer id given");
        if (reservedFundsList.get(offerId).isPresent()) throw new IllegalArgumentException("Funds are already reserved for offer " + offerId);
        BtczReserveTx reserveTx = walletService.createReserveTransaction(reserveAmount, penaltyOutputs, returnAddress);
        try {
            reservedFundsList.add(BtczReservedFunds.of(offerId, reserveTx));
        } catch (RuntimeException e) {
            walletService.releaseReserve(reserveTx);
            throw e;
        }
        offerIdsWithSpentFunds.remove(offerId);
        log.info("Reserved {} BTCZ for offer {} with reserve tx {}", BtczAmounts.format(reserveTx.getInputAmount()), offerId, reserveTx.getTxid());
        return reserveTx;
    }

    /**
     * Releases the funds reserved for an offer, e.g. when it is cancelled, so the wallet can
     * spend them again. If the node cannot be reached, the outputs are unlocked at the next
     * check instead.
     *
     * @return the funds that were reserved, if any
     */
    public synchronized Optional<BtczReservedFunds> release(String offerId) {
        Optional<BtczReservedFunds> removed = reservedFundsList.remove(offerId);
        offerIdsWithSpentFunds.remove(offerId);
        removed.ifPresent(funds -> {
            try {
                walletService.unlockOutputs(funds.getInputs());
                log.info("Released BitcoinZ funds reserved for offer {}", offerId);
            } catch (RuntimeException e) {
                log.warn("Could not unlock BitcoinZ funds of offer {} now, will retry: {}", offerId, e.toString());
                pendingUnlocks.addAll(funds.getInputs());
            }
        });
        return removed;
    }

    public Optional<BtczReservedFunds> getReservedFunds(String offerId) {
        return reservedFundsList.get(offerId);
    }

    public List<BtczReservedFunds> getAllReservedFunds() {
        return reservedFundsList.getAll();
    }

    /**
     * The offers whose reserved funds have been spent, as found by the latest checks.
     */
    public Set<String> getOfferIdsWithSpentFunds() {
        return Set.copyOf(offerIdsWithSpentFunds);
    }

    /**
     * Adds a listener called, on the check thread, with the id of each offer whose reserved
     * funds are found to have been spent.
     */
    public void addSpentFundsListener(Consumer<String> listener) {
        spentFundsListeners.add(Objects.requireNonNull(listener));
    }

    /**
     * Checks the reserved funds once, if the node is usable: finishes unlocks that failed,
     * locks again any reserved output the node has forgotten, and reports offers whose reserved
     * funds have been spent. Normally called by the background thread.
     *
     * @return the number of outputs locked again
     */
    public synchronized int restoreLocks() {
        if (!connectionService.getStatus().isUsable()) return 0;

        List<BtczOutpoint> reserved = reservedFundsList.getAllReservedOutputs();
        if (!pendingUnlocks.isEmpty()) {
            List<BtczOutpoint> unlock = new ArrayList<>(pendingUnlocks);
            unlock.removeAll(reserved);
            walletService.unlockOutputs(unlock);
            pendingUnlocks.clear();
        }
        if (reserved.isEmpty()) return 0;

        Set<BtczOutpoint> spent = new HashSet<>(walletService.getSpentOutputs(reserved));
        Set<BtczOutpoint> locked = new HashSet<>(walletService.listLockedOutputs());
        List<BtczOutpoint> relock = new ArrayList<>();
        for (BtczOutpoint output : reserved) {
            if (!spent.contains(output) && !locked.contains(output)) relock.add(output);
        }
        if (!relock.isEmpty()) {
            walletService.lockOutputs(relock);
            log.info("Locked {} reserved BitcoinZ outputs again (the node had forgotten them)", relock.size());
        }

        for (BtczReservedFunds funds : reservedFundsList.getAll()) {
            if (funds.getInputs().stream().anyMatch(spent::contains) && offerIdsWithSpentFunds.add(funds.getOfferId())) {
                log.warn("BitcoinZ funds reserved for offer {} have been spent, so its reserve tx {} is no longer valid",
                        funds.getOfferId(), funds.getReserveTxId());
                for (Consumer<String> listener : spentFundsListeners) {
                    try {
                        listener.accept(funds.getOfferId());
                    } catch (RuntimeException e) {
                        log.warn("Spent funds listener failed", e);
                    }
                }
            }
        }
        return relock.size();
    }
}
