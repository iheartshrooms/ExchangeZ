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

import java.net.InetAddress;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * Connection settings for a bitcoinzd node's JSON-RPC interface.
 *
 * The RPC user and password must match the rpcuser and rpcpassword values in the
 * node's bitcoinz.conf. RPC traffic is plain HTTP, so the node should normally run
 * on the same machine.
 */
public final class BtczRpcConfig {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_MAINNET_PORT = 1979;
    public static final int DEFAULT_TESTNET_PORT = 11979; // also the regtest default
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final String nodeName;
    @Nullable
    private final String walletName;

    public BtczRpcConfig(String host, int port, String username, String password) {
        this(host, port, username, password, DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
    }

    public BtczRpcConfig(String host,
                         int port,
                         String username,
                         String password,
                         Duration connectTimeout,
                         Duration requestTimeout) {
        if (host == null || host.isBlank()) throw new IllegalArgumentException("RPC host is required");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid RPC port: " + port);
        this.host = host;
        this.port = port;
        this.username = Objects.requireNonNull(username, "RPC username is required");
        this.password = Objects.requireNonNull(password, "RPC password is required");
        this.connectTimeout = Objects.requireNonNull(connectTimeout);
        this.requestTimeout = Objects.requireNonNull(requestTimeout);
        this.nodeName = "BitcoinZ";
        this.walletName = null;
    }

    private BtczRpcConfig(BtczRpcConfig other, String nodeName, @Nullable String walletName) {
        this.host = other.host;
        this.port = other.port;
        this.username = other.username;
        this.password = other.password;
        this.connectTimeout = other.connectTimeout;
        this.requestTimeout = other.requestTimeout;
        this.nodeName = Objects.requireNonNull(nodeName);
        this.walletName = walletName;
    }

    /**
     * The same connection for another coin's node with the same RPC interface, such as a Bitcoin
     * or Litecoin node in atomic swaps, named in messages as given.
     */
    public BtczRpcConfig withNodeName(String nodeName) {
        return new BtczRpcConfig(this, nodeName, walletName);
    }

    /**
     * The same connection, calling wallet methods on the named wallet of a node that has several
     * (Bitcoin Core and Litecoin Core); null for the node's default wallet.
     */
    public BtczRpcConfig withWallet(@Nullable String walletName) {
        return new BtczRpcConfig(this, nodeName, walletName);
    }

    /**
     * The coin named in messages about this node, such as "BitcoinZ".
     */
    public String getNodeName() {
        return nodeName;
    }

    @Nullable
    public String getWalletName() {
        return walletName;
    }

    public static BtczRpcConfig localMainnet(String username, String password) {
        return new BtczRpcConfig(DEFAULT_HOST, DEFAULT_MAINNET_PORT, username, password);
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String getUsername() {
        return username;
    }

    // not included in toString() so it never reaches the logs
    public String getPassword() {
        return password;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public String getUrl() {
        String urlHost = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return "http://" + urlHost + ":" + port + "/" + (walletName == null ? "" : "wallet/" + URLEncoder.encode(walletName, StandardCharsets.UTF_8));
    }

    /**
     * Returns true if the node is on this machine, where plain-HTTP RPC is not exposed to the network.
     */
    public boolean isLocal() {
        if ("localhost".equalsIgnoreCase(host)) return true;
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @Override
    public String toString() {
        return "BtczRpcConfig{node=" + nodeName + ", url=" + getUrl() + ", username=" + username + "}";
    }
}
