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

package haveno.desktop.main.settings.network;

import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.common.config.ConfigFileEditor;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapFundsMove;
import haveno.core.swap.SwapNodeMode;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.desktop.main.MainViewModel;
import haveno.desktop.main.overlays.popups.Popup;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the Network settings of a BitcoinZ network, in place of Haveno's Monero node list.
 * Shows the BitcoinZ node, and the Bitcoin and Litecoin nodes atomic swaps use, with how each is
 * doing, and lets the trader change how the app reaches them. Changes are saved in the app's
 * haveno.properties and used from the next start, since the nodes are connected at startup.
 */
@Slf4j
class NodeSettingsPane extends VBox {

    // one node's settings: the startup option of each field, and the field
    private static class NodeRow {
        final String coin;
        final Label status = new Label();
        final Map<String, TextField> fields = new LinkedHashMap<>();

        NodeRow(String coin) {
            this.coin = coin;
        }
    }

    static final int PRUNE_MB = 2000; // the recent blocks a pruned node keeps
    private final Config config;
    private final List<NodeRow> rows = new ArrayList<>();
    private final Button saveButton = new Button(Res.get("settings.nodes.save"));
    private final CheckBox runNode = new CheckBox(Res.get("settings.nodes.runNode"));
    private final CheckBox pruneNode = new CheckBox(Res.get("settings.nodes.prune"));
    private final List<SwapNodeChoice> swapChoices = new ArrayList<>();
    private final SwapNodes swapNodes;
    private final SwitchCheck switchCheck;

    /**
     * What stops a swap coin from switching to another wallet: open offers and trades in it, and
     * being an arbitrator (who needs a node).
     */
    interface SwitchCheck {
        int openOffers(SwapCoin coin);

        int openTrades(SwapCoin coin);

        // open swap offers in the coin this app signed as an arbitrator, whose trades it must check
        int signedOpenOffers(SwapCoin coin);
    }

    NodeSettingsPane(Config config, BtczConnectionService btczConnection, SwapNodes swapNodes, SwitchCheck switchCheck) {
        this.config = config;
        this.swapNodes = swapNodes;
        this.switchCheck = switchCheck;
        setSpacing(18);
        getStyleClass().add("network-node-settings");

        HBox heading = new HBox(12);
        heading.getStyleClass().add("network-heading");
        heading.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(Res.get("settings.nodes.title"));
        title.getStyleClass().add("network-title");
        heading.getChildren().add(title);
        Label info = new Label(Res.get("settings.nodes.info"));
        info.setWrapText(true);
        info.getStyleClass().add("network-help");
        getChildren().addAll(heading, info);

        NodeRow btcz = addNode("BTCZ", Res.get("settings.nodes.btcz"), config.btczNodeHost, config.btczNodePort, config.btczNodeUsername,
                config.btczNodePassword, null, Config.BTCZ_NODE_HOST, Config.BTCZ_NODE_PORT, Config.BTCZ_NODE_USERNAME, Config.BTCZ_NODE_PASSWORD, null);
        ChangeListener<BtczNodeStatus> btczListener = (observable, oldValue, status) -> btcz.status.setText(MainViewModel.formatBtczInfo(status));
        btczConnection.statusProperty().addListener(btczListener);
        btcz.status.setText(MainViewModel.formatBtczInfo(btczConnection.statusProperty().get()));
        addRunNodeChoice(btczConnection);

        NodeRow btc = addNode("BTC", SwapCoin.BTC.getDisplayName(), config.btcNodeHost, config.btcNodePort, config.btcNodeUsername, config.btcNodePassword,
                config.btcNodeWallet, Config.BTC_NODE_HOST, Config.BTC_NODE_PORT, Config.BTC_NODE_USERNAME, Config.BTC_NODE_PASSWORD, Config.BTC_NODE_WALLET);
        listenToSwapNode(btc, swapNodes.get(SwapCoin.BTC), SwapCoin.BTC);
        addSwapNodeChoice(SwapCoin.BTC, btc, swapNodes.get(SwapCoin.BTC));
        NodeRow ltc = addNode("LTC", SwapCoin.LTC.getDisplayName(), config.ltcNodeHost, config.ltcNodePort, config.ltcNodeUsername, config.ltcNodePassword,
                config.ltcNodeWallet, Config.LTC_NODE_HOST, Config.LTC_NODE_PORT, Config.LTC_NODE_USERNAME, Config.LTC_NODE_PASSWORD, Config.LTC_NODE_WALLET);
        listenToSwapNode(ltc, swapNodes.get(SwapCoin.LTC), SwapCoin.LTC);
        addSwapNodeChoice(SwapCoin.LTC, ltc, swapNodes.get(SwapCoin.LTC));

        Label note = new Label(Res.get("settings.nodes.note"));
        note.setWrapText(true);
        note.getStyleClass().add("network-hint");
        saveButton.getStyleClass().addAll("network-button", "network-primary");
        saveButton.setOnAction(e -> save());
        HBox saveRow = new HBox(16, saveButton, note);
        saveRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(note, Priority.ALWAYS);
        getChildren().add(saveRow);
    }

