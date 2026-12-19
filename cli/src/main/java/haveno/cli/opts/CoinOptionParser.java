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

package haveno.cli.opts;


import joptsimple.OptionSpec;

import static haveno.cli.opts.OptLabel.OPT_COIN;
import static haveno.cli.opts.OptLabel.OPT_COUNT;

/**
 * Options of the ExchangeZ coin wallet calls: the coin (BTCZ, the default, BTC or LTC), and for
 * getcointxs how many of the most recent transactions to show.
 */
public class CoinOptionParser extends AbstractMethodOptionParser implements MethodOpts {

    final OptionSpec<String> coinOpt = parser.accepts(OPT_COIN, "coin: btcz (default), btc or ltc")
            .withRequiredArg()
            .defaultsTo("BTCZ");

    final OptionSpec<Integer> countOpt = parser.accepts(OPT_COUNT, "number of most recent transactions (default 20)")
            .withRequiredArg()
            .ofType(Integer.class)
            .defaultsTo(20);

    public CoinOptionParser(String[] args) {
        super(args);
    }

    public CoinOptionParser parse() {
        return (CoinOptionParser) super.parse();
    }

    public String getCoin() {
        return options.valueOf(coinOpt);
    }

    public int getCount() {
        return options.valueOf(countOpt);
    }
}
