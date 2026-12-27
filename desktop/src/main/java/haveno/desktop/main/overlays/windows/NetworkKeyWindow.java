/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.desktop.main.overlays.windows;

import haveno.common.util.Utilities;
import haveno.core.btcz.BtczNetworkKeys;
import haveno.core.locale.Res;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.main.overlays.Overlay;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.util.GUIUtil;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.FileChooser;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: makes a key pair for the live network's privileged messages (Ctrl+K), on the key
 * holder's own computer. The public key is shown, to be listed in the app (BtczNetworkKeys); the
 * secret key is only ever saved to a file the holder chooses, never shown or sent anywhere.
 */
@Slf4j
public class NetworkKeyWindow extends Overlay<NetworkKeyWindow> {

    private enum Kind {
        NOTICE("networkKey.kind.notice", "notice"),
        FILTER("networkKey.kind.filter", "filter"),
        ARBITRATOR("networkKey.kind.arbitrator", "arbitrator-registration"),
        HELPER_NOTICE("networkKey.kind.helperNotice", "helper-notice"),
        HELPER_FILTER("networkKey.kind.helperFilter", "helper-filter");

        final String resKey;
        final String fileWord;

        Kind(String resKey, String fileWord) {
            this.resKey = resKey;
            this.fileWord = fileWord;
        }

        @Override
        public String toString() {
            return Res.get(resKey);
        }
    }

    private BtczNetworkKeys.KeyPair keyPair;
    private boolean saved;

    public NetworkKeyWindow() {
        type = Type.Attention;
    }

    public void show() {
        if (headLine == null) headLine = Res.get("networkKey.headline");
        width = 1060; // room for the whole public key
        createGridPane();
        addHeadLine();
        addContent();
        applyStyles();
        display();
    }

