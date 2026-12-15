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

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.core.btcz.BtczOfferService;
import haveno.core.offer.Offer;
import haveno.core.payment.AtomicSwapAccount;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.swap.script.SwapEscrow;
import haveno.core.swap.script.SwapSecret;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.MakerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.user.User;
import java.util.Arrays;
import java.util.Objects;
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

    @Inject
    public SwapTradeService(SwapNodes swapNodes, User user) {
        this.swapNodes = swapNodes;
        this.user = user;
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
        SwapPeerData data = new SwapPeerData(
                secrets.getSwapKey() == null ? null : Utils.HEX.encode(secrets.getSwapKey().getPubKey()),
                Utils.HEX.encode(secrets.getEscrowKey().getPubKey()),
                secret == null ? null : Utils.HEX.encode(SwapSecret.hash(secret)),
                isTrader ? getOwnDepositCoin(trade) : null);
        trade.getSelf().setSwapPeerData(data);
        trade.requestPersistence();
        return data;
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
     * The coin this trader's security deposit is in: the maker's is the one its offer names, the
     * taker's comes from its own atomic swap account.
     */
    public String getOwnDepositCoin(Trade trade) {
        if (trade instanceof MakerTrade) return BtczOfferService.getMakerSwapDepositCoin(trade.getOffer().getOfferPayload());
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
            if (data.getSwapPubKey() != null || data.getSecretHash() != null || data.getDepositCoin() != null) {
                throw new IllegalArgumentException("The arbitrator holds no swap lock key, secret or deposit");
            }
        } else {
            checkPubKey(data.getSwapPubKey(), "swap key");
            if (fromBuyer) {
                if (data.getSecretHash() == null || Utils.HEX.decode(data.getSecretHash()).length != 32) throw new IllegalArgumentException("The buyer's secret hash must be 32 bytes");
            } else if (data.getSecretHash() != null) {
                throw new IllegalArgumentException("Only the buyer holds the swap secret");
            }
            if (data.getDepositCoin() == null) throw new IllegalArgumentException("A trader's deposit coin is missing");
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
}
