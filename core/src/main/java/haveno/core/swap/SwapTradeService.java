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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.core.btcz.BtczFees;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.BtczTradeService;
import haveno.core.btcz.model.BtczSignResult;
import haveno.core.btcz.model.BtczUnspentOutput;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.offer.Offer;
import haveno.core.payment.AtomicSwapAccount;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.support.dispute.DisputeResult;
import haveno.core.swap.script.SwapChain;
import haveno.core.swap.script.SwapEscrow;
import haveno.core.swap.script.SwapEscrowPayout;
import haveno.core.swap.script.SwapScript;
import haveno.core.swap.script.SwapSecret;
import haveno.core.swap.script.SwapSpend;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.MakerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Utils;

/**
 * The swap data of ExchangeZ atomic swap trades (PORTING.md, step 6): each party's keys, the
 * buyer's secret, the traders' deposit coins, and the deposit escrow on the swap coin's chain.
 *
 * Each party makes its keys when the trade starts and shares the public part in its first
 * InitMultisigRequest, beside its BitcoinZ escrow key: the traders a key for the swap locks and
 * their deposit coin, the buyer (who pays with the swap coin and so locks first) the hash of
 * the secret, and all three a key for the deposit escrow on the swap coin's chain. The same lock
 * key serves on both chains: the buyer's key refunds the swap coin lock and claims the BTCZ
 * lock, the seller's key the other way round.
 */
@Slf4j
@Singleton
public class SwapTradeService {

    private final SwapNodes swapNodes;
    private final User user;
    @Nullable
    private final BtczWalletService btczWallet;
    private final Map<String, Long> lockMessageSentTimes = new ConcurrentHashMap<>();
    private final Map<String, String> lastWaits = new ConcurrentHashMap<>();
    @Nullable
    private Preferences preferences;

    public SwapTradeService(SwapNodes swapNodes, User user) {
        this(swapNodes, user, null);
    }

    @Inject
    public SwapTradeService(SwapNodes swapNodes, User user, @Nullable BtczWalletService btczWallet) {
        this.swapNodes = swapNodes;
        this.user = user;
        this.btczWallet = btczWallet;
    }

    // set by Guice; without it, swap payouts go to new addresses of the app's wallets
    @Inject
    public void setPreferences(Preferences preferences) {
        this.preferences = preferences;
    }

    /**
     * Whether the trade is an atomic swap.
     */
    public static boolean isSwap(Trade trade) {
        return isSwap(trade.getOffer());
    }

    public static boolean isSwap(Offer offer) {
        return offer != null && PaymentMethod.ATOMIC_SWAP_ID.equals(offer.getOfferPayload().getPaymentMethodId());
    }

    /**
     * The coin swapped for BTCZ.
     */
    public static SwapCoin getCoin(Trade trade) {
        return SwapCoin.valueOf(trade.getOffer().getCounterCurrencyCode());
    }

    public SwapNodeService getNode(Trade trade) {
        return swapNodes.get(getCoin(trade));
    }

    // ------------------------------------- this party -------------------------------------

    /**
     * This party's public swap data, making its keys (and, for the buyer, the secret) the first
     * time. A trader needs a set-up, synced node for the swap coin.
     *
     * @throws IllegalStateException if this trader has no usable node for the swap coin
     */
    public synchronized SwapPeerData prepareSelf(Trade trade) {
        boolean isTrader = !(trade instanceof ArbitratorTrade);
        if (trade.getProcessModel().getSwapSecrets() == null) {
            if (isTrader) checkNodeReady(trade);
            ECKey swapKey = isTrader ? new ECKey() : null;
            ECKey escrowKey = new ECKey();
            byte[] secret = isTrader && trade.isBuyer() ? SwapSecret.create() : null;
            trade.getProcessModel().setSwapSecrets(new SwapSecrets(swapKey == null ? null : swapKey.getPrivateKeyAsHex(), escrowKey.getPrivateKeyAsHex(),
                    secret == null ? null : Utils.HEX.encode(secret)));
            log.info("Made swap keys for {} {}", trade.getClass().getSimpleName(), trade.getShortId());
        }
        SwapSecrets secrets = trade.getProcessModel().getSwapSecrets();
        byte[] secret = secrets.getSecretBytes();

        // a trader's addresses on both chains, for a dispute ruling that pays it from either escrow, made once
        SwapPeerData existing = trade.getSelf().getSwapPeerData();
        String btczAddress = null;
        String swapCoinAddress = null;
        if (isTrader) {
            btczAddress = existing != null && existing.getBtczAddress() != null ? existing.getBtczAddress() : choosePayoutAddress(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
            swapCoinAddress = existing != null && existing.getSwapCoinAddress() != null ? existing.getSwapCoinAddress() : choosePayoutAddress(trade, getCoin(trade).name());
        }
        SwapPeerData data = new SwapPeerData(
                secrets.getSwapKey() == null ? null : Utils.HEX.encode(secrets.getSwapKey().getPubKey()),
                Utils.HEX.encode(secrets.getEscrowKey().getPubKey()),
                secret == null ? null : Utils.HEX.encode(SwapSecret.hash(secret)),
                isTrader ? getOwnDepositCoin(trade) : null,
                btczAddress,
                swapCoinAddress);
        trade.getSelf().setSwapPeerData(data);
        trade.requestPersistence();
        return data;
    }

    /**
     * This trader's address in a coin for the trade's claims, refunds and returned trade bonds:
     * the trader's own address from the settings if it has one there, else a new address of the
     * app's wallet. Chosen once when the trade starts, so changing the setting later does not
     * change a running trade. An address outside the app's wallet is watched (watch-only, no keys),
     * so the app still sees the payments to it confirm.
     */
    private String choosePayoutAddress(Trade trade, String coin) {
        boolean btcz = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin);
        SwapNodeService node = btcz ? null : getNode(trade);
        String own = preferences == null ? null : preferences.getSwapPayoutAddress(coin);
        if (own != null) {
            boolean valid = btcz ? btczWallet != null && btczWallet.isValidAddress(own) : node != null && node.isValidAddress(own);
            if (valid) {
                if (btcz && !btczWallet.isMine(own)) btczWallet.watchAddress(own);
                if (!btcz) node.watchAddress(own);
                log.info("Swap payouts in {} of {} {} go to the trader's own address {}", coin, trade.getClass().getSimpleName(), trade.getShortId(), own);
                return own;
            }
            log.warn("The {} payout address in the settings is not valid on this network, so {} {} pays a new address of the app's wallet: {}", coin,
                    trade.getClass().getSimpleName(), trade.getShortId(), own);
        }
        return btcz ? Objects.requireNonNull(btczWallet, "No BitcoinZ wallet").getNewAddress() : Objects.requireNonNull(node, "No " + coin + " node").getNewAddress();
    }

