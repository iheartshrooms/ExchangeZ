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

package haveno.core.btcz.model;

import haveno.common.proto.persistable.PersistablePayload;
import java.util.List;
import java.util.stream.Collectors;
import lombok.Value;

/**
 * The outputs a reserve transaction locked for one offer, kept on disk so the locks can be
 * applied again after the app or the node restarts (nodes forget their locks). The funds are
 * BitcoinZ, or a swap coin for a swap trader whose security deposit is in that coin.
 */
@Value
public class BtczReservedFunds implements PersistablePayload {
    public static final String BTCZ = "BTCZ";

    String offerId;
    String reserveTxId;
    String reserveTxHex;
    List<BtczOutpoint> inputs;
    long date; // when the funds were reserved, in ms since 1970
    String coin; // BTCZ, BTC or LTC

    public static BtczReservedFunds of(String offerId, BtczReserveTx reserveTx) {
        return of(offerId, reserveTx, BTCZ);
    }

    public static BtczReservedFunds of(String offerId, BtczReserveTx reserveTx, String coin) {
        return new BtczReservedFunds(offerId, reserveTx.getTxid(), reserveTx.getHex(), List.copyOf(reserveTx.getInputs()), System.currentTimeMillis(), coin);
    }

    @Override
    public protobuf.BtczReservedFunds toProtoMessage() {
        return protobuf.BtczReservedFunds.newBuilder()
                .setOfferId(offerId)
                .setReserveTxId(reserveTxId)
                .setReserveTxHex(reserveTxHex)
                .addAllInputs(inputs.stream()
                        .map(input -> protobuf.BtczOutpoint.newBuilder().setTxid(input.getTxid()).setVout(input.getVout()).build())
                        .collect(Collectors.toList()))
                .setDate(date)
                .setCoin(BTCZ.equals(coin) ? "" : coin)
                .build();
    }

    public static BtczReservedFunds fromProto(protobuf.BtczReservedFunds proto) {
        return new BtczReservedFunds(proto.getOfferId(),
                proto.getReserveTxId(),
                proto.getReserveTxHex(),
                proto.getInputsList().stream()
                        .map(input -> new BtczOutpoint(input.getTxid(), input.getVout()))
                        .collect(Collectors.toUnmodifiableList()),
                proto.getDate(),
                proto.getCoin().isEmpty() ? BTCZ : proto.getCoin());
    }
}
