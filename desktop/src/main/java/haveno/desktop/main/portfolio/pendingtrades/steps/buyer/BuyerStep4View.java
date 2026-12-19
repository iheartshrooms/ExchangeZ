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

package haveno.desktop.main.portfolio.pendingtrades.steps.buyer;

import haveno.desktop.main.portfolio.pendingtrades.TradeFormPane;
import haveno.common.UserThread;
import haveno.common.app.DevEnv;
import haveno.core.btcz.BtczAmounts;
import haveno.core.btcz.BtczTradeService;
import haveno.core.locale.Res;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.swap.SwapAmounts;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapProgress;
import haveno.core.swap.SwapTradeService;
import haveno.core.user.DontShowAgainLookup;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.TextFieldWithCopyIcon;
import haveno.desktop.main.MainView;
import haveno.desktop.main.overlays.notifications.Notification;
import haveno.desktop.main.overlays.windows.TradeFeedbackWindow;
import haveno.desktop.main.portfolio.PortfolioView;
import haveno.desktop.main.portfolio.closedtrades.ClosedTradesView;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesViewModel;
import haveno.desktop.main.portfolio.pendingtrades.steps.TradeStepView;
import haveno.desktop.util.GlyphsDude;
import de.jensd.fx.glyphs.fontawesome.FontAwesomeIcon;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Button;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static haveno.desktop.util.FormBuilder.addCompactTopLabelTextField;
import static haveno.desktop.util.FormBuilder.addCompactTopLabelTextFieldWithCopyIcon;

public class BuyerStep4View extends TradeStepView {

    private Button closeButton;

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor, Initialisation
    ///////////////////////////////////////////////////////////////////////////////////////////

    public BuyerStep4View(PendingTradesViewModel model) {
        super(model);
    }

    @Override
    public void activate() {
        super.activate();
        // Don't display any trade step info when trade is complete
        hideTradeStepInfo();
    }

