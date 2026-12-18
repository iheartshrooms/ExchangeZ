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

import haveno.core.api.model.PaymentAccountForm;
import haveno.core.api.model.PaymentAccountFormField;
import haveno.core.locale.CryptoCurrency;
import haveno.core.locale.TradeCurrency;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import java.util.List;
import lombok.NonNull;
import haveno.core.locale.Res;
import java.util.ArrayList;
import java.util.Collection;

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
            PaymentAccountFormField.FieldId.DEPOSIT_COIN,
            PaymentAccountFormField.FieldId.SALT);

    public AtomicSwapAccount() {
        super(PaymentMethod.ATOMIC_SWAP);
    }

    /**
     * A new atomic swap account for a coin, named "Atomic swap using <coin>", with its trade bond
     * in BTCZ until the trader picks another coin for a trade.
     */
    public static AtomicSwapAccount create(TradeCurrency coin) {
        AtomicSwapAccount account = new AtomicSwapAccount();
        account.init();
        account.setSingleTradeCurrency(coin);
        account.setAccountName(Res.get("payment.atomicSwap.accountName", coin.getCode()));
        return account;
    }

    /**
     * The atomic swap accounts to add so there is one for each of the given coins, as the app does
     * at startup for each coin whose node is set up, so nobody has to make one by hand.
     */
    public static List<AtomicSwapAccount> getMissing(Collection<? extends PaymentAccount> existing, Collection<String> coinCodes) {
        List<AtomicSwapAccount> missing = new ArrayList<>();
        for (TradeCurrency coin : SUPPORTED_CURRENCIES) {
            if (!coinCodes.contains(coin.getCode())) continue;
            boolean exists = existing.stream().anyMatch(account -> account instanceof AtomicSwapAccount
                    && account.getSingleTradeCurrency() != null && coin.getCode().equals(account.getSingleTradeCurrency().getCode()));
            if (!exists) missing.add(create(coin));
        }
        return missing;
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

    /**
     * Also checks that the deposit coin is BTCZ or the swap's other coin.
     */
    @Override
    public void validateForm(PaymentAccountForm form) {
        super.validateForm(form);
        String currency = null;
        String depositCoin = "";
        for (PaymentAccountFormField field : form.getFields()) {
            if (field.getId() == PaymentAccountFormField.FieldId.TRADE_CURRENCIES) currency = field.getValue();
            if (field.getId() == PaymentAccountFormField.FieldId.DEPOSIT_COIN && field.getValue() != null) depositCoin = field.getValue();
        }
        if (!depositCoin.isEmpty() && !AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(depositCoin) && !depositCoin.equals(currency)) {
            throw new IllegalArgumentException("A swap deposit must be in BTCZ or the swap's coin " + currency + ", not " + depositCoin);
        }
    }

    @Override
    protected PaymentAccountFormField getEmptyFormField(PaymentAccountFormField.FieldId fieldId) {
        var field = super.getEmptyFormField(fieldId);
        if (field.getId() == PaymentAccountFormField.FieldId.TRADE_CURRENCIES) field.setComponent(PaymentAccountFormField.Component.SELECT_ONE);
        return field;
    }
}
