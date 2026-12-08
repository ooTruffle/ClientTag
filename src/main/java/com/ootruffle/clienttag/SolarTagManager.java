package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import com.ootruffle.clienttag.solar.SolarApi;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds Solar Client users (a OneClient fork) through Solar's public player lookup (see
 * {@link SolarApi}), which needs no login. Players who show up are asked about straight away,
 * and everyone again once a minute (Solar itself asks every 30 seconds), at most 200 per request.
 * <p>
 * Like Badlion, Solar keeps accounts, not sessions: its lookup says who has a Solar Client
 * account, and that is exactly who Solar Client draws its sun badge for. So the icon marks
 * players who use Solar, not players on it right now.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the
 * player list and never waits on the network.
 */
public final class SolarTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** Solar's yellow. Our own sun is drawn rather than Solar's badge art. */
    private static final int COLOR = 0xFFC21A;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final long REFRESH_MS = 60_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Players known to use Solar Client on this server. */
    private static final Set<UUID> players = ConcurrentHashMap.newKeySet();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-Solar");
        thread.setDaemon(true);
        return thread;
    });

    /** Set once Solar's host has shut its server off (see {@link SolarApi.RestrictedException}); never asked again this launch. */
    private static volatile boolean gaveUp;

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    private static long nextRefresh;
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private SolarTagManager() {}

    /** Whether Solar has said if this player uses it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        // With Solar given up on, nobody will ever be marked, so /clienttag who shouldn't wait for it.
        return gaveUp || answers.has(uuid);
    }

    /** The player's Solar indicator color (RGB), or null if they don't use Solar Client (or aren't known yet). */
    public static Integer getSolarColor(UUID uuid) {
        // ClientTag never logs anyone into Solar, so there's nothing to hide.
        return uuid != null && players.contains(uuid) ? COLOR : null;
    }

    public static void onClientTick() {
        if (gaveUp) {
            return;
        }
        final Platform platform = Platform.get();
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.SOLAR);
        final String address = enabled ? platform.currentServerAddress() : null;
        if (!Objects.equals(address, lastAddress)) {
            lastAddress = address;
            tickCounter = 0;
            final boolean nowActive = address != null;
            EXECUTOR.execute(() -> changeServer(nowActive));
        }
        if (address == null || ++tickCounter < SYNC_INTERVAL_TICKS) {
            return;
        }
        tickCounter = 0;

        final UUID self = platform.localPlayerId();
        // Players asked about with /clienttag who first, so they're never past the limit.
        final Set<UUID> tracked = new LinkedHashSet<>();
        for (UUID uuid : WhoCommand.wanted()) {
            addTracked(tracked, uuid, self);
        }
        platform.forEachWorldPlayer((uuid, textures) -> addTracked(tracked, uuid, self));
        platform.forEachTabListPlayer((uuid, textures) -> addTracked(tracked, uuid, self));
        // Coalesce: if the background thread is still busy, the newest snapshot wins.
        if (pendingTracked.getAndSet(tracked) == null) {
            EXECUTOR.execute(SolarTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't have Solar accounts.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < MAX_TRACKED) {
            tracked.add(uuid);
        }
    }

    private static void changeServer(boolean nowActive) {
        active = nowActive;
        players.clear();
        answers.clear();
        nextRefresh = 0L;
        nextAttempt = 0L;
        backoff = MIN_BACKOFF_MS;
    }

    private static void sync() {
        final Set<UUID> tracked = pendingTracked.getAndSet(null);
        if (tracked == null || !active) {
            return;
        }
        // Players who left are forgotten.
        players.retainAll(tracked);
        answers.retain(tracked);

        final long now = System.currentTimeMillis();
        if (now < nextAttempt) {
            return;
        }
        // Everyone once a minute; in between, only players nobody has asked about yet.
        final boolean refresh = now >= nextRefresh;
        final List<UUID> due = new ArrayList<>();
        for (UUID uuid : tracked) {
            if (refresh || !answers.has(uuid)) {
                due.add(uuid);
            }
        }
        if (due.isEmpty()) {
            return;
        }
        try {
            for (int i = 0; i < due.size(); i += SolarApi.MAX_PER_REQUEST) {
                final List<UUID> batch = due.subList(i, Math.min(i + SolarApi.MAX_PER_REQUEST, due.size()));
                final Set<UUID> users = SolarApi.solarUsers(batch);
                for (UUID uuid : batch) {
                    if (users.contains(uuid)) {
                        players.add(uuid);
                    } else {
                        players.remove(uuid);
                    }
                }
                answers.answered(batch);
            }
            if (refresh) {
                nextRefresh = now + REFRESH_MS;
            }
            backoff = MIN_BACKOFF_MS;
        } catch (SolarApi.RestrictedException e) {
            gaveUp = true;
            players.clear();
            LOGGER.warn("{} - not asking Solar Client again until the game restarts", e.getMessage());
        } catch (Exception e) {
            LOGGER.warn("Couldn't reach Solar Client ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
