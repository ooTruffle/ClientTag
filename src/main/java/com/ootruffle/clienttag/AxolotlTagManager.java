package com.ootruffle.clienttag;

import com.ootruffle.clienttag.axolotl.AxolotlApi;
import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * Finds AxolotlClient users through Axolotl's player lookup (see {@link AxolotlApi}), which needs
 * no login. It answers one player per request, so players are looked up a couple a second - as
 * AxolotlClient itself does - newly seen ones first. Players Axolotl knows are asked about again
 * every {@link #KNOWN_REFRESH_MS}, as they may come online or go offline; players it has never
 * heard of only every {@link #UNKNOWN_REFRESH_MS}, as they'd first have to install it.
 * <p>
 * The icon marks players whose AxolotlClient is connected right now, the same players
 * AxolotlClient draws its badge for.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the
 * player list and never waits on the network.
 */
public final class AxolotlTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** Axolotl pink, the color of the gills on AxolotlClient's own badge. Our own axolotl head is drawn rather than its badge. */
    private static final int COLOR = 0xE8467C;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    /** Lookups per sync (about a second apart): AxolotlClient itself limits its lookups to 2 a second. */
    private static final int LOOKUPS_PER_SYNC = 2;
    private static final long KNOWN_REFRESH_MS = 60_000L;
    private static final long UNKNOWN_REFRESH_MS = 600_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Players known to be online on AxolotlClient, among those on this server. */
    private static final Set<UUID> players = ConcurrentHashMap.newKeySet();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-Axolotl");
        thread.setDaemon(true);
        return thread;
    });

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    /** When each answered player is due to be looked up again. */
    private static final Map<UUID, Long> nextLookup = new HashMap<>();
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private AxolotlTagManager() {}

    /** Whether Axolotl has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** The player's AxolotlClient indicator color (RGB), or null if they're not online on it (or aren't known yet). */
    public static Integer getAxolotlColor(UUID uuid) {
        // ClientTag never logs anyone into AxolotlClient, so there's nothing to hide.
        return uuid != null && players.contains(uuid) ? COLOR : null;
    }

    public static void onClientTick() {
        final Platform platform = Platform.get();
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.AXOLOTL);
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
            EXECUTOR.execute(AxolotlTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't be running AxolotlClient.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < MAX_TRACKED) {
            tracked.add(uuid);
        }
    }

    private static void changeServer(boolean nowActive) {
        active = nowActive;
        players.clear();
        answers.clear();
        nextLookup.clear();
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
        nextLookup.keySet().retainAll(tracked);

        final long now = System.currentTimeMillis();
        if (now < nextAttempt) {
            return;
        }
        // Players nobody has asked about yet first (in tracked order, so /clienttag who leads),
        // then whoever has been due the longest.
        final List<UUID> due = new ArrayList<>();
        final List<UUID> refresh = new ArrayList<>();
        for (UUID uuid : tracked) {
            final Long next = nextLookup.get(uuid);
            if (next == null) {
                due.add(uuid);
            } else if (now >= next) {
                refresh.add(uuid);
            }
        }
        refresh.sort(Comparator.comparingLong(nextLookup::get));
        due.addAll(refresh);

        try {
            for (int i = 0; i < Math.min(LOOKUPS_PER_SYNC, due.size()); i++) {
                final UUID uuid = due.get(i);
                final AxolotlApi.Presence presence = AxolotlApi.lookup(uuid);
                if (presence == AxolotlApi.Presence.ONLINE) {
                    players.add(uuid);
                } else {
                    players.remove(uuid);
                }
                answers.answered(uuid);
                nextLookup.put(uuid, now + (presence == AxolotlApi.Presence.UNKNOWN ? UNKNOWN_REFRESH_MS : KNOWN_REFRESH_MS));
            }
            backoff = MIN_BACKOFF_MS;
        } catch (Exception e) {
            LOGGER.warn("Couldn't reach AxolotlClient ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
