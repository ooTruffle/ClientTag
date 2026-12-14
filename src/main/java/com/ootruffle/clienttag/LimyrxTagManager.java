package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.limyrx.LimyrxApi;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds Limyrx users. Limyrx keeps a live list of everyone online on it (see {@link LimyrxApi}),
 * which is what its own nametag and tab list badges are drawn from, so one poll answers for every
 * player at once: whoever around us is on that list is running Limyrx right now.
 * <p>
 * The list is global, so it says nothing about which server a player is on: only the players in
 * our tab list and world are ever looked at, and nothing about anyone else is kept.
 * <p>
 * Polled every {@link #POLL_MS}, or sooner while a player nobody has asked about yet is waiting
 * (e.g. for {@code /clienttag who}). All network work runs on one background thread - the client
 * thread only snapshots the player list and never waits on the network.
 */
public final class LimyrxTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /**
     * Limyrx blue, the accent its launcher and store are built around. It tints Limyrx's own cat
     * badge, the art its client draws by players' names; untinted that badge is white.
     */
    private static final int COLOR = 0x0091FF;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final long POLL_MS = 15_000L;
    /** The earliest another poll can follow one made to answer a newly seen player. */
    private static final long URGENT_SPACING_MS = 3_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** The players around us who are online on Limyrx, as of the last poll. */
    private static volatile Set<UUID> players = Collections.emptySet();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-Limyrx");
        thread.setDaemon(true);
        return thread;
    });

    /** Set once Limyrx has rejected the shared token; never asked again this launch. */
    private static volatile boolean gaveUp;

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    private static long lastPoll;
    private static long nextPoll;
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private LimyrxTagManager() {}

    /** Whether Limyrx has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        // With Limyrx given up on, nobody will ever be marked, so /clienttag who shouldn't wait for it.
        return gaveUp || answers.has(uuid);
    }

    /** The player's Limyrx indicator color (RGB), or null if they're not online on Limyrx (or aren't known yet). */
    public static Integer getLimyrxColor(UUID uuid) {
        // ClientTag never logs anyone into Limyrx, so there's nothing to hide.
        return uuid != null && players.contains(uuid) ? COLOR : null;
    }

    public static void onClientTick() {
        if (gaveUp) {
            return;
        }
        final Platform platform = Platform.get();
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.LIMYRX);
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
            EXECUTOR.execute(LimyrxTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't be running Limyrx.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < MAX_TRACKED) {
            tracked.add(uuid);
        }
    }

    private static void changeServer(boolean nowActive) {
        active = nowActive;
        players = Collections.emptySet();
        answers.clear();
        lastPoll = 0L;
        nextPoll = 0L;
        nextAttempt = 0L;
        backoff = MIN_BACKOFF_MS;
    }

    private static void sync() {
        final Set<UUID> tracked = pendingTracked.getAndSet(null);
        if (tracked == null || !active) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now < nextAttempt) {
            return;
        }
        // A player nobody has asked about yet (a new arrival, or /clienttag who) is worth a poll of its own.
        boolean unanswered = false;
        for (UUID uuid : tracked) {
            if (!answers.has(uuid)) {
                unanswered = true;
                break;
            }
        }
        if (now < (unanswered ? Math.min(nextPoll, lastPoll + URGENT_SPACING_MS) : nextPoll)) {
            return;
        }

        try {
            final Set<UUID> online = LimyrxApi.onlinePlayers();
            // The poll replaces the last one wholesale, so players who left Limyrx fall off with it.
            final Set<UUID> here = new HashSet<>();
            for (UUID uuid : tracked) {
                if (online.contains(uuid)) {
                    here.add(uuid);
                }
            }
            players = Collections.unmodifiableSet(here);
            // One poll answers for everyone in it, including those who aren't on Limyrx.
            answers.answered(tracked);
            lastPoll = now;
            nextPoll = now + POLL_MS;
            backoff = MIN_BACKOFF_MS;
        } catch (LimyrxApi.TokenRejectedException e) {
            gaveUp = true;
            players = Collections.emptySet();
            LOGGER.warn("{} - not asking Limyrx again until the game restarts", e.getMessage());
        } catch (Exception e) {
            LOGGER.warn("Couldn't reach Limyrx ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
