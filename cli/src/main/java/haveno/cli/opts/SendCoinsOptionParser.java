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

import static haveno.cli.opts.OptLabel.OPT_ADDRESS;
import static haveno.cli.opts.OptLabel.OPT_AMOUNT;
import static haveno.cli.opts.OptLabel.OPT_COIN;
import static haveno.cli.opts.OptLabel.OPT_DRY_RUN;
import static haveno.cli.opts.OptLabel.OPT_SEND_ALL;

public class SendCoinsOptionParser extends AbstractMethodOptionParser implements MethodOpts {

    final OptionSpec<String> coinOpt = parser.accepts(OPT_COIN, "coin: btcz (default), btc or ltc")
            .withRequiredArg()
            .defaultsTo("BTCZ");

    final OptionSpec<String> addressOpt = parser.accepts(OPT_ADDRESS, "address to send to")
            .withRequiredArg();

    final OptionSpec<String> amountOpt = parser.accepts(OPT_AMOUNT, "amount to send, in whole coins (such as 1.5)")
            .withRequiredArg();

    final OptionSpec<Void> sendAllOpt = parser.accepts(OPT_SEND_ALL, "send the whole available balance, the network fee taken from it");

    final OptionSpec<Void> dryRunOpt = parser.accepts(OPT_DRY_RUN, "check the payment and show its fee without sending it");

    public SendCoinsOptionParser(String[] args) {
        super(args);
    }

    public SendCoinsOptionParser parse() {
        super.parse();

        // Short circuit opt validation if user just wants help.
        if (options.has(helpOpt))
            return this;

        if (!options.has(addressOpt) || options.valueOf(addressOpt).isEmpty())
            throw new IllegalArgumentException("no address specified");

        boolean hasAmount = options.has(amountOpt) && !options.valueOf(amountOpt).isEmpty();
        if (hasAmount == options.has(sendAllOpt))
            throw new IllegalArgumentException("specify either an amount or --send-all");

        return this;
    }

    public String getCoin() {
        return options.valueOf(coinOpt);
    }

    public String getAddress() {
        return options.valueOf(addressOpt);
    }

    public String getAmount() {
        return options.has(amountOpt) ? options.valueOf(amountOpt) : "";
    }

    public boolean isSendAll() {
        return options.has(sendAllOpt);
    }

    public boolean isDryRun() {
        return options.has(dryRunOpt);
    }
}
