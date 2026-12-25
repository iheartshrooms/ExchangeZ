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
package haveno.desktop.main.settings.alerts;

import com.google.inject.Inject;
import haveno.common.UserThread;
import haveno.core.app.AppInfo;
import haveno.core.locale.Res;
import haveno.core.notifications.tradealerts.TradeAlertEvent;
import haveno.core.notifications.tradealerts.TradeAlertService;
import haveno.core.notifications.tradealerts.TradeAlertSettings;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.common.view.FxmlView;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.InputTextField;
import static haveno.desktop.util.FormBuilder.addCheckBox;
import static haveno.desktop.util.FormBuilder.addHyperlinkWithIcon;
import static haveno.desktop.util.FormBuilder.addInputTextField;
import static haveno.desktop.util.FormBuilder.addMultilineLabel;
import static haveno.desktop.util.FormBuilder.addSlideToggleButton;
import static haveno.desktop.util.FormBuilder.addTitledGroupBg;
import haveno.desktop.util.Layout;
import java.util.EnumMap;
import java.util.Map;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;

/**
 * ExchangeZ: Settings → Alerts. Trade alerts on or off (off at first), on this computer, by
 * Telegram or Discord with a code from the ExchangeZ alert bot, and which trade steps alert.
 */
@FxmlView
public class AlertsView extends ActivatableView<GridPane, Void> {

    private final TradeAlertService tradeAlertService;
    private final TradeAlertSettings settings;
    private int gridRow = 0;
    private ToggleButton enabled, desktop;
    private InputTextField code;
    private Button saveCode, sendTest;
    private Label testResult;
    private final Map<TradeAlertEvent, CheckBox> events = new EnumMap<>(TradeAlertEvent.class);

    @Inject
    public AlertsView(TradeAlertService tradeAlertService) {
        super();
        this.tradeAlertService = tradeAlertService;
        this.settings = tradeAlertService.getSettings();
    }

    @Override
    public void initialize() {
        addTitledGroupBg(root, gridRow, 4, Res.get("tradeAlerts.title"));
        Label about = addMultilineLabel(root, gridRow, Res.get("tradeAlerts.about"), Layout.FIRST_ROW_DISTANCE);
        about.setMaxWidth(900);
        enabled = addSlideToggleButton(root, ++gridRow, Res.get("tradeAlerts.enabled"));
        desktop = addSlideToggleButton(root, ++gridRow, Res.get("tradeAlerts.desktop"));
        Label desktopInfo = addMultilineLabel(root, ++gridRow, Res.get("tradeAlerts.desktop.info"), 0);
        desktopInfo.setMaxWidth(900);

        addTitledGroupBg(root, ++gridRow, 6, Res.get("tradeAlerts.messages.title"), Layout.GROUP_DISTANCE);
        Label howTo = addMultilineLabel(root, gridRow, Res.get("tradeAlerts.messages.howTo"), Layout.FIRST_ROW_AND_GROUP_DISTANCE);
        howTo.setMaxWidth(900);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("tradeAlerts.messages.guide"), AppInfo.GUIDE + "alerts.html");
        code = addInputTextField(root, ++gridRow, Res.get("tradeAlerts.code"));
        code.setMaxWidth(500);
        code.setPromptText(Res.get("tradeAlerts.code.prompt"));
        saveCode = new AutoTooltipButton(Res.get("tradeAlerts.code.save"));
        sendTest = new AutoTooltipButton(Res.get("tradeAlerts.test"));
        sendTest.getStyleClass().add("action-button");
        HBox buttons = new HBox(10, saveCode, sendTest);
        GridPane.setRowIndex(buttons, ++gridRow);
        root.getChildren().add(buttons);
        testResult = addMultilineLabel(root, ++gridRow, "", 0);
        testResult.setMaxWidth(900);
        // takes no room until there is something to say
        testResult.managedProperty().bind(testResult.textProperty().isNotEmpty());
        testResult.visibleProperty().bind(testResult.managedProperty());
        Label privacy = addMultilineLabel(root, ++gridRow, Res.get("tradeAlerts.messages.privacy"), 0);
        privacy.setMaxWidth(900);

        TradeAlertEvent[] switchable = TradeAlertEvent.switchable();
        addTitledGroupBg(root, ++gridRow, switchable.length, Res.get("tradeAlerts.events.title"), Layout.GROUP_DISTANCE);
        boolean first = true;
        for (TradeAlertEvent event : switchable) {
            CheckBox checkBox = addCheckBox(root, first ? gridRow : ++gridRow, Res.get("tradeAlerts.event." + event.name()), 4);
            if (first) GridPane.setMargin(checkBox, new javafx.geometry.Insets(Layout.FIRST_ROW_AND_GROUP_DISTANCE, 0, 0, 0));
            first = false;
            events.put(event, checkBox);
        }
    }

    @Override
    protected void activate() {
        enabled.setSelected(settings.isEnabled());
        desktop.setSelected(settings.isDesktop());
        code.setText(settings.getCode() == null ? "" : settings.getCode());
        testResult.setText("");
        events.forEach((event, checkBox) -> checkBox.setSelected(settings.isOn(event)));
        refreshDisabled();

        enabled.setOnAction(e -> {
            settings.setEnabled(enabled.isSelected());
            refreshDisabled();
        });
        desktop.setOnAction(e -> settings.setDesktop(desktop.isSelected()));
        events.forEach((event, checkBox) -> checkBox.setOnAction(e -> settings.setOn(event, checkBox.isSelected())));
        saveCode.setOnAction(e -> saveCode());
        sendTest.setOnAction(e -> sendTest());
    }

    @Override
    protected void deactivate() {
        enabled.setOnAction(null);
        desktop.setOnAction(null);
        events.values().forEach(checkBox -> checkBox.setOnAction(null));
        saveCode.setOnAction(null);
        sendTest.setOnAction(null);
    }

    // everything but the main switch waits until alerts are on
    private void refreshDisabled() {
        boolean off = !enabled.isSelected();
        desktop.setDisable(off);
        code.setDisable(off);
        saveCode.setDisable(off);
        sendTest.setDisable(off);
        events.values().forEach(checkBox -> checkBox.setDisable(off));
    }

    // an empty code removes it; anything else must look like a code
    private boolean saveCode() {
        String text = code.getText() == null ? "" : code.getText().trim();
        if (!text.isEmpty() && !TradeAlertSettings.isValidCode(text)) {
            testResult.setText(Res.get("tradeAlerts.code.invalid"));
            return false;
        }
        settings.setCode(text.isEmpty() ? null : text);
        testResult.setText(Res.get(text.isEmpty() ? "tradeAlerts.code.removed" : "tradeAlerts.code.saved"));
        return true;
    }

    private void sendTest() {
        if (!saveCode()) return;
        String saved = settings.getCode();
        sendTest.setDisable(true);
        testResult.setText(Res.get(saved == null ? "tradeAlerts.test.desktopOnly" : "tradeAlerts.test.sending"));
        tradeAlertService.sendTest(saved).thenAccept(error -> UserThread.execute(() -> {
            sendTest.setDisable(!enabled.isSelected());
            if (saved == null) return;
            testResult.setText(error == null ? Res.get("tradeAlerts.test.sent") : Res.get("tradeAlerts.test." + error));
        }));
    }
}
