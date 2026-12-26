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

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.List;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: the public halves of the keys for the live network's privileged messages, in one place.
 * Each list holds public keys only; the secret halves stay with their holders (docs/network-keys.md).
 * An app accepts a privileged message only if it is signed with the secret half of a key listed here,
 * so a new key reaches traders with the next app release.
 */
public final class BtczNetworkKeys {

    /**
     * Urgent notices to every app (Ctrl+M) and messages to one trader.
     */
    public static final List<String> MAINNET_NOTICE_KEYS = List.of();

    /**
     * The filter (Ctrl+F): blocking offers, traders, payment accounts and old app versions.
     */
    public static final List<String> MAINNET_FILTER_KEYS = List.of();

    /**
     * Arbitrator registration (Ctrl+R in Account): one key for each approved arbitrator.
     */
    public static final List<String> MAINNET_ARBITRATOR_REGISTRATION_KEYS = List.of();

    /**
     * A new key pair: the public key, to be listed above, and the secret key, for its holder only.
     */
    public static KeyPair generate() {
        ECKey key = new ECKey(new SecureRandom());
        return new KeyPair(Utils.HEX.encode(key.getPubKey()), key.getPrivateKeyAsHex());
    }

    /**
     * Whether a secret key, as its holder would type it, belongs to the public key.
     */
    public static boolean matches(String secretKeyHex, String publicKeyHex) {
        try {
            ECKey key = ECKey.fromPrivate(new BigInteger(1, Utils.HEX.decode(secretKeyHex.trim())));
            return Utils.HEX.encode(key.getPubKey()).equals(publicKeyHex);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public record KeyPair(String publicKeyHex, String secretKeyHex) {
    }

    private BtczNetworkKeys() {
    }
}
