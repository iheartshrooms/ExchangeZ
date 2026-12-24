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

package haveno.desktop.main.portfolio.pendingtrades.steps;

import de.jensd.fx.glyphs.fontawesome.FontAwesomeIcon;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.core.locale.Res;
import haveno.core.practice.PracticeNetwork;
import haveno.core.swap.SwapProgress;
import haveno.core.swap.SwapTradeService;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesViewModel;
import haveno.desktop.util.GlyphsDude;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/**
 * The trade screen of an atomic swap: each lock and claim with its status, how long until an
 * unclaimed lock goes back to its owner, and the network fees this trader paid. The swap runs by
 * itself; this only shows where it stands.
 */
public class SwapStepView extends TradeStepView {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "SwapStepView");
        thread.setDaemon(true);
        return thread;
    });
    private static final long REFRESH_SECONDS = 10;

    // made in addContent(), which the base class calls from its constructor before field initializers run
    private List<Label> moveLabels;
    private List<Label> detailLabels;
    private Label waitLabel;
    private Timer refreshTimer;
    private boolean active;

    public SwapStepView(PendingTradesViewModel model) {
        super(model);
    }

    @Override
    public void activate() {
        super.activate();
        active = true;
        refresh();
        refreshTimer = UserThread.runPeriodically(this::refresh, REFRESH_SECONDS);
    }

    @Override
    public void deactivate() {
        super.deactivate();
        active = false;
        if (refreshTimer != null) refreshTimer.stop();
        refreshTimer = null;
    }

    @Override
    protected void addContent() {
        addInfoBlock();
        moveLabels = new ArrayList<>();
        detailLabels = new ArrayList<>();
        VBox moves = new VBox(14);
        for (SwapProgress.Move ignored : SwapProgress.Move.values()) {
            Label move = new Label();
            move.setWrapText(true);
            move.setGraphicTextGap(10);
            move.getStyleClass().add("trade-body");
            Label detail = new Label();
            detail.setWrapText(true);
            detail.getStyleClass().add("trade-secondary");
            detail.visibleProperty().bind(detail.textProperty().isNotEmpty());
            detail.managedProperty().bind(detail.visibleProperty());
            moveLabels.add(move);
            detailLabels.add(detail);
            moves.getChildren().add(new VBox(2, move, detail));
        }
        gridPane.add(moves, 0, ++gridRow, 2, 1);
        waitLabel = new Label();
        waitLabel.setWrapText(true);
        waitLabel.getStyleClass().add("trade-secondary");
        waitLabel.visibleProperty().bind(waitLabel.textProperty().isNotEmpty());
        waitLabel.managedProperty().bind(waitLabel.visibleProperty());
        gridPane.add(waitLabel, 0, ++gridRow, 2, 1);
        if (PracticeNetwork.isActive()) {
            // in practice mode the swap coin's side runs on ExchangeZ's own pretend chain, with faster blocks
            Label practice = new Label(Res.get("practice.swap", trade.getOffer().getCounterCurrencyCode()));
            practice.setWrapText(true);
            practice.getStyleClass().add("trade-secondary");
            gridPane.add(practice, 0, ++gridRow, 2, 1);
        }
        updateStepCaption(Res.get("portfolio.swap.caption"));
    }

    @Override
    protected String getInfoBlockTitle() {
        return Res.get("portfolio.swap.title");
    }

    @Override
    protected String getInfoText() {
        return Res.get("portfolio.swap.info");
    }

    @Override
    protected String getFirstHalfOverWarnText() {
        return Res.get("portfolio.swap.halfOver");
    }

    @Override
    protected String getPeriodOverWarnText() {
        return Res.get("portfolio.swap.periodOver");
    }

    // the nodes are asked off the user thread, then the labels updated on it
    private void refresh() {
        SwapTradeService service = trade.getProcessModel().getSwapTradeService();
        if (service == null) return;
        EXECUTOR.execute(() -> {
            SwapProgress progress;
            try {
                progress = service.getProgress(trade);
            } catch (RuntimeException e) {
                log.warn("Could not get the swap's progress for trade {}: {}", trade.getShortId(), e.getMessage());
                return;
            }
            UserThread.execute(() -> {
                if (active) show(progress);
            });
        });
    }

    private void show(SwapProgress progress) {
        List<SwapProgress.Step> steps = progress.getSteps();
        for (int i = 0; i < steps.size() && i < moveLabels.size(); i++) {
            SwapProgress.Step step = steps.get(i);
            moveLabels.get(i).setText(getMoveText(step, progress.getSwapCoin()));
            moveLabels.get(i).setGraphic(GlyphsDude.createIcon(getIcon(step.getStatus()), "14"));
            moveLabels.get(i).setOpacity(step.getStatus() == SwapProgress.Status.WAITING ? 0.6 : 1);
            detailLabels.get(i).setText(getDetails(step));
        }
        waitLabel.setText(progress.getWaitReason() == null || progress.getSteps().get(steps.size() - 1).getStatus() == SwapProgress.Status.DONE
                ? "" : Res.get("portfolio.swap.lastStatus", progress.getWaitReason()));
        updateStepCaption(progress.isRefunded() ? Res.get("portfolio.swap.caption.refunded") : Res.get("portfolio.swap.caption"));
    }

    private static String getMoveText(SwapProgress.Step step, String swapCoin) {
        String who = step.isMine() ? "you" : "other";
        String amount = step.getAmount() > 0 ? formatAmount(step.getAmount()) + " " : "";
        String text = step.getMove() == SwapProgress.Move.BONDS_RETURNED
                ? Res.get("portfolio.swap.move.BONDS_RETURNED")
                : Res.get("portfolio.swap.move." + step.getMove().name() + "." + who, amount, step.getCoin(), swapCoin);
        switch (step.getStatus()) {
            case DONE:
                return text + " " + Res.get("portfolio.swap.status.done");
            case IN_PROGRESS:
                return text + " " + Res.get("portfolio.swap.status.inProgress");
            case REFUNDED:
                return text + " " + Res.get("portfolio.swap.status.refunded");
            default:
                return text;
        }
    }

    private static String getDetails(SwapProgress.Step step) {
        List<String> details = new ArrayList<>();
        if (step.getTxid() != null) details.add(Res.get("portfolio.swap.detail.txid", step.getTxid()));
        if (step.getBlocksLeft() != null) {
            details.add(step.getBlocksLeft() <= 0
                    ? Res.get("portfolio.swap.detail.refundNow")
                    : Res.get("portfolio.swap.detail.refundIn", formatDuration(step.getBlocksLeft() * step.getBlockSeconds()), step.getBlocksLeft()));
        }
        if (step.getFeePaid() != null) details.add(Res.get("portfolio.swap.detail.fee", formatAmount(step.getFeePaid()), step.getCoin()));
        return String.join("\n", details);
    }

    // a coin amount without trailing zeros, keeping two decimals (400000.00, 0.000108)
    private static String formatAmount(long satoshis) {
        BigDecimal amount = BigDecimal.valueOf(satoshis, 8).stripTrailingZeros();
        return amount.scale() < 2 ? amount.setScale(2).toPlainString() : amount.toPlainString();
    }

    private static String formatDuration(long seconds) {
        long minutes = Math.max(1, seconds / 60);
        if (minutes < 60) return Res.get("portfolio.swap.minutes", minutes);
        return Res.get("portfolio.swap.hours", minutes / 60, minutes % 60);
    }

    private static FontAwesomeIcon getIcon(SwapProgress.Status status) {
        switch (status) {
            case DONE:
                return FontAwesomeIcon.CHECK_CIRCLE;
            case IN_PROGRESS:
                return FontAwesomeIcon.ARROW_CIRCLE_RIGHT;
            case REFUNDED:
                return FontAwesomeIcon.UNDO;
            default:
                return FontAwesomeIcon.CIRCLE_ALT;
        }
    }
}
