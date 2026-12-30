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

package haveno.desktop.main.help;

import com.google.inject.Inject;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.util.Utilities;
import haveno.core.app.AppInfo;
import haveno.core.locale.Res;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.common.view.FxmlView;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.util.Layout;
import java.io.File;
import java.io.IOException;
import javafx.scene.control.Button;
import javafx.scene.layout.GridPane;

import static haveno.desktop.util.FormBuilder.addButton;
import static haveno.desktop.util.FormBuilder.addCompactTopLabelTextField;
import static haveno.desktop.util.FormBuilder.addHyperlinkWithIcon;
import static haveno.desktop.util.FormBuilder.addMultilineLabel;
import static haveno.desktop.util.FormBuilder.addTitledGroupBg;

// ExchangeZ: one obvious place for the guide, the community chats and bug reports
@FxmlView
public class HelpView extends ActivatableView<GridPane, Void> {

    private final File logFile;
    private Button openLogButton;
    private int gridRow = 0;

    @Inject
    public HelpView(Config config) {
        super();
        logFile = new File(config.appDataDir, "haveno.log");
    }

    @Override
    public void initialize() {
        addTitledGroupBg(root, gridRow, 5, Res.get("help.guide.title"));
        addMultilineLabel(root, gridRow, Res.get("help.guide.info"), Layout.FIRST_ROW_DISTANCE);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("help.guide.start"), AppInfo.GUIDE);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("help.guide.faq"), AppInfo.GUIDE + "faq.html");
        addHyperlinkWithIcon(root, ++gridRow, Res.get("help.guide.disputes"), AppInfo.GUIDE + "disputes.html");
        addHyperlinkWithIcon(root, ++gridRow, Res.get("help.guide.safety"), AppInfo.GUIDE + "safety.html");

        addTitledGroupBg(root, ++gridRow, 3, Res.get("help.community.title"), Layout.GROUP_DISTANCE);
        addMultilineLabel(root, gridRow, Res.get("help.community.info"), Layout.FIRST_ROW_AND_GROUP_DISTANCE);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("setting.about.discord"), AppInfo.DISCORD);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("setting.about.telegram"), AppInfo.TELEGRAM);

        addTitledGroupBg(root, ++gridRow, 4, Res.get("help.report.title"), Layout.GROUP_DISTANCE);
        addMultilineLabel(root, gridRow, Res.get("help.report.info"), Layout.FIRST_ROW_AND_GROUP_DISTANCE);
        addHyperlinkWithIcon(root, ++gridRow, Res.get("help.report.github"), AppInfo.ISSUES + "/new");
        addCompactTopLabelTextField(root, ++gridRow, Res.get("setting.about.version"), Version.VERSION);
        openLogButton = addButton(root, ++gridRow, Res.get("account.backup.openLogFile"));
    }

    @Override
    protected void activate() {
        openLogButton.setOnAction(event -> {
            try {
                Utilities.openFile(logFile);
            } catch (IOException e) {
                log.warn("Could not open the log file {}: {}", logFile, e.getMessage());
                new Popup().warning(Res.get("help.report.logNotOpened", logFile.getAbsolutePath())).show();
            }
        });
    }

    @Override
    protected void deactivate() {
        openLogButton.setOnAction(null);
    }
}
