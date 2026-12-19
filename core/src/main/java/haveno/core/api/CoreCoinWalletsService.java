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

package haveno.core.api;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.core.user.Preferences;
import java.io.File;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * The API's wallets on BitcoinZ networks: the BitcoinZ node's wallet, and the Bitcoin and Litecoin
 * node wallets atomic swaps use. Amounts are in each coin's smallest units (all three have 8
 * decimals). The Monero wallet calls of CoreWalletsService are not used on these networks.
 */
@Singleton
public class CoreCoinWalletsService {

    public static final String BTCZ = BtczOfferService.BTCZ;
    public static final int MAX_TRANSACTIONS = 500;

    private final BtczWalletService btczWallet;
    private final BtczConnectionService btczConnection;
    private final SwapNodes swapNodes;
    private final Preferences preferences;

    @Value
    public static class CoinBalance {
        String coin;
        BigInteger available; // spendable now
        BigInteger pending; // incoming, not spendable yet
        BigInteger reserved; // set aside for open offers and trades
    }

    @Value
    public static class SentCoins {
        @Nullable
        String txid; // null for a dry run
        BigInteger amount; // what the receiver gets
        @Nullable
        BigInteger fee; // null when not known before sending (BitcoinZ sets it when it sends)
    }

    @Value
    public static class NodeInfo {
        String coin;
        boolean configured;
        String state;
        long height;
        long headers;
        @Nullable
        String message; // a problem to fix, if any
        @Nullable
        String wallet; // the wallet on a Bitcoin or Litecoin node that holds the trader's coins
    }

    @Inject
    public CoreCoinWalletsService(BtczWalletService btczWallet, BtczConnectionService btczConnection, SwapNodes swapNodes, Preferences preferences) {
        this.btczWallet = btczWallet;
        this.btczConnection = btczConnection;
        this.swapNodes = swapNodes;
        this.preferences = preferences;
    }

    public CoinBalance getBalance(String coinCode) {
        String coin = checkCoin(coinCode);
        if (BTCZ.equals(coin)) {
            BigInteger available = btczWallet.getAvailableBalance();
            BigInteger reserved = btczWallet.getBalance(1).subtract(available).max(BigInteger.ZERO);
            return new CoinBalance(coin, available, btczWallet.getUnconfirmedBalance(), reserved);
        }
        SwapNodeService node = getReadyNode(coin);
        long reserved = node.getReservedBalance();
        long available = Math.max(0, node.getAvailableBalance() - reserved);
        return new CoinBalance(coin, BigInteger.valueOf(available), BigInteger.valueOf(node.getPendingBalance()), BigInteger.valueOf(reserved));
    }

    /**
     * An address of the coin's wallet to receive coins at, reused until it has received some.
     */
    public String getReceiveAddress(String coinCode) {
        String coin = checkCoin(coinCode);
        return BTCZ.equals(coin) ? btczWallet.getUnusedReceiveAddress() : getReadyNode(coin).getNewAddress();
    }

    /**
     * The coin wallet's most recent transactions, newest first.
     */
    public List<BtczWalletTx> getTransactions(String coinCode, int count) {
        String coin = checkCoin(coinCode);
        if (count <= 0 || count > MAX_TRANSACTIONS) throw new IllegalArgumentException("The count must be between 1 and " + MAX_TRANSACTIONS);
        List<BtczWalletTx> txs = new ArrayList<>(BTCZ.equals(coin) ? btczWallet.listTransactions(count, 0, false) : getReadyNode(coin).listTransactions(count));
        Collections.reverse(txs);
        return txs;
    }

