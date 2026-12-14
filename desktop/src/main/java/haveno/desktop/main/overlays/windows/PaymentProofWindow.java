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
import haveno.core.btcz.BtczPaymentProof;
import haveno.core.locale.Res;
import haveno.core.util.validation.InputValidator;
import haveno.desktop.components.InputTextField;
import haveno.desktop.main.overlays.Overlay;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.util.Layout;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static haveno.desktop.util.FormBuilder.addInputTextField;
import static haveno.desktop.util.FormBuilder.addMultilineLabel;

/**
 * Asks a buyer paying with crypto for the payment's transaction ID, as proof of payment. Optional,
 * but sending without one asks the buyer to confirm first.
 */
public class PaymentProofWindow extends Overlay<PaymentProofWindow> {
    // long enough for the warning to fade out before the next window opens
    private static final long REOPEN_DELAY_MS = 400;

    private final String currencyCode;
    private Consumer<String> onConfirm;
    private InputTextField txIdTextField;
    private Runnable afterHidden;

    public PaymentProofWindow(String currencyCode) {
        super();
        this.currencyCode = currencyCode;
        type = Type.Confirmation;
        headLine = Res.get("portfolio.pending.step2_buyer.paymentProof.headline");
        actionButtonText = Res.get("portfolio.pending.step2_buyer.paymentSent");
        closeButtonText = Res.get("shared.cancel");
    }

    /**
     * Called with the transaction ID entered, or null when the buyer sends without one.
     */
    public PaymentProofWindow onConfirm(Consumer<String> onConfirm) {
        this.onConfirm = onConfirm;
        return this;
    }

    @Override
    public void show() {
        width = 868;
        createGridPane();
        addHeadLine();
        addContent();
        addButtons();
        applyStyles();
        display();
    }

    private void addContent() {
        addMultilineLabel(gridPane, ++rowIndex, Res.get("portfolio.pending.step2_buyer.paymentProof.info", currencyCode), 0, width - 64);
        txIdTextField = addInputTextField(gridPane, ++rowIndex, Res.get("portfolio.pending.step2_buyer.paymentProof.txId", currencyCode),
                Layout.COMPACT_FIRST_ROW_DISTANCE);
        txIdTextField.setValidator(new InputValidator() {
            @Override
            public ValidationResult validate(String input) {
                if (BtczPaymentProof.normalize(input).isEmpty() || BtczPaymentProof.isValid(currencyCode, input)) return new ValidationResult(true);
                return new ValidationResult(false, Res.get("portfolio.pending.step2_buyer.paymentProof.invalid", currencyCode));
            }
        });
    }

    @Override
    protected void addButtons() {
        super.addButtons();

        // the action checks the transaction ID instead of closing right away
        actionButton.setOnAction(event -> {
            String txId = BtczPaymentProof.normalize(txIdTextField.getText());
            if (txId.isEmpty()) {
                hideThen(this::showMissingProofWarning);
            } else if (BtczPaymentProof.isValid(currencyCode, txId)) {
                hideThen(() -> confirm(txId));
            } else {
                txIdTextField.resetValidation();
            }
        });
    }

    // the next window opens once this one has faded out, else it can stay invisible
    private void hideThen(Runnable next) {
        afterHidden = next;
        hide();
    }

    @Override
    protected void onHidden() {
        super.onHidden();
        Runnable next = afterHidden;
        afterHidden = null;
        if (next != null) UserThread.execute(next);
    }

    private void showMissingProofWarning() {
        new Popup().warning(Res.get("portfolio.pending.step2_buyer.paymentProof.missing"))
                .actionButtonText(Res.get("portfolio.pending.step2_buyer.paymentProof.sendWithout"))
                .onAction(() -> UserThread.runAfter(() -> confirm(null), REOPEN_DELAY_MS, TimeUnit.MILLISECONDS))
                .closeButtonText(Res.get("portfolio.pending.step2_buyer.paymentProof.addId"))
                .onClose(() -> UserThread.runAfter(() -> new PaymentProofWindow(currencyCode).onConfirm(onConfirm).show(),
                        REOPEN_DELAY_MS, TimeUnit.MILLISECONDS))
                .show();
    }

    private void confirm(String txId) {
        if (onConfirm != null) onConfirm.accept(txId);
    }
}
