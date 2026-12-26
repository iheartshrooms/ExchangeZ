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

package haveno.desktop.main.overlays.windows.downloadupdate;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.core.app.AppInfo;
import haveno.core.user.CookieKey;
import haveno.core.user.StartupSettings;
import haveno.network.Socks5ProxyProvider;
import haveno.network.http.HttpClientImpl;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: looks for a newer ExchangeZ release on GitHub, through Tor, a minute after the app
 * starts and then once a day, unless the trader switched it off (Settings → Preferences), or when
 * the trader asks (Check now). It reads the published releases of the project's GitHub repository,
 * pre-releases included (every ExchangeZ release before 1.0 is one), and leaves out drafts, so a
 * release is offered only once its installers are signed and it is published.
 */
@Slf4j
@Singleton
public class ReleaseCheck {

    // the newest releases, pre-releases included; GitHub's releases/latest leaves pre-releases out
    static final String RELEASES_PATH = "repos/" + AppInfo.REPOSITORY.replaceFirst("^https://github.com/", "") + "/releases?per_page=20";
    private static final long FIRST_CHECK_SECONDS = 60;
    private static final long CHECK_EVERY_HOURS = 24;
    // GitHub limits lookups per address, and many Tor users share an exit, so a failed lookup is tried again hourly, a few times
    private static final long RETRY_HOURS = 1;
    private static final int MAX_RETRIES = 5;

    @Value
    public static class Release {
        String version;     // e.g. 0.2.0
        String title;
        String notes;       // the release notes, as written on GitHub
        String pageUrl;
    }

    private final Config config;
    private final Socks5ProxyProvider socks5ProxyProvider;
    private boolean started;

    @Inject
    public ReleaseCheck(Config config, @Nullable Socks5ProxyProvider socks5ProxyProvider) {
        this.config = config;
        this.socks5ProxyProvider = socks5ProxyProvider;
    }

    /**
     * Whether the trader lets the app look for updates; on unless switched off.
     */
    public static boolean isEnabled(Config config) {
        return StartupSettings.read(config.appDataDir).getAsOptionalBoolean(CookieKey.CHECK_FOR_UPDATES).orElse(true);
    }

    /**
     * Starts looking for updates; {@code onNewerRelease} is told, on the JavaFX thread, of each
     * check that finds a newer release. Practice mode looks too, since the app and practice mode
     * share one installation, except while the app is running, which looks for both.
     */
    public synchronized void start(Consumer<Release> onNewerRelease) {
        if (started) return;
        started = true;
        UserThread.runAfter(() -> checkInBackground(onNewerRelease), FIRST_CHECK_SECONDS);
        UserThread.runPeriodically(() -> checkInBackground(onNewerRelease), CHECK_EVERY_HOURS, TimeUnit.HOURS);
    }

    private void checkInBackground(Consumer<Release> onNewerRelease) {
        checkInBackground(onNewerRelease, 0);
    }

    private void checkInBackground(Consumer<Release> onNewerRelease, int attempt) {
        if (!isEnabled(config)) return;
        if (config.practice && UpdateHandover.isOtherModeRunning(config)) return; // the app shows its own message
        Thread thread = new Thread(() -> {
            try {
                Optional<Release> newer = fetchLatest().filter(release -> Version.isNewVersion(release.getVersion(), Version.VERSION));
                if (newer.isPresent()) {
                    log.info("ExchangeZ {} is out (this is {})", newer.get().getVersion(), Version.VERSION);
                    UserThread.execute(() -> onNewerRelease.accept(newer.get()));
                } else {
                    log.info("No newer ExchangeZ release than {}", Version.VERSION);
                }
            } catch (Exception e) {
                log.info("Could not look for an ExchangeZ update: {}", e.getMessage());
                if (attempt < MAX_RETRIES) UserThread.runAfter(() -> checkInBackground(onNewerRelease, attempt + 1), RETRY_HOURS, TimeUnit.HOURS);
            }
        }, "ReleaseCheck");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Looks once, now, whatever the setting, as the trader asked: {@code onNewerRelease} gets a
     * newer release, {@code onUpToDate} is told there's none and {@code onFailed} gets the reason a
     * lookup failed, each on the JavaFX thread.
     */
    public void checkNow(Consumer<Release> onNewerRelease, Runnable onUpToDate, Consumer<String> onFailed) {
        Thread thread = new Thread(() -> {
            try {
                Optional<Release> newer = fetchLatest().filter(release -> Version.isNewVersion(release.getVersion(), Version.VERSION));
                log.info(newer.isPresent() ? "ExchangeZ {} is out (this is {})" : "No newer ExchangeZ release than {}",
                        newer.map(Release::getVersion).orElse(Version.VERSION), Version.VERSION);
                UserThread.execute(() -> {
                    if (newer.isPresent()) onNewerRelease.accept(newer.get());
                    else onUpToDate.run();
                });
            } catch (Exception e) {
                log.info("Could not look for an ExchangeZ update: {}", e.getMessage());
                UserThread.execute(() -> onFailed.accept(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }, "ReleaseCheckNow");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The newest published release, pre-releases included, through Tor when the app uses it.
     */
    public Optional<Release> fetchLatest() throws Exception {
        HttpClientImpl client = createHttpClient();
        client.setBaseUrl("https://api.github.com/");
        try {
            return parseNewest(client.get(RELEASES_PATH, "Accept", "application/vnd.github+json"));
        } finally {
            client.shutDown();
        }
    }

    /**
     * A client for update checks and downloads: through Tor when the app uses it, else directly.
     */
    public HttpClientImpl createHttpClient() {
        return new HttpClientImpl(socks5ProxyProvider);
    }

    // the release with the highest version in GitHub's list of releases, leaving out drafts
    static Optional<Release> parseNewest(String json) {
        Optional<Release> newest = Optional.empty();
        for (JsonElement element : JsonParser.parseString(json).getAsJsonArray()) {
            if (!element.isJsonObject()) continue;
            JsonElement draft = element.getAsJsonObject().get("draft");
            if (draft != null && !draft.isJsonNull() && draft.getAsBoolean()) continue;
            Optional<Release> release = parse(element.getAsJsonObject());
            if (release.isPresent() && (newest.isEmpty() || Version.isNewVersion(release.get().getVersion(), newest.get().getVersion()))) {
                newest = release;
            }
        }
        return newest;
    }

    static Optional<Release> parse(String json) {
        return parse(JsonParser.parseString(json).getAsJsonObject());
    }

    private static Optional<Release> parse(JsonObject release) {
        String tag = text(release.get("tag_name"));
        if (tag == null || !tag.matches("v?\\d+\\.\\d+\\.\\d+")) return Optional.empty();
        String version = tag.replaceFirst("^v", "");
        String title = text(release.get("name"));
        String notes = text(release.get("body"));
        String page = text(release.get("html_url"));
        return Optional.of(new Release(version, title == null || title.isBlank() ? AppInfo.NAME + " " + version : title,
                notes == null ? "" : notes.trim(), page == null ? AppInfo.RELEASES : page));
    }

    @Nullable
    private static String text(@Nullable JsonElement element) {
        return element == null || element.isJsonNull() ? null : element.getAsString();
    }
}