    /**
     * Sends coins from the coin's wallet; coins reserved for offers and trades are never spent.
     *
     * @param amount what the receiver gets, or null with sendAll to send the whole available
     *               balance with the fee taken from it
     * @param dryRun checks the payment (and, for Bitcoin and Litecoin, works out its fee) without sending it
     */
    public SentCoins send(String coinCode, String address, @Nullable BigInteger amount, boolean sendAll, boolean dryRun) {
        String coin = checkCoin(coinCode);
        if (address == null || address.isBlank()) throw new IllegalArgumentException("No address to send to");
        if (sendAll == (amount != null)) throw new IllegalArgumentException("Give either an amount or send all, not both");
        if (amount != null && amount.signum() <= 0) throw new IllegalArgumentException("The amount must be more than 0");
        if (BTCZ.equals(coin)) {
            if (!btczWallet.isValidAddress(address)) throw new IllegalArgumentException("Not a valid BitcoinZ address for this network: " + address);
            BigInteger available = btczWallet.getAvailableBalance();
            BigInteger toSend = sendAll ? available : amount;
            if (toSend.signum() <= 0 || toSend.compareTo(available) > 0) {
                throw new IllegalArgumentException("Not enough available BTCZ: " + BtczAmounts.toBtcz(available).toPlainString() + " BTCZ available; reserved coins cannot be sent");
            }
            if (dryRun) return new SentCoins(null, toSend, null);
            String txid = sendAll ? btczWallet.sendAll(address) : btczWallet.send(address, amount);
            BigInteger fee = btczWallet.getWalletTxFee(txid);
            return new SentCoins(txid, sendAll && fee != null ? toSend.subtract(fee) : toSend, fee);
        }
        SwapNodeService node = getReadyNode(coin);
        SwapNodeService.PreparedSend payment = node.prepareSend(address, sendAll ? 0 : amount.longValueExact(), sendAll);
        if (dryRun) return new SentCoins(null, BigInteger.valueOf(payment.getAmount()), BigInteger.valueOf(payment.getFee()));
        return new SentCoins(node.send(payment), BigInteger.valueOf(payment.getAmount()), BigInteger.valueOf(payment.getFee()));
    }

    /**
     * The BitcoinZ node, then the Bitcoin and Litecoin nodes, whether set up or not.
     */
    public List<NodeInfo> getNodeStatuses() {
        checkBitcoinZ();
        List<NodeInfo> infos = new ArrayList<>();
        infos.add(toNodeInfo(BTCZ, btczConnection.isConfigured(), btczConnection.getStatus(), null));
        for (SwapCoin coin : SwapCoin.values()) {
            SwapNodeService node = swapNodes.get(coin);
            if (node == null) continue;
            infos.add(toNodeInfo(coin.name(), node.isConfigured(), node.getStatus(), node.isConfigured() ? node.getWalletName() : null));
        }
        return infos;
    }

    /**
     * The trader's own address in a coin for atomic swap payouts, or null for the app's wallet.
     */
    @Nullable
    public String getSwapPayoutAddress(String coinCode) {
        return preferences.getSwapPayoutAddress(checkCoin(coinCode));
    }

    /**
     * Sets the trader's own address in a coin for the payouts of atomic swaps started afterwards,
     * once the coin's node says it is valid on this network; null or empty goes back to the app's wallet.
     */
    public void setSwapPayoutAddress(String coinCode, @Nullable String address) {
        String coin = checkCoin(coinCode);
        if (address == null || address.isBlank()) {
            preferences.setSwapPayoutAddress(coin, null);
            return;
        }
        String trimmed = address.trim();
        boolean valid = BTCZ.equals(coin) ? btczWallet.isValidAddress(trimmed) : getReadyNode(coin).isValidAddress(trimmed);
        if (!valid) throw new IllegalArgumentException("Not a valid " + coin + " address for this network: " + trimmed);
        preferences.setSwapPayoutAddress(coin, trimmed);
    }

    @Value
    public static class WalletBackup {
        String coin;
        @Nullable
        String path; // where the backup was written, on the node's computer
        @Nullable
        String problem; // why it was not written, in plain words
    }

