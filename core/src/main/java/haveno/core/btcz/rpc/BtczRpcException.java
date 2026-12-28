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

package haveno.core.btcz.rpc;

import javax.annotation.Nullable;

/**
 * Thrown when a call to the bitcoinzd node fails, either because the node could not
 * be reached or because it returned an error.
 */
public class BtczRpcException extends RuntimeException {

    // error codes returned by bitcoinzd, from src/rpc/protocol.h in the bitcoinz repo
    public static final int RPC_MISC_ERROR = -1;
    public static final int RPC_TYPE_ERROR = -3;
    public static final int RPC_INVALID_ADDRESS_OR_KEY = -5;
    public static final int RPC_INVALID_PARAMETER = -8;
    public static final int RPC_VERIFY_ERROR = -25;
    public static final int RPC_VERIFY_REJECTED = -26;
    public static final int RPC_VERIFY_ALREADY_IN_CHAIN = -27;
    public static final int RPC_IN_WARMUP = -28;
    public static final int RPC_METHOD_NOT_FOUND = -32601;
    public static final int RPC_WALLET_INSUFFICIENT_FUNDS = -6;
    public static final int RPC_WALLET_UNLOCK_NEEDED = -13;

    @Nullable
    private final Integer rpcErrorCode;
    @Nullable
    private final Integer httpStatus;
    @Nullable
    private final String nodeMessage; // ExchangeZ: the node's own words, e.g. "Rewinding blocks if needed..."

    public BtczRpcException(String message, @Nullable Integer rpcErrorCode, @Nullable Integer httpStatus) {
        this(message, rpcErrorCode, httpStatus, null);
    }

    public BtczRpcException(String message, @Nullable Integer rpcErrorCode, @Nullable Integer httpStatus, @Nullable String nodeMessage) {
        super(message);
        this.rpcErrorCode = rpcErrorCode;
        this.httpStatus = httpStatus;
        this.nodeMessage = nodeMessage;
    }

    public BtczRpcException(String message, Throwable cause) {
        super(message, cause);
        this.rpcErrorCode = null;
        this.httpStatus = null;
        this.nodeMessage = null;
    }

    /**
     * ExchangeZ: the message from the node's JSON-RPC error object, without the method or code,
     * or null if the node did not return one.
     */
    @Nullable
    public String getNodeMessage() {
        return nodeMessage;
    }

    /**
     * ExchangeZ: what a node still starting up is doing, in its own words without the trailing
     * dots (e.g. "Rewinding blocks if needed"), or null if it said nothing.
     */
    @Nullable
    public String getWarmUpStep() {
        if (!isWarmingUp() || nodeMessage == null || nodeMessage.isBlank()) return null;
        return nodeMessage.trim().replaceAll("\\.+$", "");
    }

    /**
     * The error code from the node's JSON-RPC error object, or null if the node was not reached
     * or did not return one.
     */
    @Nullable
    public Integer getRpcErrorCode() {
        return rpcErrorCode;
    }

    @Nullable
    public Integer getHttpStatus() {
        return httpStatus;
    }

    /**
     * Returns true if the node could not be reached or did not answer, as opposed to answering with an error.
     */
    public boolean isConnectionError() {
        return rpcErrorCode == null && httpStatus == null;
    }

    /**
     * Returns true if the node is still starting up and will accept calls shortly.
     */
    public boolean isWarmingUp() {
        return rpcErrorCode != null && rpcErrorCode == RPC_IN_WARMUP;
    }
}
