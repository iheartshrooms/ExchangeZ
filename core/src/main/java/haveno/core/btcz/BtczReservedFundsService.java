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
import haveno.core.btcz.wallet.ReserveWallet;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodes;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import javax.annotation.Nullable;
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
 * Funds can also be reserved on a swap coin's node (Bitcoin or Litecoin), for a swap trader
 * whose security deposit is in that coin; those are checked the same way while that node is ready.
 *
 * Reserving and releasing call the node, so they must not run on the UI thread.
 */
@Slf4j
public class BtczReservedFundsService {

    private final BtczWalletService walletService;
    private final BtczReservedFundsList reservedFundsList;
    private final BtczConnectionService connectionService;
    private final Map<String, ReserveWallet> wallets = new LinkedHashMap<>();
    private final Duration checkInterval;
    private final Map<String, Set<BtczOutpoint>> pendingUnlocks = new ConcurrentHashMap<>();
    private final Set<String> offerIdsWithSpentFunds = ConcurrentHashMap.newKeySet();
    private final List<Consumer<String>> spentFundsListeners = new CopyOnWriteArrayList<>();
    private ScheduledExecutorService executor;

    public BtczReservedFundsService(BtczWalletService walletService,
                                    BtczReservedFundsList reservedFundsList,
                                    BtczConnectionService connectionService,
                                    @Nullable SwapNodes swapNodes,
                                    Duration checkInterval) {
        this.walletService = Objects.requireNonNull(walletService);
        this.reservedFundsList = Objects.requireNonNull(reservedFundsList);
        this.connectionService = Objects.requireNonNull(connectionService);
        this.checkInterval = Objects.requireNonNull(checkInterval);
        wallets.put(BtczReservedFunds.BTCZ, new BtczReserveWallet());
        if (swapNodes != null) {
            for (SwapCoin coin : SwapCoin.values()) {
                if (swapNodes.get(coin) != null) wallets.put(coin.name(), swapNodes.get(coin));
            }
        }
    }

    // the BitcoinZ wallet, usable when its node is
    private class BtczReserveWallet implements ReserveWallet {
        @Override
        public String getCoinCode() {
            return BtczReservedFunds.BTCZ;
        }

        @Override
        public boolean isUsable() {
            return connectionService.getStatus().isUsable();
        }

        @Override
        public BtczReserveTx createReserveTransaction(BigInteger reserveAmount, Map<String, BigInteger> penaltyOutputs, String returnAddress) {
            return walletService.createReserveTransaction(reserveAmount, penaltyOutputs, returnAddress);
        }

        @Override
        public void lockOutputs(Collection<BtczOutpoint> outputs) {
            walletService.lockOutputs(outputs);
        }

        @Override
        public void unlockOutputs(Collection<BtczOutpoint> outputs) {
            walletService.unlockOutputs(outputs);
        }

        @Override
        public List<BtczOutpoint> listLockedOutputs() {
            return walletService.listLockedOutputs();
        }

        @Override
        public List<BtczOutpoint> getSpentOutputs(Collection<BtczOutpoint> outputs) {
            return walletService.getSpentOutputs(outputs);
        }
    }

    private ReserveWallet getWallet(String coin) {
        ReserveWallet wallet = wallets.get(coin);
        if (wallet == null) throw new IllegalArgumentException("No wallet for reserving " + coin);
        return wallet;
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
        return reserve(offerId, BtczReservedFunds.BTCZ, reserveAmount, penaltyOutputs, returnAddress);
    }

    /**
     * Reserves funds in a coin: BitcoinZ, or a swap coin for a swap trader whose security
     * deposit is in that coin, with amounts in the coin's smallest units.
     */
    public synchronized BtczReserveTx reserve(String offerId,
                                              String coin,
                                              BigInteger reserveAmount,
                                              Map<String, BigInteger> penaltyOutputs,
                                              String returnAddress) {
        if (offerId == null || offerId.isEmpty()) throw new IllegalArgumentException("No offer id given");
        if (reservedFundsList.get(offerId).isPresent()) throw new IllegalArgumentException("Funds are already reserved for offer " + offerId);
        ReserveWallet wallet = getWallet(coin);
        BtczReserveTx reserveTx = wallet.createReserveTransaction(reserveAmount, penaltyOutputs, returnAddress);
        try {
            reservedFundsList.add(BtczReservedFunds.of(offerId, reserveTx, coin));
        } catch (RuntimeException e) {
            wallet.unlockOutputs(reserveTx.getInputs());
            throw e;
        }
        offerIdsWithSpentFunds.remove(offerId);
        log.info("Reserved {} {} for offer {} with reserve tx {}", BtczAmounts.format(reserveTx.getInputAmount()), coin, offerId, reserveTx.getTxid());
        return reserveTx;
    }

