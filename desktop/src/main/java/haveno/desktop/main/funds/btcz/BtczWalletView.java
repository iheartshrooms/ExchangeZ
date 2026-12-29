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

package haveno.desktop.main.funds.btcz;

import java.util.Optional;
import haveno.core.user.Preferences;
import haveno.common.config.Config;
import com.google.inject.Inject;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.core.api.CoreAccountService;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.model.BtczWalletTx;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.locale.Res;
import haveno.core.trade.ClosedTradableManager;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.failed.FailedTradesManager;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.common.view.FxmlView;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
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
 * The BitcoinZ wallet in Funds: balances, a deposit address, sending, and transaction history,
 * all from the BitcoinZ node through BtczWalletService.
 *
 * This sits beside the Monero tabs until offers and trades move to BitcoinZ (stages 4 and 5 of
 * the switch-over plan in PORTING.md). Node calls run on a background thread; while the view is
 * open it refreshes every few seconds, so unconfirmed transactions show before the next block.
 */
@Slf4j
@FxmlView
public class BtczWalletView extends ActivatableView<VBox, Void> {

    private static final int QR_CODE_SIZE = 150;
    private static final int MAX_TRANSACTIONS = 200;
    private static final long REFRESH_INTERVAL_SEC = 3;

    private final BtczWalletService walletService;
    private final BtczConnectionService connectionService;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "BtczWalletView");
        thread.setDaemon(true);
        return thread;
    });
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
    private BigInteger available = BigInteger.ZERO;

    private CoreAccountService accountService;
    private WalletPasswordWindow walletPasswordWindow;
    private TradeManager tradeManager;
    private ClosedTradableManager closedTradableManager;
    private FailedTradesManager failedTradesManager;
    private final Set<String> escrowAddresses = new HashSet<>();
    private Preferences preferences;

    @Inject
    public BtczWalletView(BtczWalletService walletService, BtczConnectionService connectionService) {
        this.walletService = walletService;
        this.connectionService = connectionService;
    }

    // set by Guice
    @Inject
    public void setAccountPasswordCheck(CoreAccountService accountService, WalletPasswordWindow walletPasswordWindow) {
        this.accountService = accountService;
        this.walletPasswordWindow = walletPasswordWindow;
    }

    // set by Guice: the block explorer for transaction links
    @Inject
    public void setPreferences(Preferences preferences) {
        this.preferences = preferences;
    }

    // set by Guice: the trades whose escrow addresses the history must never offer to copy
    @Inject
    public void setTrades(TradeManager tradeManager, ClosedTradableManager closedTradableManager, FailedTradesManager failedTradesManager) {
        this.tradeManager = tradeManager;
        this.closedTradableManager = closedTradableManager;
        this.failedTradesManager = failedTradesManager;
    }

    @Override
    public void initialize() {
        notReadyLabel = new AutoTooltipLabel();
        notReadyLabel.setWrapText(true);
        notReadyLabel.getStyleClass().add("btcz-wallet-notice");

        availableLabel = new Label();
        pendingLabel = new Label();
        reservedLabel = new Label();
        balanceRow = new HBox(40, balanceBox(Res.get("funds.btcz.available"), availableLabel),
                balanceBox(Res.get("funds.btcz.pending"), pendingLabel),
                balanceBox(Res.get("funds.btcz.reserved"), reservedLabel));
        balanceRow.setAlignment(Pos.CENTER_LEFT);

        cardsRow = new HBox(14, createReceiveCard(), createSendCard());
        historyBox = createHistory();
        VBox.setVgrow(historyBox, Priority.ALWAYS);

        root.getChildren().addAll(notReadyLabel, balanceRow, cardsRow, historyBox);
        statusListener = (ov, oldValue, newValue) -> onStatus(newValue);
    }

    @Override
    protected void activate() {
        connectionService.statusProperty().addListener(statusListener);
        onStatus(connectionService.statusProperty().get());
        // the status only changes with new blocks, so poll for unconfirmed transactions too
        refreshTimer = UserThread.runPeriodically(() -> {
            if (connectionService.getStatus().isUsable()) refresh();
        }, REFRESH_INTERVAL_SEC);
    }

    @Override
    protected void deactivate() {
        connectionService.statusProperty().removeListener(statusListener);
        if (refreshTimer != null) refreshTimer.stop();
        refreshTimer = null;
    }

    // ------------------------------- layout -------------------------------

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
        addressField.setPromptText(Res.get("funds.btcz.receive.address"));
        newAddressLink = new Hyperlink(Res.get("funds.btcz.receive.newAddress"));
        newAddressLink.setOnAction(event -> {
            newAddressLink.setVisited(false);
            onNewAddress();
        });
        Label info = new Label(Res.get("funds.btcz.receive.info"));
        info.setWrapText(true);
        info.getStyleClass().add("small-text");

        Label addressTitle = new Label(Res.get("funds.btcz.receive.address"));
        addressTitle.getStyleClass().add("small-text");
        VBox addressBox = new VBox(6, addressTitle, addressField, newAddressLink, info);
        HBox.setHgrow(addressBox, Priority.ALWAYS);
        HBox body = new HBox(14, qrCodeImageView, addressBox);
        body.setAlignment(Pos.TOP_LEFT);
        return card(Res.get("funds.btcz.receive.title"), body);
    }

    private VBox createSendCard() {
        sendAddressField = new InputTextField();
        sendAddressField.setPromptText(Res.get("funds.btcz.send.address"));
        sendAmountField = new InputTextField();
        sendAmountField.setPromptText(Res.get("funds.btcz.send.amount"));
        sendAmountField.setMaxWidth(260);
        sendAllCheckBox = new CheckBox(Res.get("funds.btcz.send.all"));
        sendAllCheckBox.selectedProperty().addListener((ov, oldValue, sendAll) -> {
            sendAmountField.setDisable(sendAll);
            if (sendAll) sendAmountField.setText(BtczAmounts.format(available));
        });
        sendButton = new AutoTooltipButton(Res.get("funds.btcz.send.button"));
        sendButton.getStyleClass().add("action-button");
        sendButton.setOnAction(event -> onSend());
        VBox.setMargin(sendButton, new Insets(4, 0, 0, 0));
        return card(Res.get("funds.btcz.send.title"), sendAddressField, sendAmountField, sendAllCheckBox, sendButton);
    }

    private VBox createHistory() {
        TableView<BtczWalletTx> table = new TableView<>(transactions);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY); // before the style, so the columns fit their content
        GUIUtil.applyTableStyle(table);
        table.getStyleClass().add("non-interactive-table");
        table.setPlaceholder(new AutoTooltipLabel(Res.get("funds.btcz.tx.none")));
        table.getColumns().add(column(Res.get("funds.btcz.tx.date"), 130,
                tx -> DisplayUtils.formatDateTime(new Date(tx.getTime() * 1000))));
        table.getColumns().add(column(Res.get("funds.btcz.tx.type"), 110, this::typeText));
        table.getColumns().add(column(Res.get("funds.btcz.tx.amount"), 120, tx -> BtczAmounts.format(tx.getAmount())));
        table.getColumns().add(column(Res.get("funds.btcz.tx.fee"), 90,
                tx -> tx.getFee() == null ? "" : BtczAmounts.format(tx.getFee().negate())));
        table.getColumns().add(column(Res.get("funds.btcz.tx.confirmations"), 100, tx -> String.valueOf(tx.getConfirmations())));
        table.getColumns().add(addressColumn());
        table.getColumns().add(GUIUtil.transactionIdColumn(Res.get("funds.btcz.tx.id"), BtczWalletTx::getTxid, this::explorerUrl));
        VBox.setVgrow(table, Priority.ALWAYS);

        Label title = new Label(Res.get("funds.btcz.tx.title"));
        title.getStyleClass().add("titled-group-bg-label");
        VBox box = new VBox(8, title, table);
        return box;
    }

    private static TableColumn<BtczWalletTx, String> column(String title, double minWidth, Function<BtczWalletTx, String> value) {
        TableColumn<BtczWalletTx, String> column = new TableColumn<>(title);
        column.setMinWidth(minWidth);
        column.getProperties().put(GUIUtil.AUTO_FIT_CONTENT_KEY, true); // sized to the values, so none is cut off
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        return column;
    }

    // the transaction on the block explorer chosen in the settings; none off the live network, where it wouldn't be found
    private Optional<String> explorerUrl(String txId) {
        if (preferences == null || !Config.baseCurrencyNetwork().isMainnet() || preferences.getBlockChainExplorer() == null) return Optional.empty();
        return Optional.of(preferences.getBlockChainExplorer().txUrl + txId);
    }

    private String typeText(BtczWalletTx tx) {
        if ("send".equals(tx.getCategory()) && isEscrowDeposit(tx)) return Res.get("funds.btcz.tx.escrowDeposit");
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
        boolean usable = status.isUsable();
        if (status.getState() == BtczNodeStatus.State.NOT_CONFIGURED) {
            notReadyLabel.setText(Res.get("funds.btcz.notConfigured"));
        } else {
            notReadyLabel.setText(Res.get("funds.btcz.notReady", MainViewModel.formatBtczInfo(status)));
        }
        notReadyLabel.setVisible(!usable);
        notReadyLabel.setManaged(!usable);
        for (Region region : List.of(balanceRow, cardsRow, historyBox)) region.setDisable(!usable);
        if (usable) refresh();
    }

    // loads everything from the node on the background thread, then shows it on the user thread
    private void refresh() {
        if (!refreshing.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                String address = shownAddress;
                if (address == null || walletService.getReceivedByAddress(address, 0).signum() > 0) {
                    address = walletService.getUnusedReceiveAddress();
                }
                BigInteger availableNow = walletService.getAvailableBalance();
                BigInteger confirmed = walletService.getBalance(1);
                BigInteger pending = walletService.getUnconfirmedBalance();
                BigInteger reserved = confirmed.subtract(availableNow).max(BigInteger.ZERO);
                List<BtczWalletTx> txs = new ArrayList<>(walletService.listTransactions(MAX_TRANSACTIONS, 0, false));
                Collections.reverse(txs); // newest first
                String finalAddress = address;
                UserThread.execute(() -> show(finalAddress, availableNow, pending, reserved, txs));
            } catch (RuntimeException e) {
                log.warn("Could not load the BitcoinZ wallet: {}", e.getMessage());
            } finally {
                refreshing.set(false);
            }
        });
    }

    private void show(String address, BigInteger availableNow, BigInteger pending, BigInteger reserved, List<BtczWalletTx> txs) {
        available = availableNow;
        availableLabel.setText(BtczAmounts.format(availableNow) + " BTCZ");
        pendingLabel.setText(BtczAmounts.format(pending) + " BTCZ");
        reservedLabel.setText(BtczAmounts.format(reserved) + " BTCZ");
        if (sendAllCheckBox.isSelected()) sendAmountField.setText(BtczAmounts.format(availableNow));
        showAddress(address);
        updateEscrowAddresses();
        if (!transactions.equals(txs)) transactions.setAll(txs);
    }

    // ExchangeZ: the escrow addresses of every trade, open, closed or failed
    private void updateEscrowAddresses() {
        escrowAddresses.clear();
        List<Trade> trades = new ArrayList<>();
        if (tradeManager != null) trades.addAll(tradeManager.getObservableList());
        if (failedTradesManager != null) trades.addAll(failedTradesManager.getObservableList());
        if (closedTradableManager != null) {
            closedTradableManager.getObservableList().stream().filter(Trade.class::isInstance).map(Trade.class::cast).forEach(trades::add);
        }
        for (Trade trade : trades) {
            String escrowAddress = trade.getProcessModel().getMultisigAddress();
            if (escrowAddress != null) escrowAddresses.add(escrowAddress);
        }
    }

    private boolean isEscrowDeposit(BtczWalletTx tx) {
        return tx.getAddress() != null && escrowAddresses.contains(tx.getAddress());
    }

    // an escrow address is never shown outright: it only ever takes a trade's deposits, and coins sent there later are lost
    private TableColumn<BtczWalletTx, BtczWalletTx> addressColumn() {
        TableColumn<BtczWalletTx, BtczWalletTx> column = new TableColumn<>(Res.get("funds.btcz.tx.address"));
        column.setMinWidth(160);
        column.getProperties().put(GUIUtil.SHRINK_FIRST_KEY, true); // an address shortens well, so it gives up width first
        column.getProperties().put(GUIUtil.AUTO_FIT_CONTENT_KEY, true);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        column.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(BtczWalletTx tx, boolean empty) {
                super.updateItem(tx, empty);
                setText(null);
                setGraphic(null);
                if (empty || tx == null || tx.getAddress() == null) return;
                if (!isEscrowDeposit(tx)) {
                    setText(tx.getAddress());
                    setTextOverrun(OverrunStyle.CENTER_ELLIPSIS); // the start and end of an address are what people compare
                    return;
                }
                Label warning = new Label(Res.get("funds.btcz.tx.escrowAddress"));
                warning.getStyleClass().add("btcz-escrow-warning");
                Hyperlink show = new Hyperlink(Res.get("funds.btcz.tx.escrowAddress.show"));
                show.setOnAction(e -> {
                    warning.setText(tx.getAddress() + " · " + Res.get("funds.btcz.tx.escrowAddress"));
                    show.setVisible(false);
                    show.setManaged(false);
                });
                HBox box = new HBox(6, warning, show);
                box.setAlignment(Pos.CENTER_LEFT);
                setGraphic(box);
            }
        });
        return column;
    }

    private void showAddress(String address) {
        if (address.equals(addressField.getText())) return;
        shownAddress = address;
        addressField.setText(address);
        byte[] png = GUIUtil.generateQrCodePng("bitcoinz:" + address, 300, 300);
        qrCodeImageView.setImage(new Image(new ByteArrayInputStream(png)));
    }

    // ------------------------------- actions -------------------------------

    private void onNewAddress() {
        executor.execute(() -> {
            try {
                String address = walletService.getNewAddress();
                UserThread.execute(() -> showAddress(address));
            } catch (RuntimeException e) {
                UserThread.execute(() -> new Popup().warning(e.getMessage()).show());
            }
        });
    }

    private void onSend() {
        String address = sendAddressField.getText() == null ? "" : sendAddressField.getText().trim();
        boolean sendAll = sendAllCheckBox.isSelected();
        BigInteger amount;
        try {
            amount = sendAll ? available : BtczAmounts.toAtomicUnits(new BigDecimal(sendAmountField.getText().trim()));
            BtczAmounts.checkValidAmount(amount);
        } catch (RuntimeException e) {
            new Popup().warning(Res.get("funds.btcz.send.invalidAmount")).show();
            return;
        }
        if (amount.compareTo(available) > 0) {
            new Popup().warning(Res.get("funds.btcz.send.notEnough", BtczAmounts.format(available))).show();
            return;
        }
        sendButton.setDisable(true);
        executor.execute(() -> {
            boolean valid;
            try {
                valid = walletService.isValidAddress(address);
            } catch (RuntimeException e) {
                valid = false;
            }
            boolean finalValid = valid;
            UserThread.execute(() -> {
                sendButton.setDisable(false);
                if (!finalValid) {
                    new Popup().warning(Res.get("funds.btcz.send.invalidAddress")).show();
                    return;
                }
                String message = sendAll
                        ? Res.get("funds.btcz.send.confirmAll", BtczAmounts.format(amount), address)
                        : Res.get("funds.btcz.send.confirm", BtczAmounts.format(amount), address);
                new Popup().headLine(Res.get("funds.btcz.send.confirm.headline"))
                        .confirmation(message)
                        .actionButtonText(Res.get("funds.btcz.send.button"))
                        .onAction(() -> withAccountPassword(() -> doSend(address, amount, sendAll)))
                        .closeButtonText(Res.get("shared.cancel"))
                        .show();
            });
        });
    }

    private void doSend(String address, BigInteger amount, boolean sendAll) {
        sendButton.setDisable(true);
        executor.execute(() -> {
            try {
                String txid = sendAll ? walletService.sendAll(address) : walletService.send(address, amount);
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    sendAddressField.setText("");
                    sendAmountField.setText("");
                    sendAllCheckBox.setSelected(false);
                    new Popup().feedback(Res.get("funds.btcz.send.done", txid)).show();
                    refresh();
                });
            } catch (RuntimeException e) {
                UserThread.execute(() -> {
                    sendButton.setDisable(false);
                    new Popup().warning(e.getMessage()).show();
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
