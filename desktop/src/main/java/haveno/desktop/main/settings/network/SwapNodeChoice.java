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
import haveno.core.locale.Res;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeMode;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.electrum.ElectrumSwapNode;
import haveno.core.swap.electrum.PublicServers;
import haveno.desktop.main.overlays.popups.Popup;
import java.util.Collection;
import java.util.List;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * ExchangeZ: how the app reaches Bitcoin or Litecoin for atomic swaps: public servers, a pruned
 * node the app runs, or the trader's own node (whose RPC fields are only used then).
 */
class SwapNodeChoice extends VBox {

    private final Config config;
    private final SwapCoin coin;
    private final ToggleGroup group = new ToggleGroup();
    private final RadioButton publicServers;
    private final RadioButton run;
    private final RadioButton own;
    private final TextField servers = new TextField();
    private final Label help = new Label();
    private final VBox publicBox;
    private final String passwordOption;

    /**
     * @param ownNodeFields the RPC fields of the coin's node, enabled only for the trader's own node
     */
    SwapNodeChoice(Config config, SwapCoin coin, SwapNodeService node, Collection<? extends Node> ownNodeFields) {
        super(6);
        this.config = config;
        this.coin = coin;
        boolean btc = coin == SwapCoin.BTC;
        this.passwordOption = btc ? Config.BTC_NODE_PASSWORD : Config.LTC_NODE_PASSWORD;
        String name = coin.getDisplayName();
        publicServers = new RadioButton(Res.get("settings.nodes.swap.public"));
        run = new RadioButton(Res.get("settings.nodes.swap.run", name));
        own = new RadioButton(Res.get("settings.nodes.swap.own", name));
        for (RadioButton button : new RadioButton[]{publicServers, run, own}) button.setToggleGroup(group);
        boolean available = PublicServers.isAvailable(coin, config.btczNetwork);
        publicServers.setDisable(!available && current() != SwapNodeMode.PUBLIC);

        // the server list and the seed words, shown with public servers
        Label serversLabel = new Label(Res.get("settings.nodes.swap.servers", PublicServers.getBuiltIn(coin).size()));
        serversLabel.getStyleClass().add("network-stat-label");
        servers.setText(btc ? config.btcElectrumServers : config.ltcElectrumServers);
        servers.setPromptText(Res.get("settings.nodes.swap.servers.prompt"));
        servers.getStyleClass().add("network-add-field");
        HBox.setHgrow(servers, Priority.ALWAYS);
        HBox serverRow = new HBox(10, serversLabel, servers);
        serverRow.setAlignment(Pos.CENTER_LEFT);
        publicBox = new VBox(6, serverRow);
        ElectrumSwapNode running = node == null ? null : node.getPublicServers();
        if (running != null) {
            Button seedWords = new Button(Res.get("settings.nodes.swap.seedWords"));
            seedWords.getStyleClass().add("network-button");
            seedWords.setOnAction(e -> showSeedWords(running));
            Label where = new Label(Res.get("settings.nodes.swap.public.running", name, running.getWallet().getFile().getParent()));
            where.setWrapText(true);
            where.getStyleClass().add("network-hint");
            where.setMinHeight(Region.USE_PREF_SIZE);
            HBox.setHgrow(where, Priority.ALWAYS);
            HBox seedRow = new HBox(12, seedWords, where);
            seedRow.setAlignment(Pos.CENTER_LEFT);
            publicBox.getChildren().add(seedRow);
        }

        help.setWrapText(true);
        help.getStyleClass().add("network-hint");
        help.setMinHeight(Region.USE_PREF_SIZE);
        getChildren().addAll(publicServers, run, own, help, publicBox);

        group.selectedToggleProperty().addListener((observable, oldValue, selected) -> {
            SwapNodeMode mode = getSelected();
            // picked by the trader (not shown at the start): arbitrators need a node
            if (selected == publicServers && oldValue != null) new Popup().information(Res.get("settings.nodes.swap.arbitrator", name)).show();
            ownNodeFields.forEach(field -> field.setDisable(mode != SwapNodeMode.OWN));
            publicBox.setVisible(mode == SwapNodeMode.PUBLIC);
            publicBox.setManaged(mode == SwapNodeMode.PUBLIC);
            if (mode == SwapNodeMode.PUBLIC) help.setText(Res.get("settings.nodes.swap.public.help", name));
            else if (mode == SwapNodeMode.RUN) help.setText(node != null && node.getManagedNode() != null
                    ? Res.get("settings.nodes.runSwapNode.running", name, node.getManagedNode().getDataDir().getAbsolutePath())
                    : RunSwapNode.explain(coin));
            else if (mode == SwapNodeMode.OWN) help.setText(Res.get("settings.nodes.swap.own.help"));
            else help.setText(available ? "" : Res.get("settings.nodes.swap.public.unavailable", name));
        });
        SwapNodeMode current = current();
        // a node choice without a password yet still shows the fields to fill in
        group.selectToggle(current == SwapNodeMode.PUBLIC ? publicServers : current == SwapNodeMode.RUN ? run : current == SwapNodeMode.OWN ? own : null);
        if (current == SwapNodeMode.NONE) {
            ownNodeFields.forEach(field -> field.setDisable(true));
            publicBox.setVisible(false);
            publicBox.setManaged(false);
            help.setText(available ? "" : Res.get("settings.nodes.swap.public.unavailable", name));
        }
    }