    @Override
    protected void setupKeyHandler(Scene scene) {
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                e.consume();
                close();
            }
        });
    }

    private void addContent() {
        gridPane.getColumnConstraints().get(0).setHalignment(HPos.LEFT);
        gridPane.getColumnConstraints().remove(1);

        Label info = new Label(Res.get("networkKey.info"));
        info.setWrapText(true);
        addRow(info);

        ComboBox<Kind> kindBox = new ComboBox<>();
        kindBox.getItems().addAll(Kind.values());
        kindBox.getSelectionModel().select(Kind.NOTICE);
        kindBox.setMaxWidth(Double.MAX_VALUE);
        addRow(labelled(Res.get("networkKey.kind"), kindBox));

        TextField nameField = new TextField();
        nameField.setPromptText(Res.get("networkKey.name.prompt"));
        addRow(labelled(Res.get("networkKey.name"), nameField));

        Button makeButton = new AutoTooltipButton(Res.get("networkKey.make"));
        makeButton.getStyleClass().add("action-button");
        addRow(makeButton);

        TextField publicKeyField = new TextField();
        publicKeyField.setEditable(false);
        Button copyButton = new AutoTooltipButton(Res.get("shared.copyToClipboard"));
        HBox publicKeyRow = new HBox(8, publicKeyField, copyButton);
        HBox.setHgrow(publicKeyField, Priority.ALWAYS);
        publicKeyRow.setAlignment(Pos.CENTER_LEFT);
        GridPane publicKeyBox = labelled(Res.get("networkKey.publicKey"), publicKeyRow);
        publicKeyBox.setVisible(false);
        publicKeyBox.setManaged(false);
        addRow(publicKeyBox);

        Label afterLabel = new Label();
        afterLabel.setWrapText(true);
        afterLabel.setVisible(false);
        afterLabel.setManaged(false);
        addRow(afterLabel);

        Button saveButton = new AutoTooltipButton(Res.get("networkKey.save"));
        saveButton.getStyleClass().add("action-button");
        saveButton.setVisible(false);
        saveButton.setManaged(false);
        Button closeButton = new AutoTooltipButton(Res.get("shared.close"));
        HBox buttons = new HBox(10, saveButton, closeButton);
        GridPane.setMargin(buttons, new Insets(10, 0, 0, 0));
        addRow(buttons);

        makeButton.setOnAction(e -> {
            if (keyPair != null && !saved) {
                new Popup().warning(Res.get("networkKey.notSaved")).show();
                return;
            }
            keyPair = BtczNetworkKeys.generate();
            saved = false;
            saveButton.setDisable(false); // it was greyed out once the key before was saved
            publicKeyField.setText(keyPair.publicKeyHex());
            publicKeyBox.setVisible(true);
            publicKeyBox.setManaged(true);
            afterLabel.setText(Res.get("networkKey.saveFirst"));
            afterLabel.setVisible(true);
            afterLabel.setManaged(true);
            saveButton.setVisible(true);
            saveButton.setManaged(true);
            kindBox.setDisable(true);
            nameField.setDisable(true);
            makeButton.setDisable(true);
        });
        copyButton.setOnAction(e -> Utilities.copyToClipboard(publicKeyField.getText()));
        saveButton.setOnAction(e -> {
            Kind kind = kindBox.getValue();
            String name = nameField.getText().trim();
            if (save(kind, name)) {
                saved = true;
                afterLabel.setText(Res.get(kind == Kind.ARBITRATOR ? "networkKey.saved.arbitrator"
                        : kind == Kind.HELPER_NOTICE || kind == Kind.HELPER_FILTER ? "networkKey.saved.helper" : "networkKey.saved"));
                kindBox.setDisable(false);
                nameField.setDisable(false);
                makeButton.setDisable(false);
                saveButton.setDisable(true);
            }
        });
        closeButton.setOnAction(e -> close());
    }

    private boolean save(Kind kind, String name) {
        String suffix = name.isEmpty() ? "" : "-" + name.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("(^-|-$)", "");
        FileChooser chooser = new FileChooser();
        // the start of the public key keeps two keys made the same day from getting the same file name
        chooser.setInitialFileName("exchangez-" + kind.fileWord + "-key" + suffix + "-" + LocalDate.now() + "-" + keyPair.publicKeyHex().substring(0, 8) + ".txt");
        GUIUtil.startInLastFolder(chooser);
        File file = chooser.showSaveDialog(gridPane.getScene().getWindow());
        if (file == null) return false;
        GUIUtil.rememberFolder(file);
        List<String> lines = new ArrayList<>();
        lines.add(Res.get("networkKey.file.title"));
        lines.add("");
        lines.add(Res.get("networkKey.file.kind", kind.toString()));
        if (!name.isEmpty()) lines.add(Res.get("networkKey.file.name", name));
        lines.add(Res.get("networkKey.file.made", LocalDate.now().toString()));
        lines.add("");
        lines.add(Res.get("networkKey.file.publicKey"));
        lines.add(keyPair.publicKeyHex());
        lines.add("");
        lines.add(Res.get("networkKey.file.secretKey"));
        int secretLine = lines.size();
        lines.add(keyPair.secretKeyHex());
        lines.add("");
        lines.add(Res.get(kind == Kind.ARBITRATOR ? "networkKey.file.howTo.arbitrator"
                : kind == Kind.HELPER_NOTICE || kind == Kind.HELPER_FILTER ? "networkKey.file.howTo.helper" : "networkKey.file.howTo"));
        try {
            Files.write(file.toPath(), lines, StandardCharsets.UTF_8);
            if (!BtczNetworkKeys.matches(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8).get(secretLine), keyPair.publicKeyHex())) {
                throw new IOException("the saved file can't be read back");
            }
            log.info("Saved a new {} network key, public key {}", kind.fileWord, keyPair.publicKeyHex());
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("Could not save the network key: {}", e.getMessage());
            new Popup().warning(Res.get("networkKey.saveFailed", e.getMessage())).show();
            return false;
        }
    }

    private void close() {
        if (keyPair != null && !saved) {
            new Popup().warning(Res.get("networkKey.closeUnsaved"))
                    .actionButtonText(Res.get("networkKey.closeAnyway"))
                    .onAction(this::hide)
                    .closeButtonText(Res.get("shared.cancel"))
                    .show();
            return;
        }
        hide();
    }

    private void addRow(Node node) {
        GridPane.setRowIndex(node, ++rowIndex);
        GridPane.setMargin(node, new Insets(6, 0, 0, 0));
        gridPane.getChildren().add(node);
    }

    private GridPane labelled(String label, Node node) {
        GridPane box = new GridPane();
        box.setHgap(10);
        Label l = new Label(label);
        l.setMinWidth(170);
        box.add(l, 0, 0);
        box.add(node, 1, 0);
        GridPane.setHgrow(node, Priority.ALWAYS);
        if (node instanceof Region region) region.setMaxWidth(Double.MAX_VALUE);
        return box;
    }
}
