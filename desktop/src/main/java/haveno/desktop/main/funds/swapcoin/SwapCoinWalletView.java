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

package haveno.desktop.main.funds.swapcoin;

import java.util.Optional;
import haveno.core.btcz.BtczPaymentProof;
import haveno.common.config.Config;
import com.google.inject.Inject;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.core.api.CoreAccountService;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.AutoTooltipLabel;
import haveno.desktop.components.InputTextField;
import haveno.desktop.components.TextFieldWithCopyIcon;
import haveno.desktop.main.MainViewModel;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.main.overlays.windows.WalletPasswordWindow;
import haveno.desktop.util.DisplayUtils;
import haveno.desktop.util.GUIUtil;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import lombok.extern.slf4j.Slf4j;

/**
 * The app wallet of a swap coin (Bitcoin or Litecoin) in Funds: balances, a receiving address,
 * sending, and transaction history, from the coin's node through SwapNodeService. It is laid
 * out like the BitcoinZ wallet (BtczWalletView); before anything is sent the exact network fee is
 * shown, since these fees can be large. Shown only when the coin's node is set up (FundsView).
 */
@Slf4j
public abstract class SwapCoinWalletView extends ActivatableView<VBox, Void> {

    private static final int QR_CODE_SIZE = 150;
    private static final int MAX_TRANSACTIONS = 200;
    private static final long REFRESH_INTERVAL_SEC = 3;

    private final SwapNodeService node;
    private final SwapCoin coin;
    private final ExecutorService executor;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final ObservableList<BtczWalletTx> transactions = FXCollections.observableArrayList();
    private ChangeListener<BtczNodeStatus> statusListener;
    private Timer refreshTimer;
    private volatile String shownAddress;

    private Label notReadyLabel, availableLabel, pendingLabel, reservedLabel;
    private ImageView qrCodeImageView;
    private TextFieldWithCopyIcon addressField;
    private InputTextField sendAddressField, sendAmountField;
    private CheckBox sendAllCheckBox;
    private AutoTooltipButton sendButton;
    private Hyperlink newAddressLink;
    private HBox balanceRow, cardsRow;
    private VBox historyBox;
    private long sendable;

    private CoreAccountService accountService;
    private WalletPasswordWindow walletPasswordWindow;

