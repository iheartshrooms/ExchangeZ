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

package haveno.core.practice;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the price server of practice mode, on this computer only. It gives fixed practice
 * prices in the price index's format, so practice mode never contacts the real price server
 * and works offline.
 */
@Slf4j
public class PracticePriceServer {

    // what 1 BTCZ costs in each currency, near real prices so amounts look familiar
    static final Map<String, Double> PRICES = new LinkedHashMap<>();

    static {
        PRICES.put("USD", 0.0000245);
        PRICES.put("EUR", 0.0000230);
        PRICES.put("GBP", 0.0000195);
        PRICES.put("CAD", 0.0000335);
        PRICES.put("AUD", 0.0000370);
        PRICES.put("JPY", 0.00370);
        PRICES.put("INR", 0.00205);
        PRICES.put("BRL", 0.000134);
        PRICES.put("MXN", 0.000440);
        PRICES.put("BTC", 0.00000000027);
        PRICES.put("LTC", 0.00000028);
        PRICES.put("ETH", 0.0000000082);
    }

    private final int port;
    @Nullable
    private HttpServer server;

    public PracticePriceServer(int port) {
        this.port = port;
    }

    public synchronized void start() throws IOException {
        if (server != null) return;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/getAllMarketPrices", exchange -> {
            byte[] body = buildPrices(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        log.info("Practice prices served on port {}", port);
    }

    static String buildPrices(long timestampMs) {
        JsonArray data = new JsonArray();
        for (Map.Entry<String, Double> price : PRICES.entrySet()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("currencyCode", price.getKey());
            entry.addProperty("baseCurrencyCode", "BTCZ");
            entry.addProperty("counterCurrencyCode", price.getKey());
            entry.addProperty("price", price.getValue());
            entry.addProperty("timestampMs", (double) timestampMs);
            data.add(entry);
        }
        JsonObject prices = new JsonObject();
        prices.add("data", data);
        return prices.toString();
    }

    public synchronized void stop() {
        if (server == null) return;
        server.stop(0);
        server = null;
    }
}
