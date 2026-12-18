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

package haveno.desktop.main.funds.swapcoin;

import com.google.inject.Inject;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodes;
import haveno.desktop.common.view.FxmlView;

/**
 * The Litecoin wallet tab in Funds, shown when a Litecoin node is set up for atomic swaps.
 */
@FxmlView
public class LtcWalletView extends SwapCoinWalletView {

    @Inject
    public LtcWalletView(SwapNodes swapNodes) {
        super(swapNodes.get(SwapCoin.LTC));
    }
}