    /**
     * Backs up the wallets on the BitcoinZ node and on the Bitcoin and Litecoin nodes that are
     * ready, while they run. A BitcoinZ node writes its backup into the folder set by its own
     * exportdir option; the Bitcoin and Litecoin wallets go into the given folder.
     *
     * @param folder a folder on the computer the Bitcoin and Litecoin nodes run on, or null to back up only BitcoinZ
     * @param stamp  added to each backup's name to tell backups apart, such as 20261218-2030
     */
    public List<WalletBackup> backupNodeWallets(@Nullable String folder, String stamp) {
        checkBitcoinZ();
        String safeStamp = stamp.replaceAll("[^A-Za-z0-9]", "");
        List<WalletBackup> backups = new ArrayList<>();
        try {
            backups.add(new WalletBackup(BTCZ, btczWallet.backupWallet("btczwallet" + safeStamp), null));
        } catch (RuntimeException e) {
            String message = String.valueOf(e.getMessage());
            backups.add(new WalletBackup(BTCZ, null, message.contains("exportdir")
                    ? "The BitcoinZ node can only write wallet backups into a folder you choose for it: add exportdir=<a folder> to bitcoinz.conf and restart the node"
                    : message));
        }
        for (SwapCoin coin : SwapCoin.values()) {
            SwapNodeService node = swapNodes.get(coin);
            if (node == null || !node.isConfigured()) continue;
            if (folder == null) {
                backups.add(new WalletBackup(coin.name(), null, "Choose a backup location first"));
                continue;
            }
            if (!node.isReady()) {
                backups.add(new WalletBackup(coin.name(), null, "The " + coin.getDisplayName() + " node is not ready"));
                continue;
            }
            String path = new File(folder, coin.name().toLowerCase(Locale.ROOT) + "-wallet-" + node.getWalletName().replaceAll("[^A-Za-z0-9_-]", "_") + "-" + safeStamp + ".dat").getPath();
            try {
                node.backupWallet(path);
                backups.add(new WalletBackup(coin.name(), path, null));
            } catch (RuntimeException e) {
                backups.add(new WalletBackup(coin.name(), null, String.valueOf(e.getMessage())));
            }
        }
        return backups;
    }

    // ------------------------------------------------------------------------------------------

    private static NodeInfo toNodeInfo(String coin, boolean configured, BtczNodeStatus status, @Nullable String wallet) {
        long height = status.getChainInfo() == null ? 0 : status.getChainInfo().getBlocks();
        long headers = status.getChainInfo() == null ? 0 : status.getChainInfo().getHeaders();
        return new NodeInfo(coin, configured, status.getState().name(), height, headers, status.getMessage(), wallet);
    }

    // the coin code upper-cased, if this network trades it
    private String checkCoin(String coinCode) {
        checkBitcoinZ();
        String coin = coinCode == null || coinCode.isBlank() ? BTCZ : coinCode.trim().toUpperCase(Locale.ROOT);
        if (BTCZ.equals(coin)) {
            if (!btczConnection.getStatus().isUsable()) throw new IllegalStateException("The BitcoinZ node is not ready: " + btczConnection.getStatus().getState());
            return coin;
        }
        try {
            return SwapCoin.valueOf(coin).name();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown coin " + coinCode + ": use BTCZ, BTC or LTC");
        }
    }

    private SwapNodeService getReadyNode(String coin) {
        SwapNodeService node = swapNodes.get(SwapCoin.valueOf(coin));
        if (node == null || !node.isConfigured()) {
            throw new IllegalStateException("No " + coin + " node is set up (" + coin.toLowerCase(Locale.ROOT) + "NodeUsername and " + coin.toLowerCase(Locale.ROOT) + "NodePassword)");
        }
        if (!node.isReady()) {
            BtczNodeStatus status = node.getStatus();
            throw new IllegalStateException("The " + SwapCoin.valueOf(coin).getDisplayName() + " node is not ready: "
                    + (status.getMessage() != null ? status.getMessage() : status.getState().name()));
        }
        return node;
    }

    private static void checkBitcoinZ() {
        if (!BtczOfferService.isBitcoinZ()) throw new IllegalStateException("These wallet calls are for BitcoinZ networks; use the Monero wallet calls here");
    }
}
