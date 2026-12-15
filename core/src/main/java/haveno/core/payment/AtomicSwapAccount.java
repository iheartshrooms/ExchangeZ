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

package haveno.core.payment;

import haveno.core.api.model.PaymentAccountFormField;
import haveno.core.locale.CryptoCurrency;
import haveno.core.locale.TradeCurrency;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import java.util.List;
import lombok.NonNull;

/**
 * An ExchangeZ atomic swap account: trades BTCZ for another coin inside the app, both coins
 * locked on their own chains. It holds no payment details, since every swap uses fresh addresses
 * of the user's own nodes; only the coin the user's security deposits are in.
 */
public final class AtomicSwapAccount extends PaymentAccount {

    // the coins the app has swap nodes for (haveno.core.swap.SwapCoin)
    public static final List<TradeCurrency> SUPPORTED_CURRENCIES = List.of(
            new CryptoCurrency("BTC", "Bitcoin"),
            new CryptoCurrency("LTC", "Litecoin"));

    private static final List<PaymentAccountFormField.FieldId> INPUT_FIELD_IDS = List.of(
            PaymentAccountFormField.FieldId.TRADE_CURRENCIES,
            PaymentAccountFormField.FieldId.ACCOUNT_NAME,
            PaymentAccountFormField.FieldId.SALT);

    public AtomicSwapAccount() {
        super(PaymentMethod.ATOMIC_SWAP);
    }

    @Override
    protected PaymentAccountPayload createPayload() {
        return new AtomicSwapAccountPayload(paymentMethod.getId(), id);
    }

    @Override
    public @NonNull List<TradeCurrency> getSupportedCurrencies() {
        return SUPPORTED_CURRENCIES;
    }

    @Override
    public @NonNull List<PaymentAccountFormField.FieldId> getInputFieldIds() {
        return INPUT_FIELD_IDS;
    }

    /**
     * The coin this user's security deposits are in: "BTCZ" or the swap's other coin.
     */
    public String getDepositCoin() {
        return ((AtomicSwapAccountPayload) paymentAccountPayload).getDepositCoin();
    }

    public void setDepositCoin(String depositCoin) {
        ((AtomicSwapAccountPayload) paymentAccountPayload).setDepositCoin(depositCoin);
    }

    @Override
    protected PaymentAccountFormField getEmptyFormField(PaymentAccountFormField.FieldId fieldId) {
        var field = super.getEmptyFormField(fieldId);
        if (field.getId() == PaymentAccountFormField.FieldId.TRADE_CURRENCIES) field.setComponent(PaymentAccountFormField.Component.SELECT_ONE);
        return field;
    }
}