    // where this trader's claims and refunds in a coin go: its address in its swap data, made when the trade started
    private String getOwnPayoutAddress(Trade trade, String coin) {
        SwapPeerData data = trade.getSelf().getSwapPeerData();
        String address = data == null ? null : data.getAddress(coin);
        if (address != null) return address;
        return AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin) ? btczWallet.getNewAddress() : getNode(trade).getNewAddress();
    }

    /**
     * Checks that this trader's node for the swap coin is set up and synced.
     *
     * @throws IllegalStateException if it is not
     */
    public void checkNodeReady(Trade trade) {
        SwapNodeService node = getNode(trade);
        if (!node.isConfigured()) throw new IllegalStateException("Set up a " + node.getCoin().getDisplayName() + " node to trade atomic swaps in " + node.getCoin());
        if (!node.isReady()) throw new IllegalStateException(node.getCoin().getDisplayName() + " node is not ready: " + node.getStatus());
    }

    /**
     * The coin this trader's security deposit (trade bond) is in: the maker's is the one its offer
     * names; the taker's is the one it reserved its funds in, chosen for this trade on its atomic
     * swap account just before taking the offer (the account keeps it only as the next default).
     */
    public String getOwnDepositCoin(Trade trade) {
        if (trade instanceof MakerTrade) return BtczOfferService.getMakerSwapDepositCoin(trade.getOffer().getOfferPayload());
        if (trade.getSelf().getReserveTxHash() != null) {
            return trade.getSelf().getReserveCoin() == null ? AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ : trade.getSelf().getReserveCoin();
        }
        PaymentAccount account = user.getPaymentAccount(trade.getSelf().getPaymentAccountId());
        if (!(account instanceof AtomicSwapAccount)) throw new IllegalStateException("Atomic swap trade " + trade.getShortId() + " is not taken with a swap account");
        return ((AtomicSwapAccount) account).getDepositCoin();
    }

    // ------------------------------------- the others -------------------------------------

    /**
     * Checks and keeps another party's public swap data, which must match what it sent before.
     *
     * @throws IllegalArgumentException if it is malformed, wrong for the sender's role, or changed
     */
    public void applyPeerData(Trade trade, TradePeer sender, SwapPeerData data) {
        Objects.requireNonNull(data, "No swap data from a party to an atomic swap");
        boolean fromArbitrator = sender == trade.getArbitrator();
        boolean fromBuyer = sender == trade.getBuyer();
        checkPubKey(data.getEscrowPubKey(), "escrow key");
        if (fromArbitrator) {
            if (data.getSwapPubKey() != null || data.getSecretHash() != null || data.getDepositCoin() != null || data.getBtczAddress() != null || data.getSwapCoinAddress() != null) {
                throw new IllegalArgumentException("The arbitrator holds no swap lock key, secret, deposit or payout address");
            }
        } else {
            checkPubKey(data.getSwapPubKey(), "swap key");
            if (fromBuyer) {
                if (data.getSecretHash() == null || Utils.HEX.decode(data.getSecretHash()).length != 32) throw new IllegalArgumentException("The buyer's secret hash must be 32 bytes");
            } else if (data.getSecretHash() != null) {
                throw new IllegalArgumentException("Only the buyer holds the swap secret");
            }
            if (data.getDepositCoin() == null) throw new IllegalArgumentException("A trader's deposit coin is missing");
            if (data.getBtczAddress() == null || data.getSwapCoinAddress() == null) throw new IllegalArgumentException("A trader's addresses for dispute payouts are missing");
            BtczOfferService.checkSwapDepositCoin(data.getDepositCoin(), trade.getOffer().getCounterCurrencyCode());
            if (sender == trade.getMaker() && !data.getDepositCoin().equals(BtczOfferService.getMakerSwapDepositCoin(trade.getOffer().getOfferPayload()))) {
                throw new IllegalArgumentException("The maker's deposit coin differs from its offer's");
            }
        }
        // the arbitrator checked each trader's reserve in a coin, which its deposit must be in too
        if (sender != trade.getArbitrator() && trade instanceof ArbitratorTrade) {
            String reserveCoin = sender.getReserveCoin() == null ? AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ : sender.getReserveCoin();
            if (!reserveCoin.equals(data.getDepositCoin())) {
                throw new IllegalArgumentException("A trader's deposit coin " + data.getDepositCoin() + " differs from its reserve's coin " + reserveCoin);
            }
        }
        if (sender.getSwapPeerData() != null && !sender.getSwapPeerData().equals(data)) {
            throw new IllegalArgumentException("Swap data differs from what the party sent before");
        }
        sender.setSwapPeerData(data);
        trade.requestPersistence();
        log.info("Got swap data from {} for {} {}", trade.getPeerRole(sender), trade.getClass().getSimpleName(), trade.getShortId());
        logIfComplete(trade);
    }

    // one line all three parties should agree on once everyone's data is in
    public static void logIfComplete(Trade trade) {
        SwapEscrow escrow = getDepositEscrow(trade);
        if (escrow == null) return;
        byte[] hash = getSecretHash(trade);
        log.info("Have all swap data for {} {}: deposit escrow {}, secret hash {}", trade.getClass().getSimpleName(), trade.getShortId(),
                Utils.HEX.encode(Sha256Hash.hash(escrow.getScript())).substring(0, 16), hash == null ? "none" : Utils.HEX.encode(hash).substring(0, 16));
    }

    private static void checkPubKey(String hex, String name) {
        byte[] key;
        try {
            key = hex == null ? null : Utils.HEX.decode(hex);
        } catch (IllegalArgumentException e) {
            key = null;
        }
        if (key == null || key.length != 33 || (key[0] != 2 && key[0] != 3)) throw new IllegalArgumentException("Invalid swap " + name + ": " + hex);
        try {
            ECKey.fromPublicOnly(key);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid swap " + name + ": " + hex);
        }
    }

    // ------------------------------------- derived -------------------------------------

    /**
     * Whether all three parties' swap data are in.
     */
    public static boolean hasAllPeerData(Trade trade) {
        return trade.getBuyer().getSwapPeerData() != null && trade.getSeller().getSwapPeerData() != null && trade.getArbitrator().getSwapPeerData() != null;
    }

    /**
     * Whether the trader's security deposit is on the swap coin's chain rather than BitcoinZ.
     */
    public static boolean isDepositOnSwapChain(Trade trade, TradePeer trader) {
        SwapPeerData data = trader.getSwapPeerData();
        return data != null && trade.getOffer().getCounterCurrencyCode().equals(data.getDepositCoin());
    }

    /**
     * The coin a trader's security deposit is in: what the arbitrator recorded with its reserve,
     * or what the trader said in its swap data, else BTCZ.
     */
    public static String getDepositCoin(TradePeer peer) {
        if (peer.getReserveCoin() != null) return peer.getReserveCoin();
        if (peer.getSwapPeerData() != null && peer.getSwapPeerData().getDepositCoin() != null) return peer.getSwapPeerData().getDepositCoin();
        return AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ;
    }

    /**
     * Whether either trader's deposit is in the swap coin, so it goes into the escrow on that coin.
     */
    public static boolean hasSwapCoinDeposit(Trade trade) {
        return !AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(getDepositCoin(trade.getMaker()))
                || !AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(getDepositCoin(trade.getTaker()));
    }

    /**
     * The address of the deposit escrow on the swap coin, which this app's node of that coin
     * then watches, so it sees both traders' deposits there.
     *
     * @throws IllegalStateException if the parties' swap data is not complete
     */
    public String watchDepositEscrow(Trade trade) {
        SwapEscrow escrow = getDepositEscrow(trade);
        if (escrow == null) throw new IllegalStateException("The swap data of trade " + trade.getShortId() + " is not complete, so it has no deposit escrow");
        SwapNodeService node = getNode(trade);
        if (node == null || !node.isReady()) throw new IllegalStateException(getCoin(trade).getDisplayName() + " node is not ready");
        String address = node.getWitnessScriptAddress(escrow.getScript());
        node.watchAddress(address);
        return address;
    }

    /**
     * The 2-of-3 deposit escrow on the swap coin's chain, once all three escrow keys are in.
     */
    @Nullable
    public static SwapEscrow getDepositEscrow(Trade trade) {
        if (!hasAllPeerData(trade)) return null;
        return new SwapEscrow(Utils.HEX.decode(trade.getBuyer().getSwapPeerData().getEscrowPubKey()),
                Utils.HEX.decode(trade.getSeller().getSwapPeerData().getEscrowPubKey()),
                Utils.HEX.decode(trade.getArbitrator().getSwapPeerData().getEscrowPubKey()));
    }

    /**
     * The hash of the swap secret, from the buyer's swap data.
     */
    @Nullable
    public static byte[] getSecretHash(Trade trade) {
        SwapPeerData buyer = trade.getBuyer().getSwapPeerData();
        return buyer == null || buyer.getSecretHash() == null ? null : Utils.HEX.decode(buyer.getSecretHash());
    }

    /**
     * Returns true if this buyer's own secret matches the hash it shared.
     */
    public static boolean ownSecretMatches(Trade trade) {
        SwapSecrets secrets = trade.getProcessModel().getSwapSecrets();
        byte[] hash = getSecretHash(trade);
        return secrets != null && secrets.getSecretBytes() != null && hash != null && Arrays.equals(SwapSecret.hash(secrets.getSecretBytes()), hash);
    }

    // ------------------------------------------- swap steps -------------------------------------------

    /**
     * How long each lock lasts before it refunds (decided for ExchangeZ): the BTCZ buyer's lock
     * of the swap coin 24 hours, since it is made first and must outlast the seller's lock by a wide
     * margin, and the seller's BTCZ lock 6 hours. (Widened from 12 hours after a review: the locks
     * count blocks on two chains, and a slow BitcoinZ chain stretches the seller's 6 hours.)
     */
    public static final Duration BUYER_LOCK_TIME = Duration.ofHours(24);
    public static final Duration SELLER_LOCK_TIME = Duration.ofHours(6);

    /**
     * The seller locks its BTCZ only while the buyer's lock has at least this long left: its own
     * lock's 6 hours, 6 more in case BitcoinZ's blocks come at half speed, and 6 more to claim the
     * swap coin once the buyer's claim reveals the secret, even with fees rising.
     */
    public static final Duration SELLER_LOCK_MIN_BUYER_TIME_LEFT = SELLER_LOCK_TIME.plusHours(12);

    /**
     * The buyer claims the BTCZ only while its own lock has at least this long left, so the seller
     * always has time to claim the swap coin with the secret the claim reveals.
     */
    public static final Duration BUYER_CLAIM_MIN_OWN_TIME_LEFT = Duration.ofHours(6);

    public static final long BTCZ_BLOCK_SECONDS = 150;

    /**
     * The buyer claims the seller's BTCZ lock after 10 confirmations (the recommended wait of 5e).
     */
    public static final int SELLER_LOCK_CLAIM_CONFIRMATIONS = 10;

    /**
     * The buyer claims only while the seller's lock has at least this many BitcoinZ blocks (about
     * 30 minutes) left before its refund height. A later claim could lose the race with the
     * seller's refund, while revealing the secret that lets the seller claim the swap coin too.
     */
    public static final long BUYER_CLAIM_MIN_BLOCKS_LEFT = 12;

    // what a lock's network fee may come to on top of its amount, in the coin's smallest units
    private static final long SWAP_COIN_LOCK_FEE_MARGIN = 10_000;

    // the seller locks only if the buyer's lock still holds more than dust after a claim fee this many times today's
    static final long CLAIM_FEE_HEADROOM = 3;
    static final long SWAP_COIN_DUST = 546;
    private static final BigInteger BTCZ_LOCK_FEE_MARGIN = BigInteger.valueOf(100_000);

    private static final long LOCK_MESSAGE_RESEND_MS = TimeUnit.MINUTES.toMillis(10);

    /**
     * The number of blocks that take about the given time.
     */
    public static long toBlocks(Duration time, long blockSeconds) {
        return (time.getSeconds() + blockSeconds - 1) / blockSeconds;
    }

    /**
     * The BTCZ buyer's lock of the swap coin: the seller claims it with the buyer's secret, or it
     * refunds to the buyer at the refund height.
     */
    public static SwapScript getBuyerLockScript(Trade trade, long refundHeight) {
        return new SwapScript(getSecretHash(trade), getSwapPubKey(trade.getSeller()), getSwapPubKey(trade.getBuyer()), refundHeight);
    }

    /**
     * The BTCZ seller's lock of its BTCZ: the buyer claims it with its secret, which reveals the
     * secret to the seller, or it refunds to the seller at the refund height.
     */
    public static SwapScript getSellerLockScript(Trade trade, long refundHeight) {
        return new SwapScript(getSecretHash(trade), getSwapPubKey(trade.getBuyer()), getSwapPubKey(trade.getSeller()), refundHeight);
    }

    private static byte[] getSwapPubKey(TradePeer trader) {
        SwapPeerData data = trader.getSwapPeerData();
        if (data == null || data.getSwapPubKey() == null) throw new IllegalStateException("A trader's swap key is missing");
        return Utils.HEX.decode(data.getSwapPubKey());
    }

    /**
     * Takes the next swap step this trader can, once the deposits are unlocked: the buyer locks
     * the swap coin; the seller, once that lock is on the chain with enough confirmations and
     * time left, locks its BTCZ. Each trader then tells the other and the arbitrator where its
     * lock is, until they acknowledge it. Called as the trade watches the chains; a step that has
     * to wait logs why, once.
     */
    public void advance(Trade trade) {
        if (!isSwap(trade) || trade instanceof ArbitratorTrade || !trade.isDepositsUnlocked() || !hasAllPeerData(trade)) return;
        if (trade.isPayoutPublished() && !hasUnsettledLock(trade)) return;
        synchronized (trade.getLock()) {
            if (trade.isBuyer()) advanceBuyer(trade);
            else advanceSeller(trade);
        }
        maybeSendLockMessages(trade);
    }

    /**
     * Whether this trader still has a swap lock to settle: its lock is out and neither its claim
     * of the other side's lock nor its refund of its own has confirmed. Until then the trade keeps
     * watching the chains, whatever happened to the deposits, and is not filed as complete: a claim
     * or refund that was sent can still lose the race to the other trader's spend.
     */
    public static boolean hasUnsettledLock(Trade trade) {
        if (!isSwap(trade) || trade instanceof ArbitratorTrade) return false;
        TradePeer self = trade.getSelf();
        SwapLock lock = self.getSwapLock();
        return lock != null && lock.isSent() && !self.isSwapSettled();
    }

    // notes that this trader's claim or refund has confirmed, so the trade has nothing left to watch
    private void markSettled(Trade trade, String what) {
        if (trade.getSelf().isSwapSettled()) return;
        trade.getSelf().setSwapSettled(true);
        persistNow(trade);
        log.info("The swap of {} {} is settled: {} confirmed", trade.getClass().getSimpleName(), trade.getShortId(), what);
    }

    // once a dispute is open or the deposits are paid out, a trader makes no new lock; locks already out are still claimed or refunded
    private static boolean isNewLockAllowed(Trade trade) {
        return !trade.isPayoutPublished() && !trade.getDisputeState().isDisputed();
    }

    private void advanceBuyer(Trade trade) {
        TradePeer self = trade.getSelf();
        SwapNodeService node = getNode(trade);
        if (node == null || !node.isReady()) {
            waitFor(trade, getCoin(trade).getDisplayName() + " node is not ready to lock the swap coin");
            return;
        }
        SwapLock lock = self.getSwapLock();
        if (lock == null && !isNewLockAllowed(trade)) {
            waitFor(trade, "The trade is in dispute or settled, so this trader does not lock");
            return;
        }
        if (lock == null) {
            long amount = trade.getVolume().getValue();
            if (node.getAvailableBalance() < amount + SWAP_COIN_LOCK_FEE_MARGIN) {
                waitFor(trade, "Not enough " + getCoin(trade).getDisplayName() + " in the app wallet to lock " + SwapCoin.toCoinString(amount));
                return;
            }
            long refundHeight = node.getBlockCount() + toBlocks(BUYER_LOCK_TIME, getCoin(trade).getBlockSeconds());
            lock = SwapLock.pending(getCoin(trade).name(), amount, refundHeight);
            saveLock(trade, lock);
        }
        if (!lock.isSent()) sendSwapCoinLock(trade, node, lock);
        if (maybeRefundSwapCoin(trade, node)) return;
        maybeClaimBtcz(trade);
    }

    /**
     * The buyer takes back its lock of the swap coin once its refund height is reached, if it
     * never claimed the seller's BTCZ: the seller did not lock, or the buyer did not claim in
     * time. Once the buyer has claimed, the swap coin is the seller's, so it never refunds.
     *
     * @return whether the buyer has refunded, so it must not claim the BTCZ
     */
    private boolean maybeRefundSwapCoin(Trade trade, SwapNodeService node) {
        TradePeer self = trade.getSelf();
        if (self.getSwapRefundTxHex() != null) {
            if (node.getConfirmations(self.getSwapRefundTxId()) > 0) markSettled(trade, "its refund");
            else rebroadcast(trade, node, self.getSwapRefundTxId(), self.getSwapRefundTxHex());
            return true;
        }
        SwapLock lock = self.getSwapLock();
        if (self.getSwapClaimTxHex() != null || node.getBlockCount() < lock.getRefundHeight()) return false;
        JsonObject txOut = node.getTxOut(lock.getTxid(), lock.getVout());
        if (txOut == null) return false; // spent: claimed by the seller, which is the swap done, or already refunded
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        String payTo = getOwnPayoutAddress(trade, lock.getCoin());
        String refundHex = SwapSpend.createRefund(getCoin(trade).getChain(), getBuyerLockScript(trade, lock.getRefundHeight()), lock.getTxid(), lock.getVout(),
                amount, node.getScriptPubKey(payTo), node.getSwapSpendFee(), trade.getProcessModel().getSwapSecrets().getSwapKey(), 0);
        saveRefund(trade, node.decodeTransaction(refundHex).get("txid").getAsString(), refundHex, amount, lock.getCoin(), payTo);
        rebroadcast(trade, node, self.getSwapRefundTxId(), self.getSwapRefundTxHex());
        return true;
    }

    // the buyer claims the seller's BTCZ lock, revealing its secret
    private void maybeClaimBtcz(Trade trade) {
        TradePeer self = trade.getSelf();
        if (self.getSwapClaimTxHex() != null) {
            long confirmations = btczWallet.getConfirmations(self.getSwapClaimTxId());
            SwapLock lock = trade.getSeller().getSwapLock();
            if (confirmations > 0) {
                markSettled(trade, "its claim");
            } else if (confirmations < 0 && btczWallet.getTxOut(lock.getTxid(), lock.getVout()) == null) {
                // the seller's lock is spent, but not by our claim, which is neither in a block nor waiting: the seller
                // refunded first. The claim can never confirm, so it is dropped and this trader refunds its own lock in time
                log.warn("The seller's BTCZ lock of {} {} was spent by another transaction before this trader's claim {} confirmed; refunding this trader's lock instead",
                        trade.getClass().getSimpleName(), trade.getShortId(), self.getSwapClaimTxId());
                self.setSwapClaimTxId(null);
                self.setSwapClaimTxHex(null);
                persistNow(trade);
                return;
            } else {
                rebroadcastBtczClaim(trade);
            }
            maybeCompletePayouts(trade);
            return;
        }
        SwapLock sellerLock = trade.getSeller().getSwapLock();
        if (sellerLock == null || !sellerLock.isSent()) {
            waitFor(trade, "Waiting for the seller's swap lock");
            return;
        }
        if (btczWallet == null) throw new IllegalStateException("No BitcoinZ wallet");
        JsonObject txOut = btczWallet.getTxOut(sellerLock.getTxid(), sellerLock.getVout());
        String problem = checkSellerLock(trade, txOut, sellerLock);
        if (problem != null) {
            waitFor(trade, problem);
            return;
        }
        long blocksLeft = sellerLock.getRefundHeight() - btczWallet.getHeight();
        if (blocksLeft < BUYER_CLAIM_MIN_BLOCKS_LEFT) {
            waitFor(trade, "The seller's lock refunds in " + blocksLeft + " blocks, too soon to claim the BTCZ safely, so this trader does not claim");
            return;
        }
        SwapNodeService node = getNode(trade);
        SwapLock ownLock = self.getSwapLock();
        if (node == null || !node.isReady()) {
            waitFor(trade, getCoin(trade).getDisplayName() + " node is not ready to check this trader's lock before claiming");
            return;
        }
        long ownBlocksLeft = ownLock.getRefundHeight() - node.getBlockCount();
        if (ownBlocksLeft * getCoin(trade).getBlockSeconds() < BUYER_CLAIM_MIN_OWN_TIME_LEFT.getSeconds()) {
            waitFor(trade, "This trader's lock refunds in " + ownBlocksLeft + " blocks, too soon for the seller to claim it after a claim of the BTCZ, so this trader does not claim");
            return;
        }

        // the claim is saved before it is broadcast, so a restart broadcasts the same claim again
        SwapSecrets secrets = trade.getProcessModel().getSwapSecrets();
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        String payTo = getOwnPayoutAddress(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        String claimHex = SwapSpend.createClaim(SwapChain.BTCZ, getSellerLockScript(trade, sellerLock.getRefundHeight()), sellerLock.getTxid(), sellerLock.getVout(),
                amount, btczWallet.getScriptPubKey(payTo), BtczFees.DEFAULT_FEE.longValueExact(), secrets.getSwapKey(), secrets.getSecretBytes(), btczWallet.getNextBlockBranchId());
        self.setSwapClaimTxId(btczWallet.decodeRawTransaction(claimHex).get("txid").getAsString());
        self.setSwapClaimTxHex(claimHex);
        persistNow(trade);
        log.info("Claiming {} BTCZ of the seller's lock for {} {} to {}, revealing the secret: {}", SwapCoin.toCoinString(amount), trade.getClass().getSimpleName(),
                trade.getShortId(), payTo, self.getSwapClaimTxId());
        rebroadcastBtczClaim(trade);
    }

    // broadcasts the buyer's claim until it confirms
    private void rebroadcastBtczClaim(Trade trade) {
        TradePeer self = trade.getSelf();
        if (btczWallet.getConfirmations(self.getSwapClaimTxId()) > 0) return;
        try {
            btczWallet.sendRawTransaction(self.getSwapClaimTxHex());
        } catch (RuntimeException e) {
            if (isAlreadyKnown(e)) return;

            // a claim signed before a BitcoinZ network upgrade is refused after it, so it is signed again
            SwapLock sellerLock = trade.getSeller().getSwapLock();
            SwapSecrets secrets = trade.getProcessModel().getSwapSecrets();
            String claimHex = signBtczSpendAgain(self.getSwapClaimTxHex(), (lockAmount, payToScriptPubKey, branchId) -> SwapSpend.createClaim(SwapChain.BTCZ,
                    getSellerLockScript(trade, sellerLock.getRefundHeight()), sellerLock.getTxid(), sellerLock.getVout(), lockAmount, payToScriptPubKey,
                    BtczFees.DEFAULT_FEE.longValueExact(), secrets.getSwapKey(), secrets.getSecretBytes(), branchId));
            if (claimHex == null) throw e;
            self.setSwapClaimTxId(btczWallet.decodeRawTransaction(claimHex).get("txid").getAsString());
            self.setSwapClaimTxHex(claimHex);
            persistNow(trade);
            log.info("Signed the BTCZ claim of {} {} again after a BitcoinZ network upgrade: {}", trade.getClass().getSimpleName(), trade.getShortId(), self.getSwapClaimTxId());
            btczWallet.sendRawTransaction(claimHex);
        }
    }

    // signs a BitcoinZ swap claim or refund
    private interface BtczSpendSigner {
        String sign(long lockAmount, byte[] payToScriptPubKey, long branchId);
    }

    /**
     * Signs a saved BitcoinZ claim or refund again, with the same lock, amount and address, under
     * the network upgrade of the next block. A BitcoinZ signature commits to the network upgrade
     * it was made under, so one made before an upgrade is refused once it is active.
     *
     * @return the spend signed again, or null if that changes nothing (its upgrade is still current)
     */
    @Nullable
    private String signBtczSpendAgain(String savedHex, BtczSpendSigner signer) {
        JsonObject output = btczWallet.decodeRawTransaction(savedHex).getAsJsonArray("vout").get(0).getAsJsonObject();
        long lockAmount = SwapCoin.toSatoshis(output.get("value")) + BtczFees.DEFAULT_FEE.longValueExact();
        byte[] payToScriptPubKey = Utils.HEX.decode(output.getAsJsonObject("scriptPubKey").get("hex").getAsString());
        String hex = signer.sign(lockAmount, payToScriptPubKey, btczWallet.getNextBlockBranchId());
        return hex.equalsIgnoreCase(savedHex) ? null : hex;
    }

    /**
     * Checks the seller's lock on the BitcoinZ chain, as the buyer does before claiming it: an
     * unspent output at the place the seller named, paying the lock with the trade's keys and
     * secret hash at the seller's refund height, of at least the trade's amount, with 10 confirmations.
     *
     * @param txOut the lock's unspent output as the node has it, or null if it has none
     * @return null if it is good, else why not (yet)
     */
    @Nullable
    public static String checkSellerLock(Trade trade, @Nullable JsonObject txOut, SwapLock sellerLock) {
        if (txOut == null) return "The seller's lock " + sellerLock.getTxid() + ":" + sellerLock.getVout() + " is not on the BitcoinZ chain, or is spent";
        byte[] expected = getSellerLockScript(trade, sellerLock.getRefundHeight()).getScriptPubKey(SwapChain.BTCZ);
        if (!Utils.HEX.encode(expected).equalsIgnoreCase(txOut.getAsJsonObject("scriptPubKey").get("hex").getAsString())) {
            return "The seller's lock does not pay the swap lock of this trade";
        }
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        if (amount < trade.getAmount().longValueExact()) return "The seller's lock holds " + amount + ", less than the trade's " + trade.getAmount();
        long confirmations = txOut.get("confirmations").getAsLong();
        if (confirmations < SELLER_LOCK_CLAIM_CONFIRMATIONS) return "The seller's lock has " + confirmations + " of " + SELLER_LOCK_CLAIM_CONFIRMATIONS + " confirmations";
        return null;
    }

    private void advanceSeller(Trade trade) {
        TradePeer self = trade.getSelf();
        SwapLock lock = self.getSwapLock();
        if (lock == null) {
            String problem = checkBeforeSellerLock(trade);
            if (problem != null) {
                waitFor(trade, problem);
                return;
            }
            if (btczWallet == null) throw new IllegalStateException("No BitcoinZ wallet");
            BigInteger amount = trade.getAmount();
            if (btczWallet.getAvailableBalance().compareTo(amount.add(BTCZ_LOCK_FEE_MARGIN)) < 0) {
                waitFor(trade, "Not enough BTCZ available to lock " + amount);
                return;
            }
            long refundHeight = btczWallet.getHeight() + toBlocks(SELLER_LOCK_TIME, BTCZ_BLOCK_SECONDS);
            lock = SwapLock.pending(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, amount.longValueExact(), refundHeight);
            saveLock(trade, lock);
        }
        if (!lock.isSent()) {
            // a lock that could not be sent before (e.g. the node was down) is sent later only if everything still allows it:
            // by then the buyer may have refunded its own lock, or its refund may be too near
            if (!isBtczLockOnChain(trade, lock)) {
                String problem = checkBeforeSellerLock(trade);
                if (problem != null) {
                    waitFor(trade, problem);
                    return;
                }
            }
            sendBtczLock(trade, lock);
        }
        if (maybeRefundBtcz(trade)) return;
        maybeClaimSwapCoin(trade);
    }

    /**
     * Checks that the seller may lock its BTCZ now: the trade is not in dispute or settled, and the
     * buyer's lock is on its chain as agreed, with enough time left before its refund.
     *
     * @return null if it may, else why not (yet)
     */
    @Nullable
    private String checkBeforeSellerLock(Trade trade) {
        if (!isNewLockAllowed(trade)) return "The trade is in dispute or settled, so this trader does not lock";
        SwapLock buyerLock = trade.getBuyer().getSwapLock();
        if (buyerLock == null || !buyerLock.isSent()) return "Waiting for the buyer's swap lock";
        SwapNodeService node = getNode(trade);
        if (node == null || !node.isReady()) return getCoin(trade).getDisplayName() + " node is not ready to check the buyer's lock";
        String problem = checkBuyerLock(trade, node, buyerLock);
        if (problem != null) return problem;
        long blocksLeft = buyerLock.getRefundHeight() - node.getBlockCount();
        if (blocksLeft * getCoin(trade).getBlockSeconds() < SELLER_LOCK_MIN_BUYER_TIME_LEFT.getSeconds()) {
            return "The buyer's lock refunds in " + blocksLeft + " blocks, too soon to lock BTCZ safely, so this trader does not lock";
        }
        // the seller must be able to claim the buyer's lock even if fees rise, or it would lock BTCZ for coins it can't take
        long claimFee = node.getSwapSpendFee() * CLAIM_FEE_HEADROOM;
        if (buyerLock.getAmount() - claimFee < SWAP_COIN_DUST) {
            return "The buyer's lock of " + SwapCoin.toCoinString(buyerLock.getAmount()) + " " + getCoin(trade).name()
                    + " is too small to claim at the current network fees, so this trader does not lock";
        }
        return null;
    }

    // whether the seller's BTCZ lock is already on its way, sent by an earlier attempt whose result was not saved
    private boolean isBtczLockOnChain(Trade trade, SwapLock lock) {
        String address = btczWallet.getScriptHashAddress(getSellerLockScript(trade, lock.getRefundHeight()).getScript());
        btczWallet.watchAddress(address);
        for (BtczUnspentOutput output : btczWallet.listUnspent(0, List.of(address))) {
            if (output.getAmount().longValueExact() == lock.getAmount()) return true;
        }
        return false;
    }

    /**
     * The seller takes back its BTCZ lock once its refund height is reached, if the buyer never
     * claimed it (so the secret never came out).
     *
     * @return whether the seller has refunded
     */
    private boolean maybeRefundBtcz(Trade trade) {
        TradePeer self = trade.getSelf();
        if (self.getSwapRefundTxHex() != null) {
            if (btczWallet.getConfirmations(self.getSwapRefundTxId()) > 0) {
                markSettled(trade, "its refund");
                return true;
            }
            if (findSecret(trade) != null) {
                // the buyer's claim beat the refund, which can now never confirm; the claim revealed the secret, so
                // this trader claims the buyer's lock instead
                log.warn("The buyer claimed the BTCZ lock of {} {} before this trader's refund {} confirmed; claiming the buyer's lock instead",
                        trade.getClass().getSimpleName(), trade.getShortId(), self.getSwapRefundTxId());
                self.setSwapRefundTxId(null);
                self.setSwapRefundTxHex(null);
                persistNow(trade);
                return false;
            }
            rebroadcastBtczRefund(trade);
            return true;
        }
        SwapLock lock = self.getSwapLock();
        if (btczWallet.getHeight() < lock.getRefundHeight()) return false;
        JsonObject txOut = btczWallet.getTxOut(lock.getTxid(), lock.getVout());
        if (txOut == null) return false; // spent: claimed by the buyer, which reveals the secret
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        String payTo = getOwnPayoutAddress(trade, lock.getCoin());
        String refundHex = SwapSpend.createRefund(SwapChain.BTCZ, getSellerLockScript(trade, lock.getRefundHeight()), lock.getTxid(), lock.getVout(), amount,
                btczWallet.getScriptPubKey(payTo), BtczFees.DEFAULT_FEE.longValueExact(), trade.getProcessModel().getSwapSecrets().getSwapKey(), btczWallet.getNextBlockBranchId());
        saveRefund(trade, btczWallet.decodeRawTransaction(refundHex).get("txid").getAsString(), refundHex, amount, lock.getCoin(), payTo);
        rebroadcastBtczRefund(trade);
        return true;
    }

    // broadcasts the seller's BTCZ refund until it confirms
    private void rebroadcastBtczRefund(Trade trade) {
        TradePeer self = trade.getSelf();
        try {
            rebroadcast(trade, null, self.getSwapRefundTxId(), self.getSwapRefundTxHex());
        } catch (RuntimeException e) {

            // a refund signed before a BitcoinZ network upgrade is refused after it, so it is signed again
            SwapLock lock = self.getSwapLock();
            String refundHex = signBtczSpendAgain(self.getSwapRefundTxHex(), (lockAmount, payToScriptPubKey, branchId) -> SwapSpend.createRefund(SwapChain.BTCZ,
                    getSellerLockScript(trade, lock.getRefundHeight()), lock.getTxid(), lock.getVout(), lockAmount, payToScriptPubKey,
                    BtczFees.DEFAULT_FEE.longValueExact(), trade.getProcessModel().getSwapSecrets().getSwapKey(), branchId));
            if (refundHex == null) throw e;
            self.setSwapRefundTxId(btczWallet.decodeRawTransaction(refundHex).get("txid").getAsString());
            self.setSwapRefundTxHex(refundHex);
            persistNow(trade);
            log.info("Signed the BTCZ refund of {} {} again after a BitcoinZ network upgrade: {}", trade.getClass().getSimpleName(), trade.getShortId(), self.getSwapRefundTxId());
            btczWallet.sendRawTransaction(refundHex);
        }
    }

    // saves a refund before it is broadcast, so a restart broadcasts the same refund again
    private void saveRefund(Trade trade, String txid, String hex, long amount, String coin, String payTo) {
        trade.getSelf().setSwapRefundTxId(txid);
        trade.getSelf().setSwapRefundTxHex(hex);
        persistNow(trade);
        log.info("Refunding {} {} of this trader's lock for {} {} to {}, its refund height reached: {}", SwapCoin.toCoinString(amount), coin,
                trade.getClass().getSimpleName(), trade.getShortId(), payTo, txid);
    }

    // broadcasts a refund until it confirms, on the swap coin's chain if a node is given, else on BitcoinZ
    private void rebroadcast(Trade trade, @Nullable SwapNodeService node, String txid, String hex) {
        if ((node != null ? node.getConfirmations(txid) : btczWallet.getConfirmations(txid)) > 0) return;
        try {
            if (node != null) node.broadcast(hex);
            else btczWallet.sendRawTransaction(hex);
        } catch (RuntimeException e) {
            if (!isAlreadyKnown(e)) throw e;
        }
    }

    // the seller reads the secret from the buyer's claim of its BTCZ lock and claims the buyer's lock of the swap coin
    private void maybeClaimSwapCoin(Trade trade) {
        TradePeer self = trade.getSelf();
        SwapNodeService node = getNode(trade);
        if (node == null || !node.isReady()) {
            waitFor(trade, getCoin(trade).getDisplayName() + " node is not ready to claim the swap coin");
            return;
        }
        if (self.getSwapClaimTxHex() != null) {
            if (node.getConfirmations(self.getSwapClaimTxId()) > 0) markSettled(trade, "its claim");
            else rebroadcastSwapCoinClaim(trade, node);
            maybeOfferPayouts(trade, node);
            return;
        }
        byte[] secret = findSecret(trade);
        if (secret == null) {
            waitFor(trade, "Waiting for the buyer to claim the BTCZ, which reveals the secret");
            return;
        }
        SwapLock buyerLock = trade.getBuyer().getSwapLock();
        JsonObject txOut = node.getTxOut(buyerLock.getTxid(), buyerLock.getVout());
        if (txOut == null) {
            waitFor(trade, "The buyer's lock " + buyerLock.getTxid() + ":" + buyerLock.getVout() + " is already spent, so there is nothing to claim");
            return;
        }

        // the claim is saved before it is broadcast, so a restart broadcasts the same claim again
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        String payTo = getOwnPayoutAddress(trade, getCoin(trade).name());
        String claimHex = SwapSpend.createClaim(getCoin(trade).getChain(), getBuyerLockScript(trade, buyerLock.getRefundHeight()), buyerLock.getTxid(), buyerLock.getVout(),
                amount, node.getScriptPubKey(payTo), node.getSwapSpendFee(), trade.getProcessModel().getSwapSecrets().getSwapKey(), secret, 0);
        self.setSwapClaimTxId(node.decodeTransaction(claimHex).get("txid").getAsString());
        self.setSwapClaimTxHex(claimHex);
        persistNow(trade);
        log.info("Claiming {} {} of the buyer's lock for {} {} to {} with the revealed secret: {}", SwapCoin.toCoinString(amount), getCoin(trade).name(),
                trade.getClass().getSimpleName(), trade.getShortId(), payTo, self.getSwapClaimTxId());
        rebroadcastSwapCoinClaim(trade, node);
    }

    // broadcasts the seller's claim until it confirms
    private void rebroadcastSwapCoinClaim(Trade trade, SwapNodeService node) {
        TradePeer self = trade.getSelf();
        if (node.getConfirmations(self.getSwapClaimTxId()) > 0) return;
        try {
            node.broadcast(self.getSwapClaimTxHex());
        } catch (RuntimeException e) {
            if (!isAlreadyKnown(e)) throw e;
        }
    }

    /**
     * The buyer's secret, as the seller learns it: from the buyer's claim of the seller's BTCZ
     * lock, found among the BitcoinZ wallet's transactions since the lock (the lock's address is
     * watched), and saved once found. Null while the lock is unspent, or if only spends without the
     * secret (this trader's own refund) are found.
     */
    @Nullable
    private byte[] findSecret(Trade trade) {
        SwapSecrets secrets = trade.getProcessModel().getSwapSecrets();
        if (secrets.getSecret() != null) return secrets.getSecretBytes();
        SwapLock lock = trade.getSelf().getSwapLock();
        if (btczWallet.getTxOut(lock.getTxid(), lock.getVout()) != null) return null;
        SwapScript script = getSellerLockScript(trade, lock.getRefundHeight());
        String ownRefund = trade.getSelf().getSwapRefundTxId();
        for (String txid : btczWallet.listTransactionIdsAfter(lock.getTxid())) {
            if (txid.equalsIgnoreCase(lock.getTxid()) || txid.equalsIgnoreCase(ownRefund)) continue;
            String hex = btczWallet.getTransactionHex(txid);
            JsonArray inputs = btczWallet.decodeRawTransaction(hex).getAsJsonArray("vin");
            for (int i = 0; i < inputs.size(); i++) {
                JsonObject input = inputs.get(i).getAsJsonObject();
                if (!input.has("txid") || !lock.getTxid().equalsIgnoreCase(input.get("txid").getAsString()) || input.get("vout").getAsInt() != lock.getVout()) continue;
                byte[] secret = SwapSpend.findSecret(script, btczWallet.getInputPushes(hex, i));
                if (secret == null) {
                    log.warn("The seller's BTCZ lock of {} {} was spent by {} without the secret", trade.getClass().getSimpleName(), trade.getShortId(), txid);
                    continue;
                }
                trade.getProcessModel().setSwapSecrets(new SwapSecrets(secrets.getSwapPrivKey(), secrets.getEscrowPrivKey(), Utils.HEX.encode(secret)));
                persistNow(trade);
                log.info("Read the secret of {} {} from the buyer's claim {}", trade.getClass().getSimpleName(), trade.getShortId(), txid);
                return secret;
            }
        }
        return null;
    }

    // ------------------------------------------- deposits back -------------------------------------------

    /**
     * The buyer accepts a swap coin payout fee of up to 3 times its own estimate for it, or 5,000
     * of the coin's smallest units if that is more, since fee estimates differ between nodes.
     */
    public static final long MAX_PAYOUT_FEE_MULTIPLE = 3;
    public static final long MIN_PAYOUT_FEE_ALLOWANCE = 5_000;

    private static final long PAYOUT_MESSAGE_RESEND_MS = TimeUnit.MINUTES.toMillis(10);
    private final Map<String, Long> payoutMessageSentTimes = new ConcurrentHashMap<>();

    /**
     * The traders whose deposits are in a coin (BTCZ, or the swap coin), maker first.
     */
    public static List<TradePeer> getDepositors(Trade trade, String coin) {
        List<TradePeer> depositors = new ArrayList<>();
        for (TradePeer trader : List.of(trade.getMaker(), trade.getTaker())) {
            if (coin.equals(getDepositCoin(trader))) depositors.add(trader);
        }
        return depositors;
    }

    // where a trader's deposit comes back: its payout address in the contract, in its deposit coin
    // where a trader's returned trade bond in a coin goes: its address in that coin from its swap data (its own
    // address if it set one), else its payout address in the contract, which also took its reserve's change
    private static String getPayoutAddress(Trade trade, TradePeer trader, String coin) {
        String address = trader.getSwapPeerData() == null ? null : trader.getSwapPeerData().getAddress(coin);
        if (address != null) return address;
        return trader == trade.getBuyer() ? trade.getContract().getBuyerPayoutAddressString() : trade.getContract().getSellerPayoutAddressString();
    }

    // each depositor's escrow amount less an even share of the payout's network fee, the first depositor paying any remainder
    private static List<Long> getPayoutAmounts(Trade trade, List<TradePeer> depositors, String coin, long fee) {
        List<Long> amounts = new ArrayList<>();
        long share = fee / depositors.size();
        for (int i = 0; i < depositors.size(); i++) {
            TradePeer depositor = depositors.get(i);
            long escrowAmount = BtczTradeService.getSwapEscrowAmount(trade.getOffer().getOfferPayload(), trade.getAmount(), trade.getPrice(),
                    depositor == trade.getBuyer(), coin).longValueExact();
            long amount = escrowAmount - share - (i == 0 ? fee % depositors.size() : 0);
            if (amount <= 0 || (!AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin) && SwapAmounts.isDust(BigInteger.valueOf(amount)))) {
                throw new IllegalStateException("A deposit of " + escrowAmount + " cannot pay its share of a " + fee + " payout fee");
            }
            amounts.add(amount);
        }
        return amounts;
    }

    /**
     * The BitcoinZ escrow's payout: each trader whose deposit is in BTCZ gets it back, less an
     * even share of the network fee.
     */
    public static Map<String, BigInteger> getBtczPayoutOutputs(Trade trade) {
        List<TradePeer> depositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        List<Long> amounts = getPayoutAmounts(trade, depositors, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, BtczFees.DEFAULT_FEE.longValueExact());
        Map<String, BigInteger> outputs = new LinkedHashMap<>();
        for (int i = 0; i < depositors.size(); i++) outputs.merge(getPayoutAddress(trade, depositors.get(i), AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ), BigInteger.valueOf(amounts.get(i)), BigInteger::add);
        return outputs;
    }

    private static List<String> getDepositTxids(List<TradePeer> depositors) {
        List<String> txids = new ArrayList<>();
        for (TradePeer depositor : depositors) txids.add(Objects.requireNonNull(depositor.getDepositTxHash(), "A deposit's id is unknown"));
        return txids;
    }

    /**
     * The swap coin escrow's payout, as every party builds it from the trade's data and the fee:
     * it spends each deposit's escrow output, maker's first, and pays each trader whose deposit is
     * in the swap coin its deposit back, less an even share of the fee.
     */
    public SwapEscrowPayout getSwapCoinPayout(Trade trade, SwapNodeService node, long fee) {
        String coin = getCoin(trade).name();
        List<TradePeer> depositors = getDepositors(trade, coin);
        SwapEscrow escrow = Objects.requireNonNull(getDepositEscrow(trade), "No deposit escrow");
        List<Long> amounts = getPayoutAmounts(trade, depositors, coin, fee);
        List<SwapEscrowPayout.Output> outputs = new ArrayList<>();
        for (int i = 0; i < depositors.size(); i++) outputs.add(new SwapEscrowPayout.Output(node.getScriptPubKey(getPayoutAddress(trade, depositors.get(i), coin)), amounts.get(i)));
        return new SwapEscrowPayout(escrow, getSwapCoinEscrowOutputs(trade, node), outputs);
    }

    // each swap coin deposit's escrow output, maker's first
    private List<SwapOutput> getSwapCoinEscrowOutputs(Trade trade, SwapNodeService node) {
        String coin = getCoin(trade).name();
        SwapEscrow escrow = Objects.requireNonNull(getDepositEscrow(trade), "No deposit escrow");
        String escrowScript = Utils.HEX.encode(escrow.getScriptPubKey());
        List<SwapOutput> escrowOutputs = new ArrayList<>();
        for (TradePeer depositor : getDepositors(trade, coin)) {
            String hex = depositor.getDepositTxHex() != null ? depositor.getDepositTxHex() : node.getTransactionHex(depositor.getDepositTxHash());
            JsonArray outputs = node.decodeTransaction(hex).getAsJsonArray("vout");
            SwapOutput escrowOutput = null;
            for (int i = 0; i < outputs.size(); i++) {
                JsonObject output = outputs.get(i).getAsJsonObject();
                String script = output.getAsJsonObject("scriptPubKey").get("hex").getAsString();
                if (escrowScript.equalsIgnoreCase(script)) escrowOutput = new SwapOutput(depositor.getDepositTxHash(), i, script, SwapCoin.toSatoshis(output.get("value")), 0);
            }
            if (escrowOutput == null) throw new IllegalStateException("A " + coin + " deposit does not pay the escrow");
            escrowOutputs.add(escrowOutput);
        }
        return escrowOutputs;
    }

    // a fee for the swap coin escrow's payout: about one claim's fee per input and output
    private static long estimatePayoutFee(SwapNodeService node, int depositors) {
        return node.getSwapSpendFee() * (depositors + 1);
    }

    // the seller, once its claim of the swap coin confirms, signs the deposits' payouts and sends them to the buyer
    private void maybeOfferPayouts(Trade trade, SwapNodeService node) {
        ProcessModel processModel = trade.getProcessModel();
        if (processModel.getSwapPayoutOffer() == null) {
            if (node.getConfirmations(trade.getSelf().getSwapClaimTxId()) < 1) {
                waitFor(trade, "Waiting for this trader's claim of the swap coin to confirm before paying the deposits back");
                return;
            }
            String btczPayoutHex = null;
            List<TradePeer> btczDepositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
            if (!btczDepositors.isEmpty()) {
                btczPayoutHex = processModel.getBtczTradeService().createAndSignPayout(getDepositTxids(btczDepositors), processModel.getMultisigAddress(),
                        getBtczPayoutOutputs(trade), BtczFees.DEFAULT_FEE).getHex();
            }
            long fee = 0;
            List<byte[]> signatures = new ArrayList<>();
            List<TradePeer> coinDepositors = getDepositors(trade, getCoin(trade).name());
            if (!coinDepositors.isEmpty()) {
                fee = estimatePayoutFee(node, coinDepositors.size());
                signatures = getSwapCoinPayout(trade, node, fee).sign(processModel.getSwapSecrets().getEscrowKey());
            }
            processModel.setSwapPayoutOffer(new SwapPayoutOffer(btczPayoutHex, fee, signatures));
            persistNow(trade);
            log.info("Signed the deposits' payouts of {} {} for the buyer: BitcoinZ {}, {} {}", trade.getClass().getSimpleName(), trade.getShortId(),
                    btczPayoutHex != null, getCoin(trade).name(), !signatures.isEmpty());
        }
        if (processModel.isSwapPayoutMessageAcked()) return;
        Long sent = payoutMessageSentTimes.get(trade.getId());
        if (sent != null && System.currentTimeMillis() - sent < PAYOUT_MESSAGE_RESEND_MS) return;
        payoutMessageSentTimes.put(trade.getId(), System.currentTimeMillis());
        trade.getProtocol().sendSwapPayoutMessage();
    }

    /**
     * Keeps the deposits' payouts the seller signed, as the buyer does when they arrive: a
     * BitcoinZ payout if a deposit is in BTCZ, swap coin signatures if one is in the swap coin.
     * They are checked when the buyer signs them.
     */
    public void applyPayoutOffer(Trade trade, SwapPayoutOffer offer) {
        if (!isSwap(trade)) throw new IllegalArgumentException("Not a swap trade");
        boolean btczDeposits = !getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ).isEmpty();
        boolean coinDeposits = !getDepositors(trade, getCoin(trade).name()).isEmpty();
        if (btczDeposits != (offer.getBtczPayoutTxHex() != null)) throw new IllegalArgumentException("The payouts do not match the BTCZ deposits");
        if (coinDeposits == offer.getSwapCoinPayoutSignatures().isEmpty()) throw new IllegalArgumentException("The payouts do not match the " + getCoin(trade).name() + " deposits");
        ProcessModel processModel = trade.getProcessModel();
        if (!processModel.getSwapPayoutTxIds().isEmpty()) {
            log.info("Already paid the deposits of {} {} back, ignoring the seller's payouts", trade.getClass().getSimpleName(), trade.getShortId());
            return;
        }
        processModel.setSwapPayoutOffer(offer);
        log.info("Got the deposits' payouts of {} {} from the seller", trade.getClass().getSimpleName(), trade.getShortId());
    }

    // the buyer, once its claim of the BTCZ confirms, checks and adds its signature to the seller's payouts and broadcasts them
    private void maybeCompletePayouts(Trade trade) {
        ProcessModel processModel = trade.getProcessModel();
        if (!processModel.getSwapPayoutTxIds().isEmpty()) return;
        SwapPayoutOffer offer = processModel.getSwapPayoutOffer();
        if (offer == null) {
            waitFor(trade, "Waiting for the seller's payouts of the deposits");
            return;
        }
        if (btczWallet.getConfirmations(trade.getSelf().getSwapClaimTxId()) < 1) {
            waitFor(trade, "Waiting for this trader's claim of the BTCZ to confirm before paying the deposits back");
            return;
        }
        List<String> ids = new ArrayList<>();
        List<String> hexes = new ArrayList<>();
        BtczTradeService tradeService = processModel.getBtczTradeService();
        List<TradePeer> btczDepositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        if (!btczDepositors.isEmpty()) {
            BtczSignResult signed = tradeService.checkAndSignPayout(offer.getBtczPayoutTxHex(), getDepositTxids(btczDepositors), processModel.getMultisigAddress(),
                    getBtczPayoutOutputs(trade), BtczFees.DEFAULT_FEE);
            if (!signed.isComplete()) throw new IllegalArgumentException("The BitcoinZ payout is not complete with this trader's signature: " + signed.getErrors());
            ids.add(tradeService.getTxid(signed.getHex()));
            hexes.add(signed.getHex());
        }
        List<TradePeer> coinDepositors = getDepositors(trade, getCoin(trade).name());
        SwapNodeService node = getNode(trade);
        if (!coinDepositors.isEmpty()) {
            if (node == null || !node.isReady()) {
                waitFor(trade, getCoin(trade).getDisplayName() + " node is not ready to pay the deposits back");
                return;
            }
            long maxFee = Math.max(MAX_PAYOUT_FEE_MULTIPLE * estimatePayoutFee(node, coinDepositors.size()), MIN_PAYOUT_FEE_ALLOWANCE);
            if (offer.getSwapCoinPayoutFee() <= 0 || offer.getSwapCoinPayoutFee() > maxFee) {
                throw new IllegalArgumentException("The seller's " + getCoin(trade).name() + " payout fee of " + offer.getSwapCoinPayoutFee() + " is not between 1 and " + maxFee);
            }
            SwapEscrowPayout payout = getSwapCoinPayout(trade, node, offer.getSwapCoinPayoutFee());
            byte[] sellerKey = Utils.HEX.decode(trade.getSeller().getSwapPeerData().getEscrowPubKey());
            if (!payout.verify(sellerKey, offer.getSwapCoinPayoutSignatures())) throw new IllegalArgumentException("The seller's signatures do not sign the expected " + getCoin(trade).name() + " payout");
            ECKey ownKey = processModel.getSwapSecrets().getEscrowKey();
            Map<byte[], List<byte[]>> signatures = new LinkedHashMap<>();
            signatures.put(ownKey.getPubKey(), payout.sign(ownKey));
            signatures.put(sellerKey, offer.getSwapCoinPayoutSignatures());
            String hex = payout.complete(signatures);
            ids.add(node.decodeTransaction(hex).get("txid").getAsString());
            hexes.add(hex);
        }

        // saved before they are broadcast, then broadcast until they confirm (getPayoutConfirmations())
        processModel.setSwapPayoutTxIds(ids);
        processModel.setSwapPayoutTxHexes(hexes);
        persistNow(trade);
        log.info("Paying the deposits of {} {} back: {}", trade.getClass().getSimpleName(), trade.getShortId(), ids);
        broadcastPayouts(trade);
    }

    // broadcasts the known payouts each on its chain, BitcoinZ's first; a payout a node already has is fine
    private void broadcastPayouts(Trade trade) {
        ProcessModel processModel = trade.getProcessModel();
        List<String> hexes = processModel.getSwapPayoutTxHexes();
        boolean btczFirst = !getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ).isEmpty();
        for (int i = 0; i < hexes.size(); i++) {
            try {
                if (i == 0 && btczFirst) processModel.getBtczTradeService().broadcast(hexes.get(i));
                else getNode(trade).broadcast(hexes.get(i));
            } catch (RuntimeException e) {
                if (!isAlreadyKnown(e)) throw e;
            }
        }
    }

    /**
     * How far the deposits' payouts are confirmed, as every party follows them: the fewest
     * confirmations among them, counted as BitcoinZ confirmations as for deposits
     * (SwapCoin.toBtczConfirmations()). A party that did not broadcast them finds them as spends
     * of the escrows it watches. Null until all are found; one a node no longer knows is broadcast again.
     */
    @Nullable
    public Long getPayoutConfirmations(Trade trade) {
        ProcessModel processModel = trade.getProcessModel();
        BtczTradeService tradeService = processModel.getBtczTradeService();
        List<TradePeer> btczDepositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        List<TradePeer> coinDepositors = getDepositors(trade, getCoin(trade).name());
        SwapNodeService node = getNode(trade);
        if (!coinDepositors.isEmpty() && (node == null || !node.isReady())) return null;

        // find payouts this party did not broadcast; a trader looks only once it has claimed, since payouts come after both claims
        if (processModel.getSwapPayoutTxIds().isEmpty()) {
            boolean disputed = trade.getDisputeState().ordinal() >= Trade.DisputeState.DISPUTE_OPENED.ordinal();
            if (!(trade instanceof ArbitratorTrade) && trade.getSelf().getSwapClaimTxId() == null && !disputed) return null;
            List<String> ids = new ArrayList<>();
            List<String> hexes = new ArrayList<>();
            if (!btczDepositors.isEmpty()) {
                Optional<String> spend = tradeService.findEscrowSpend(getDepositTxids(btczDepositors), processModel.getMultisigAddress());
                if (spend.isEmpty()) return null;
                ids.add(tradeService.getTxid(spend.get()));
                hexes.add(spend.get());
            }
            if (!coinDepositors.isEmpty()) {
                SwapOutput escrowOutput = getSwapCoinEscrowOutputs(trade, node).get(0);
                if (node.getTxOut(escrowOutput.getTxid(), escrowOutput.getVout()) != null) return null;
                Optional<String> spend = node.findSpendingTransaction(escrowOutput.getTxid(), escrowOutput.getVout());
                if (spend.isEmpty()) return null;
                ids.add(node.decodeTransaction(spend.get()).get("txid").getAsString());
                hexes.add(spend.get());
            }
            processModel.setSwapPayoutTxIds(ids);
            processModel.setSwapPayoutTxHexes(hexes);
            trade.requestPersistence();
            log.info("Found the deposits' payouts of {} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), ids);
        }

        // their confirmations, broadcasting again one a node no longer knows
        List<String> ids = processModel.getSwapPayoutTxIds();
        long confirmations = Long.MAX_VALUE;
        for (int i = 0; i < ids.size(); i++) {
            boolean onBtcz = i == 0 && !btczDepositors.isEmpty();
            long txConfirmations = onBtcz ? tradeService.getConfirmations(ids.get(i)) : node.getConfirmations(ids.get(i));
            if (txConfirmations < 0) {
                broadcastPayouts(trade);
                txConfirmations = onBtcz ? tradeService.getConfirmations(ids.get(i)) : node.getConfirmations(ids.get(i));
            }
            confirmations = Math.min(confirmations, onBtcz ? txConfirmations : getCoin(trade).toBtczConfirmations(txConfirmations));
        }
        return confirmations;
    }

    // ------------------------------------------- disputes -------------------------------------------

    /**
     * What a dispute ruling pays from one escrow: the escrow's balance split between the traders
     * in the ruling's proportion (a swap's escrows hold only the deposits, so a ruling counts
     * the deposits alone, see CoreDisputesService), each to its address on that chain from its
     * swap data, less the network fee, paid by the side the ruling names (or half each, the other
     * side paying what a share cannot). A share too small to send goes to the other trader.
     *
     * @throws IllegalArgumentException if the ruling pays nothing, or a share cannot pay its fee
     */
    public static Map<String, Long> getDisputePayoutOutputs(Trade trade, String coin, long escrowTotal, long fee, DisputeResult result) {
        BigInteger buyerRuling = result.getBuyerPayoutAmountBeforeCost();
        BigInteger sellerRuling = result.getSellerPayoutAmountBeforeCost();
        BigInteger rulingTotal = buyerRuling.add(sellerRuling);
        if (rulingTotal.signum() <= 0) throw new IllegalArgumentException("The ruling pays nothing");
        long buyerShare = BigInteger.valueOf(escrowTotal).multiply(buyerRuling).divide(rulingTotal).longValueExact();
        long sellerShare = escrowTotal - buyerShare;
        long buyerFee;
        if (buyerShare == 0) buyerFee = 0;
        else if (sellerShare == 0) buyerFee = fee;
        else if (result.getSubtractFeeFrom() == DisputeResult.SubtractFeeFrom.BUYER_ONLY) buyerFee = Math.min(fee, buyerShare);
        else if (result.getSubtractFeeFrom() == DisputeResult.SubtractFeeFrom.SELLER_ONLY) buyerFee = fee - Math.min(fee, sellerShare);
        else buyerFee = Math.min(Math.max(fee / 2, fee - sellerShare), buyerShare); // half each, or what the smaller share cannot pay
        long buyerAmount = buyerShare - buyerFee;
        long sellerAmount = sellerShare - (fee - buyerFee);
        if (buyerAmount < 0 || sellerAmount < 0) throw new IllegalArgumentException("A share of the " + coin + " escrow cannot pay its part of the " + fee + " fee");
        boolean btcz = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin);
        if (buyerAmount > 0 && (btcz ? BtczFees.isDust(BigInteger.valueOf(buyerAmount)) : SwapAmounts.isDust(BigInteger.valueOf(buyerAmount))) && sellerAmount > 0) {
            sellerAmount += buyerAmount;
            buyerAmount = 0;
        }
        if (sellerAmount > 0 && (btcz ? BtczFees.isDust(BigInteger.valueOf(sellerAmount)) : SwapAmounts.isDust(BigInteger.valueOf(sellerAmount))) && buyerAmount > 0) {
            buyerAmount += sellerAmount;
            sellerAmount = 0;
        }
        Map<String, Long> outputs = new LinkedHashMap<>();
        if (buyerAmount > 0) outputs.put(getDisputePayoutAddress(trade.getBuyer(), coin), buyerAmount);
        if (sellerAmount > 0) outputs.merge(getDisputePayoutAddress(trade.getSeller(), coin), sellerAmount, Long::sum);
        return outputs;
    }

    private static String getDisputePayoutAddress(TradePeer trader, String coin) {
        String address = trader.getSwapPeerData() == null ? null : trader.getSwapPeerData().getAddress(coin);
        if (address == null) throw new IllegalStateException("A trader has no " + coin + " address for a dispute payout");
        return address;
    }

    // the BTCZ deposits' total in the BitcoinZ escrow
    private static long getBtczEscrowTotal(Trade trade) {
        long total = 0;
        for (TradePeer depositor : getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ)) {
            total += BtczTradeService.getSwapEscrowAmount(trade.getOffer().getOfferPayload(), trade.getAmount(), trade.getPrice(),
                    depositor == trade.getBuyer(), AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ).longValueExact();
        }
        return total;
    }

    private static Map<String, BigInteger> toBigIntegers(Map<String, Long> amounts) {
        Map<String, BigInteger> converted = new LinkedHashMap<>();
        amounts.forEach((address, amount) -> converted.put(address, BigInteger.valueOf(amount)));
        return converted;
    }

    // the ruling's payout of the swap coin's escrow, as the arbitrator and the trader both build it
    private SwapEscrowPayout getSwapCoinDisputePayout(Trade trade, SwapNodeService node, long fee, DisputeResult result) {
        List<SwapOutput> inputs = getSwapCoinEscrowOutputs(trade, node);
        long total = 0;
        for (SwapOutput input : inputs) total += input.getSatoshis();
        List<SwapEscrowPayout.Output> outputs = new ArrayList<>();
        for (Map.Entry<String, Long> output : getDisputePayoutOutputs(trade, getCoin(trade).name(), total, fee, result).entrySet()) {
            outputs.add(new SwapEscrowPayout.Output(node.getScriptPubKey(output.getKey()), output.getValue()));
        }
        return new SwapEscrowPayout(Objects.requireNonNull(getDepositEscrow(trade), "No deposit escrow"), inputs, outputs);
    }

    /**
     * The payouts of a swap's escrows a dispute ruling calls for, signed by the arbitrator: the
     * BitcoinZ escrow's as a transaction, the swap coin escrow's as signatures with its fee. The
     * trader who receives them adds its signatures and broadcasts them.
     */
    public SwapPayoutOffer createDisputePayouts(Trade trade, DisputeResult result) {
        ProcessModel processModel = trade.getProcessModel();
        String btczHex = null;
        List<TradePeer> btczDepositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        if (!btczDepositors.isEmpty()) {
            Map<String, Long> outputs = getDisputePayoutOutputs(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, getBtczEscrowTotal(trade),
                    BtczFees.DEFAULT_FEE.longValueExact(), result);
            btczHex = processModel.getBtczTradeService().createAndSignDisputePayout(getDepositTxids(btczDepositors), processModel.getMultisigAddress(),
                    toBigIntegers(outputs), BtczFees.DEFAULT_FEE).getHex();
        }
        long fee = 0;
        List<byte[]> signatures = new ArrayList<>();
        List<TradePeer> coinDepositors = getDepositors(trade, getCoin(trade).name());
        if (!coinDepositors.isEmpty()) {
            SwapNodeService node = getNode(trade);
            if (node == null || !node.isReady()) throw new IllegalStateException(getCoin(trade).getDisplayName() + " node is not ready to pay out the " + getCoin(trade).name() + " deposits");
            fee = estimatePayoutFee(node, coinDepositors.size());
            signatures = getSwapCoinDisputePayout(trade, node, fee, result).sign(processModel.getSwapSecrets().getEscrowKey());
        }
        log.info("Signed the dispute payouts of {} {}: BitcoinZ {}, {} {}", trade.getClass().getSimpleName(), trade.getShortId(), btczHex != null,
                getCoin(trade).name(), !signatures.isEmpty());
        return new SwapPayoutOffer(btczHex, fee, signatures);
    }

    /**
     * Checks the arbitrator's payouts of a swap's escrows against its ruling, adds this trader's
     * signatures and broadcasts them, as the trader does when the dispute closes. Payouts already
     * published (by the other trader) are found and followed instead (getPayoutConfirmations()).
     *
     * @return the payouts' ids, BitcoinZ's first, or empty if they were already published
     */
    public List<String> completeDisputePayouts(Trade trade, DisputeResult result, SwapPayoutOffer offer) {
        ProcessModel processModel = trade.getProcessModel();
        if (!processModel.getSwapPayoutTxIds().isEmpty()) {
            broadcastPayouts(trade);
            return processModel.getSwapPayoutTxIds();
        }
        BtczTradeService tradeService = processModel.getBtczTradeService();
        List<TradePeer> btczDepositors = getDepositors(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        List<TradePeer> coinDepositors = getDepositors(trade, getCoin(trade).name());
        SwapNodeService node = getNode(trade);
        if (!coinDepositors.isEmpty() && (node == null || !node.isReady())) throw new IllegalStateException(getCoin(trade).getDisplayName() + " node is not ready");

        // the other trader may have published the ruling's payouts already
        if (!btczDepositors.isEmpty() && tradeService.findEscrowSpend(getDepositTxids(btczDepositors), processModel.getMultisigAddress()).isPresent()) return List.of();
        if (!coinDepositors.isEmpty()) {
            SwapOutput escrowOutput = getSwapCoinEscrowOutputs(trade, node).get(0);
            if (node.getTxOut(escrowOutput.getTxid(), escrowOutput.getVout()) == null) return List.of();
        }

        List<String> ids = new ArrayList<>();
        List<String> hexes = new ArrayList<>();
        if (!btczDepositors.isEmpty()) {
            if (offer.getBtczPayoutTxHex() == null) throw new IllegalArgumentException("The ruling has no BitcoinZ payout");
            Map<String, Long> outputs = getDisputePayoutOutputs(trade, AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, getBtczEscrowTotal(trade),
                    BtczFees.DEFAULT_FEE.longValueExact(), result);
            BtczSignResult signed = tradeService.checkAndSignDisputePayout(offer.getBtczPayoutTxHex(), getDepositTxids(btczDepositors), processModel.getMultisigAddress(),
                    toBigIntegers(outputs), BtczFees.DEFAULT_FEE);
            if (!signed.isComplete()) throw new IllegalArgumentException("The BitcoinZ dispute payout is not complete with this trader's signature: " + signed.getErrors());
            ids.add(tradeService.getTxid(signed.getHex()));
            hexes.add(signed.getHex());
        }
        if (!coinDepositors.isEmpty()) {
            long maxFee = Math.max(MAX_PAYOUT_FEE_MULTIPLE * estimatePayoutFee(node, coinDepositors.size()), MIN_PAYOUT_FEE_ALLOWANCE);
            if (offer.getSwapCoinPayoutFee() <= 0 || offer.getSwapCoinPayoutFee() > maxFee) {
                throw new IllegalArgumentException("The arbitrator's " + getCoin(trade).name() + " payout fee of " + offer.getSwapCoinPayoutFee() + " is not between 1 and " + maxFee);
            }
            SwapEscrowPayout payout = getSwapCoinDisputePayout(trade, node, offer.getSwapCoinPayoutFee(), result);
            byte[] arbitratorKey = Utils.HEX.decode(trade.getArbitrator().getSwapPeerData().getEscrowPubKey());
            if (!payout.verify(arbitratorKey, offer.getSwapCoinPayoutSignatures())) {
                throw new IllegalArgumentException("The arbitrator's signatures do not sign the " + getCoin(trade).name() + " payout its ruling calls for");
            }
            ECKey ownKey = processModel.getSwapSecrets().getEscrowKey();
            Map<byte[], List<byte[]>> signatures = new LinkedHashMap<>();
            signatures.put(ownKey.getPubKey(), payout.sign(ownKey));
            signatures.put(arbitratorKey, offer.getSwapCoinPayoutSignatures());
            String hex = payout.complete(signatures);
            ids.add(node.decodeTransaction(hex).get("txid").getAsString());
            hexes.add(hex);
        }
        processModel.setSwapPayoutTxIds(ids);
        processModel.setSwapPayoutTxHexes(hexes);
        persistNow(trade);
        log.info("Paying out the deposits of {} {} as the dispute ruling says: {}", trade.getClass().getSimpleName(), trade.getShortId(), ids);
        broadcastPayouts(trade);
        return ids;
    }

    // a node refusing a transaction it already has, in its mempool or chain
    private static boolean isAlreadyKnown(RuntimeException e) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return message.contains("already");
    }

    /**
     * Checks the buyer's lock on the swap coin's chain, as the seller does before locking BTCZ:
     * an unspent output at the place the buyer named, paying the lock with the trade's keys and
     * secret hash at the buyer's refund height, of at least the trade's volume, with the coin's
     * lock confirmations (2 Bitcoin, 6 Litecoin).
     *
     * @return null if it is good, else why not (yet)
     */
    @Nullable
    public static String checkBuyerLock(Trade trade, SwapNodeService node, SwapLock buyerLock) {
        SwapCoin coin = getCoin(trade);
        JsonObject txOut = node.getTxOut(buyerLock.getTxid(), buyerLock.getVout());
        if (txOut == null) return "The buyer's lock " + buyerLock.getTxid() + ":" + buyerLock.getVout() + " is not on the " + coin.getDisplayName() + " chain, or is spent";
        byte[] expected = getBuyerLockScript(trade, buyerLock.getRefundHeight()).getScriptPubKey(coin.getChain());
        if (!Utils.HEX.encode(expected).equalsIgnoreCase(txOut.getAsJsonObject("scriptPubKey").get("hex").getAsString())) {
            return "The buyer's lock does not pay the swap lock of this trade";
        }
        long amount = SwapCoin.toSatoshis(txOut.get("value"));
        if (amount < trade.getVolume().getValue()) return "The buyer's lock holds " + amount + ", less than the trade's " + trade.getVolume().getValue();
        long confirmations = txOut.get("confirmations").getAsLong();
        if (confirmations < coin.getLockConfirmations()) return "The buyer's lock has " + confirmations + " of " + coin.getLockConfirmations() + " confirmations";
        return null;
    }

    // saves the lock before its coins are sent, so a restart finds the lock instead of sending again
    private void saveLock(Trade trade, SwapLock lock) {
        trade.getSelf().setSwapLock(lock);
        trade.getSelf().setSwapLockMessageAcked(false);
        trade.getTradePeer().setSwapLockMessageAcked(false);
        trade.getArbitrator().setSwapLockMessageAcked(false);
        persistNow(trade);
    }

    private void sendSwapCoinLock(Trade trade, SwapNodeService node, SwapLock lock) {
        String address = node.getWitnessScriptAddress(getBuyerLockScript(trade, lock.getRefundHeight()).getScript());
        node.watchAddress(address);
        String txid = null;
        int vout = -1;
        for (SwapOutput output : node.getWatchedOutputs(address, 0)) {
            if (output.getSatoshis() == lock.getAmount()) {
                txid = output.getTxid();
                vout = output.getVout();
                log.info("Found the {} swap lock already sent for {} {}: {}:{}", lock.getCoin(), trade.getClass().getSimpleName(), trade.getShortId(), txid, vout);
            }
        }
        if (txid == null) {
            txid = node.send(address, lock.getAmount());
            vout = findOutput(node.getOutputAddresses(node.getTransactionHex(txid)), address);
        }
        sent(trade, lock.sent(txid, vout), address);
    }

    private void sendBtczLock(Trade trade, SwapLock lock) {
        SwapScript script = getSellerLockScript(trade, lock.getRefundHeight());
        String address = btczWallet.getScriptHashAddress(script.getScript());
        btczWallet.watchAddress(address);
        String txid = null;
        int vout = -1;
        for (BtczUnspentOutput output : btczWallet.listUnspent(0, List.of(address))) {
            if (output.getAmount().longValueExact() == lock.getAmount()) {
                txid = output.getTxid();
                vout = output.getVout();
                log.info("Found the BTCZ swap lock already sent for {} {}: {}:{}", trade.getClass().getSimpleName(), trade.getShortId(), txid, vout);
            }
        }
        if (txid == null) {
            txid = btczWallet.send(address, BigInteger.valueOf(lock.getAmount()));
            String scriptPubKey = Utils.HEX.encode(script.getScriptPubKey(SwapChain.BTCZ));
            JsonArray outputs = btczWallet.decodeRawTransaction(btczWallet.getTransactionHex(txid)).getAsJsonArray("vout");
            for (int i = 0; i < outputs.size(); i++) {
                if (scriptPubKey.equalsIgnoreCase(outputs.get(i).getAsJsonObject().getAsJsonObject("scriptPubKey").get("hex").getAsString())) vout = i;
            }
        }
        sent(trade, lock.sent(txid, vout), address);
    }

    private static int findOutput(List<String> outputAddresses, String address) {
        int vout = outputAddresses.indexOf(address);
        if (vout < 0) throw new IllegalStateException("The lock transaction does not pay the lock address " + address);
        return vout;
    }

    private void sent(Trade trade, SwapLock lock, String address) {
        if (lock.getVout() < 0) throw new IllegalStateException("Could not find the swap lock's output in " + lock.getTxid());
        trade.getSelf().setSwapLock(lock);
        persistNow(trade);
        lastWaits.remove(trade.getId());
        log.info("Locked {} {} for {} {} at {} ({}:{}), refundable from height {}", SwapCoin.toCoinString(lock.getAmount()), lock.getCoin(),
                trade.getClass().getSimpleName(), trade.getShortId(), address, lock.getTxid(), lock.getVout(), lock.getRefundHeight());
        lockMessageSentTimes.remove(trade.getId());
    }

    // tells the other trader and the arbitrator about this trader's lock, until they acknowledge it
    private void maybeSendLockMessages(Trade trade) {
        SwapLock lock = trade.getSelf().getSwapLock();
        if (lock == null || !lock.isSent()) return;
        if (trade.getTradePeer().isSwapLockMessageAcked() && trade.getArbitrator().isSwapLockMessageAcked()) return;
        Long sent = lockMessageSentTimes.get(trade.getId());
        if (sent != null && System.currentTimeMillis() - sent < LOCK_MESSAGE_RESEND_MS) return;
        lockMessageSentTimes.put(trade.getId(), System.currentTimeMillis());
        trade.getProtocol().sendSwapLockMessages();
    }

    /**
     * Keeps the other trader's swap lock, as the other trader and the arbitrator do when told of
     * it: the buyer's lock is of the swap coin and at least the trade's volume, the seller's of
     * BTCZ and at least the trade's amount. Whether it is really on the chain is checked before
     * relying on it. A lock cannot change once known.
     */
    public void applyPeerLock(Trade trade, TradePeer sender, SwapLock lock) {
        if (!isSwap(trade)) throw new IllegalArgumentException("Not a swap trade");
        boolean fromBuyer = sender == trade.getBuyer();
        if (!fromBuyer && sender != trade.getSeller()) throw new IllegalArgumentException("Swap lock not from a trader");
        String expectedCoin = fromBuyer ? getCoin(trade).name() : AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ;
        if (!expectedCoin.equals(lock.getCoin())) throw new IllegalArgumentException("The " + (fromBuyer ? "buyer's" : "seller's") + " swap lock must be in " + expectedCoin);
        if (lock.getTxid() == null || !lock.getTxid().matches("[0-9a-fA-F]{64}")) throw new IllegalArgumentException("Swap lock has no valid transaction id");
        if (lock.getVout() < 0) throw new IllegalArgumentException("Swap lock has no valid output");
        if (lock.getRefundHeight() <= 0 || lock.getRefundHeight() >= SwapScript.MAX_HEIGHT) throw new IllegalArgumentException("Swap lock has no valid refund height");
        long minAmount = fromBuyer ? trade.getVolume().getValue() : trade.getAmount().longValueExact();
        if (lock.getAmount() < minAmount) throw new IllegalArgumentException("Swap lock of " + lock.getAmount() + " is less than the trade's " + minAmount);
        if (sender.getSwapLock() != null && !sender.getSwapLock().equals(lock)) throw new IllegalArgumentException("A trader's swap lock cannot change");
        sender.setSwapLock(lock);
        log.info("Got the {} swap lock of the {} for {} {}: {}:{}, refundable from height {}", lock.getCoin(), fromBuyer ? "buyer" : "seller",
                trade.getClass().getSimpleName(), trade.getShortId(), lock.getTxid(), lock.getVout(), lock.getRefundHeight());
    }

    // logs why a step waits, once per reason
    /**
     * What the swap last waited for, or null if it waited for nothing since the app started.
     */
    @Nullable
    public String getWaitReason(Trade trade) {
        return lastWaits.get(trade.getId());
    }

    /**
     * Where a swap stands, for the trade screen. Asks the nodes for heights and fees, so it is
     * not called on the user thread; a node that is down only leaves those details out.
     */
    public SwapProgress getProgress(Trade trade) {
        TradePeer self = trade.getSelf();
        TradePeer buyer = trade.getBuyer();
        TradePeer seller = trade.getSeller();
        boolean isBuyer = trade.isBuyer();
        SwapCoin coin = getCoin(trade);
        SwapNodeService node = getNode(trade);
        boolean nodeReady = node != null && node.isReady();
        String btcz = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ;

        SwapLock buyerLock = buyer.getSwapLock();
        SwapLock sellerLock = seller.getSwapLock();
        boolean buyerLocked = buyerLock != null && buyerLock.isSent();
        boolean sellerLocked = sellerLock != null && sellerLock.isSent();
        boolean buyerRefunded = isBuyer && self.getSwapRefundTxId() != null;
        boolean sellerRefunded = !isBuyer && self.getSwapRefundTxId() != null;
        // the seller learns of the buyer's claim from the secret it reveals, and the buyer of the
        // seller's claim from the bond payout the seller offers once its claim confirms
        boolean buyerClaimed = isBuyer ? self.getSwapClaimTxId() != null : self.getSwapClaimTxId() != null || isOwnLockSpentByPeer(trade);
        boolean sellerClaimed = isBuyer ? trade.getProcessModel().getSwapPayoutOffer() != null || trade.isPayoutPublished() : self.getSwapClaimTxId() != null;
        boolean bondsReturned = trade.isPayoutPublished();
        boolean started = trade.isDepositsUnlocked();

        List<SwapProgress.Step> steps = new ArrayList<>();
        long coinAmount = trade.getVolume() == null ? 0 : trade.getVolume().getValue();
        long btczAmount = trade.getAmount() == null ? 0 : trade.getAmount().longValueExact();

        // the buyer locks the swap coin
        SwapProgress.Status status = buyerRefunded ? SwapProgress.Status.REFUNDED : buyerLocked ? SwapProgress.Status.DONE
                : started ? SwapProgress.Status.IN_PROGRESS : SwapProgress.Status.WAITING;
        Long blocksLeft = null;
        if (buyerLocked && !sellerClaimed && !buyerRefunded && nodeReady) blocksLeft = quietly(() -> buyerLock.getRefundHeight() - node.getBlockCount());
        Long fee = isBuyer && buyerLocked && nodeReady ? quietly(() -> node.getWalletTxFee(buyerLock.getTxid())) : null;
        steps.add(new SwapProgress.Step(SwapProgress.Move.BUYER_LOCK, status, coin.name(), buyerLocked ? buyerLock.getAmount() : coinAmount,
                buyerLocked ? buyerLock.getTxid() : null, blocksLeft, coin.getBlockSeconds(), fee, isBuyer));

        // the seller locks BTCZ
        status = sellerRefunded ? SwapProgress.Status.REFUNDED : sellerLocked ? SwapProgress.Status.DONE
                : buyerLocked && !buyerRefunded ? SwapProgress.Status.IN_PROGRESS : SwapProgress.Status.WAITING;
        blocksLeft = null;
        if (sellerLocked && !buyerClaimed && !sellerRefunded && btczWallet != null) blocksLeft = quietly(() -> sellerLock.getRefundHeight() - btczWallet.getHeight());
        fee = null;
        if (!isBuyer && sellerLocked && btczWallet != null) {
            BigInteger lockFee = quietly(() -> btczWallet.getWalletTxFee(sellerLock.getTxid()));
            fee = lockFee == null ? null : lockFee.longValueExact();
        }
        steps.add(new SwapProgress.Step(SwapProgress.Move.SELLER_LOCK, status, btcz, sellerLocked ? sellerLock.getAmount() : btczAmount,
                sellerLocked ? sellerLock.getTxid() : null, blocksLeft, BTCZ_BLOCK_SECONDS, fee, !isBuyer));

        // the buyer claims the BTCZ, revealing the secret
        status = buyerClaimed ? SwapProgress.Status.DONE : sellerLocked && !sellerRefunded ? SwapProgress.Status.IN_PROGRESS : SwapProgress.Status.WAITING;
        fee = isBuyer && buyerClaimed ? BtczFees.DEFAULT_FEE.longValueExact() : null;
        steps.add(new SwapProgress.Step(SwapProgress.Move.BUYER_CLAIM, status, btcz, sellerLocked ? sellerLock.getAmount() : btczAmount,
                isBuyer ? self.getSwapClaimTxId() : null, null, BTCZ_BLOCK_SECONDS, fee, isBuyer));

        // the seller claims the swap coin with the secret
        status = sellerClaimed ? SwapProgress.Status.DONE : buyerClaimed ? SwapProgress.Status.IN_PROGRESS : SwapProgress.Status.WAITING;
        fee = null;
        if (!isBuyer && self.getSwapClaimTxHex() != null && buyerLocked && nodeReady) {
            Long outputs = quietly(() -> node.getOutputTotal(self.getSwapClaimTxHex()));
            fee = outputs == null ? null : buyerLock.getAmount() - outputs;
        }
        steps.add(new SwapProgress.Step(SwapProgress.Move.SELLER_CLAIM, status, coin.name(), buyerLocked ? buyerLock.getAmount() : coinAmount,
                isBuyer ? null : self.getSwapClaimTxId(), null, coin.getBlockSeconds(), fee, !isBuyer));

        // the trade bonds are paid back
        status = bondsReturned ? SwapProgress.Status.DONE : sellerClaimed ? SwapProgress.Status.IN_PROGRESS : SwapProgress.Status.WAITING;
        steps.add(new SwapProgress.Step(SwapProgress.Move.BONDS_RETURNED, status, getOwnDepositCoin(trade), 0, null, null, 0, null, false));

        return new SwapProgress(steps, isBuyer, coin.name(), getWaitReason(trade));
    }

    // whether the seller's BTCZ lock is spent other than by its own refund, so the buyer claimed it;
    // only reads, since the trade's own thread saves the secret it reveals (findSecret)
    private boolean isOwnLockSpentByPeer(Trade trade) {
        TradePeer self = trade.getSelf();
        if (trade.getProcessModel().getSwapSecrets() != null && trade.getProcessModel().getSwapSecrets().getSecret() != null) return true;
        SwapLock lock = self.getSwapLock();
        if (lock == null || !lock.isSent() || self.getSwapRefundTxId() != null || btczWallet == null) return false;
        Boolean spent = quietly(() -> btczWallet.getTxOut(lock.getTxid(), lock.getVout()) == null);
        return spent != null && spent;
    }

    @Nullable
    private static <T> T quietly(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            log.debug("Could not get a swap detail: {}", e.getMessage());
            return null;
        }
    }

    private void waitFor(Trade trade, String reason) {
        if (!reason.equals(lastWaits.put(trade.getId(), reason))) log.info("{} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), reason);
    }

    private static void persistNow(Trade trade) {
        trade.requestPersistence();
        if (trade.getProcessModel().getTradeManager() != null) trade.getProcessModel().getTradeManager().persistNowAndWait();
    }
}
