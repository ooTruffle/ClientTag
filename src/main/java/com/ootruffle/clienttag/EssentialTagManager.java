package com.ootruffle.clienttag;

import com.ootruffle.clienttag.essential.EssentialAuthenticator;
import com.ootruffle.clienttag.essential.EssentialSocket;
import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.render.ClientIcon;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.platform.SessionJoins;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
 * Finds Essential users the way Essential does: the UUIDs of world players plus the tab list
 * (at most 512) are subscribed on its connection manager, each new one's selected outfit is
 * requested, and outfit changes are pushed after that. A player whose outfit has something
 * in the {@code ICON} slot gets the indicator - that's exactly what Essential itself draws.
 * <p>
 * Only runs without Essential - with it installed, Essential draws its own indicator and
 * holds its own connection on this account. All socket work runs on one background
 * thread - the client thread only snapshots the player list and never waits on the network.
 */
public final class EssentialTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** Our own color for the indicator; Essential's own icon art isn't used. */
    private static final int COLOR = 0x47A3FF;
    private static final String ICON_SLOT = "ICON";

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final int MAX_BATCH = 100;
    private static final long MIN_BACKOFF_MS = 10_000;
    private static final long MAX_BACKOFF_MS = 300_000;
    private static final long STABLE_CONNECTION_MS = 300_000;

    private static final Set<UUID> iconUsers = ConcurrentHashMap.newKeySet();
    /** Everyone's current slot -> cosmetic id map, so Clientmetics can reuse it for outfits. */
    private static final Map<UUID, Map<String, String>> equippedByPlayer = new ConcurrentHashMap<>();
    private static final Answers answers = new Answers(3_000);
    private static final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ClientTag-Essential");
        thread.setDaemon(true);
        return thread;
    });

    // Client thread only.
    private static String lastAddress;
    private static boolean wasEnabled = true;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    private static boolean disabled;
    private static EssentialSocket socket;
    private static long connectedAt;
    private static final Set<UUID> subscribed = new HashSet<>();
    private static long nextConnectAttempt;
    private static long backoff = MIN_BACKOFF_MS;

    private EssentialTagManager() {}

    /** Whether the client has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** The Essential indicator color (RGB), or null if they have no Essential icon (or it's not known yet). */
    public static Integer getEssentialColor(UUID uuid) {
        // ClientTag logs its users into every client, so theirs are only shown if they said they're really on it.
        return iconUsers.contains(uuid) && !ClientTagUsers.hides(uuid, ClientIcon.ESSENTIAL) ? COLOR : null;
    }

    public static void onClientTick() {
        final Platform platform = Platform.get();
        // Turned off in the settings: leave the server as far as this client knows, then disconnect.
        final boolean enabled = ClientTagSettings.isEnabled(ClientIcon.ESSENTIAL);
        final String address = enabled ? platform.currentServerAddress() : null;
        if (!Objects.equals(address, lastAddress)) {
            lastAddress = address;
            tickCounter = 0;
            final boolean nowActive = address != null;
            EXECUTOR.execute(() -> changeServer(nowActive));
        }
        if (enabled != wasEnabled) {
            wasEnabled = enabled;
            if (!enabled) {
                EXECUTOR.execute(EssentialTagManager::disconnect);
            }
        }
        if (address == null) {
            Warmup.connect(Warmup.Service.ESSENTIAL, enabled, EXECUTOR, () -> EssentialTagManager.ensureConnected());
            return;
        }
        if (++tickCounter < SYNC_INTERVAL_TICKS) {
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
        // Coalesce: if the background thread is still busy (e.g. connecting), the newest snapshot wins.
        if (pendingTracked.getAndSet(tracked) == null) {
            EXECUTOR.execute(EssentialTagManager::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; Essential skips NPCs and nicked players (anything else) too.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < MAX_TRACKED
                && !ClientTagUsers.hides(uuid, ClientIcon.ESSENTIAL)) {
            tracked.add(uuid);
        }
    }

    private static void changeServer(boolean nowActive) {
        active = nowActive;
        if (socket != null && socket.isOpen() && !subscribed.isEmpty()) {
            updateSubscription(new ArrayList<>(subscribed), false);
        }
        subscribed.clear();
        iconUsers.clear();
        equippedByPlayer.clear();
        answers.clear();
    }

    private static void sync() {
        final Set<UUID> tracked = pendingTracked.getAndSet(null);
        if (tracked == null || !active || !ensureConnected()) {
            return;
        }

        final List<UUID> removed = new ArrayList<>();
        for (UUID uuid : subscribed) {
            if (!tracked.contains(uuid)) {
                removed.add(uuid);
            }
        }
        if (!removed.isEmpty()) {
            subscribed.removeAll(removed);
            removed.forEach(iconUsers::remove);
            removed.forEach(equippedByPlayer::remove);
            answers.forget(removed);
            updateSubscription(removed, false);
        }

        final List<UUID> added = new ArrayList<>();
        for (UUID uuid : tracked) {
            if (subscribed.add(uuid)) {
                added.add(uuid);
            }
        }
        if (!added.isEmpty()) {
            updateSubscription(added, true);
            // Subscribing only brings future changes - the current outfit has to be asked for.
            added.forEach(socket::requestOutfit);
            answers.asked(added);
        }
    }

    /** Sends subscription updates in packets of at most 100 UUIDs. */
    private static void updateSubscription(List<UUID> players, boolean subscribe) {
        for (int i = 0; i < players.size(); i += MAX_BATCH) {
            socket.updateSubscription(new ArrayList<>(players.subList(i, Math.min(i + MAX_BATCH, players.size()))), subscribe);
        }
    }

    private static void onEquipped(UUID player, Map<String, String> equipped) {
        // Late answers for players who already left (or a previous server) don't count.
        if (subscribed.contains(player)) {
            equippedByPlayer.put(player, new HashMap<>(equipped));
        }
        if (equipped.containsKey(ICON_SLOT) && subscribed.contains(player)) {
            iconUsers.add(player);
        } else {
            iconUsers.remove(player);
        }
        if (subscribed.contains(player)) {
            answers.answered(player);
        }
    }

    /**
     * This player's current Essential outfit (slot -> cosmetic id), or null if ClientTag doesn't
     * know one. Shared with Clientmetics so both mods use one Essential connection.
     */
    public static Map<String, String> equipped(UUID player) {
        final Map<String, String> outfit = player == null ? null : equippedByPlayer.get(player);
        return outfit == null ? null : new HashMap<>(outfit);
    }

    /** Closes the socket; the next sync after the client is turned back on reconnects. */
    private static void disconnect() {
        if (socket != null) {
            socket.close();
            socket = null;
            LOGGER.info("Disconnected from Essential (turned off in settings)");
        }
        subscribed.clear();
        iconUsers.clear();
        equippedByPlayer.clear();
        answers.clear();
    }

    private static boolean ensureConnected() {
        if (disabled) {
            return false;
        }
        if (socket != null && socket.isOpen()) {
            return true;
        }
        final long now = System.currentTimeMillis();
        if (socket != null) {
            LOGGER.info("Essential socket closed: {}", socket.closeReason());
            if (socket.closeCode() == EssentialSocket.CLOSE_SUSPENDED) {
                LOGGER.warn("Essential says this account is suspended; Essential indicators are off until restart");
                disabled = true;
            }
            if (now - connectedAt >= STABLE_CONNECTION_MS) {
                backoff = MIN_BACKOFF_MS;
            }
            socket = null;
            subscribed.clear();
            iconUsers.clear();
            equippedByPlayer.clear();
            answers.clear();
            scheduleRetry(now);
            return false;
        }
        if (now < nextConnectAttempt) {
            return false;
        }

        try {
            final Platform platform = Platform.get();
            final String authorization = EssentialAuthenticator.authorize(platform.sessionName(), SessionJoins::join);
            socket = EssentialSocket.connect(platform.sessionId(), platform.sessionName(), authorization,
                    (player, equipped) -> EXECUTOR.execute(() -> onEquipped(player, equipped)));
            connectedAt = System.currentTimeMillis();
            LOGGER.info("Connected to Essential");
            return true;
        } catch (EssentialSocket.OutdatedException e) {
            // Retrying won't help until the protocol version in EssentialSocket is updated.
            LOGGER.warn("Essential indicators are off until restart: {}", e.getMessage());
            disabled = true;
            return false;
        } catch (Exception e) {
            LOGGER.warn("Couldn't connect to Essential ({}), retrying in {}s", e.toString(), backoff / 1000);
            scheduleRetry(now);
            return false;
        }
    }

    private static void scheduleRetry(long now) {
        nextConnectAttempt = now + backoff;
        backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
    }

}
