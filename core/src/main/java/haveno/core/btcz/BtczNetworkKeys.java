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
import java.util.ArrayList;
import java.util.List;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;

/**
 * ExchangeZ: the public halves of the keys for the live network's privileged messages, in one place.
 * Each list holds public keys only; the secret halves stay with their holders (docs/network-keys.md).
 * An app accepts a privileged message only if it is signed with the secret half of a key listed here,
 * so a new key reaches traders with the next app release.
 *
 * Two levels: owner keys, and helper keys for people who help run the network. Both send notices and
 * filters alike, but only a filter signed with an owner key can revoke a key (the filter's list of
 * banned privileged keys), which then works at once in every app; a helper's filter can't revoke any
 * key, so an owner's revocation of a helper key can't be undone by the helper.
 */
public final class BtczNetworkKeys {

    /**
     * Urgent notices to every app (Ctrl+M) and messages to one trader.
     */
    public static final List<String> MAINNET_NOTICE_KEYS = List.of(
            "02e6c5c1ddc097a99ab8b529c46af545cbb2da3e78581368d93f5b853e5d022af3", // main
            "03b4993acb5003ca45f6609bbccc07747d8e7312158b2513f67ba543217e6fcac0" // spare
    );

    /**
     * The filter (Ctrl+F): blocking offers, traders, payment accounts and old app versions.
     */
    public static final List<String> MAINNET_FILTER_KEYS = List.of(
            "02e5b2d5770c435dd11193f9fe4f7494e229fc7b1c20bc30e3fb1c0577f9f155c9", // main
            "030b1c45fc61abc55dd8ea6002d4b37751ee466ed9accf13a11b5300280746716c" // spare
    );

    /**
     * Helper keys for notices: work as notice keys, and an owner's filter can revoke them at once.
     */
    public static final List<String> MAINNET_HELPER_NOTICE_KEYS = List.of();

    /**
     * Helper keys for the filter: work as filter keys, but can't revoke keys, and an owner's filter can revoke them at once.
     */
    public static final List<String> MAINNET_HELPER_FILTER_KEYS = List.of();

    /**
     * Arbitrator registration (Ctrl+R in Account): one key for each approved arbitrator.
     */
    public static final List<String> MAINNET_ARBITRATOR_REGISTRATION_KEYS = List.of(
            "028ab7ecd715d7884bdd28b6089a633c79e6f3d9a5717262aba0e38e177e230fd5", // first arbitrator
            "03b0b9237beaf8475be8cbb6838aee53dee9a1983c7f6b711ac2a9e77e6d98fe67", // spare 1, for an arbitrator still to be chosen
            "02b1404b5bae7db2d9f208aa1030a7a26ec962255d6048e0bc8797d83291976201", // spare 2, for an arbitrator still to be chosen
            "03f741752a3f0d4b814cc253f7ea537aa4a4e86956bc8827b8fe6e84fccdb223a8", // spare 3, for an arbitrator still to be chosen
            "02e0ca68c56a02bdbb069c3097945ec2d4183419eadc44f182f07c376fc288f66e", // spare 4, for an arbitrator still to be chosen
            "031b4a20c97578471272e8730ab130689d76250459024d04e5c453f8b24e574be1" // spare 5, for an arbitrator still to be chosen
    );

    /**
     * The notice keys apps accept on mainnet: the owners' and the helpers'.
     */
    public static List<String> mainnetNoticeKeys() {
        return concat(MAINNET_NOTICE_KEYS, MAINNET_HELPER_NOTICE_KEYS);
    }

    /**
     * The filter keys apps accept on mainnet: the owners' and the helpers'.
     */
    public static List<String> mainnetFilterKeys() {
        return concat(MAINNET_FILTER_KEYS, MAINNET_HELPER_FILTER_KEYS);
    }

    /**
     * Whether a public key is a helper's, so its filters can't revoke keys. Every other listed key is an owner's.
     */
    public static boolean isHelperKey(String publicKeyHex) {
        return MAINNET_HELPER_NOTICE_KEYS.contains(publicKeyHex) || MAINNET_HELPER_FILTER_KEYS.contains(publicKeyHex);
    }

    private static List<String> concat(List<String> owners, List<String> helpers) {
        List<String> keys = new ArrayList<>(owners);
        helpers.stream().filter(key -> !keys.contains(key)).forEach(keys::add);
        return List.copyOf(keys);
    }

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
