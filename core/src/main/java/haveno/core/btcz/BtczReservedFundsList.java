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

package haveno.core.btcz;

import com.google.inject.Inject;
import com.google.protobuf.Message;
import haveno.common.persistence.PersistenceManager;
import haveno.common.proto.persistable.PersistableEnvelope;
import haveno.common.proto.persistable.PersistedDataHost;
import haveno.core.btcz.model.BtczOutpoint;
import haveno.core.btcz.model.BtczReservedFunds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The BitcoinZ funds reserved for each open offer, by offer id, saved in the app's data folder.
 */
public final class BtczReservedFundsList implements PersistableEnvelope, PersistedDataHost {
    transient private PersistenceManager<BtczReservedFundsList> persistenceManager;
    private final Map<String, BtczReservedFunds> byOfferId = new ConcurrentHashMap<>();

    @Inject
    public BtczReservedFundsList(PersistenceManager<BtczReservedFundsList> persistenceManager) {
        this.persistenceManager = persistenceManager;
        this.persistenceManager.initialize(this, PersistenceManager.Source.PRIVATE);
    }

    @Override
    public void readPersisted(Runnable completeHandler) {
        persistenceManager.readPersisted(persisted -> {
            byOfferId.clear();
            byOfferId.putAll(persisted.byOfferId);
            completeHandler.run();
        },
        completeHandler);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // PROTO BUFFER
    ///////////////////////////////////////////////////////////////////////////////////////////

    private BtczReservedFundsList(List<BtczReservedFunds> reservedFunds) {
        reservedFunds.forEach(funds -> byOfferId.put(funds.getOfferId(), funds));
    }

    public static BtczReservedFundsList fromProto(protobuf.BtczReservedFundsList proto) {
        return new BtczReservedFundsList(proto.getReservedFundsList().stream()
                .map(BtczReservedFunds::fromProto)
                .collect(Collectors.toList()));
    }

    @Override
    public Message toProtoMessage() {
        return protobuf.PersistableEnvelope.newBuilder()
                .setBtczReservedFundsList(protobuf.BtczReservedFundsList.newBuilder()
                        .addAllReservedFunds(byOfferId.values().stream()
                                .map(BtczReservedFunds::toProtoMessage)
                                .collect(Collectors.toList())))
                .build();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    /**
     * @throws IllegalArgumentException if funds are already reserved for the offer
     */
    public void add(BtczReservedFunds funds) {
        if (byOfferId.putIfAbsent(funds.getOfferId(), funds) != null) {
            throw new IllegalArgumentException("Funds are already reserved for offer " + funds.getOfferId());
        }
        persistenceManager.requestPersistence();
    }

    public Optional<BtczReservedFunds> remove(String offerId) {
        BtczReservedFunds removed = byOfferId.remove(offerId);
        if (removed != null) persistenceManager.requestPersistence();
        return Optional.ofNullable(removed);
    }

    public Optional<BtczReservedFunds> get(String offerId) {
        return Optional.ofNullable(byOfferId.get(offerId));
    }

    public List<BtczReservedFunds> getAll() {
        return new ArrayList<>(byOfferId.values());
    }

    public List<BtczOutpoint> getAllReservedOutputs() {
        List<BtczOutpoint> outputs = new ArrayList<>();
        byOfferId.values().forEach(funds -> outputs.addAll(funds.getInputs()));
        return outputs;
    }
}
