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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * The secret of a swap: 32 random bytes whose SHA-256 hash both locks carry. Revealing it to
 * claim one lock lets the other side claim the other.
 */
public final class SwapSecret {

    public static final int LENGTH = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private SwapSecret() {
    }

    public static byte[] create() {
        byte[] secret = new byte[LENGTH];
        RANDOM.nextBytes(secret);
        return secret;
    }

    public static byte[] hash(byte[] secret) {
        return sha256(secret);
    }

    /**
     * Returns true if the secret has the right length and hashes to the given hash.
     */
    public static boolean matches(byte[] secret, byte[] hash) {
        return secret != null && secret.length == LENGTH && MessageDigest.isEqual(sha256(secret), hash);
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] doubleSha256(byte[] data) {
        return sha256(sha256(data));
    }

    static byte[] copy(byte[] bytes) {
        return Arrays.copyOf(bytes, bytes.length);
    }
}
