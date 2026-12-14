package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import com.ootruffle.clienttag.luka.LukaApi;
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
 * Finds luka users through Luka Online's player lookup (see {@link LukaApi}), which needs no
 * login. Players who show up are asked about straight away, and everyone again once a minute
 * (as luka itself does), at most {@link LukaApi#MAX_PER_REQUEST} per request.
 * <p>
 * luka's service only lists players it has heard from in the last couple of minutes, so the icon
 * marks players on luka right now, the same players luka draws its purple mark for.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the
 * player list and never waits on the network.
 */
public final class LukaTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** luka's launcher purple, the color its own mark is drawn in. Our own ringed "L" is drawn rather than luka's logo file. */
    private static final int COLOR = 0x9655F5;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final long REFRESH_MS = 60_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Players known to be online on luka, among those on this server. */
    private static final Set<UUID> players = ConcurrentHashMap.newKeySet();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-Luka");
        thread.setDaemon(true);
        return thread;
    });

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    private static long nextRefresh;
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private LukaTagManager() {}

    /** Whether luka has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** The player's luka indicator color (RGB), or null if they're not online on luka (or aren't known yet). */
    public static Integer getLukaColor(UUID uuid) {
        // ClientTag never logs anyone into luka, so there's nothing to hide.
        return uuid != null && players.contains(uuid) ? COLOR : null;
    }

    public static void onClientTick() {
        final Platform platform = Platform.get();
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.LUKA);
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
            EXECUTOR.execute(LukaTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't be running luka.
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
            for (int i = 0; i < due.size(); i += LukaApi.MAX_PER_REQUEST) {
                final List<UUID> batch = due.subList(i, Math.min(i + LukaApi.MAX_PER_REQUEST, due.size()));
                final Set<UUID> users = LukaApi.lukaUsers(batch);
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
        } catch (Exception e) {
            LOGGER.warn("Couldn't reach luka ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
