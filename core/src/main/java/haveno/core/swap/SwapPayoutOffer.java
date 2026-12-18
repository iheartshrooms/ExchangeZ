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

import com.google.protobuf.ByteString;
import haveno.common.proto.ProtoUtil;
import haveno.common.proto.network.NetworkPayload;
import haveno.common.proto.persistable.PersistablePayload;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * The deposits' payouts of a swap, signed by the seller once it has claimed the swap coin, for
 * the buyer to add its signature and broadcast once it has claimed the BTCZ: the BitcoinZ
 * escrow's payout as a signed transaction, and the seller's signatures of the swap coin escrow's
 * payout, which the buyer builds the same way from the trade's data and this fee.
 */
@Value
public class SwapPayoutOffer implements NetworkPayload, PersistablePayload {
    @Nullable
    String btczPayoutTxHex;
    long swapCoinPayoutFee;
    List<byte[]> swapCoinPayoutSignatures;

    @Override
    public protobuf.SwapPayoutOffer toProtoMessage() {
        protobuf.SwapPayoutOffer.Builder builder = protobuf.SwapPayoutOffer.newBuilder().setSwapCoinPayoutFee(swapCoinPayoutFee);
        if (btczPayoutTxHex != null) builder.setBtczPayoutTxHex(btczPayoutTxHex);
        for (byte[] signature : swapCoinPayoutSignatures) builder.addSwapCoinPayoutSignatures(ByteString.copyFrom(signature));
        return builder.build();
    }

    public static SwapPayoutOffer fromProto(protobuf.SwapPayoutOffer proto) {
        List<byte[]> signatures = new ArrayList<>();
        for (ByteString signature : proto.getSwapCoinPayoutSignaturesList()) signatures.add(signature.toByteArray());
        return new SwapPayoutOffer(ProtoUtil.stringOrNullFromProto(proto.getBtczPayoutTxHex()), proto.getSwapCoinPayoutFee(), signatures);
    }

    // byte arrays compare by content, so the same offer received again is recognized
    public boolean sameAs(SwapPayoutOffer other) {
        if (other == null || swapCoinPayoutFee != other.swapCoinPayoutFee || !Objects.equals(btczPayoutTxHex, other.btczPayoutTxHex)) return false;
        if (swapCoinPayoutSignatures.size() != other.swapCoinPayoutSignatures.size()) return false;
        for (int i = 0; i < swapCoinPayoutSignatures.size(); i++) {
            if (!Arrays.equals(swapCoinPayoutSignatures.get(i), other.swapCoinPayoutSignatures.get(i))) return false;
        }
        return true;
    }
}
