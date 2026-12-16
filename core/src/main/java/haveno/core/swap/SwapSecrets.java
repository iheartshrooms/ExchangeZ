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

package haveno.core.swap;

import haveno.common.proto.persistable.PersistablePayload;
import javax.annotation.Nullable;
import lombok.Value;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;

/**
 * This party's own swap keys and, for the buyer, the swap secret, kept with the trade and never
 * sent. Hex strings.
 */
@Value
public class SwapSecrets implements PersistablePayload {
    @Nullable
    String swapPrivKey;
    String escrowPrivKey;
    @Nullable
    String secret;

    public ECKey getSwapKey() {
        return swapPrivKey == null ? null : ECKey.fromPrivate(Utils.HEX.decode(swapPrivKey));
    }

    public ECKey getEscrowKey() {
        return ECKey.fromPrivate(Utils.HEX.decode(escrowPrivKey));
    }

    public byte[] getSecretBytes() {
        return secret == null ? null : Utils.HEX.decode(secret);
    }

    @Override
    public protobuf.SwapSecrets toProtoMessage() {
        protobuf.SwapSecrets.Builder builder = protobuf.SwapSecrets.newBuilder().setEscrowPrivKey(escrowPrivKey);
        if (swapPrivKey != null) builder.setSwapPrivKey(swapPrivKey);
        if (secret != null) builder.setSecret(secret);
        return builder.build();
    }

    @Nullable
    public static SwapSecrets fromProto(protobuf.SwapSecrets proto) {
        if (proto.getEscrowPrivKey().isEmpty()) return null;
        return new SwapSecrets(proto.getSwapPrivKey().isEmpty() ? null : proto.getSwapPrivKey(), proto.getEscrowPrivKey(),
                proto.getSecret().isEmpty() ? null : proto.getSecret());
    }

    @Override
    public String toString() {
        return "SwapSecrets{hidden}";
    }
}
