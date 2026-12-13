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

package haveno.core.presentation;

import com.google.inject.Inject;
import haveno.common.UserThread;
import haveno.core.api.model.XmrBalanceInfo;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.BtczOfferService;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.wallet.BtczWalletService;
import haveno.core.trade.HavenoUtils;
import haveno.core.xmr.Balances;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class BalancePresentation {

    private final ReadOnlyObjectWrapper<XmrBalanceInfo> balanceInfo = new ReadOnlyObjectWrapper<>();
    @Getter
    private final StringProperty availableBalance = new SimpleStringProperty();
    @Getter
    private final StringProperty pendingBalance = new SimpleStringProperty();
    @Getter
    private final StringProperty reservedBalance = new SimpleStringProperty();

    @Inject
    public BalancePresentation(Balances balances, BtczConnectionService btczConnectionService, BtczWalletService btczWalletService) {
        if (BtczOfferService.isBitcoinZ()) {
            watchBtczBalances(btczConnectionService, btczWalletService);
            return;
        }
        balances.getUpdateCounter().addListener((observable, oldValue, newValue) -> {
            XmrBalanceInfo info = balances.getBalances();
            UserThread.execute(() -> {
                balanceInfo.set(info);
                availableBalance.set(HavenoUtils.formatXmr(info.getAvailableBalance(), true));
                pendingBalance.set(HavenoUtils.formatXmr(info.getPendingBalance(), true));
                reservedBalance.set(HavenoUtils.formatXmr(info.getReservedBalance(), true));
            });
        });
    }

    // on BitcoinZ networks the balances come from the BitcoinZ node, read as often as the node is checked:
    // available (confirmed and not reserved), incoming (unconfirmed) and reserved for offers
    private void watchBtczBalances(BtczConnectionService btczConnectionService, BtczWalletService btczWalletService) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BtczBalances");
            thread.setDaemon(true);
            return thread;
        });
        long intervalMs = btczConnectionService.getPollInterval().toMillis();
        executor.scheduleWithFixedDelay(() -> {
            if (btczConnectionService.getStatus().getState() != BtczNodeStatus.State.SYNCED) return;
            try {
                long available = btczWalletService.getAvailableBalance().longValueExact();
                long pending = btczWalletService.getUnconfirmedBalance().longValueExact();
                long reserved = btczWalletService.getLockedBalance().longValueExact();
                setBalances(new XmrBalanceInfo(available + pending + reserved, available, pending, reserved, 0));
            } catch (RuntimeException e) {
                log.warn("Could not get BitcoinZ balances: {}", e.getMessage());
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    private void setBalances(XmrBalanceInfo info) {
        UserThread.execute(() -> {
            balanceInfo.set(info);
            availableBalance.set(HavenoUtils.formatXmr(info.getAvailableBalance(), true));
            pendingBalance.set(HavenoUtils.formatXmr(info.getPendingBalance(), true));
            reservedBalance.set(HavenoUtils.formatXmr(info.getReservedBalance(), true));
        });
    }

    public ReadOnlyObjectProperty<XmrBalanceInfo> balanceInfoProperty() {
        return balanceInfo.getReadOnlyProperty();
    }
}
