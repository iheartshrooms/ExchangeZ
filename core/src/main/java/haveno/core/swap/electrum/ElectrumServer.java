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

package haveno.core.swap.electrum;

import java.util.Locale;
import lombok.Value;

/**
 * ExchangeZ: an Electrum server's address, written as host:port:s (TLS) or host:port:t (plain),
 * the form Electrum wallets use. A .onion host is reached through Tor only.
 */
@Value
public class ElectrumServer {

    String host;
    int port;
    boolean tls;

    public static ElectrumServer parse(String text) {
        String[] parts = text.trim().split(":");
        if (parts.length < 2 || parts.length > 3) throw new IllegalArgumentException("Not an Electrum server address (host:port:s): " + text);
        int port = Integer.parseInt(parts[1]);
        if (port <= 0 || port > 65535) throw new IllegalArgumentException("Not a port: " + parts[1]);
        boolean tls = parts.length == 2 || parts[2].equalsIgnoreCase("s");
        if (parts.length == 3 && !tls && !parts[2].equalsIgnoreCase("t")) throw new IllegalArgumentException("Use s (TLS) or t (plain) after the port: " + text);
        return new ElectrumServer(parts[0].toLowerCase(Locale.ROOT), port, tls);
    }

    public boolean isOnion() {
        return host.endsWith(".onion");
    }

    @Override
    public String toString() {
        return host + ":" + port + ":" + (tls ? "s" : "t");
    }
}
