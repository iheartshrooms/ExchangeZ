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

package haveno.desktop.components.paymentmethods;

import haveno.core.account.witness.AccountAgeWitnessService;
import haveno.core.locale.Res;
import haveno.core.locale.TradeCurrency;
import haveno.core.payment.AtomicSwapAccount;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.payload.AtomicSwapAccountPayload;
import haveno.core.util.coin.CoinFormatter;
import haveno.core.util.validation.InputValidator;
import haveno.desktop.util.FormBuilder;
import haveno.desktop.util.Layout;
import java.util.List;
import javafx.collections.FXCollections;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.util.StringConverter;

import static haveno.desktop.util.FormBuilder.addCompactTopLabelTextField;

/**
 * An ExchangeZ atomic swap account: the coin swapped with BTCZ (one with a node set up in the app)
 * and the coin the trader's security deposits are in, BTCZ or that coin. It holds no payment
 * details, since the coins move by locks on their own chains.
 */
public class AtomicSwapForm extends PaymentMethodForm {

    private final AtomicSwapAccount account;
    private final List<TradeCurrency> availableCoins;
    private ComboBox<String> depositCoinComboBox;

    public AtomicSwapForm(PaymentAccount paymentAccount,
                          List<TradeCurrency> availableCoins,
                          AccountAgeWitnessService accountAgeWitnessService,
                          InputValidator inputValidator,
                          GridPane gridPane,
                          int gridRow,
                          CoinFormatter formatter) {
        super(paymentAccount, accountAgeWitnessService, inputValidator, gridPane, gridRow, formatter);
        this.account = (AtomicSwapAccount) paymentAccount;
        this.availableCoins = availableCoins;
    }

    @Override
    public void addFormForAddAccount() {
        gridRowFrom = gridRow + 1;

        Label info = FormBuilder.addMultilineLabel(gridPane, ++gridRow, Res.get("payment.atomicSwap.info"), Layout.COMPACT_FIRST_ROW_DISTANCE);
        info.setMaxWidth(700);

        currencyComboBox = FormBuilder.addComboBox(gridPane, ++gridRow, Res.get("payment.atomicSwap.coin"));
        currencyComboBox.setItems(FXCollections.observableArrayList(availableCoins));
        currencyComboBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(TradeCurrency coin) {
                return coin == null ? "" : coin.getNameAndCode();
            }

            @Override
            public TradeCurrency fromString(String s) {
                return null;
            }
        });
        currencyComboBox.setOnAction(e -> {
            TradeCurrency coin = currencyComboBox.getSelectionModel().getSelectedItem();
            paymentAccount.setSingleTradeCurrency(coin);
            fillDepositCoins(coin);
            updateFromInputs();
        });

        depositCoinComboBox = FormBuilder.addComboBox(gridPane, ++gridRow, Res.get("payment.atomicSwap.depositCoin"));
        depositCoinComboBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(String coin) {
                if (coin == null) return "";
                return AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ.equals(coin) ? Res.get("payment.atomicSwap.depositCoin.btcz") : coin;
            }

            @Override
            public String fromString(String s) {
                return null;
            }
        });
        depositCoinComboBox.setOnAction(e -> {
            String depositCoin = depositCoinComboBox.getSelectionModel().getSelectedItem();
            if (depositCoin != null) account.setDepositCoin(depositCoin);
            updateFromInputs();
        });
        Label depositInfo = FormBuilder.addMultilineLabel(gridPane, ++gridRow, Res.get("payment.atomicSwap.depositCoin.info"), 0);
        depositInfo.setMaxWidth(700);

        addAccountNameTextFieldWithAutoFillToggleButton();
        if (availableCoins.size() == 1) currencyComboBox.getSelectionModel().select(0);
        fillDepositCoins(currencyComboBox.getSelectionModel().getSelectedItem());
        if (currencyComboBox.getSelectionModel().getSelectedItem() != null) {
            paymentAccount.setSingleTradeCurrency(currencyComboBox.getSelectionModel().getSelectedItem());
        }
        updateFromInputs();
    }

    // the deposit can be in BTCZ (chosen first) or the swap's coin
    private void fillDepositCoins(TradeCurrency coin) {
        String selected = account.getDepositCoin();
        depositCoinComboBox.setItems(coin == null
                ? FXCollections.observableArrayList(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ)
                : FXCollections.observableArrayList(AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ, coin.getCode()));
        if (!depositCoinComboBox.getItems().contains(selected)) selected = AtomicSwapAccountPayload.DEPOSIT_COIN_BTCZ;
        depositCoinComboBox.getSelectionModel().select(selected);
        account.setDepositCoin(selected);
    }

    @Override
    protected void autoFillNameTextField() {
        if (useCustomAccountNameToggleButton != null && !useCustomAccountNameToggleButton.isSelected()) {
            TradeCurrency coin = account.getSingleTradeCurrency();
            accountNameTextField.setText(coin == null ? "" : Res.get("payment.atomicSwap.accountName", coin.getCode(), account.getDepositCoin()));
        }
    }

    @Override
    public void addFormForEditAccount() {
        gridRowFrom = gridRow;
        addAccountNameTextFieldWithAutoFillToggleButton();
        addCompactTopLabelTextField(gridPane, ++gridRow, Res.get("shared.paymentMethod"), Res.get(account.getPaymentMethod().getId()));
        TradeCurrency coin = account.getSingleTradeCurrency();
        addCompactTopLabelTextField(gridPane, ++gridRow, Res.get("payment.atomicSwap.coin"), coin == null ? "" : coin.getNameAndCode());
        addCompactTopLabelTextField(gridPane, ++gridRow, Res.get("payment.atomicSwap.depositCoin"), account.getDepositCoin());
    }

    @Override
    public void updateAllInputsValid() {
        allInputsValid.set(isAccountNameValid()
                && account.getSingleTradeCurrency() != null
                && account.getDepositCoin() != null);
    }
}
