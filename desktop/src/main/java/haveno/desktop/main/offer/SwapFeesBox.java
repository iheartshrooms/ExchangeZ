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

package haveno.desktop.main.offer;

import haveno.common.UserThread;
import haveno.common.util.Tuple3;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.BtczTradeRules;
import haveno.core.locale.Res;
import haveno.core.monetary.Price;
import haveno.core.payment.AtomicSwapAccount;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapFees;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.desktop.components.AutoTooltipLabel;
import haveno.desktop.util.FormBuilder;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javafx.collections.FXCollections;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import lombok.extern.slf4j.Slf4j;

/**
 * The atomic swap part of the offer screens: the coin of this trade's bond, every fee the trader
 * pays in the swap, and a warning when a Bitcoin or Litecoin bond is small enough for its network
 * fees to take much of it, with a link to use BTCZ instead (decided for ExchangeZ). Hidden unless
 * the payment method is an atomic swap. The bond coin is kept on the swap payment method, which
 * the offer or the trade takes it from, so the trader's last choice is offered next time.
 */
@Slf4j
public class SwapFeesBox extends VBox {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "SwapFeesBox");
        thread.setDaemon(true);
        return thread;
    });

    private final SwapNodes swapNodes;
    private final Consumer<AtomicSwapAccount> onBondCoinChanged;
    private final ComboBox<String> bondCoinComboBox;
    private final Label feesLabel, warningLabel, balanceLabel;
    private final Hyperlink useBtczLink;
    private final HBox warningBox;
    private final Map<SwapCoin, Long> spendFees = new ConcurrentHashMap<>();

    private AtomicSwapAccount account;
    private boolean btczBuyer, maker;
    private BigInteger amount;
    private Price price;

    public SwapFeesBox(SwapNodes swapNodes, Consumer<AtomicSwapAccount> onBondCoinChanged) {
        super(8);
        this.swapNodes = swapNodes;
        this.onBondCoinChanged = onBondCoinChanged;

        Label title = new AutoTooltipLabel(Res.get("offer.swap.title"));
        title.getStyleClass().add("titled-group-bg-label");
        Tuple3<VBox, Label, ComboBox<String>> bondCoinBox = FormBuilder.addTopLabelComboBox(Res.get("payment.atomicSwap.depositCoin.thisTrade"), "");
        bondCoinComboBox = bondCoinBox.third;
        bondCoinComboBox.setMinWidth(300);
        bondCoinComboBox.getStyleClass().add("input-with-border");
        bondCoinComboBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(String coin) {
                if (coin == null) return "";
                return AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin) ? Res.get("payment.atomicSwap.depositCoin.btcz") : coin;
            }

            @Override
            public String fromString(String s) {
                return null;
            }
        });
        bondCoinComboBox.setOnAction(e -> onBondCoinSelected(bondCoinComboBox.getSelectionModel().getSelectedItem()));

        // ExchangeZ: the swap coin's wallet in this app, so a trader sees what they can lock without opening the wallet
        balanceLabel = new Label();
        balanceLabel.setWrapText(true);
        balanceLabel.setMaxWidth(800);
        balanceLabel.setMinHeight(Region.USE_PREF_SIZE);
        balanceLabel.getStyleClass().add("swap-wallet-balance");

        feesLabel = new Label();
        feesLabel.setWrapText(true);
        feesLabel.setMaxWidth(800);
        feesLabel.setMinHeight(Region.USE_PREF_SIZE); // grows to show every line

        warningLabel = new Label();
        warningLabel.setWrapText(true);
        warningLabel.setMaxWidth(640);
        warningLabel.setMinHeight(Region.USE_PREF_SIZE);
        warningLabel.getStyleClass().add("error-text");
        useBtczLink = new Hyperlink(Res.get("offer.swap.smallBond.useBtcz"));
        useBtczLink.setOnAction(e -> {
            useBtczLink.setVisited(false);
            bondCoinComboBox.getSelectionModel().select(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
            onBondCoinSelected(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
        });
        warningBox = new HBox(12, warningLabel, useBtczLink);

        getChildren().addAll(title, balanceLabel, bondCoinBox.first, feesLabel, warningBox);
        show(false);
    }

    /**
     * Shows the swap part for an atomic swap payment method, or hides it for any other.
     *
     * @param btczBuyer whether this trader buys BTCZ in the trade
     * @param maker whether this trader makes the offer
     * @param amount the trade's BTCZ amount, if entered
     * @param price the price of BTCZ in the swap coin, if entered
     */
    // the controls a trader can change, locked with the rest of the offer after "Next step"
    public List<Node> getEditableNodes() {
        return List.of(bondCoinComboBox, useBtczLink);
    }

    public void update(PaymentAccount paymentAccount, boolean btczBuyer, boolean maker, BigInteger amount, Price price) {
        if (!(paymentAccount instanceof AtomicSwapAccount) || paymentAccount.getSingleTradeCurrency() == null) {
            account = null;
            show(false);
            return;
        }
        AtomicSwapAccount swapAccount = (AtomicSwapAccount) paymentAccount;
        if (swapAccount != account) {
            String coin = swapAccount.getSingleTradeCurrency().getCode();
            bondCoinComboBox.setOnAction(null);
            bondCoinComboBox.setItems(FXCollections.observableArrayList(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, coin));
            String depositCoin = swapAccount.getDepositCoin();
            bondCoinComboBox.getSelectionModel().select(bondCoinComboBox.getItems().contains(depositCoin) ? depositCoin : AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ);
            bondCoinComboBox.setOnAction(e -> onBondCoinSelected(bondCoinComboBox.getSelectionModel().getSelectedItem()));
        }
        account = swapAccount;
        this.btczBuyer = btczBuyer;
        this.maker = maker;
        this.amount = amount;
        this.price = price;
        show(true);
        refresh();
    }

    private void show(boolean visible) {
        setVisible(visible);
        setManaged(visible);
    }

    private void onBondCoinSelected(String coin) {
        if (account == null || coin == null || coin.equals(account.getDepositCoin())) return;
        account.setDepositCoin(coin);
        onBondCoinChanged.accept(account);
        refresh();
    }

    private void refresh() {
        if (account == null) return;
        SwapCoin coin = SwapCoin.valueOf(account.getSingleTradeCurrency().getCode());
        loadBalance(coin);
        BigDecimal usdPerBtcz = BtczOfferService.getCurrentUsdPrice();
        Long spendFee = spendFees.get(coin);
        if (spendFee == null) {
            feesLabel.setText(Res.get("offer.swap.fees.loading", coin.getDisplayName()));
            warningBox.setVisible(false);
            warningBox.setManaged(false);
            loadSpendFee(coin);
            return;
        }
        if (amount == null || amount.signum() <= 0 || price == null || price.getValue() <= 0 || usdPerBtcz == null) {
            feesLabel.setText(Res.get("offer.swap.fees.enterAmount"));
            warningBox.setVisible(false);
            warningBox.setManaged(false);
            return;
        }
        String bondCoin = account.getDepositCoin();
        try {
            SwapFees fees = SwapFees.estimate(btczBuyer, maker, amount, price, bondCoin, spendFee, usdPerBtcz);
            feesLabel.setText(describe(fees, coin));
            boolean small = fees.isSmallBond();
            warningLabel.setText(small ? Res.get("offer.swap.smallBond", format(fees.getBondNetworkFee()), bondCoin, format(fees.getBond()),
                    SwapFees.SMALL_BOND_FEE_PERCENT) : "");

            // a bond in Bitcoin needs a big enough trade to pay Bitcoin's fee when it comes back; the trade cannot go ahead below that
            BigDecimal minUsd = BtczTradeRules.getMinSwapTradeUsd(bondCoin);
            BigInteger min = BtczTradeRules.usdToBtcz(minUsd, usdPerBtcz, RoundingMode.CEILING);
            boolean tooSmall = amount.compareTo(min) < 0;
            if (tooSmall) {
                warningLabel.setText(Res.get("offer.swap.btcBondMinimum", BtczTradeRules.MIN_BTC_BOND_USD.toPlainString(), minUsd.toPlainString(),
                        BtczTradeRules.formatWholeBtcz(min)));
            }
            warningBox.setVisible(small || tooSmall);
            warningBox.setManaged(small || tooSmall);
        } catch (RuntimeException e) {
            log.warn("Could not estimate the fees of an atomic swap: {}", e.getMessage());
            feesLabel.setText(Res.get("offer.swap.fees.enterAmount"));
        }
    }

    private String describe(SwapFees fees, SwapCoin coin) {
        String bondCoin = fees.getBondCoin();
        String code = coin.name();
        String tradeFee = fees.getTradeFee().signum() == 0
                ? Res.get("offer.swap.fees.tradeFee.none")
                : Res.get("offer.swap.fees.tradeFee", format(fees.getTradeFee()), bondCoin);
        String bond = Res.get("offer.swap.fees.bond", format(fees.getBond()), bondCoin);
        String lockAndClaim = btczBuyer
                ? Res.get("offer.swap.fees.network.buyer", format(BigInteger.valueOf(fees.getSwapCoinNetworkFee())), code, coin.getDisplayName(), format(fees.getBtczNetworkFee()))
                : Res.get("offer.swap.fees.network.seller", format(fees.getBtczNetworkFee()), format(BigInteger.valueOf(fees.getSwapCoinNetworkFee())), code, coin.getDisplayName());
        String bondFees = Res.get("offer.swap.fees.network.bond", format(fees.getBondNetworkFee()), bondCoin);
        return Res.get("offer.swap.fees", tradeFee, bond, lockAndClaim, bondFees);
    }

    private static String format(BigInteger amount) {
        return BtczAmounts.format(amount);
    }

    // the wallet's balance, asked for off the user thread (at most one request waiting)
    private final AtomicBoolean balanceQueued = new java.util.concurrent.atomic.AtomicBoolean();

    private void loadBalance(SwapCoin coin) {
        SwapNodeService node = swapNodes.get(coin);
        if (node == null) {
            balanceLabel.setText(Res.get("offer.swap.balance.noNode", coin.getDisplayName()));
            return;
        }
        if (!balanceQueued.compareAndSet(false, true)) return;
        EXECUTOR.execute(() -> {
            balanceQueued.set(false);
            String text;
            try {
                if (!node.isReady()) {
                    text = Res.get("offer.swap.balance.noNode", coin.getDisplayName());
                } else {
                    long sendable = node.getSendableBalance();
                    long pending = node.getPendingBalance();
                    text = Res.get("offer.swap.balance", coin.getDisplayName(), SwapCoin.toCoinString(sendable) + " " + coin.name());
                    if (pending > 0) text += " " + Res.get("offer.swap.balance.incoming", SwapCoin.toCoinString(pending) + " " + coin.name());
                }
            } catch (RuntimeException e) {
                log.warn("Could not get the {} wallet's balance: {}", coin.getDisplayName(), e.getMessage());
                text = Res.get("offer.swap.balance.noNode", coin.getDisplayName());
            }
            String shown = text;
            UserThread.execute(() -> balanceLabel.setText(shown));
        });
    }

    // the node's fee estimate, asked for off the user thread
    private void loadSpendFee(SwapCoin coin) {
        SwapNodeService node = swapNodes.get(coin);
        EXECUTOR.execute(() -> {
            try {
                if (!node.isReady()) {
                    UserThread.execute(() -> feesLabel.setText(Res.get("offer.swap.fees.noNode", coin.getDisplayName())));
                    return;
                }
                spendFees.put(coin, node.getSwapSpendFee());
                UserThread.execute(this::refresh);
            } catch (RuntimeException e) {
                log.warn("Could not get the {} node's fee estimate: {}", coin.getDisplayName(), e.getMessage());
                UserThread.execute(() -> feesLabel.setText(Res.get("offer.swap.fees.noNode", coin.getDisplayName())));
            }
        });
    }
}
