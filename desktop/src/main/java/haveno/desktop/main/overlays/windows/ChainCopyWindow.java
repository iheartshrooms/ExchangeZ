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

package haveno.desktop.main.overlays.windows;

import haveno.common.UserThread;
import haveno.common.util.Utilities;
import haveno.core.btcz.BtczChainCopyMaker;
import haveno.core.btcz.rpc.BtczRpcConfig;
import haveno.core.locale.Res;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.main.overlays.Overlay;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.util.GUIUtil;
import java.io.File;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.stage.DirectoryChooser;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: makes an addition to the app's copy of the BitcoinZ chain (Ctrl+B), with the node
 * the app uses, for a release of the repository (BtczChainCopyMaker).
 */
@Slf4j
public class ChainCopyWindow extends Overlay<ChainCopyWindow> {

    private final BtczRpcConfig rpcConfig;
    private BtczChainCopyMaker.Plan plan;
    private File folder;
    private boolean working;
    private boolean made;

    public ChainCopyWindow(BtczRpcConfig rpcConfig) {
        this.rpcConfig = rpcConfig;
        type = Type.Attention;
    }

    public void show() {
        if (headLine == null) headLine = Res.get("chainCopy.headline");
        width = 900;
        createGridPane();
        addHeadLine();
        addContent();
        applyStyles();
        display();
    }

    @Override
    protected void setupKeyHandler(Scene scene) {
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE && !working) {
                e.consume();
                hide();
            }
        });
    }

    private void addContent() {
        gridPane.getColumnConstraints().get(0).setHalignment(HPos.LEFT);
        gridPane.getColumnConstraints().remove(1);

        Label info = new Label(Res.get("chainCopy.info"));
        info.setWrapText(true);
        addRow(info);

        Label planLabel = new Label(Res.get("chainCopy.checking"));
        planLabel.setWrapText(true);
        addRow(planLabel);

        Label folderLabel = new Label(Res.get("chainCopy.noFolder"));
        folderLabel.setWrapText(true);
        Button folderButton = new AutoTooltipButton(Res.get("chainCopy.chooseFolder"));
        HBox folderRow = new HBox(10, folderButton, folderLabel);
        addRow(folderRow);

        Button makeButton = new AutoTooltipButton(Res.get("chainCopy.make"));
        makeButton.getStyleClass().add("action-button");
        makeButton.setDisable(true);
        addRow(makeButton);

        Label progressLabel = new Label();
        progressLabel.setWrapText(true);
        addRow(progressLabel);

        Button openButton = new AutoTooltipButton(Res.get("chainCopy.openFolder"));
        openButton.setVisible(false);
        openButton.setManaged(false);
        Button closeButton = new AutoTooltipButton(Res.get("shared.close"));
        HBox buttons = new HBox(10, openButton, closeButton);
        GridPane.setMargin(buttons, new Insets(10, 0, 0, 0));
        addRow(buttons);

        Runnable updateMakeButton = () -> makeButton.setDisable(working || made || folder == null || plan == null || !plan.isWorthMaking() || !plan.nodeHasTheBlocks());

        // start with the folder used last
        File last = GUIUtil.lastFolder();
        if (last != null) {
            folder = last;
            folderLabel.setText(Res.get("chainCopy.folder", last.getAbsolutePath(), last.getUsableSpace() / 1_000_000));
        }

        // ask the node which blocks an addition would hold
        new Thread(() -> {
            try {
                BtczChainCopyMaker.Plan found = new BtczChainCopyMaker(rpcConfig).plan();
                UserThread.execute(() -> {
                    plan = found;
                    String text = Res.get("chainCopy.plan", found.getStartHeight() - 1, found.getStartHeight(), found.getEndHeight(), found.getBlockCount());
                    if (!found.isWorthMaking()) text += "\n\n" + Res.get("chainCopy.plan.tooFew");
                    else if (!found.nodeHasTheBlocks()) text += "\n\n" + Res.get("chainCopy.plan.pruned", found.getPruneHeight());
                    planLabel.setText(text);
                    updateMakeButton.run();
                });
            } catch (RuntimeException e) {
                log.info("Can't make a chain copy addition now: {}", e.getMessage());
                UserThread.execute(() -> planLabel.setText(Res.get("chainCopy.cantPlan", e.getMessage())));
            }
        }, "ChainCopyPlan").start();

        folderButton.setOnAction(e -> {
            DirectoryChooser chooser = new DirectoryChooser();
            if (folder != null && folder.isDirectory()) chooser.setInitialDirectory(folder);
            File chosen = chooser.showDialog(gridPane.getScene().getWindow());
            if (chosen == null) return;
            GUIUtil.rememberFolder(new File(chosen, "x"));
            folder = chosen;
            folderLabel.setText(Res.get("chainCopy.folder", chosen.getAbsolutePath(), chosen.getUsableSpace() / 1_000_000));
            updateMakeButton.run();
        });

        makeButton.setOnAction(e -> {
            working = true;
            updateMakeButton.run();
            folderButton.setDisable(true);
            closeButton.setDisable(true);
            File into = folder;
            new Thread(() -> {
                try {
                    BtczChainCopyMaker.Result result = new BtczChainCopyMaker(rpcConfig).make(into,
                            step -> UserThread.execute(() -> progressLabel.setText(step)));
                    UserThread.execute(() -> {
                        made = true;
                        progressLabel.setText(Res.get("chainCopy.done", result.getParts().size(), result.getReleaseTag(), into.getAbsolutePath()));
                        openButton.setVisible(true);
                        openButton.setManaged(true);
                    });
                } catch (Exception ex) {
                    log.warn("Could not make the chain copy addition: {}", ex.toString());
                    UserThread.execute(() -> {
                        progressLabel.setText("");
                        new Popup().warning(Res.get("chainCopy.failed", ex.getMessage())).show();
                    });
                } finally {
                    UserThread.execute(() -> {
                        working = false;
                        folderButton.setDisable(false);
                        closeButton.setDisable(false);
                        updateMakeButton.run();
                    });
                }
            }, "ChainCopyMaker").start();
        });
        openButton.setOnAction(e -> {
            try {
                Utilities.openFile(folder);
            } catch (Exception ex) {
                log.warn("Could not open {}: {}", folder, ex.getMessage());
            }
        });
        closeButton.setOnAction(e -> hide());
    }

    private void addRow(Node node) {
        GridPane.setRowIndex(node, ++rowIndex);
        GridPane.setMargin(node, new Insets(6, 0, 0, 0));
        gridPane.getChildren().add(node);
    }
}