    SwapCoin getCoin() {
        return coin;
    }

    /**
     * How the app reaches the coin since it started, from its settings.
     */
    SwapNodeMode current() {
        return SwapNodeMode.of(config, coin);
    }

    SwapNodeMode getSelected() {
        if (group.getSelectedToggle() == publicServers) return SwapNodeMode.PUBLIC;
        if (group.getSelectedToggle() == run) return SwapNodeMode.RUN;
        if (group.getSelectedToggle() == own) return SwapNodeMode.OWN;
        return SwapNodeMode.NONE;
    }

    /**
     * The mode the saved settings give, with the RPC password typed now (a node choice without
     * one sets nothing up).
     */
    SwapNodeMode getEffective(String typedPassword) {
        SwapNodeMode selected = getSelected();
        return selected == SwapNodeMode.OWN && typedPassword.isEmpty() ? SwapNodeMode.NONE : selected;
    }

    String getPasswordOption() {
        return passwordOption;
    }

    /**
     * Checks the server list, returning the mistake or null.
     */
    String checkServers() {
        if (getSelected() != SwapNodeMode.PUBLIC || servers.getText() == null || servers.getText().isBlank()) return null;
        try {
            PublicServers.parse(servers.getText());
            return null;
        } catch (IllegalArgumentException e) {
            return Res.get("settings.nodes.swap.badServers", coin.getDisplayName(), e.getMessage());
        }
    }

    /**
     * Saves the choice. The node's RPC fields stay saved whatever is chosen, so switching back to
     * the trader's own node needs no retyping.
     */
    void write(ConfigFileEditor editor) {
        boolean btc = coin == SwapCoin.BTC;
        String modeOption = btc ? Config.BTC_SWAP_NODE : Config.LTC_SWAP_NODE;
        String publicOption = btc ? Config.BTC_PUBLIC_SERVERS : Config.LTC_PUBLIC_SERVERS;
        String runOption = btc ? Config.BTC_RUN_NODE : Config.LTC_RUN_NODE;
        String serversOption = btc ? Config.BTC_ELECTRUM_SERVERS : Config.LTC_ELECTRUM_SERVERS;
        SwapNodeMode mode = getSelected();
        if (mode == SwapNodeMode.NONE) editor.clearOption(modeOption);
        else editor.setOption(modeOption, mode.getOption());
        // the older switches too, for a version that doesn't know the saved choice
        if (mode == SwapNodeMode.PUBLIC) editor.setOption(publicOption, "true");
        else editor.clearOption(publicOption);
        if (mode == SwapNodeMode.RUN) editor.setOption(runOption, "true");
        else editor.clearOption(runOption);
        String list = servers.getText() == null ? "" : servers.getText().trim();
        if (list.isEmpty()) editor.clearOption(serversOption);
        else editor.setOption(serversOption, list);
    }

    private void showSeedWords(ElectrumSwapNode node) {
        String name = coin.getDisplayName();
        List<String> words = node.getWallet().getSeedWords();
        if (words == null || words.isEmpty()) {
            new Popup().warning(Res.get("settings.nodes.swap.seedWords.notYet", name)).show();
            return;
        }
        StringBuilder numbered = new StringBuilder();
        for (int i = 0; i < words.size(); i++) numbered.append(i + 1).append(". ").append(words.get(i)).append(i % 4 == 3 ? "\n" : "     ");
        new Popup().headLine(Res.get("settings.nodes.swap.seedWords.headline", name))
                .information(Res.get("settings.nodes.swap.seedWords.text", name, numbered.toString().trim()))
                .width(720)
                .hideCopyButton()
                .show();
    }
}