    protected SwapCoinWalletView(SwapNodeService node) {
        this.node = node;
        this.coin = node.getCoin();
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, coin.getDisplayName() + "WalletView");
            thread.setDaemon(true);
            return thread;
        });
    }

    // set by Guice
    @Inject
    public void setAccountPasswordCheck(CoreAccountService accountService, WalletPasswordWindow walletPasswordWindow) {
        this.accountService = accountService;
        this.walletPasswordWindow = walletPasswordWindow;
    }

    @Override
    public void initialize() {
        notReadyLabel = new AutoTooltipLabel();
        notReadyLabel.setWrapText(true);
        notReadyLabel.setMinHeight(Region.USE_PREF_SIZE);
        notReadyLabel.getStyleClass().add("btcz-wallet-notice");

        availableLabel = new Label();
        pendingLabel = new Label();
        reservedLabel = new Label();
        balanceRow = new HBox(40, balanceBox(Res.get("funds.btcz.available"), availableLabel),
                balanceBox(Res.get("funds.btcz.pending"), pendingLabel),
                balanceBox(Res.get("funds.swapCoin.reserved"), reservedLabel));
        balanceRow.setAlignment(Pos.CENTER_LEFT);

        cardsRow = new HBox(14, createReceiveCard(), createSendCard());
        historyBox = createHistory();
        VBox.setVgrow(historyBox, Priority.ALWAYS);

        root.getChildren().addAll(notReadyLabel, balanceRow, cardsRow, historyBox);
        statusListener = (ov, oldValue, newValue) -> onStatus(newValue);
    }

    @Override
    protected void activate() {
        node.statusProperty().addListener(statusListener);
        onStatus(node.getStatus());
        // the status only changes with new blocks, so poll for unconfirmed transactions too
        refreshTimer = UserThread.runPeriodically(() -> {
            if (node.isReady()) refresh();
        }, REFRESH_INTERVAL_SEC);
    }

    @Override
    protected void deactivate() {
        node.statusProperty().removeListener(statusListener);
        if (refreshTimer != null) refreshTimer.stop();
        refreshTimer = null;
    }

    // ------------------------------- layout -------------------------------

    private String name() {
        return coin.getDisplayName();
    }

    private String code() {
        return coin.name();
    }

    private static String format(long satoshis) {
        return BtczAmounts.format(BigInteger.valueOf(satoshis));
    }

    private VBox balanceBox(String title, Label amount) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("btcz-wallet-balance-title");
        amount.getStyleClass().add("btcz-wallet-balance-amount");
        return new VBox(2, titleLabel, amount);
    }

    private VBox card(String title, javafx.scene.Node... content) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("titled-group-bg-label");
        VBox card = new VBox(10);
        card.getChildren().add(titleLabel);
        card.getChildren().addAll(content);
        card.getStyleClass().add("btcz-wallet-card");
        HBox.setHgrow(card, Priority.ALWAYS);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private VBox createReceiveCard() {
        qrCodeImageView = new ImageView();
        qrCodeImageView.setFitWidth(QR_CODE_SIZE);
        qrCodeImageView.setFitHeight(QR_CODE_SIZE);

        addressField = new TextFieldWithCopyIcon();
        addressField.setPromptText(Res.get("funds.swapCoin.receive.address", name()));
        newAddressLink = new Hyperlink(Res.get("funds.btcz.receive.newAddress"));
        newAddressLink.setOnAction(event -> {
            newAddressLink.setVisited(false);
            onNewAddress();
        });
        Label info = new Label(node.isExistingWallet()
                ? Res.get("funds.swapCoin.receive.info.existingWallet", name(), node.getWalletName(), code())
                : Res.get("funds.swapCoin.receive.info", code()));
        info.setWrapText(true);
        info.getStyleClass().add("small-text");

        Label addressTitle = new Label(Res.get("funds.swapCoin.receive.address", name()));
        addressTitle.getStyleClass().add("small-text");
        VBox addressBox = new VBox(6, addressTitle, addressField, newAddressLink, info);
        HBox.setHgrow(addressBox, Priority.ALWAYS);
        HBox body = new HBox(14, qrCodeImageView, addressBox);
        body.setAlignment(Pos.TOP_LEFT);
        return card(Res.get("funds.swapCoin.receive.title", name()), body);
    }

    private VBox createSendCard() {
        sendAddressField = new InputTextField();
        sendAddressField.setPromptText(Res.get("funds.swapCoin.send.address", name()));
        sendAmountField = new InputTextField();
        sendAmountField.setPromptText(Res.get("funds.swapCoin.send.amount", code()));
        sendAmountField.setMaxWidth(260);
        sendAllCheckBox = new CheckBox(Res.get("funds.swapCoin.send.all"));
        sendAllCheckBox.selectedProperty().addListener((ov, oldValue, sendAll) -> {
            sendAmountField.setDisable(sendAll);
            if (sendAll) sendAmountField.setText(format(sendable));
        });
        sendButton = new AutoTooltipButton(Res.get("funds.swapCoin.send.button", code()));
        sendButton.getStyleClass().add("action-button");
        sendButton.setOnAction(event -> onSend());
        VBox.setMargin(sendButton, new Insets(4, 0, 0, 0));
        return card(Res.get("funds.swapCoin.send.title", name()), sendAddressField, sendAmountField, sendAllCheckBox, sendButton);
    }

    private VBox createHistory() {
        TableView<BtczWalletTx> table = new TableView<>(transactions);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY); // before the style, so the columns fit their content
        GUIUtil.applyTableStyle(table);
        table.getStyleClass().add("non-interactive-table");
        table.setPlaceholder(new AutoTooltipLabel(Res.get("funds.swapCoin.tx.none", name())));
        table.getColumns().add(column(Res.get("funds.btcz.tx.date"), 130,
                tx -> DisplayUtils.formatDateTime(new Date(tx.getTime() * 1000))));
        table.getColumns().add(column(Res.get("funds.btcz.tx.type"), 110, SwapCoinWalletView::typeText));
        table.getColumns().add(column(Res.get("funds.swapCoin.tx.amount", code()), 120, tx -> BtczAmounts.format(tx.getAmount())));
        table.getColumns().add(column(Res.get("funds.swapCoin.tx.fee", code()), 90,
                tx -> tx.getFee() == null ? "" : BtczAmounts.format(tx.getFee().negate())));
        table.getColumns().add(column(Res.get("funds.btcz.tx.confirmations"), 100, tx -> String.valueOf(tx.getConfirmations())));
        TableColumn<BtczWalletTx, String> addressColumn = column(Res.get("funds.btcz.tx.address"), 160, tx -> tx.getAddress() == null ? "" : tx.getAddress());
        addressColumn.getProperties().put(GUIUtil.SHRINK_FIRST_KEY, true); // an address shortens well, so it gives up width first
        table.getColumns().add(addressColumn);
        table.getColumns().add(GUIUtil.transactionIdColumn(Res.get("funds.btcz.tx.id"), BtczWalletTx::getTxid,
                // a public block explorer for the coin; none off the live network, where it wouldn't be found
                txId -> Config.baseCurrencyNetwork().isMainnet() ? BtczPaymentProof.getExplorerUrl(code(), txId) : Optional.empty()));
        VBox.setVgrow(table, Priority.ALWAYS);

        Label title = new Label(Res.get("funds.swapCoin.tx.title", name()));
        title.getStyleClass().add("titled-group-bg-label");
        return new VBox(8, title, table);
    }

    private static TableColumn<BtczWalletTx, String> column(String title, double minWidth, Function<BtczWalletTx, String> value) {
        TableColumn<BtczWalletTx, String> column = new TableColumn<>(title);
        column.setMinWidth(minWidth);
        column.getProperties().put(GUIUtil.AUTO_FIT_CONTENT_KEY, true); // sized to the values, so none is cut off
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        return column;
    }

    private static String typeText(BtczWalletTx tx) {
        switch (tx.getCategory()) {
            case "receive":
                // not in the balance until a block holds it
                return tx.getConfirmations() > 0 ? Res.get("funds.btcz.tx.received") : Res.get("funds.btcz.tx.incoming");
            case "send":
                return Res.get("funds.btcz.tx.sent");
            case "generate":
                return Res.get("funds.btcz.tx.mined");
            case "immature":
                return Res.get("funds.btcz.tx.immature");
            default:
                return tx.getCategory();
        }
    }

    // ------------------------------- status and refresh -------------------------------

    private void onStatus(BtczNodeStatus status) {
        boolean ready = node.isReady();
        // a problem the trader must fix on the node, such as a locked wallet, is said in full
        notReadyLabel.setText(status.getState() == BtczNodeStatus.State.ERROR && status.getMessage() != null ? status.getMessage()
                : Res.get("funds.swapCoin.notReady", name(), MainViewModel.formatSwapNodeInfo(coin, status)));
        notReadyLabel.setVisible(!ready);
        notReadyLabel.setManaged(!ready);
        for (Region region : List.of(balanceRow, cardsRow, historyBox)) region.setDisable(!ready);
        if (ready) refresh();
    }

    // loads everything from the node on the background thread, then shows it on the user thread
    private void refresh() {
        if (!refreshing.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                List<BtczWalletTx> txs = new ArrayList<>(node.listTransactions(MAX_TRANSACTIONS));
                Collections.reverse(txs); // newest first
                String address = shownAddress;
                if (address == null || hasReceived(txs, address)) address = node.getNewAddress();
                long reserved = node.getReservedBalance();
                long sendableNow = Math.max(0, node.getAvailableBalance() - reserved);
                long pending = node.getPendingBalance();
                String finalAddress = address;
                UserThread.execute(() -> show(finalAddress, sendableNow, pending, reserved, txs));
            } catch (RuntimeException e) {
                log.warn("Could not load the {} wallet: {}", name(), e.getMessage());
            } finally {
                refreshing.set(false);
            }
        });
    }

    // whether the shown address has received a payment, so a new one is shown
    private static boolean hasReceived(List<BtczWalletTx> txs, String address) {
        for (BtczWalletTx tx : txs) {
            if ("receive".equals(tx.getCategory()) && address.equals(tx.getAddress())) return true;
        }
        return false;
    }

    private void show(String address, long sendableNow, long pending, long reserved, List<BtczWalletTx> txs) {
        sendable = sendableNow;
        availableLabel.setText(format(sendableNow) + " " + code());
        pendingLabel.setText(format(pending) + " " + code());
        reservedLabel.setText(format(reserved) + " " + code());
        if (sendAllCheckBox.isSelected()) sendAmountField.setText(format(sendableNow));
        showAddress(address);
        if (!transactions.equals(txs)) transactions.setAll(txs);
    }

    private void showAddress(String address) {
        if (address.equals(addressField.getText())) return;
        shownAddress = address;
        addressField.setText(address);
        byte[] png = GUIUtil.generateQrCodePng(coin.getDisplayName().toLowerCase() + ":" + address, 300, 300);
        qrCodeImageView.setImage(new Image(new ByteArrayInputStream(png)));
    }

    // ------------------------------- actions -------------------------------

    private void onNewAddress() {
        executor.execute(() -> {
            try {
                String address = node.getNewAddress();
                UserThread.execute(() -> showAddress(address));
            } catch (RuntimeException e) {
                UserThread.execute(() -> new Popup().warning(e.getMessage()).show());
            }
        });
    }

    // builds and signs the payment first, so the confirmation shows its exact network fee
    private void onSend() {
        String address = sendAddressField.getText() == null ? "" : sendAddressField.getText().trim();
        boolean sendAll = sendAllCheckBox.isSelected();
        long amount;
        try {
            amount = sendAll ? sendable : BtczAmounts.toAtomicUnits(new BigDecimal(sendAmountField.getText().trim())).longValueExact();
            if (amount <= 0) throw new IllegalArgumentException("Amount must be positive");
        } catch (RuntimeException e) {
            new Popup().warning(Res.get("funds.swapCoin.send.invalidAmount", code())).show();
            return;
        }
        if (amount > sendable) {
            new Popup().warning(Res.get("funds.swapCoin.send.notEnough", name(), format(sendable), code())).show();
            return;
        }
        sendButton.setDisable(true);
        executor.execute(() -> {
            if (!isValidAddress(address)) {
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    new Popup().warning(Res.get("funds.swapCoin.send.invalidAddress", name())).show();
                });
                return;
            }
            try {
                SwapNodeService.PreparedSend payment = node.prepareSend(address, amount, sendAll);
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    String message = sendAll
                            ? Res.get("funds.swapCoin.send.confirmAll", format(payment.getAmount()), code(), address, format(payment.getFee()))
                            : Res.get("funds.swapCoin.send.confirm", format(payment.getAmount()), code(), address, format(payment.getFee()),
                                    format(payment.getAmount() + payment.getFee()));
                    new Popup().headLine(Res.get("funds.swapCoin.send.confirm.headline", name()))
                            .confirmation(message)
                            .actionButtonText(Res.get("funds.swapCoin.send.button", code()))
                            .onAction(() -> withAccountPassword(() -> doSend(payment)))
                            .closeButtonText(Res.get("shared.cancel"))
                            .show();
                });
            } catch (RuntimeException e) {
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    new Popup().warning(e.getMessage()).show();
                });
            }
        });
    }

    private boolean isValidAddress(String address) {
        try {
            return !address.isEmpty() && node.isValidAddress(address);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void doSend(SwapNodeService.PreparedSend payment) {
        sendButton.setDisable(true);
        executor.execute(() -> {
            try {
                String txid = node.send(payment);
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    sendAddressField.setText("");
                    sendAmountField.setText("");
                    sendAllCheckBox.setSelected(false);
                    new Popup().feedback(Res.get("funds.swapCoin.send.done", name(), format(payment.getFee()), code(), txid)).show();
                    refresh();
                });
            } catch (RuntimeException e) {
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    new Popup().warning(Res.get("funds.swapCoin.send.failed", e.getMessage())).show();
                });
            }
        });
    }

    // with an account password set, sending coins asks for it first, as Haveno's withdrawals do
    private void withAccountPassword(Runnable send) {
        if (accountService == null || walletPasswordWindow == null || accountService.getPassword() == null) {
            send.run();
            return;
        }
        UserThread.runAfter(() -> walletPasswordWindow.headLine(Res.get("funds.send.password.headline"))
                .onSuccess(send::run)
                .hideForgotPasswordButton()
                .show(), 300, TimeUnit.MILLISECONDS);
    }
}
