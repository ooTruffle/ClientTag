package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.platform.SessionJoins;
import com.ootruffle.clienttag.render.ClientIcon;
import com.ootruffle.clienttag.sourclient.SourClientApi;
import com.ootruffle.clienttag.sourclient.SourClientAuth;
import java.awt.Color;
import java.util.ArrayList;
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
 * Finds SourClient users through SourClient's player lookup (see {@link SourClientApi}), which
 * needs no login. Players who show up are asked about straight away, and everyone again once a
 * minute (as SourClient itself does), at most {@link SourClientApi#MAX_PER_REQUEST} per request.
 * <p>
 * The lookup says which players are SourClient users - the players SourClient draws its badge
 * for - and in which color, so the icon takes the color of each player's SourClient badge.
 * That only says a player has SourClient, not that they're on it now. SourClient has no public
 * lookup for that: only a signed-in account's friends list says which of its friends are in-game.
 * So with {@link ClientTagSettings#sourClientSignIn} on (it's off by default), ClientTag signs in
 * as the player (see {@link SourClientAuth}) and reads that list once a minute: friends in-game
 * get the icon, friends who aren't lose it, and everyone else keeps the "has SourClient" answer.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the
 * player list and never waits on the network.
 */
public final class SourClientTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** SourClient's prismatic mark runs through every hue every 3.6 seconds, as in SourClient. */
    private static final long PRISMATIC_PERIOD_MS = 3600L;
    /**
     * In a fixed number of steps: 1.8.9 gives every icon color its own glyph for good
     * (see IconGlyphs), so a smoothly changing color would run through them.
     */
    private static final int PRISMATIC_STEPS = 36;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final long REFRESH_MS = 60_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Badge colors (RGB, or {@link SourClientApi#PRISMATIC}) of known SourClient users on this server. */
    private static final Map<UUID, Integer> players = new ConcurrentHashMap<>();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-SourClient");
        thread.setDaemon(true);
        return thread;
    });

    // Client thread only.
    private static String lastAddress;
    private static int tickCounter;

    /** The signed-in account's friends list, or null while not signed in. */
    private static volatile SourClientApi.Friends friends;
    /** The sign-in setting, as the client thread last saw it. */
    private static volatile boolean signInWanted;

    // Background thread only.
    private static boolean active;
    private static SourClientAuth.Token token;
    private static UUID tokenFor;
    private static long nextFriends;
    private static long friendsBackoff = MIN_BACKOFF_MS;
    private static long nextRefresh;
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private SourClientTagManager() {}

    /** Whether SourClient has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** The player's SourClient badge color (RGB), or null if they're not a SourClient user (or aren't known yet). */
    public static Integer getSourClientColor(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        Integer color = players.get(uuid);
        // A signed-in friends list knows for sure whether a friend is on SourClient right now.
        final SourClientApi.Friends known = friends;
        if (known != null && known.all.contains(uuid)) {
            color = !known.inGame.contains(uuid) ? null : color != null ? color : SourClientApi.DEFAULT_COLOR;
        }
        if (color == null || color != SourClientApi.PRISMATIC) {
            return color;
        }
        final long step = System.currentTimeMillis() % PRISMATIC_PERIOD_MS * PRISMATIC_STEPS / PRISMATIC_PERIOD_MS;
        final float hue = (float) step / PRISMATIC_STEPS;
        return Color.HSBtoRGB(hue, 0.62f, 1.0f) & 0xFFFFFF;
    }

    public static void onClientTick() {
        final Platform platform = Platform.get();
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.SOURCLIENT);
        signInWanted = enabled && ClientTagSettings.sourClientSignIn();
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
            EXECUTOR.execute(SourClientTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't be running SourClient.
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
        // SourClient's icon (or its sign-in) is off: sync() won't run again until it's back on, so
        // forget the token and friends list now rather than keep them around until then.
        if (!signInWanted) {
            token = null;
            tokenFor = null;
            friends = null;
            nextFriends = 0L;
        }
    }

    /** Signs in and reads the friends list once a minute while sign-in is on; forgets both once it's off. */
    private static void syncFriends(long now) {
        final UUID self = Platform.get().sessionId();
        if (!signInWanted || self == null) {
            token = null;
            tokenFor = null;
            friends = null;
            nextFriends = 0L;
            return;
        }
        if (now < nextFriends) {
            return;
        }
        try {
            if (token == null || !self.equals(tokenFor) || now >= token.expiresAt) {
                friends = null;
                token = SourClientAuth.fetchToken(self, Platform.get().sessionName(), SessionJoins::join);
                tokenFor = self;
                LOGGER.info("Signed in to SourClient");
            }
            try {
                friends = SourClientApi.friends(token.bearer);
            } catch (SourClientApi.Unauthorized e) {
                // The token was revoked early; sign in again next time round.
                token = null;
                throw e;
            }
            nextFriends = now + REFRESH_MS;
            friendsBackoff = MIN_BACKOFF_MS;
        } catch (Exception e) {
            LOGGER.warn("Couldn't read SourClient friends ({}), retrying in {}s", e.toString(), friendsBackoff / 1000);
            nextFriends = now + friendsBackoff;
            friendsBackoff = Math.min(friendsBackoff * 2, MAX_BACKOFF_MS);
        }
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
        syncFriends(now);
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
            for (int i = 0; i < due.size(); i += SourClientApi.MAX_PER_REQUEST) {
                final List<UUID> batch = due.subList(i, Math.min(i + SourClientApi.MAX_PER_REQUEST, due.size()));
                final Map<UUID, Integer> users = SourClientApi.sourUsers(batch);
                for (UUID uuid : batch) {
                    final Integer color = users.get(uuid);
                    if (color != null) {
                        players.put(uuid, color);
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
            LOGGER.warn("Couldn't reach SourClient ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
