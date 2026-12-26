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

import haveno.common.UserThread;
import haveno.common.config.Config;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: the app and ExchangeZ Practice run from one installation, so an update installed from
 * either updates both, and the installer can only replace the app once neither is running. Each
 * holds a lock in its data folder while it runs, and watches that folder for a request to close.
 * Before installing, the one updating asks the other to close and waits for its lock to be free.
 */
@Slf4j
public class UpdateHandover {

    private static final String RUNNING_LOCK = "running.lock";
    private static final String CLOSE_REQUEST = "close-for-update";
    private static final long WATCH_SECONDS = 3;
    private static final long REQUEST_FRESH_MILLIS = TimeUnit.MINUTES.toMillis(5); // an older request is left over, not for now
    private static final long WAIT_FOR_CLOSE_SECONDS = 120; // the other mode stops its BitcoinZ node and, in practice, its robots

    // kept for the app's whole life; released by the system when the app ends
    private static FileChannel runningChannel;
    private static FileLock runningLock;

    private UpdateHandover() {
    }

    /**
     * Marks this app as running and closes it, through {@code shutDown}, when the other mode asks so it can install an update.
     */
    public static synchronized void start(Config config, Consumer<String> onCloseRequested) {
        if (runningLock != null) return;
        try {
            runningChannel = new RandomAccessFile(new File(config.appDataDir, RUNNING_LOCK), "rw").getChannel();
            runningLock = runningChannel.tryLock();
        } catch (IOException | OverlappingFileLockException e) {
            log.info("Could not mark this app as running: {}", e.getMessage());
        }
        File request = new File(config.appDataDir, CLOSE_REQUEST);
        deleteQuietly(request); // a request from before this start is not for this run
        UserThread.runPeriodically(() -> {
            if (!request.exists()) return;
            boolean fresh = System.currentTimeMillis() - request.lastModified() < REQUEST_FRESH_MILLIS;
            deleteQuietly(request);
            if (fresh) {
                log.info("The other ExchangeZ mode is installing an update; closing");
                onCloseRequested.accept(otherModeName(config));
            }
        }, WATCH_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * The data folder of the other mode: the app's for practice mode, practice mode's for the app.
     */
    @Nullable
    static File otherAppDataDir(Config config) {
        File dir = config.appDataDir;
        String name = dir.getName();
        if (config.practice) {
            if (!name.endsWith(Config.PRACTICE_APP_NAME_SUFFIX)) return null;
            return new File(dir.getParentFile(), name.substring(0, name.length() - Config.PRACTICE_APP_NAME_SUFFIX.length()));
        }
        return new File(dir.getParentFile(), name + Config.PRACTICE_APP_NAME_SUFFIX);
    }

    /**
     * The other mode's name, as traders see it.
     */
    public static String otherModeName(Config config) {
        return config.practice ? "ExchangeZ" : "ExchangeZ Practice";
    }

    /**
     * Whether the other mode is running now.
     */
    public static boolean isOtherModeRunning(Config config) {
        File other = otherAppDataDir(config);
        if (other == null || !other.isDirectory()) return false;
        File lockFile = new File(other, RUNNING_LOCK);
        if (!lockFile.exists()) return false;
        try (FileChannel channel = new RandomAccessFile(lockFile, "rw").getChannel()) {
            FileLock lock = channel.tryLock();
            if (lock == null) return true;
            lock.release();
            return false;
        } catch (OverlappingFileLockException e) {
            return false; // held in this app, so not by another one
        } catch (IOException e) {
            return true; // on Windows a locked file can't even be opened
        }
    }

    /**
     * Asks the other mode to close, if it's running, then calls {@code onClosed} once it has, or
     * {@code onStillRunning} if it's still running after two minutes; both on the JavaFX thread.
     */
    public static void closeOtherMode(Config config, Runnable onClosed, Runnable onStillRunning) {
        if (!isOtherModeRunning(config)) {
            onClosed.run();
            return;
        }
        File other = otherAppDataDir(config);
        try {
            Files.writeString(new File(other, CLOSE_REQUEST).toPath(), Long.toString(System.currentTimeMillis()));
        } catch (IOException e) {
            log.warn("Could not ask {} to close: {}", otherModeName(config), e.getMessage());
            onStillRunning.run();
            return;
        }
        Thread thread = new Thread(() -> {
            long until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_FOR_CLOSE_SECONDS);
            while (System.currentTimeMillis() < until) {
                if (!isOtherModeRunning(config)) {
                    log.info("{} has closed", otherModeName(config));
                    UserThread.execute(onClosed);
                    return;
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            log.warn("{} is still running", otherModeName(config));
            deleteQuietly(new File(other, CLOSE_REQUEST)); // so it doesn't close later, out of the blue
            UserThread.execute(onStillRunning);
        }, "UpdateHandover");
        thread.setDaemon(true);
        thread.start();
    }

    private static void deleteQuietly(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException e) {
            log.info("Could not delete {}: {}", file, e.getMessage());
        }
    }
}
