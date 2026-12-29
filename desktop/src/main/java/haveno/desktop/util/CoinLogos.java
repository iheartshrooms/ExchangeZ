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

package haveno.desktop.util;

import haveno.core.btcz.model.BtczNodeStatus;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javax.annotation.Nullable;

/**
 * ExchangeZ: the logos of BitcoinZ, Bitcoin and Litecoin (transparent backgrounds), for the
 * header's wallet choice and the footer's node statuses. The BitcoinZ logo is the one in the
 * BitcoinZ node's source (share/pixmaps, MIT licence).
 */
public final class CoinLogos {

    private static final int LOADED_SIZE = 64; // loaded small, so the large source images take little memory
    private static final Map<String, Image> IMAGES = new ConcurrentHashMap<>();

    // the footer ring's colours: synced, syncing or starting, unavailable
    private static final Color SYNCED = Color.web("#25b135");
    private static final Color SYNCING = Color.web("#f0b400");
    private static final Color UNAVAILABLE = Color.web("#d73030");

    private CoinLogos() {
    }

    /**
     * The coin's logo at the given size, or null for a coin without one.
     */
    @Nullable
    public static ImageView logo(String coinCode, double size) {
        Image image = image(coinCode);
        if (image == null) return null;
        ImageView view = new ImageView(image);
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        return view;
    }

    @Nullable
    private static Image image(String coinCode) {
        String code = coinCode == null ? "" : coinCode.toLowerCase(Locale.ROOT);
        if (!code.equals("btcz") && !code.equals("btc") && !code.equals("ltc")) return null;
        return IMAGES.computeIfAbsent(code, c -> {
            URL url = CoinLogos.class.getResource("/images/" + c + "_logo.png");
            return url == null ? null : new Image(url.toExternalForm(), LOADED_SIZE, LOADED_SIZE, true, true);
        });
    }

    /**
     * A node status's logo inside a ring: green when synced, yellow while starting or syncing, red
     * when the node is unavailable.
     */
    public static final class StatusLogo extends StackPane {
        private final Circle ring;

        public StatusLogo(String coinCode, double size) {
            ring = new Circle(size / 2 + 1.5);
            ring.setFill(Color.TRANSPARENT);
            ring.setStrokeWidth(2);
            ring.setStroke(UNAVAILABLE);
            ImageView logo = logo(coinCode, size - 2);
            getChildren().add(ring);
            if (logo != null) getChildren().add(logo);
            setMinSize(size + 5, size + 5);
            setMaxSize(size + 5, size + 5);
        }

        public void show(@Nullable BtczNodeStatus status) {
            ring.setStroke(colorOf(status));
        }
    }

    static Color colorOf(@Nullable BtczNodeStatus status) {
        if (status == null) return UNAVAILABLE;
        switch (status.getState()) {
            case SYNCED:
                return SYNCED;
            case CONNECTING:
            case STARTING:
            case SYNCING:
                return SYNCING;
            default:
                return UNAVAILABLE;
        }
    }
}
