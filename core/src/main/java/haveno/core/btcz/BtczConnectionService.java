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

import com.google.common.annotations.VisibleForTesting;
import haveno.common.UserThread;
import haveno.core.btcz.model.BtczChainInfo;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.btcz.rpc.BtczRpcException;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.Res;
import java.io.File;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * Keeps track of the BitcoinZ node: whether it can be reached, whether it is on the configured
 * network, and how far it has synced. This is the BitcoinZ counterpart of XmrConnectionService,
 * much simpler because the app uses one configured node rather than a list of public nodes.
 *
 * The node is checked on a background thread every poll interval. Without an RPC password the
 * service reports NOT_CONFIGURED and never contacts a node.
 */
@Slf4j
public class BtczConnectionService {

    private final BtczWalletService walletService;
    private final BtczRpcConfig rpcConfig;
    private final Duration pollInterval;
    private final ObjectProperty<BtczNodeStatus> status = new SimpleObjectProperty<>(BtczNodeStatus.CONNECTING);
    private volatile BtczNodeStatus lastStatus = BtczNodeStatus.CONNECTING;
    private ScheduledExecutorService executor;
    @Nullable
    private final BtczManagedNode managedNode; // ExchangeZ: the node the app runs for the user, if it runs one

    // ExchangeZ: the node the app runs stops when its disk is full, so the app warns before that
    public static final long LOW_DISK_SPACE_BYTES = 2_000_000_000L;
    private volatile long freeDiskSpace = -1;

    // ExchangeZ: bitcoinzd 2.3.1 sometimes marks a valid block invalid while adding many blocks fast (seen twice in
    // testing, "ConnectBlock failed" with no reason; the same block was accepted after a restart), and then stops
    // adding blocks. When the node the app runs is stuck like that, the app asks it to check the block again.
    static final Duration STALL_TIME = Duration.ofMinutes(10);
    private Duration stallTime = STALL_TIME;
    private long lastBlocks = -1;
    private long lastProgressAt;
    private long lastRecheckAt;

    public BtczConnectionService(BtczWalletService walletService, BtczRpcConfig rpcConfig, Duration pollInterval) {
        this(walletService, rpcConfig, pollInterval, null);
    }

    public BtczConnectionService(BtczWalletService walletService, BtczRpcConfig rpcConfig, Duration pollInterval, @Nullable BtczManagedNode managedNode) {
        this.walletService = Objects.requireNonNull(walletService);
        this.rpcConfig = Objects.requireNonNull(rpcConfig);
        this.pollInterval = Objects.requireNonNull(pollInterval);
        this.managedNode = managedNode;
    }

    /**
     * Whether the app runs the BitcoinZ node itself.
     */
    public boolean isRunningOwnNode() {
        return managedNode != null;
    }

    /**
     * The data folder of the node the app runs, or null if it does not run one.
     */
    @Nullable
    public File getManagedNodeDataDir() {
        return managedNode == null ? null : managedNode.getDataDir();
    }

    /**
     * Returns true if an RPC password is set, i.e. the user has set up a BitcoinZ node.
     */
    public Duration getPollInterval() {
        return pollInterval;
    }

    public boolean isConfigured() {
        return !rpcConfig.getPassword().isEmpty();
    }

    /**
     * Starts checking the node. Calling it again has no effect.
     */
    public synchronized void start() {
        if (executor != null) return;
        if (!isConfigured()) {
            log.info("No BitcoinZ node configured (btczNodePassword is not set)");
            update(BtczNodeStatus.NOT_CONFIGURED);
            return;
        }
        if (managedNode != null) managedNode.startInBackground();
        log.info("Checking BitcoinZ node at {} every {} seconds", rpcConfig.getUrl(), pollInterval.toSeconds());
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BtczConnectionService");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::poll, 0, pollInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * ExchangeZ: asks the node the app runs to stop, without waiting, so it saves its progress
     * while the app closes its other parts.
     */
    public void requestNodeStop() {
        if (managedNode != null) managedNode.requestStop();
    }

    /**
     * Stops checking the node, waiting up to 5 seconds for a check in progress to end.
     */
    public synchronized void shutDown() {
        if (executor == null) return;
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) log.warn("BitcoinZ node check did not stop within 5 seconds");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor = null;
        if (managedNode != null) managedNode.stop();
    }

    /**
     * The latest status, as a JavaFX property updated on the user thread, for the UI to bind to.
     */
    public ReadOnlyObjectProperty<BtczNodeStatus> statusProperty() {
        return status;
    }

    /**
     * The latest status, safe to read from any thread.
     */
    public BtczNodeStatus getStatus() {
        return lastStatus;
    }

