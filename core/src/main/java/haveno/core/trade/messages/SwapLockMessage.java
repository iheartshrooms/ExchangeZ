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

package haveno.core.trade.messages;

import haveno.common.app.Version;
import haveno.core.swap.SwapLock;
import haveno.network.p2p.NodeAddress;
import lombok.EqualsAndHashCode;
import lombok.Value;

/**
 * ExchangeZ atomic swaps: a trader tells the other trader and the arbitrator that its swap lock is
 * sent, and where, so the other trader can check it on the chain and the arbitrator knows it in a
 * dispute. Sent again until acknowledged.
 */
@EqualsAndHashCode(callSuper = true)
@Value
public final class SwapLockMessage extends TradeMailboxMessage {
    private final NodeAddress senderNodeAddress;
    private final SwapLock swapLock;

    public SwapLockMessage(String tradeId, NodeAddress senderNodeAddress, String uid, SwapLock swapLock) {
        super(Version.getP2PMessageVersion(), tradeId, uid);
        this.senderNodeAddress = senderNodeAddress;
        this.swapLock = swapLock;
    }

    @Override
    public protobuf.NetworkEnvelope toProtoNetworkEnvelope() {
        protobuf.SwapLockMessage.Builder builder = protobuf.SwapLockMessage.newBuilder()
                .setTradeId(offerId)
                .setSenderNodeAddress(senderNodeAddress.toProtoMessage())
                .setUid(uid)
                .setSwapLock(swapLock.toProtoMessage());
        return getNetworkEnvelopeBuilder().setSwapLockMessage(builder).build();
    }

    public static SwapLockMessage fromProto(protobuf.SwapLockMessage proto, String messageVersion) {
        return new SwapLockMessage(proto.getTradeId(), NodeAddress.fromProto(proto.getSenderNodeAddress()), proto.getUid(), SwapLock.fromProto(proto.getSwapLock()));
    }

    @Override
    public String toString() {
        return "SwapLockMessage {" +
                "\n     senderNodeAddress=" + senderNodeAddress +
                ",\n     swapLock=" + swapLock +
                "\n} " + super.toString();
    }
}
