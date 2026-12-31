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

package haveno.core.swap.electrum;

import haveno.core.swap.SwapCoin;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Locale;
import javax.annotation.Nullable;
import org.bitcoinj.core.Base58;

/**
 * ExchangeZ: Bitcoin and Litecoin addresses for the wallet ExchangeZ holds itself: SegWit
 * addresses (bech32, and bech32m for Taproot, BIP 173 and 350) and the older base58 ones, turned
 * into the output script they pay, and the wallet's own native SegWit (P2WPKH) addresses.
 */
public final class ElectrumAddress {

    private static final String CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
    private static final int BECH32_CONST = 1;
    private static final int BECH32M_CONST = 0x2bc830a3;

    private final String hrp;
    private final int p2pkhVersion;
    private final int[] p2shVersions;

    private ElectrumAddress(String hrp, int p2pkhVersion, int... p2shVersions) {
        this.hrp = hrp;
        this.p2pkhVersion = p2pkhVersion;
        this.p2shVersions = p2shVersions;
    }

    public static ElectrumAddress of(SwapCoin coin, boolean regtest) {
        if (coin == SwapCoin.BTC) return regtest ? new ElectrumAddress("bcrt", 0x6f, 0xc4) : new ElectrumAddress("bc", 0x00, 0x05);
        // Litecoin's P2SH addresses start with M (0x32), and older ones with 3 like Bitcoin's (0x05)
        return regtest ? new ElectrumAddress("rltc", 0x6f, 0x3a, 0xc4) : new ElectrumAddress("ltc", 0x30, 0x32, 0x05);
    }

    /**
     * The native SegWit address of a 20-byte public key hash.
     */
    public String p2wpkh(byte[] pubKeyHash) {
        return encodeSegwit(0, pubKeyHash);
    }

    /**
     * The output script an address pays.
     *
     * @throws IllegalArgumentException if it isn't a valid address of this coin and chain
     */
    public byte[] toScriptPubKey(String address) {
        String trimmed = address.trim();
        int separator = trimmed.lastIndexOf('1');
        if (separator > 0 && trimmed.substring(0, separator).equalsIgnoreCase(hrp)) return segwitScript(trimmed);
        byte[] decoded;
        try {
            decoded = Base58.decodeChecked(trimmed);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not a valid address: " + address);
        }
        if (decoded.length != 21) throw new IllegalArgumentException("Not a valid address: " + address);
        int version = decoded[0] & 0xff;
        byte[] hash = Arrays.copyOfRange(decoded, 1, 21);
        if (version == p2pkhVersion) return concat(new byte[]{0x76, (byte) 0xa9, 0x14}, hash, new byte[]{(byte) 0x88, (byte) 0xac});
        for (int p2sh : p2shVersions) {
            if (version == p2sh) return concat(new byte[]{(byte) 0xa9, 0x14}, hash, new byte[]{(byte) 0x87});
        }
        throw new IllegalArgumentException("Not an address of this coin: " + address);
    }

    /**
     * The address an output script pays, or null for a script that has none (such as OP_RETURN).
     */
    @Nullable
    public String fromScript(byte[] script) {
        int length = script.length;
        if (length >= 4 && length <= 42 && (script[0] == 0 || ((script[0] & 0xff) >= 0x51 && (script[0] & 0xff) <= 0x60)) && (script[1] & 0xff) == length - 2) {
            int version = script[0] == 0 ? 0 : (script[0] & 0xff) - 0x50;
            if (version == 0 && length != 22 && length != 34) return null;
            return encodeSegwit(version, Arrays.copyOfRange(script, 2, length));
        }
        if (length == 25 && (script[0] & 0xff) == 0x76 && (script[1] & 0xff) == 0xa9 && script[2] == 20 && (script[23] & 0xff) == 0x88 && (script[24] & 0xff) == 0xac) {
            return Base58.encodeChecked(p2pkhVersion, Arrays.copyOfRange(script, 3, 23));
        }
        if (length == 23 && (script[0] & 0xff) == 0xa9 && script[1] == 20 && (script[22] & 0xff) == 0x87) {
            return Base58.encodeChecked(p2shVersions[0], Arrays.copyOfRange(script, 2, 22));
        }
        return null;
    }

