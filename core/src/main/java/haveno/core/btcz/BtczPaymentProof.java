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

package haveno.core.btcz;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The transaction ID a buyer may add as proof when paying for BitcoinZ with another crypto. The
 * seller sees it and, in a dispute, the arbitrator, each with a link to a block explorer when one
 * is known for the coin.
 */
public final class BtczPaymentProof {

    // the protocol drops a transaction ID of 100 characters or more
    public static final int MAX_LENGTH = 99;

    private static final Pattern HEX_64 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ETHEREUM = Pattern.compile("(0x)?[0-9a-fA-F]{64}");
    private static final Pattern OTHER = Pattern.compile("\\S{8," + MAX_LENGTH + "}");

    private BtczPaymentProof() {
    }

    /**
     * The transaction ID as entered, without surrounding spaces.
     */
    public static String normalize(String txId) {
        return txId == null ? "" : txId.trim();
    }

    /**
     * Whether a transaction ID has the form one of the given coin has; for coins without a known
     * form, any 8 to 99 characters without spaces.
     */
    public static boolean isValid(String currencyCode, String txId) {
        String id = normalize(txId);
        if (id.length() > MAX_LENGTH) return false;
        String code = currencyCode == null ? "" : currencyCode.toUpperCase(Locale.ROOT);
        if (isEthereum(code)) return ETHEREUM.matcher(id).matches();
        if (isBitcoinLike(code) || code.endsWith("-TRC20")) return HEX_64.matcher(id).matches();
        return OTHER.matcher(id).matches();
    }

    /**
     * A block explorer page for the transaction, if one is known for the coin.
     */
    public static Optional<String> getExplorerUrl(String currencyCode, String txId) {
        if (!isValid(currencyCode, txId)) return Optional.empty();
        String id = normalize(txId);
        String code = currencyCode.toUpperCase(Locale.ROOT);
        switch (code) {
            case "BTC":
                return Optional.of("https://mempool.space/tx/" + id);
            case "BCH":
                return Optional.of("https://blockchair.com/bitcoin-cash/transaction/" + id);
            case "LTC":
                return Optional.of("https://blockchair.com/litecoin/transaction/" + id);
            default:
                break;
        }
        if (isEthereum(code)) return Optional.of("https://etherscan.io/tx/" + (id.startsWith("0x") ? id : "0x" + id));
        if (code.endsWith("-TRC20")) return Optional.of("https://tronscan.org/#/transaction/" + id);
        return Optional.empty();
    }

    private static boolean isBitcoinLike(String code) {
        return code.equals("BTC") || code.equals("BCH") || code.equals("LTC");
    }

    private static boolean isEthereum(String code) {
        return code.equals("ETH") || code.endsWith("-ERC20");
    }
}
