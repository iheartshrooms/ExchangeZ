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

package haveno.common.config;

import lombok.Getter;
import org.bitcoinj.core.NetworkParameters;
import org.bitcoinj.params.MainNetParams;
import org.bitcoinj.params.RegTestParams;
import org.bitcoinj.utils.MonetaryFormat;

public enum BaseCurrencyNetwork {
    XMR_MAINNET(new XmrMainNetParams(), "XMR", "MAINNET", "Monero"), // TODO (woodser): network params are part of bitcoinj and shouldn't be needed. only used to get MonetaryFormat? replace with MonetaryFormat if so
    XMR_STAGENET(new XmrStageNetParams(), "XMR", "STAGENET", "Monero"),
    XMR_LOCAL(new XmrRegTestParams(), "XMR", "REGTEST", "Monero"),
    BTCZ_MAINNET(new BtczMainNetParams(), "BTCZ", "MAINNET", "BitcoinZ"),
    BTCZ_TESTNET(new BtczTestNetParams(), "BTCZ", "TESTNET", "BitcoinZ"),
    BTCZ_LOCAL(new BtczRegTestParams(), "BTCZ", "REGTEST", "BitcoinZ");

    @Getter
    private final NetworkParameters parameters;
    @Getter
    private final String currencyCode;
    @Getter
    private final String network;
    @Getter
    private final String currencyName;

    // the coin this network trades
    public TradeCoin getCoin() {
        return TradeCoin.valueOf(currencyCode);
    }

    // whether this network trades Monero, so the Monero wallet and node connection run
    public boolean isMonero() {
        return getCoin() == TradeCoin.XMR;
    }

    BaseCurrencyNetwork(NetworkParameters parameters, String currencyCode, String network, String currencyName) {
        this.parameters = parameters;
        this.currencyCode = currencyCode;
        this.network = network;
        this.currencyName = currencyName;
    }

    public boolean isMainnet() {
        return "MAINNET".equals(network);
    }

    public boolean isLocal() {
        return "REGTEST".equals(network);
    }

    // the public test network: Monero's stagenet or BitcoinZ's testnet
    public boolean isStagenet() {
        return "STAGENET".equals(network) || "TESTNET".equals(network);
    }

    public long getDefaultMinFeePerVbyte() {
        return 15;  // 2021-02-22 due to mempool congestion, increased from 2
    }

    private static final MonetaryFormat XMR_MONETARY_FORMAT = new MonetaryFormat().minDecimals(2).repeatOptionalDecimals(2, 3).noCode().code(0, "XMR");

    private static class XmrMainNetParams extends MainNetParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return XMR_MONETARY_FORMAT;
        }
    }

    private static class XmrRegTestParams extends RegTestParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return XMR_MONETARY_FORMAT;
        }
    }

    private static class XmrStageNetParams extends MainNetParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return XMR_MONETARY_FORMAT;
        }
    }

    private static final MonetaryFormat BTCZ_MONETARY_FORMAT = new MonetaryFormat().minDecimals(2).repeatOptionalDecimals(2, 3).noCode().code(0, "BTCZ");

    private static class BtczMainNetParams extends MainNetParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return BTCZ_MONETARY_FORMAT;
        }
    }

    private static class BtczTestNetParams extends MainNetParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return BTCZ_MONETARY_FORMAT;
        }
    }

    private static class BtczRegTestParams extends RegTestParams {
        @Override
        public MonetaryFormat getMonetaryFormat() {
            return BTCZ_MONETARY_FORMAT;
        }
    }
}
