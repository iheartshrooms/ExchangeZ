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

import haveno.common.proto.ProtoUtil;
import haveno.common.proto.network.NetworkPayload;
import haveno.common.proto.persistable.PersistablePayload;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * A trader's swap lock: the coins it trades, locked on their chain (SwapScript) until the other
 * trader claims them with the secret or they refund to the trader at the refund height. The BTCZ
 * buyer locks the swap coin first, the seller then locks BTCZ. Saved before the coins are sent,
 * without a transaction id, so a restart finds the lock instead of sending again.
 */
@Value
public class SwapLock implements NetworkPayload, PersistablePayload {
    String coin; // BTCZ, BTC or LTC
    @Nullable
    String txid; // null while being sent
    int vout;
    long amount; // in the coin's smallest units
    long refundHeight;

    public static SwapLock pending(String coin, long amount, long refundHeight) {
        return new SwapLock(coin, null, -1, amount, refundHeight);
    }

    public SwapLock sent(String txid, int vout) {
        return new SwapLock(coin, txid, vout, amount, refundHeight);
    }

    public boolean isSent() {
        return txid != null;
    }

    @Override
    public protobuf.SwapLock toProtoMessage() {
        protobuf.SwapLock.Builder builder = protobuf.SwapLock.newBuilder()
                .setCoin(coin)
                .setVout(vout)
                .setAmount(amount)
                .setRefundHeight(refundHeight);
        if (txid != null) builder.setTxid(txid);
        return builder.build();
    }

    public static SwapLock fromProto(protobuf.SwapLock proto) {
        return new SwapLock(proto.getCoin(), ProtoUtil.stringOrNullFromProto(proto.getTxid()), proto.getVout(), proto.getAmount(), proto.getRefundHeight());
    }
}