    /**
     * Lets another offer share the funds reserved for an offer (offers that share funds, one per
     * payment method): it gets the same reserve transaction, and the outputs stay locked until the
     * last offer sharing them is released.
     */
    public synchronized BtczReservedFunds share(String sourceOfferId, String offerId) {
        if (offerId == null || offerId.isEmpty()) throw new IllegalArgumentException("No offer id given");
        BtczReservedFunds source = reservedFundsList.get(sourceOfferId)
                .orElseThrow(() -> new IllegalArgumentException("No funds are reserved for offer " + sourceOfferId));
        BtczReservedFunds shared = new BtczReservedFunds(offerId, source.getReserveTxId(), source.getReserveTxHex(), source.getInputs(), source.getDate(), source.getCoin());
        reservedFundsList.add(shared);
        offerIdsWithSpentFunds.remove(offerId);
        log.info("Offer {} shares the {} funds reserved for offer {} (reserve tx {})", offerId, source.getCoin(), sourceOfferId, source.getReserveTxId());
        return shared;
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
            // outputs still shared with another offer stay locked for it
            Set<BtczOutpoint> stillShared = new HashSet<>(reservedFundsList.getAllReservedOutputs());
            List<BtczOutpoint> unlock = new ArrayList<>(funds.getInputs());
            unlock.removeAll(stillShared);
            if (unlock.isEmpty()) {
                log.info("Released offer {}, whose {} funds stay reserved for the offers sharing them", offerId, funds.getCoin());
                return;
            }
            try {
                getWallet(funds.getCoin()).unlockOutputs(unlock);
                log.info("Released {} funds reserved for offer {}", funds.getCoin(), offerId);
            } catch (RuntimeException e) {
                log.warn("Could not unlock {} funds of offer {} now, will retry: {}", funds.getCoin(), offerId, e.toString());
                pendingUnlocks.computeIfAbsent(funds.getCoin(), coin -> ConcurrentHashMap.newKeySet()).addAll(unlock);
            }
        });
        return removed;
    }

    /**
     * Signs an offer's BitcoinZ reserve transaction again if a network upgrade has made its
     * signatures invalid: it keeps its inputs and outputs, but gets a new id. Reserves in a swap
     * coin are left alone, since Bitcoin and Litecoin signatures do not depend on network upgrades.
     *
     * @return the funds with the reserve transaction signed again, or empty if it is still valid
     */
    public synchronized Optional<BtczReservedFunds> signAgainIfStale(String offerId) {
        Optional<BtczReservedFunds> reserved = reservedFundsList.get(offerId);
        if (reserved.isEmpty() || !BtczReservedFunds.BTCZ.equals(reserved.get().getCoin())) return Optional.empty();
        BtczReservedFunds funds = reserved.get();
        String hex = walletService.signAgain(funds.getReserveTxHex());
        if (hex.equalsIgnoreCase(funds.getReserveTxHex())) return Optional.empty();
        String txid = walletService.decodeRawTransaction(hex).get("txid").getAsString();
        BtczReservedFunds updated = new BtczReservedFunds(offerId, txid, hex, funds.getInputs(), funds.getDate(), funds.getCoin());
        reservedFundsList.remove(offerId); // its outputs stay locked for the same reserve
        reservedFundsList.add(updated);
        log.info("Signed the reserve tx of offer {} again after a BitcoinZ network upgrade: {} is now {}", offerId, funds.getReserveTxId(), txid);
        return Optional.of(updated);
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
        int relocked = 0;
        for (ReserveWallet wallet : wallets.values()) {
            try {
                relocked += restoreLocks(wallet);
            } catch (RuntimeException e) {
                if (BtczReservedFunds.BTCZ.equals(wallet.getCoinCode())) throw e;
                log.warn("Could not check reserved {} funds: {}", wallet.getCoinCode(), e.toString());
            }
        }
        return relocked;
    }

    private int restoreLocks(ReserveWallet wallet) {
        String coin = wallet.getCoinCode();
        Set<BtczOutpoint> pending = pendingUnlocks.getOrDefault(coin, Set.of());
        List<BtczReservedFunds> coinFunds = new ArrayList<>();
        for (BtczReservedFunds funds : reservedFundsList.getAll()) {
            if (coin.equals(funds.getCoin())) coinFunds.add(funds);
        }
        if ((coinFunds.isEmpty() && pending.isEmpty()) || !wallet.isUsable()) return 0;

        Set<BtczOutpoint> reservedOnce = new LinkedHashSet<>(); // offers that share funds list the same outputs
        coinFunds.forEach(funds -> reservedOnce.addAll(funds.getInputs()));
        List<BtczOutpoint> reserved = new ArrayList<>(reservedOnce);
        if (!pending.isEmpty()) {
            List<BtczOutpoint> unlock = new ArrayList<>(pending);
            unlock.removeAll(reserved);
            wallet.unlockOutputs(unlock);
            pending.clear();
        }
        if (reserved.isEmpty()) return 0;

        Set<BtczOutpoint> spent = new HashSet<>(wallet.getSpentOutputs(reserved));
        Set<BtczOutpoint> locked = new HashSet<>(wallet.listLockedOutputs());
        List<BtczOutpoint> relock = new ArrayList<>();
        for (BtczOutpoint output : reserved) {
            if (!spent.contains(output) && !locked.contains(output)) relock.add(output);
        }
        if (!relock.isEmpty()) {
            wallet.lockOutputs(relock);
            log.info("Locked {} reserved {} outputs again (the node had forgotten them)", relock.size(), coin);
        }

        for (BtczReservedFunds funds : coinFunds) {
            if (funds.getInputs().stream().anyMatch(spent::contains) && offerIdsWithSpentFunds.add(funds.getOfferId())) {
                log.warn("{} funds reserved for offer {} have been spent, so its reserve tx {} is no longer valid",
                        coin, funds.getOfferId(), funds.getReserveTxId());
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
