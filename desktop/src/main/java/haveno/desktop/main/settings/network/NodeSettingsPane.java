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

import haveno.common.config.Config;
import haveno.common.config.ConfigFileEditor;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.desktop.main.MainViewModel;
import haveno.desktop.main.overlays.popups.Popup;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final Map<SwapCoin, CheckBox> runSwapNode = new LinkedHashMap<>();

    NodeSettingsPane(Config config, BtczConnectionService btczConnection, SwapNodes swapNodes) {
        this.config = config;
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
        addRunSwapNodeChoice(SwapCoin.BTC, config.btcRunNode, swapNodes.get(SwapCoin.BTC));
        NodeRow ltc = addNode("LTC", SwapCoin.LTC.getDisplayName(), config.ltcNodeHost, config.ltcNodePort, config.ltcNodeUsername, config.ltcNodePassword,
                config.ltcNodeWallet, Config.LTC_NODE_HOST, Config.LTC_NODE_PORT, Config.LTC_NODE_USERNAME, Config.LTC_NODE_PASSWORD, Config.LTC_NODE_WALLET);
        listenToSwapNode(ltc, swapNodes.get(SwapCoin.LTC), SwapCoin.LTC);
        addRunSwapNodeChoice(SwapCoin.LTC, config.ltcRunNode, swapNodes.get(SwapCoin.LTC));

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

    // ExchangeZ runs a pruned Bitcoin or Litecoin node, downloaded the first time, when the trader asks and no node password is filled in
    private void addRunSwapNodeChoice(SwapCoin coin, boolean selected, SwapNodeService node) {
        CheckBox run = new CheckBox(Res.get("settings.nodes.runSwapNode", coin.getDisplayName()));
        run.setSelected(selected);
        runSwapNode.put(coin, run);
        Label help = new Label(node != null && node.getManagedNode() != null
                ? Res.get("settings.nodes.runSwapNode.running", coin.getDisplayName(), node.getManagedNode().getDataDir().getAbsolutePath())
                : RunSwapNode.explain(coin) + " " + Res.get("settings.nodes.runSwapNode.help", coin.getDisplayName()));
        help.setWrapText(true);
        help.getStyleClass().add("network-hint");
        help.setMinHeight(Region.USE_PREF_SIZE);
        getChildren().add(new VBox(6, run, help));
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
            for (Map.Entry<SwapCoin, CheckBox> entry : runSwapNode.entrySet()) {
                String option = entry.getKey() == SwapCoin.BTC ? Config.BTC_RUN_NODE : Config.LTC_RUN_NODE;
                if (entry.getValue().isSelected()) editor.setOption(option, "true");
                else editor.clearOption(option);
            }
            new Popup().feedback(Res.get("settings.nodes.saved", config.configFile.getAbsolutePath())).show();
        } catch (RuntimeException e) {
            log.warn("Could not save the node settings to {}", config.configFile, e);
            new Popup().warning(Res.get("settings.nodes.notSaved", String.valueOf(e.getMessage()))).show();
        }
    }
}