    @Override
    public void deactivate() {
        super.deactivate();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Content
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    protected void addContent() {
        gridPane.getColumnConstraints().get(1).setHgrow(Priority.SOMETIMES);

        Label completedTradeLabel = new Label();
        if (trade.getDisputeState().isMediated()) {
            completedTradeLabel.setText(Res.get("portfolio.pending.step5_buyer.groupTitle.mediated"));
        } else if (trade.getDisputeState().isDisputed() && trade.getDisputeResult() != null) {
            completedTradeLabel.setText(Res.get("portfolio.pending.step5_buyer.groupTitle.arbitrated"));
        } else if (trade.isCanceled()) {
            completedTradeLabel.setText(Res.get("portfolio.pending.step5_buyer.groupTitle.canceled"));
        } else {
            completedTradeLabel.setText(Res.get("portfolio.pending.step5_buyer.groupTitle"));
        }

        completedTradeLabel.setWrapText(true);
        completedTradeLabel.getStyleClass().add("trade-action-title");
        completedTradeLabel.setGraphic(GlyphsDude.createIcon(FontAwesomeIcon.CHECK_CIRCLE, "22"));
        completedTradeLabel.getGraphic().getStyleClass().add("trade-completed-icon");
        completedTradeLabel.setGraphicTextGap(10);
        gridPane.add(completedTradeLabel, 0, gridRow, 2, 1);
        if (trade.isPaymentReceived()) {
            TradeFormPane summary = new TradeFormPane();
            TextFieldWithCopyIcon xmrAmount = addCompactTopLabelTextFieldWithCopyIcon(summary, 0, getXmrTradeAmountLabel(), model.getTradeVolume()).second;
            xmrAmount.setCopyWithoutCurrencyPostFix(true);
            xmrAmount.setCopyAccessibleText(Res.get("shared.copyToClipboard") + ": " + model.getTradeVolume());
            TextFieldWithCopyIcon paymentAmount = addCompactTopLabelTextFieldWithCopyIcon(summary, 1, getTraditionalTradeAmountLabel(), model.getFiatVolume()).second;
            paymentAmount.setCopyWithoutCurrencyPostFix(true);
            paymentAmount.setCopyAccessibleText(Res.get("shared.copyToClipboard") + ": " + model.getFiatVolume());
            addCompactTopLabelTextField(summary, 2, Res.get("portfolio.pending.step5_buyer.refunded"), model.getSecurityDeposit());
            addCompactTopLabelTextField(summary, 3, Res.get("portfolio.pending.step5_buyer.tradeFee"), model.getTradeFee());
            summary.finish(false);
            // amounts fit on one line, so undo the wrapping text area finish() gives copy fields
            xmrAmount.setWrapText(false);
            paymentAmount.setWrapText(false);
            summary.getStyleClass().add("trade-completed-summary");
            gridPane.add(summary, 0, ++gridRow, 2, 1);
        } else if (SwapTradeService.isSwap(trade) && trade.isPayoutPublished()) {
            gridPane.add(createSwapSummary(), 0, ++gridRow, 2, 1);
        }

        closeButton = new AutoTooltipButton(Res.get("shared.close"));
        closeButton.setDefaultButton(true);
        closeButton.getStyleClass().add("action-button");
        GridPane.setRowIndex(closeButton, ++gridRow);
        GridPane.setMargin(closeButton, new Insets(4, 0, 0, 0));
        gridPane.getChildren().add(closeButton);

        closeButton.setOnAction(e -> {
            handleTradeCompleted();
            model.dataModel.tradeManager.onTradeCompleted(trade);
        });

        String key = "tradeCompleted" + trade.getId();
        if (!DevEnv.isDevMode() && DontShowAgainLookup.showAgain(key) && !trade.isCanceled()) {
            DontShowAgainLookup.dontShowAgain(key, true);
            new Notification().headLine(Res.get("notification.tradeCompleted.headline"))
                    .notification(Res.get("notification.tradeCompleted.msg"))
                    .autoClose()
                    .show();
        }
    }

    // a swap has no payment to confirm: it shows what was swapped, the bond paid back and the
    // trade fee in the bond's coin, and the network fees this trader paid for its locks and claims
    private TradeFormPane createSwapSummary() {
        TradeFormPane summary = new TradeFormPane();
        addCompactTopLabelTextField(summary, 0, getXmrTradeAmountLabel(), model.getTradeVolume());
        addCompactTopLabelTextField(summary, 1, getTraditionalTradeAmountLabel(), model.getFiatVolume());
        SwapTradeService service = trade.getProcessModel().getSwapTradeService();
        String bondCoin = service == null ? AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ : service.getOwnDepositCoin(trade);
        boolean btczBond = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(bondCoin);
        BigInteger bond = BtczTradeService.getSwapEscrowAmount(trade.getOffer().getOfferPayload(), trade.getAmount(), trade.getPrice(), trade.isBuyer(), bondCoin);
        BigInteger tradeFee = trade.isMaker() ? trade.getMakerFee() : trade.getTakerFee();
        addCompactTopLabelTextField(summary, 2, Res.get("portfolio.pending.step5_buyer.refunded"),
                btczBond ? model.getSecurityDeposit() : BtczAmounts.format(bond) + " " + bondCoin);
        addCompactTopLabelTextField(summary, 3, Res.get("portfolio.pending.step5_buyer.tradeFee"),
                tradeFee.signum() == 0 ? Res.get("shared.none") : btczBond ? model.getTradeFee()
                        : BtczAmounts.format(SwapAmounts.toCoinPayment(tradeFee, trade.getPrice())) + " " + bondCoin);
        TextField networkFees = addCompactTopLabelTextField(summary, 4, Res.get("portfolio.swap.summary.networkFees"), "").second;
        summary.finish(false);
        summary.getStyleClass().add("trade-completed-summary");
        if (service != null) {
            Thread thread = new Thread(() -> {
                String fees;
                try {
                    fees = getSwapNetworkFees(service.getProgress(trade));
                } catch (RuntimeException e) {
                    log.warn("Could not get the swap's network fees for trade {}: {}", trade.getShortId(), e.getMessage());
                    return;
                }
                UserThread.execute(() -> networkFees.setText(fees));
            }, "SwapSummary");
            thread.setDaemon(true);
            thread.start();
        }
        return summary;
    }

    // this trader's network fees by coin, such as "0.00001721 BTCZ + 0.00000401 BTC"
    private static String getSwapNetworkFees(SwapProgress progress) {
        Map<String, Long> byCoin = new LinkedHashMap<>();
        for (SwapProgress.Step step : progress.getSteps()) {
            if (step.isMine() && step.getFeePaid() != null) byCoin.merge(step.getCoin(), step.getFeePaid(), Long::sum);
        }
        if (byCoin.isEmpty()) return Res.get("portfolio.swap.summary.networkFees.unknown");
        List<String> fees = new ArrayList<>();
        byCoin.forEach((coin, fee) -> fees.add(SwapCoin.toCoinString(fee) + " " + coin));
        return String.join(" + ", fees);
    }

    private void handleTradeCompleted() {
        if (closeCallback != null) closeCallback.run(); // move focus off the button before it's disabled and removed
        closeButton.setDisable(true);
        model.dataModel.xmrWalletService.swapAddressEntryToAvailable(trade.getId(), XmrAddressEntry.Context.TRADE_PAYOUT);

        if (!trade.isCanceled()) openTradeFeedbackWindow();
    }

    private void openTradeFeedbackWindow() {
        String key = "feedbackPopupAfterTrade";
        if (!DevEnv.isDevMode() && preferences.showAgain(key)) {
            UserThread.runAfter(() -> new TradeFeedbackWindow()
                    .dontShowAgainId(key)
                    .actionButtonTextWithGoTo("portfolio.tab.history")
                    .onAction(() -> model.dataModel.navigation.navigateTo(MainView.class, PortfolioView.class, ClosedTradesView.class))
                    .show(), 500, TimeUnit.MILLISECONDS);
        }
    }

    protected String getXmrTradeAmountLabel() {
        return Res.get("portfolio.pending.step5_buyer.bought");
    }

    protected String getTraditionalTradeAmountLabel() {
        return Res.get("portfolio.pending.step5_buyer.paid");
    }
}
