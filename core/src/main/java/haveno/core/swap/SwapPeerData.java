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
import haveno.common.proto.network.NetworkPayload;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * What a party to an atomic swap shares with the other two: a trader's key in the swap locks,
 * the party's key in the deposit escrow on the swap coin's chain, the buyer's hash of the swap
 * secret, and the coin of a trader's security deposit. Keys and the hash are hex strings.
 */
@Value
public class SwapPeerData implements NetworkPayload, PersistablePayload {
    @Nullable
    String swapPubKey;
    String escrowPubKey;
    @Nullable
    String secretHash;
    @Nullable
    String depositCoin;
    @Nullable
    String btczAddress; // a trader's, for a dispute ruling that pays it from the BitcoinZ escrow
    @Nullable
    String swapCoinAddress; // a trader's, for a ruling that pays it from the swap coin's escrow

    public SwapPeerData(@Nullable String swapPubKey, String escrowPubKey, @Nullable String secretHash, @Nullable String depositCoin) {
        this(swapPubKey, escrowPubKey, secretHash, depositCoin, null, null);
    }

    public SwapPeerData(@Nullable String swapPubKey, String escrowPubKey, @Nullable String secretHash, @Nullable String depositCoin,
                        @Nullable String btczAddress, @Nullable String swapCoinAddress) {
        this.swapPubKey = swapPubKey;
        this.escrowPubKey = escrowPubKey;
        this.secretHash = secretHash;
        this.depositCoin = depositCoin;
        this.btczAddress = btczAddress;
        this.swapCoinAddress = swapCoinAddress;
    }

    /**
     * This trader's address on a chain: BTCZ, or the swap coin.
     */
    @Nullable
    public String getAddress(String coin) {
        return "BTCZ".equals(coin) ? btczAddress : swapCoinAddress;
    }

    @Override
    public protobuf.SwapPeerData toProtoMessage() {
        protobuf.SwapPeerData.Builder builder = protobuf.SwapPeerData.newBuilder().setEscrowPubKey(escrowPubKey);
        if (swapPubKey != null) builder.setSwapPubKey(swapPubKey);
        if (secretHash != null) builder.setSecretHash(secretHash);
        if (depositCoin != null) builder.setDepositCoin(depositCoin);
        if (btczAddress != null) builder.setBtczAddress(btczAddress);
        if (swapCoinAddress != null) builder.setSwapCoinAddress(swapCoinAddress);
        return builder.build();
    }

    @Nullable
    public static SwapPeerData fromProto(protobuf.SwapPeerData proto) {
        if (proto.getEscrowPubKey().isEmpty()) return null;
        return new SwapPeerData(emptyToNull(proto.getSwapPubKey()), proto.getEscrowPubKey(), emptyToNull(proto.getSecretHash()), emptyToNull(proto.getDepositCoin()),
                emptyToNull(proto.getBtczAddress()), emptyToNull(proto.getSwapCoinAddress()));
    }

    private static String emptyToNull(String value) {
        return value.isEmpty() ? null : value;
    }
}
