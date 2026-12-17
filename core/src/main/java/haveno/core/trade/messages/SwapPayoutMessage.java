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
import haveno.core.swap.SwapPayoutOffer;
import haveno.network.p2p.NodeAddress;
import lombok.EqualsAndHashCode;
import lombok.Value;

/**
 * ExchangeZ atomic swaps: the seller sends the buyer the deposits' payouts it signed, once it has
 * claimed the swap coin. Sent again until acknowledged.
 */
@EqualsAndHashCode(callSuper = true)
@Value
public final class SwapPayoutMessage extends TradeMailboxMessage {
    private final NodeAddress senderNodeAddress;
    private final SwapPayoutOffer payoutOffer;

    public SwapPayoutMessage(String tradeId, NodeAddress senderNodeAddress, String uid, SwapPayoutOffer payoutOffer) {
        super(Version.getP2PMessageVersion(), tradeId, uid);
        this.senderNodeAddress = senderNodeAddress;
        this.payoutOffer = payoutOffer;
    }

    @Override
    public protobuf.NetworkEnvelope toProtoNetworkEnvelope() {
        protobuf.SwapPayoutMessage.Builder builder = protobuf.SwapPayoutMessage.newBuilder()
                .setTradeId(offerId)
                .setSenderNodeAddress(senderNodeAddress.toProtoMessage())
                .setUid(uid)
                .setPayoutOffer(payoutOffer.toProtoMessage());
        return getNetworkEnvelopeBuilder().setSwapPayoutMessage(builder).build();
    }

    public static SwapPayoutMessage fromProto(protobuf.SwapPayoutMessage proto, String messageVersion) {
        return new SwapPayoutMessage(proto.getTradeId(), NodeAddress.fromProto(proto.getSenderNodeAddress()), proto.getUid(), SwapPayoutOffer.fromProto(proto.getPayoutOffer()));
    }

    @Override
    public String toString() {
        return "SwapPayoutMessage {" +
                "\n     senderNodeAddress=" + senderNodeAddress +
                ",\n     btczPayout=" + (payoutOffer.getBtczPayoutTxHex() != null) +
                ",\n     swapCoinPayoutFee=" + payoutOffer.getSwapCoinPayoutFee() +
                "\n} " + super.toString();
    }
}
