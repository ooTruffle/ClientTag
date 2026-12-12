package com.ootruffle.clienttag;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.oneconfig.OneConfigAuthenticator;
import com.ootruffle.clienttag.oneconfig.OneConfigSocket;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.platform.SessionJoins;
import com.ootruffle.clienttag.render.ClientIcon;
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
import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds the users of one PolyPlus-protocol backend the way PolyPlus does: the UUIDs of world
 * players plus the tab list (at most 512) are subscribed on its websocket, which answers with
 * the ones online and pushes presence changes after that.
 * <p>
 * One instance per backend: PolyPlus itself (see {@link OneConfigTagManager}) and Gala Client,
 * a rebranded PolyPlus with its own servers (see {@link GalaTagManager}). All socket work runs
 * on the instance's own background thread - the client thread only snapshots the player list
 * and never waits on the network.
 */
final class PolyPlusPresence {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    private static final int MAX_BATCH = 64;
    private static final long RETRY_FAILED_MS = 30_000;
    private static final long TOKEN_TTL_MS = 2 * 60 * 60 * 1000L - 5 * 60 * 1000L;
    private static final long MIN_BACKOFF_MS = 10_000;
    private static final long MAX_BACKOFF_MS = 300_000;
    private static final long STABLE_CONNECTION_MS = 300_000;

    private final OneConfigSocket.Endpoint endpoint;
    private final ClientIcon icon;
    private final Warmup.Service warmup;
    private final String name;

    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Answers answers = new Answers(0);
    private final AtomicReference<Set<UUID>> pendingTracked = new AtomicReference<>();
    private final ExecutorService executor;

    // Client thread only.
    private String lastAddress;
    private boolean wasEnabled = true;
    private int tickCounter;

    // Background thread only.
    private boolean active;
    private OneConfigSocket socket;
    private String token;
    private long tokenExpiresAt;
    private long connectedAt;
    private final Set<UUID> subscribed = new HashSet<>();
    private final Map<Long, List<UUID>> pendingRequests = new HashMap<>();
    private final Set<UUID> failed = new HashSet<>();
    private long failedClearedAt;
    private long nextRequestId;
    private long nextConnectAttempt;
    private long backoff = MIN_BACKOFF_MS;

