package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import com.ootruffle.clienttag.solar.SolarApi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds players on Solar Client through Solar's player lookup (see {@link SolarApi}), which
 * needs no login. Players who show up are asked about straight away, and everyone again once a
 * minute (as Solar itself does without its websocket), at most 200 per request.
 * <p>
 * The lookup says who is on Solar right now, so that's what the icon means. Solar Client also
 * badges staff and Solar+ members who are offline there; those get no icon here, since they're
 * playing on something else. As in Solar, the icon takes the color of the player's rank, or the
 * one they picked for Solar+; everyone else's is yellow rather than Solar's near-white.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the
 * player list and never waits on the network.
 */
public final class SolarTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** For players without a rank or Solar+: Solar's yellow. Our own sun is drawn rather than Solar's badge art. */
    private static final int COLOR = 0xFFC21A;
    /** The rank of everyone without a real one. */
    private static final String DEFAULT_RANK = "PLAYER";

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final long REFRESH_MS = 60_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Icon colors (RGB) of the players on this server who are on Solar Client right now. */
    private static final Map<UUID, Integer> players = new ConcurrentHashMap<>();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Tracking.worker("ClientTag-Solar");

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    private static long nextRefresh;
    /** Rank colors by id; empty until Solar has sent them, then kept for this launch. */
    private static Map<String, Integer> rankColors = Collections.emptyMap();
    private static final Tracking.Backoff backoff = new Tracking.Backoff(MIN_BACKOFF_MS, MAX_BACKOFF_MS);

    private SolarTagManager() {}

    /** Whether Solar has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** The player's Solar indicator color (RGB), or null if they aren't on Solar Client (or aren't known yet). */
    public static Integer getSolarColor(UUID uuid) {
        // ClientTag never logs anyone into Solar, so there's nothing to hide.
        return uuid != null ? players.get(uuid) : null;
    }

    public static void onClientTick() {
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

        // Players asked about with /clienttag who first, so they're never past the limit.
        final Set<UUID> tracked = Tracking.players();
        // Coalesce: if the background thread is still busy, the newest snapshot wins.
        if (pendingTracked.getAndSet(tracked) == null) {
            EXECUTOR.execute(SolarTagManager::sync);
        }
    }

    private static void changeServer(boolean nowActive) {
        active = nowActive;
        players.clear();
        answers.clear();
        nextRefresh = 0L;
        backoff.reset();
    }

    private static void sync() {
        final Set<UUID> tracked = pendingTracked.getAndSet(null);
        if (tracked == null || !active) {
            return;
        }
        // Players who left are forgotten.
        players.keySet().retainAll(tracked);
        answers.retain(tracked);

        final long now = System.currentTimeMillis();
        if (backoff.waiting(now)) {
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
            if (refresh && rankColors.isEmpty()) {
                loadRankColors();
            }
            for (int i = 0; i < due.size(); i += SolarApi.MAX_PER_REQUEST) {
                final List<UUID> batch = due.subList(i, Math.min(i + SolarApi.MAX_PER_REQUEST, due.size()));
                final Map<UUID, SolarApi.Player> online = SolarApi.onlinePlayers(batch);
                for (UUID uuid : batch) {
                    final SolarApi.Player player = online.get(uuid);
                    if (player != null) {
                        players.put(uuid, color(player));
                    } else {
                        players.remove(uuid);
                    }
                }
                answers.answered(batch);
            }
            if (refresh) {
                nextRefresh = now + REFRESH_MS;
            }
            backoff.succeeded();
            ClientHealth.worked(ClientIcon.SOLAR);
        } catch (Exception e) {
            ClientHealth.failed(ClientIcon.SOLAR, e);
            LOGGER.warn("Couldn't reach Solar Client ({}), retrying in {}s", e.toString(), backoff.failed(now));
        }
    }

    /** Only the icon colors need these, so without them ranked players are yellow until the next refresh. */
    private static void loadRankColors() {
        try {
            rankColors = SolarApi.rankColors();
        } catch (Exception e) {
            LOGGER.warn("Couldn't get Solar Client's rank colors: {}", e.toString());
        }
    }

    /** The color Solar Client gives the player's badge: their rank's, else their Solar+ color. */
    private static int color(SolarApi.Player player) {
        final Integer rank = player.rank == null || DEFAULT_RANK.equals(player.rank) ? null : rankColors.get(player.rank);
        if (rank != null) {
            return rank;
        }
        return player.plusColor != null ? player.plusColor : COLOR;
    }

}