    // ExchangeZ runs the BitcoinZ node that comes with it when no node password is filled in
    private void addRunNodeChoice(BtczConnectionService btczConnection) {
        runNode.setSelected(config.btczRunNode);
        pruneNode.setSelected(config.btczNodePrune > 0);
        pruneNode.disableProperty().bind(runNode.selectedProperty().not());
        Label help = new Label(btczConnection.isRunningOwnNode()
                ? Res.get("settings.nodes.runNode.running", btczConnection.getManagedNodeDataDir().getAbsolutePath())
                : Res.get("settings.nodes.runNode.help"));
        help.setWrapText(true);
        help.getStyleClass().add("network-hint");
        help.setMinHeight(Region.USE_PREF_SIZE);
        VBox box = new VBox(6, runNode, pruneNode, help);
        getChildren().add(box);
    }

    // public servers, a pruned node the app runs (downloaded the first time), or the trader's own node
    private void addSwapNodeChoice(SwapCoin coin, NodeRow row, SwapNodeService node) {
        SwapNodeChoice choice = new SwapNodeChoice(config, coin, node, row.fields.values());
        swapChoices.add(choice);
        getChildren().add(choice);
    }

    private void listenToSwapNode(NodeRow row, SwapNodeService node, SwapCoin coin) {
        if (node == null || !node.isConfigured()) {
            row.status.setText(Res.get("settings.nodes.notSetUp", coin.getDisplayName()));
            return;
        }
        ChangeListener<BtczNodeStatus> listener = (observable, oldValue, status) -> row.status.setText(formatSwapStatus(coin, status));
        node.statusProperty().addListener(listener);
        row.status.setText(formatSwapStatus(coin, node.statusProperty().get()));
    }

    // a problem the trader must fix on the node, such as a locked wallet, is said in full
    private static String formatSwapStatus(SwapCoin coin, BtczNodeStatus status) {
        String text = MainViewModel.formatSwapNodeInfo(coin, status);
        return status.getState() == BtczNodeStatus.State.ERROR && status.getMessage() != null ? text + "\n" + status.getMessage() : text;
    }

    private NodeRow addNode(String coin, String name, String host, int port, String username, String password, String wallet,
                            String hostOption, String portOption, String usernameOption, String passwordOption, String walletOption) {
        NodeRow row = new NodeRow(coin);
        Label title = new Label(Res.get("settings.nodes.node", name));
        title.getStyleClass().add("network-setting-title");
        row.status.setWrapText(true);
        row.status.getStyleClass().add("network-help");
        row.status.setMinHeight(Region.USE_PREF_SIZE);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        int column = 0;
        column = addField(grid, row, column, hostOption, Res.get("settings.nodes.host"), host, false, 180);
        column = addField(grid, row, column, portOption, Res.get("settings.nodes.port"), port > 0 ? String.valueOf(port) : "", false, 90);
        column = addField(grid, row, column, usernameOption, Res.get("settings.nodes.username"), username, false, 160);
        column = addField(grid, row, column, passwordOption, Res.get("settings.nodes.password"), password, true, 160);
        if (walletOption != null) addField(grid, row, column, walletOption, Res.get("settings.nodes.wallet"), wallet, false, 160);

        VBox box = new VBox(6, title, row.status, grid);
        getChildren().add(box);
        rows.add(row);
        return row;
    }

    private static int addField(GridPane grid, NodeRow row, int column, String option, String label, String value, boolean secret, double width) {
        Label caption = new Label(label);
        caption.getStyleClass().add("network-stat-label");
        TextField field = secret ? new PasswordField() : new TextField();
        field.setText(value == null ? "" : value);
        field.setPrefWidth(width);
        field.getStyleClass().add("network-add-field");
        grid.add(caption, column, 0);
        grid.add(field, column, 1);
        row.fields.put(option, field);
        return column + 1;
    }

