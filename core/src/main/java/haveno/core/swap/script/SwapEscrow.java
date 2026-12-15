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

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The 2-of-3 escrow that holds security deposits in Bitcoin or Litecoin, like the BitcoinZ
 * escrow: the buyer, the seller and the arbitrator each hold one key, and any two can pay it out.
 * Its script is OP_2 &lt;key&gt; &lt;key&gt; &lt;key&gt; OP_3 OP_CHECKMULTISIG with the keys
 * sorted (BIP 67), so the three parties build the same escrow whatever order they list the keys
 * in, paid to as pay-to-witness-script-hash.
 */
public final class SwapEscrow {

    private static final int OP_2 = 0x52;
    private static final int OP_3 = 0x53;
    private static final int OP_CHECKMULTISIG = 0xae;

    private final List<byte[]> pubKeys;
    private final byte[] script;

    public SwapEscrow(byte[] pubKey1, byte[] pubKey2, byte[] pubKey3) {
        List<byte[]> keys = new ArrayList<>();
        for (byte[] key : List.of(pubKey1, pubKey2, pubKey3)) {
            if (key == null || key.length != 33 || (key[0] != 2 && key[0] != 3)) throw new IllegalArgumentException("Public key must be 33 bytes, compressed");
            keys.add(SwapSecret.copy(key));
        }
        keys.sort(Comparator.comparing(key -> key, Arrays::compareUnsigned));
        for (int i = 1; i < keys.size(); i++) {
            if (Arrays.equals(keys.get(i - 1), keys.get(i))) throw new IllegalArgumentException("The three keys must differ");
        }
        this.pubKeys = keys;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(OP_2);
        for (byte[] key : keys) SwapScript.writePush(out, key);
        out.write(OP_3);
        out.write(OP_CHECKMULTISIG);
        this.script = out.toByteArray();
    }

    public byte[] getScript() {
        return SwapSecret.copy(script);
    }

    /**
     * The output script that pays the escrow (pay-to-witness-script-hash).
     */
    public byte[] getScriptPubKey() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(SwapScript.OP_0);
        SwapScript.writePush(out, SwapSecret.sha256(script));
        return out.toByteArray();
    }

    /**
     * Returns true if the key is one of the escrow's three.
     */
    public boolean hasKey(byte[] pubKey) {
        return indexOf(pubKey) >= 0;
    }

    // the key's place in the script, which orders the signatures of a spend
    int indexOf(byte[] pubKey) {
        for (int i = 0; i < pubKeys.size(); i++) {
            if (Arrays.equals(pubKeys.get(i), pubKey)) return i;
        }
        return -1;
    }
}
