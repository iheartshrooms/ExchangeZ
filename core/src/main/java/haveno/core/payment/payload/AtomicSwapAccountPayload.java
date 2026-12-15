/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.payment.payload;

import com.google.protobuf.Message;
import haveno.core.locale.Res;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.ArrayUtils;

/**
 * An ExchangeZ atomic swap account's data, which goes into every trade's contract: only the coin
 * the trader's security deposit is in, so the other trader and the arbitrator know which chain
 * each deposit is on.
 */
@EqualsAndHashCode(callSuper = true)
@ToString
@Setter
@Getter
public final class AtomicSwapAccountPayload extends PaymentAccountPayload {

    public static final String DEPOSIT_COIN_BTCZ = "BTCZ";

    private String depositCoin = DEPOSIT_COIN_BTCZ;

    public AtomicSwapAccountPayload(String paymentMethod, String id) {
        super(paymentMethod, id);
    }

    // an empty or missing deposit coin means BTCZ
    public void setDepositCoin(String depositCoin) {
        this.depositCoin = depositCoin == null || depositCoin.isEmpty() ? DEPOSIT_COIN_BTCZ : depositCoin;
    }

    private AtomicSwapAccountPayload(String paymentMethod, String id, String depositCoin, long maxTradePeriod, Map<String, String> excludeFromJsonDataMap) {
        super(paymentMethod, id, maxTradePeriod, excludeFromJsonDataMap);
        this.depositCoin = depositCoin.isEmpty() ? DEPOSIT_COIN_BTCZ : depositCoin;
    }

    @Override
    public Message toProtoMessage() {
        return getPaymentAccountPayloadBuilder()
                .setAtomicSwapAccountPayload(protobuf.AtomicSwapAccountPayload.newBuilder().setDepositCoin(depositCoin))
                .build();
    }

    public static AtomicSwapAccountPayload fromProto(protobuf.PaymentAccountPayload proto) {
        return new AtomicSwapAccountPayload(proto.getPaymentMethodId(),
                proto.getId(),
                proto.getAtomicSwapAccountPayload().getDepositCoin(),
                proto.getMaxTradePeriod(),
                new HashMap<>(proto.getExcludeFromJsonDataMap()));
    }

    @Override
    public String getPaymentDetails() {
        return Res.get("payment.atomicSwap.details", depositCoin);
    }

    @Override
    public String getPaymentDetailsForTradePopup() {
        return getPaymentDetails();
    }

    @Override
    public byte[] getAgeWitnessInputData() {
        return super.getAgeWitnessInputData(ArrayUtils.addAll(id.getBytes(StandardCharsets.UTF_8)));
    }
}