    // writes the settings into haveno.properties, for the next start
    private void save() {
        for (NodeRow row : rows) {
            for (Map.Entry<String, TextField> entry : row.fields.entrySet()) {
                String value = entry.getValue().getText() == null ? "" : entry.getValue().getText().trim();
                if (entry.getKey().endsWith("NodePort") && !value.isEmpty()) {
                    try {
                        int port = Integer.parseInt(value);
                        if (port < 1 || port > 65535) throw new NumberFormatException();
                    } catch (NumberFormatException e) {
                        new Popup().warning(Res.get("settings.nodes.badPort", row.coin, value)).show();
                        return;
                    }
                }
            }
        }
        List<SwapNodeChoice> switching = new ArrayList<>();
        for (SwapNodeChoice choice : swapChoices) {
            String mistake = choice.checkServers();
            if (mistake != null) {
                new Popup().warning(mistake).show();
                return;
            }
            SwapNodeMode next = choice.getEffective(typedPassword(choice));
            if (next == choice.current()) continue;
            String name = choice.getCoin().getDisplayName();
            int offers = switchCheck.openOffers(choice.getCoin());
            int trades = switchCheck.openTrades(choice.getCoin());
            if (offers > 0 || trades > 0) {
                new Popup().warning(Res.get("settings.nodes.swap.busy", name, offers, trades)).show();
                return;
            }
            if (choice.current() != SwapNodeMode.NONE) switching.add(choice);
        }
        checkSignedOffers(switching, 0);
    }

    // an arbitrator moving a coin to public servers is told about the open offers it signed in it, one coin at a time
    private void checkSignedOffers(List<SwapNodeChoice> switching, int index) {
        if (index >= switching.size()) {
            checkFunds(switching, 0);
            return;
        }
        SwapNodeChoice choice = switching.get(index);
        int signed = choice.getSelected() == SwapNodeMode.PUBLIC ? switchCheck.signedOpenOffers(choice.getCoin()) : 0;
        if (signed == 0) {
            checkSignedOffers(switching, index + 1);
            return;
        }
        new Popup().warning(Res.get("settings.nodes.swap.arbitrator.signed", choice.getCoin().getDisplayName(), signed))
                .actionButtonText(Res.get("settings.nodes.swap.funds.switch"))
                .onAction(() -> checkSignedOffers(switching, index + 1))
                .closeButtonText(Res.get("shared.cancel"))
                .show();
    }

    // coins left in a wallet the app stops using are pointed out first, one coin at a time
    private void checkFunds(List<SwapNodeChoice> switching, int index) {
        if (index >= switching.size()) {
            confirmPrune();
            return;
        }
        SwapCoin coin = switching.get(index).getCoin();
        String whereTheyStay = Res.get(switching.get(index).current() == SwapNodeMode.PUBLIC ? "settings.nodes.swap.funds.public" : "settings.nodes.swap.funds.node");
        SwapNodeService node = swapNodes.get(coin);
        if (node == null || node.statusProperty().get().getState() != BtczNodeStatus.State.SYNCED) {
            checkFunds(switching, index + 1);
            return;
        }
        CompletableFuture.supplyAsync(() -> {
            try {
                return node.getAvailableBalance() + node.getPendingBalance();
            } catch (RuntimeException e) {
                return 0L; // can't tell: the node isn't answering
            }
        }).thenAccept(total -> UserThread.execute(() -> {
            if (total <= 0) {
                checkFunds(switching, index + 1);
                return;
            }
            // between public servers and the trader's own node both wallets are there now, so the coins can go across first
            SwapNodeChoice choice = switching.get(index);
            boolean canMove = SwapFundsMove.canMove(choice.current(), choice.getEffective(typedPassword(choice)));
            Popup warning = new Popup().warning(Res.get(canMove ? "settings.nodes.swap.funds.canMove" : "settings.nodes.swap.funds",
                            coin.getDisplayName(), SwapCoin.toCoinString(total) + " " + coin.name(), whereTheyStay))
                    .actionButtonText(Res.get("settings.nodes.swap.funds.switch"))
                    .onAction(() -> checkFunds(switching, index + 1))
                    .closeButtonText(Res.get("shared.cancel"));
            if (canMove) warning.secondaryActionButtonText(Res.get("settings.nodes.swap.funds.move")).onSecondaryAction(() -> moveFunds(switching, index));
            warning.show();
        }));
    }