    PolyPlusPresence(OneConfigSocket.Endpoint endpoint, ClientIcon icon, Warmup.Service warmup, String threadName) {
        this.endpoint = endpoint;
        this.icon = icon;
        this.warmup = warmup;
        this.name = endpoint.name();
        this.executor = Executors.newSingleThreadExecutor(r -> {
            final Thread thread = new Thread(r, threadName);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Whether the backend has said if this player is on it (see {@link WhoCommand}). */
    boolean hasAnswered(UUID uuid) {
        return answers.has(uuid);
    }

    /** Whether the backend reports the player online right now. */
    boolean isOnline(UUID uuid) {
        return online.contains(uuid);
    }

    void onClientTick() {
        final Platform platform = Platform.get();
        // Turned off in the settings: leave the server as far as this client knows, then disconnect.
        final boolean enabled = ClientTagSettings.isEnabled(icon);
        final String address = enabled ? platform.currentServerAddress() : null;
        if (!Objects.equals(address, lastAddress)) {
            lastAddress = address;
            tickCounter = 0;
            final boolean nowActive = address != null;
            executor.execute(() -> changeServer(nowActive));
        }
        if (enabled != wasEnabled) {
            wasEnabled = enabled;
            if (!enabled) {
                executor.execute(this::disconnect);
            }
        }
        if (address == null) {
            Warmup.connect(warmup, enabled, executor, this::ensureConnected);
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
            executor.execute(this::sync);
        }
    }

    private static void addTracked(Set<UUID> tracked, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; PolyPlus ignores everything else.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < MAX_TRACKED) {
            tracked.add(uuid);
        }
    }

    private void changeServer(boolean nowActive) {
        active = nowActive;
        if (socket != null && socket.isOpen() && !subscribed.isEmpty()) {
            unsubscribe(new ArrayList<>(subscribed));
        }
        subscribed.clear();
        pendingRequests.clear();
        failed.clear();
        online.clear();
        answers.clear();
    }

    private void sync() {
        final Set<UUID> tracked = pendingTracked.getAndSet(null);
        if (tracked == null || !active || !ensureConnected()) {
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - failedClearedAt >= RETRY_FAILED_MS) {
            failedClearedAt = now;
            failed.clear();
        }

        final List<UUID> removed = new ArrayList<>();
        for (UUID uuid : subscribed) {
            if (!tracked.contains(uuid)) {
                removed.add(uuid);
            }
        }
        if (!removed.isEmpty()) {
            subscribed.removeAll(removed);
            removed.forEach(online::remove);
            answers.forget(removed);
            unsubscribe(removed);
        }

        final List<UUID> added = new ArrayList<>();
        for (UUID uuid : tracked) {
            if (!failed.contains(uuid) && subscribed.add(uuid)) {
                added.add(uuid);
            }
        }
        for (int i = 0; i < added.size(); i += MAX_BATCH) {
            final List<UUID> batch = new ArrayList<>(added.subList(i, Math.min(i + MAX_BATCH, added.size())));
            final long requestId = ++nextRequestId;
            pendingRequests.put(requestId, batch);
            socket.subscribe(batch, requestId);
        }
    }

    private void unsubscribe(List<UUID> players) {
        for (int i = 0; i < players.size(); i += MAX_BATCH) {
            socket.unsubscribe(new ArrayList<>(players.subList(i, Math.min(i + MAX_BATCH, players.size()))));
        }
    }

    private void onSnapshot(long requestId, List<UUID> users, List<UUID> rejected) {
        final List<UUID> batch = pendingRequests.remove(requestId);
        if (batch != null) {
            for (UUID uuid : batch) {
                if (subscribed.contains(uuid)) {
                    answers.answered(uuid);
                }
            }
        }
        for (UUID uuid : users) {
            // Late answers for players who already left (or a previous server) don't count.
            if (subscribed.contains(uuid)) {
                online.add(uuid);
            }
        }
        // Rejected players stay marked as subscribed, so they aren't asked about again on this server.
        if (!rejected.isEmpty()) {
            LOGGER.debug("{} rejected {} subscription(s)", name, rejected.size());
        }
        LOGGER.debug("{} snapshot: {} online ({} known this server)", name, users.size(), online.size());
    }

    private void onPresence(UUID player, boolean isOnline) {
        if (isOnline && subscribed.contains(player)) {
            online.add(player);
        } else {
            online.remove(player);
        }
    }

    private void onError(long requestId, String code) {
        final List<UUID> batch = pendingRequests.remove(requestId);
        if (batch == null) {
            LOGGER.debug("{} error: {}", name, code);
            return;
        }
        LOGGER.warn("{} rejected subscription request {} ({}); retrying {} player(s) later",
                name, requestId, code, batch.size());
        subscribed.removeAll(batch);
        failed.addAll(batch);
    }

    /** Closes the socket; the next sync after the client is turned back on reconnects. */
    private void disconnect() {
        if (socket != null) {
            socket.close();
            socket = null;
            LOGGER.info("Disconnected from {} (turned off in settings)", name);
        }
        subscribed.clear();
        pendingRequests.clear();
        failed.clear();
        online.clear();
        answers.clear();
    }

    private boolean ensureConnected() {
        if (socket != null && socket.isOpen()) {
            return true;
        }
        final long now = System.currentTimeMillis();
        if (socket != null) {
            final String reason = socket.closeReason();
            LOGGER.info("{} socket closed: {}", name, reason);
            if (now - connectedAt >= STABLE_CONNECTION_MS) {
                backoff = MIN_BACKOFF_MS;
            }
            if (reason != null && (reason.contains("401") || reason.contains("Unauthorized"))) {
                token = null;
            }
            socket = null;
            subscribed.clear();
            pendingRequests.clear();
            online.clear();
            answers.clear();
            scheduleRetry(now);
            return false;
        }
        if (now < nextConnectAttempt) {
            return false;
        }

        try {
            if (token == null || now >= tokenExpiresAt) {
                token = fetchToken();
                tokenExpiresAt = now + TOKEN_TTL_MS;
            }
            socket = connect(token);
            connectedAt = System.currentTimeMillis();
            LOGGER.info("Connected to {}", name);
            return true;
        } catch (Exception e) {
            // A rejected handshake doesn't say why, so the token may be the problem - get a new one next time.
            token = null;
            LOGGER.warn("Couldn't connect to {} ({}), retrying in {}s", name, e.toString(), backoff / 1000);
            scheduleRetry(now);
            return false;
        }
    }

    private OneConfigSocket connect(String jwt) throws Exception {
        return OneConfigSocket.connect(endpoint, jwt, new OneConfigSocket.Listener() {
            @Override
            public void onSnapshot(long requestId, List<UUID> users, List<UUID> rejected) {
                executor.execute(() -> PolyPlusPresence.this.onSnapshot(requestId, users, rejected));
            }

            @Override
            public void onPresence(UUID player, boolean isOnline) {
                executor.execute(() -> PolyPlusPresence.this.onPresence(player, isOnline));
            }

            @Override
            public void onError(long requestId, String code) {
                executor.execute(() -> PolyPlusPresence.this.onError(requestId, code));
            }
        });
    }

    private String fetchToken() throws Exception {
        final Platform platform = Platform.get();
        return OneConfigAuthenticator.fetchToken(endpoint, platform.sessionName(), clientVersion(), "1.8.9", SessionJoins::join);
    }

    /** "clienttag/1.0.0" - honest about which client is asking. */
    private static String clientVersion() {
        return "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    private void scheduleRetry(long now) {
        nextConnectAttempt = now + backoff;
        backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
    }

}