    /**
     * Checks the node once and returns the result. Normally called by the background thread.
     */
    public BtczNodeStatus poll() {
        if (managedNode != null) freeDiskSpace = getUsableSpace(managedNode.getDataDir());
        BtczNodeStatus next;

        // the node the app runs may still be downloading its files or starting, or may have failed to start
        if (managedNode != null && managedNode.getPreparing() != null) {
            update(new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, managedNode.getPreparing()));
            return lastStatus;
        }
        if (managedNode != null && managedNode.getError() != null) {
            update(new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, managedNode.getError()));
            return lastStatus;
        }
        try {
            BtczChainInfo info = walletService.getChainInfo();
            if (!walletService.getExpectedChain().equals(info.getChain())) {
                next = new BtczNodeStatus(BtczNodeStatus.State.WRONG_NETWORK, null,
                        "BitcoinZ node is on chain '" + info.getChain() + "' but the app expects '" + walletService.getExpectedChain() + "'");
            } else {
                // the node the app runs may be importing the chain copy of its first start
                String importing = managedNode != null && managedNode.isImportingBootstrap() ? Res.get("btczNode.importingBootstrap") : null;
                next = new BtczNodeStatus(info.isSynced() && importing == null ? BtczNodeStatus.State.SYNCED : BtczNodeStatus.State.SYNCING, info, importing);
                if (next.getState() == BtczNodeStatus.State.SYNCED && managedNode != null) managedNode.onSynced();
                if (managedNode != null && importing == null) recheckIfStuck(info);
                if (managedNode != null) managedNode.noteHeight(info.getBlocks());
            }
        } catch (BtczRpcException e) {
            // a node still loading its blocks answers "warming up" (code -28): show the step it is on, not an error
            if (e.isWarmingUp()) next = new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, warmUpMessage(e));
            else if (e.isConnectionError() && managedNode != null && managedNode.isRunning()) next = new BtczNodeStatus(BtczNodeStatus.State.STARTING, null, null);
            else if (e.isConnectionError() && managedNode != null && managedNode.hasExited()) next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, managedNode.getExitMessage());
            else if (e.isConnectionError()) next = new BtczNodeStatus(BtczNodeStatus.State.OFFLINE, null, e.getMessage());
            else next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.getMessage());
        } catch (RuntimeException e) {
            next = new BtczNodeStatus(BtczNodeStatus.State.ERROR, null, e.toString());
        }
        update(next);
        return next;
    }

    /**
     * ExchangeZ: the free space on the disk of the node the app runs, in bytes, or -1 if the app
     * runs no node or has not checked yet.
     */
    public long getFreeDiskSpace() {
        return freeDiskSpace;
    }

    /**
     * ExchangeZ: whether the disk of the node the app runs is nearly full.
     */
    public boolean isLowOnDiskSpace() {
        return freeDiskSpace >= 0 && freeDiskSpace < LOW_DISK_SPACE_BYTES;
    }

    // the free space where the folder is, or would be before the node's first start
    private static long getUsableSpace(File dir) {
        for (File folder = dir; folder != null; folder = folder.getParentFile()) {
            if (folder.exists()) return folder.getUsableSpace();
        }
        return -1;
    }

    // asks the node to check again the blocks it marked invalid, if it has added no block for a while though it knows of more
    private void recheckIfStuck(BtczChainInfo info) {
        long now = System.currentTimeMillis();
        if (info.getBlocks() != lastBlocks || info.getBlocks() >= info.getHeaders()) {
            lastBlocks = info.getBlocks();
            lastProgressAt = now;
            return;
        }
        if (now - lastProgressAt < stallTime.toMillis() || now - lastRecheckAt < stallTime.toMillis()) return;
        lastRecheckAt = now;
        try {
            for (String hash : walletService.getInvalidTipsAbove(info.getBlocks())) {
                log.warn("The BitcoinZ node has added no block for {} minutes and refuses block {}: asking it to check that block again",
                        (now - lastProgressAt) / 60_000, hash);
                walletService.reconsiderBlock(hash);
            }
        } catch (RuntimeException e) {
            log.warn("Could not ask the BitcoinZ node to check its refused blocks again: {}", e.toString());
        }
    }

    // e.g. "starting, rewinding blocks if needed (this can take a few minutes)"
    public static String warmUpMessage(BtczRpcException e) {
        String step = e.getWarmUpStep();
        return step == null ? Res.get("btczNode.warmingUp") : Res.get("btczNode.warmingUpStep", step.substring(0, 1).toLowerCase(Locale.ROOT) + step.substring(1));
    }

    @VisibleForTesting
    void setStallTime(Duration stallTime) {
        this.stallTime = stallTime;
    }

    private void update(BtczNodeStatus next) {
        BtczNodeStatus previous = lastStatus;
        lastStatus = next;
        if (previous.getState() != next.getState()) {
            if (next.getMessage() == null) log.info("BitcoinZ node is {}", next.getState());
            else log.warn("BitcoinZ node is {}: {}", next.getState(), next.getMessage());
        }
        UserThread.execute(() -> status.set(next));
    }
}