    // sends the coins the app can spend in the wallet it stops using to a new address of the one it switches to, then goes on switching
    private void moveFunds(List<SwapNodeChoice> switching, int index) {
        SwapNodeChoice choice = switching.get(index);
        SwapCoin coin = choice.getCoin();
        String name = coin.getDisplayName();
        boolean btc = coin == SwapCoin.BTC;
        SwapNodeService from = swapNodes.get(coin);
        SwapNodeMode to = choice.getEffective(typedPassword(choice));
        String portText = typedText(btc ? Config.BTC_NODE_PORT : Config.LTC_NODE_PORT);
        int port;
        try {
            port = portText.isEmpty() ? Config.defaultSwapNodePort(config.btczNetwork, coin.name()) : Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            new Popup().warning(Res.get("settings.nodes.swap.move.failed", e.getMessage())).show();
            return;
        }
        BtczRpcConfig typedNode = new BtczRpcConfig(typedText(btc ? Config.BTC_NODE_HOST : Config.LTC_NODE_HOST), port,
                typedText(btc ? Config.BTC_NODE_USERNAME : Config.LTC_NODE_USERNAME), typedPassword(choice));
        String typedWallet = typedText(btc ? Config.BTC_NODE_WALLET : Config.LTC_NODE_WALLET);
        CompletableFuture.supplyAsync(() -> {
            try {
                String address = SwapFundsMove.getNewWalletAddress(config, coin, to, typedNode, typedWallet.isEmpty() ? null : typedWallet);
                return from.prepareSend(address, 0, true);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }).whenComplete((payment, error) -> UserThread.execute(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                new Popup().warning(Res.get("settings.nodes.swap.move.failed", cause.getMessage())).show();
                return;
            }
            new Popup().headLine(Res.get("settings.nodes.swap.move.headline", name))
                    .confirmation(Res.get("settings.nodes.swap.move.confirm", name, SwapCoin.toCoinString(payment.getAmount() + payment.getFee()),
                            payment.getAddress(), SwapCoin.toCoinString(payment.getFee()), SwapCoin.toCoinString(payment.getAmount())))
                    .actionButtonText(Res.get("settings.nodes.swap.move.yes"))
                    .onAction(() -> sendMove(switching, index, from, payment, to))
                    .closeButtonText(Res.get("shared.cancel"))
                    .show();
        }));
    }

    private void sendMove(List<SwapNodeChoice> switching, int index, SwapNodeService from, SwapNodeService.PreparedSend payment, SwapNodeMode to) {
        String name = from.getCoin().getDisplayName();
        CompletableFuture.supplyAsync(() -> from.send(payment)).whenComplete((txid, error) -> UserThread.execute(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                new Popup().warning(Res.get("settings.nodes.swap.move.failed", cause.getMessage())).show();
                return;
            }
            String next = to == SwapNodeMode.PUBLIC ? Res.get("settings.nodes.swap.move.sent.public") : "";
            new Popup().feedback(Res.get("settings.nodes.swap.move.sent", name, txid, next))
                    .onClose(() -> checkFunds(switching, index + 1))
                    .show();
        }));
    }

    private String typedText(String option) {
        for (NodeRow row : rows) {
            TextField field = row.fields.get(option);
            if (field != null) return field.getText() == null ? "" : field.getText().trim();
        }
        return "";
    }

    private String typedPassword(SwapNodeChoice choice) {
        for (NodeRow row : rows) {
            TextField field = row.fields.get(choice.getPasswordOption());
            if (field != null) return field.getText() == null ? "" : field.getText().trim();
        }
        return "";
    }

    private void confirmPrune() {
        if (config.btczNodePrune > 0 && !pruneNode.isSelected() && runNode.isSelected()) {
            // a pruned node has thrown old blocks away, so keeping all of them again means downloading them again
            new Popup().warning(Res.get("settings.nodes.prune.off")).actionButtonText(Res.get("settings.nodes.save")).onAction(this::write)
                    .closeButtonText(Res.get("shared.cancel")).show();
            return;
        }
        write();
    }

    private void write() {
        try {
            ConfigFileEditor editor = new ConfigFileEditor(config.configFile);
            for (NodeRow row : rows) {
                for (Map.Entry<String, TextField> entry : row.fields.entrySet()) {
                    String value = entry.getValue().getText() == null ? "" : entry.getValue().getText().trim();
                    if (value.isEmpty()) editor.clearOption(entry.getKey());
                    else editor.setOption(entry.getKey(), value);
                }
            }
            if (runNode.isSelected()) editor.clearOption(Config.BTCZ_RUN_NODE);
            else editor.setOption(Config.BTCZ_RUN_NODE, "false");
            if (pruneNode.isSelected()) editor.setOption(Config.BTCZ_NODE_PRUNE, String.valueOf(PRUNE_MB));
            else editor.clearOption(Config.BTCZ_NODE_PRUNE);
            for (SwapNodeChoice choice : swapChoices) choice.write(editor);
            new Popup().feedback(Res.get("settings.nodes.saved", config.configFile.getAbsolutePath())).show();
        } catch (RuntimeException e) {
            log.warn("Could not save the node settings to {}", config.configFile, e);
            new Popup().warning(Res.get("settings.nodes.notSaved", String.valueOf(e.getMessage()))).show();
        }
    }
}
