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

package haveno.core.swap.script;

/**
 * The chains a swap lock can be on, and how their locks and spends are built: BitcoinZ uses
 * pay-to-script-hash with Zcash version 4 transactions signed per ZIP 243; Bitcoin and Litecoin
 * use pay-to-witness-script-hash signed per BIP 143.
 */
public enum SwapChain {
    BTCZ(false),
    BTC(true),
    LTC(true);

    private final boolean segwit;

    SwapChain(boolean segwit) {
        this.segwit = segwit;
    }

    public boolean isSegwit() {
        return segwit;
    }
}