    public boolean isValid(String address) {
        try {
            toScriptPubKey(address);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ---------------------------------------- bech32 ----------------------------------------

    String encodeSegwit(int witnessVersion, byte[] program) {
        byte[] converted = convertBits(program, 8, 5, true);
        byte[] data = new byte[1 + converted.length];
        data[0] = (byte) witnessVersion;
        System.arraycopy(converted, 0, data, 1, converted.length);
        int constant = witnessVersion == 0 ? BECH32_CONST : BECH32M_CONST;
        int checksum = polymod(concat(hrpExpand(hrp), data, new byte[6])) ^ constant;
        StringBuilder out = new StringBuilder(hrp).append('1');
        for (byte b : data) out.append(CHARSET.charAt(b));
        for (int i = 0; i < 6; i++) out.append(CHARSET.charAt((checksum >> (5 * (5 - i))) & 31));
        return out.toString();
    }

    private byte[] segwitScript(String address) {
        if (!address.equals(address.toLowerCase(Locale.ROOT)) && !address.equals(address.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Mixed case in address: " + address);
        }
        String lower = address.toLowerCase(Locale.ROOT);
        int separator = lower.lastIndexOf('1');
        if (lower.length() > 90 || lower.length() - separator - 1 < 7) throw new IllegalArgumentException("Not a valid address: " + address);
        byte[] data = new byte[lower.length() - separator - 1];
        for (int i = 0; i < data.length; i++) {
            int value = CHARSET.indexOf(lower.charAt(separator + 1 + i));
            if (value < 0) throw new IllegalArgumentException("Not a valid address: " + address);
            data[i] = (byte) value;
        }
        int witnessVersion = data[0];
        int expected = witnessVersion == 0 ? BECH32_CONST : BECH32M_CONST;
        if (witnessVersion > 16 || polymod(concat(hrpExpand(hrp), data)) != expected) {
            throw new IllegalArgumentException("Not a valid address (checksum): " + address);
        }
        byte[] program = convertBits(Arrays.copyOfRange(data, 1, data.length - 6), 5, 8, false);
        if (program.length < 2 || program.length > 40 || (witnessVersion == 0 && program.length != 20 && program.length != 32)) {
            throw new IllegalArgumentException("Not a valid address: " + address);
        }
        byte[] script = new byte[2 + program.length];
        script[0] = (byte) (witnessVersion == 0 ? 0 : 0x50 + witnessVersion); // OP_0, or OP_1 to OP_16
        script[1] = (byte) program.length;
        System.arraycopy(program, 0, script, 2, program.length);
        return script;
    }

    private static int polymod(byte[] values) {
        int[] generator = {0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3};
        int checksum = 1;
        for (byte value : values) {
            int top = checksum >>> 25;
            checksum = ((checksum & 0x1ffffff) << 5) ^ (value & 0xff);
            for (int i = 0; i < 5; i++) if (((top >> i) & 1) == 1) checksum ^= generator[i];
        }
        return checksum;
    }

    private static byte[] hrpExpand(String hrp) {
        byte[] out = new byte[hrp.length() * 2 + 1];
        for (int i = 0; i < hrp.length(); i++) {
            out[i] = (byte) (hrp.charAt(i) >> 5);
            out[i + hrp.length() + 1] = (byte) (hrp.charAt(i) & 31);
        }
        return out;
    }

    private static byte[] convertBits(byte[] data, int from, int to, boolean pad) {
        int acc = 0;
        int bits = 0;
        int max = (1 << to) - 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte b : data) {
            int value = b & 0xff;
            if ((value >> from) != 0) throw new IllegalArgumentException("Bad address data");
            acc = (acc << from) | value;
            bits += from;
            while (bits >= to) {
                bits -= to;
                out.write((acc >> bits) & max);
            }
        }
        if (pad) {
            if (bits > 0) out.write((acc << (to - bits)) & max);
        } else if (bits >= from || ((acc << (to - bits)) & max) != 0) {
            throw new IllegalArgumentException("Bad address padding");
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }
}
