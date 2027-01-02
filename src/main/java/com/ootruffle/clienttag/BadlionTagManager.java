package com.ootruffle.clienttag;

import com.ootruffle.clienttag.badlion.BadlionApi;
import com.ootruffle.clienttag.badlion.BadlionAuth;
import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.config.UpdateNotifications;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds players with a Badlion nametag icon by asking Badlion for their outfits (see
 * {@link BadlionApi}). One bulk call covers every player in view, so the players in the tab list
 * and the world are asked about together, at most every {@link #STALE_MS}, and only when the set
 * of players has changed since the last answer.
 * <p>
 * Badlion keeps an account's outfit, not its session, and its gateway exposes no presence lookup
 * (every path but {@code HasCosmeticBulk} answers 503), so nobody - ClientTag or Badlion itself -
 * can ask whether a player is on Badlion right now. What Badlion does draw beside a name is an
 * equipped nametag icon, and that is what this looks for: the icon here stands for exactly what a
 * Badlion user sees next to that player, no more. Anyone without one equipped simply doesn't get it.
 * <p>
 * All network work runs on one background thread - the client thread only snapshots the player
 * list and never waits on the network.
 */
public final class BadlionTagManager {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    /** Badlion's blue. Unlike Lunar's or Dawn's, its icons have no per-player color to copy. */
    private static final int COLOR = 0x2D7FF9;

    private static final int SYNC_INTERVAL_TICKS = 20;
    private static final int MAX_TRACKED = 512;
    /** Ask again about an unchanged set of players this often, so a changed outfit shows up. */
    private static final long STALE_MS = 15_000L;
    private static final long MIN_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;

    /** Players known to have a Badlion nametag icon on this server. */
    private static final Set<UUID> players = ConcurrentHashMap.newKeySet();
    private static final Answers answers = new Answers(0);
    private static final AtomicReference<Set<UUID>> pendingVisible = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Tracking.worker("ClientTag-Badlion");

    /** Set when Badlion says we have no account there, for the client thread to turn Badlion off. */
    private static volatile boolean noAccount;

    // Client thread only.
    /** Off until the game restarts: we have no Badlion account, and there's no setting to turn off without OneConfig. */
    private static boolean gaveUp;
    private static String lastAddress;
    private static int tickCounter;

    // Background thread only.
    private static boolean active;
    /** Who the last answer was about, and when it came, so an unchanged list isn't asked again. */
    private static final Set<UUID> askedFor = new HashSet<>();
    private static long askedAt;
    private static long nextAttempt;
    private static long backoff = MIN_BACKOFF_MS;
    private static volatile int generation;

    private BadlionTagManager() {}

    /** The player's Badlion indicator color (RGB), or null if they have no nametag icon (or aren't known yet). */
    public static Integer getBadlionColor(UUID uuid) {
        // ClientTag logs its user into Badlion's service too, so its own users can look like
        // Badlion users; the ClientTag server says which clients they're really on.
        return uuid != null && players.contains(uuid) && !ClientTagUsers.hides(uuid, ClientIcon.BADLION)
                ? COLOR : null;
    }

    /** Whether Badlion has said if this player has a nametag icon, since we joined this server. */
    public static boolean hasAnswered(UUID uuid) {
        // With Badlion given up on, nobody will ever be marked, so /clienttag who shouldn't wait for it.
        return gaveUp || answers.has(uuid);
    }

    public static void onClientTick() {
        final Platform platform = Platform.get();
        if (noAccount) {
            noAccount = false;
            turnOff();
        }
        // Turned off in the settings: leave the server as far as this client knows, and forget everyone.
        final boolean enabled = !gaveUp && ClientTagSettings.isEnabled(ClientIcon.BADLION);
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
        final Set<UUID> visible = new LinkedHashSet<>();
        for (UUID uuid : WhoCommand.wanted()) {
            addVisible(visible, uuid, self);
        }
        platform.forEachWorldPlayer((uuid, textures) -> addVisible(visible, uuid, self));
        platform.forEachTabListPlayer((uuid, textures) -> addVisible(visible, uuid, self));
        // Coalesce: if the background thread is still busy, the newest snapshot wins.
        if (pendingVisible.getAndSet(visible) == null) {
            EXECUTOR.execute(BadlionTagManager::sync);
        }
    }

    /**
     * Turns Badlion off in the settings, where the user can turn it back on to try again (say, once
     * they've made an account), and tells them why.
     */
    private static void turnOff() {
        if (!ClientTagSettings.isEnabled(ClientIcon.BADLION)) {
            return;
        }
        if (!ClientTagSettings.turnOff(ClientIcon.BADLION)) {
            gaveUp = true;
            return;
        }
        UpdateNotifications.warning("Badlion Client turned off",
                "You don't have a Badlion account, so ClientTag can't look up Badlion players. "
                        + "Once you've made one, turn Badlion back on in ClientTag's settings.");
    }

    private static void addVisible(Set<UUID> visible, UUID uuid, UUID self) {
        // Real accounts have v4 UUIDs; server-side NPCs can't have Badlion cosmetics.
        // The real client never looks itself up either.
        if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && visible.size() < MAX_TRACKED
                && !ClientTagUsers.hides(uuid, ClientIcon.BADLION)) {
            visible.add(uuid);
        }
    }

    private static void changeServer(boolean nowActive) {
        generation++;
        active = nowActive;
        players.clear();
        answers.clear();
        askedFor.clear();
        askedAt = 0L;
        nextAttempt = 0L;
        backoff = MIN_BACKOFF_MS;
    }

    private static void sync() {
        final Set<UUID> visible = pendingVisible.getAndSet(null);
        if (visible == null || !active || visible.isEmpty()) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now < nextAttempt) {
            return;
        }
        // The same players, and the last answer is still fresh: nothing to ask.
        if (visible.equals(askedFor) && now - askedAt < STALE_MS) {
            return;
        }

        final int gen = generation;
        final Platform platform = Platform.get();
        final List<UUID> lookup = new ArrayList<>(visible);
        try {
            final Set<UUID> withIcon = BadlionApi.playersWithNametagIcons(platform.sessionId(), platform.sessionName(), lookup);
            if (gen != generation) {
                return;
            }
            // Players who left are forgotten; everyone else keeps whatever the answer said.
            players.retainAll(visible);
            players.addAll(withIcon);
            answers.answered(lookup);
            askedFor.clear();
            askedFor.addAll(visible);
            askedAt = now;
            ClientHealth.worked(ClientIcon.BADLION);
            backoff = MIN_BACKOFF_MS;
            nextAttempt = 0L;
            LOGGER.debug("Badlion: asked about {} players, {} have a nametag icon ({} known this server)",
                    lookup.size(), withIcon.size(), players.size());
        } catch (BadlionAuth.NoAccountException e) {
            // Not a problem with Badlion, so ClientHealth isn't told. No retries: only a change of server resets this.
            nextAttempt = Long.MAX_VALUE;
            LOGGER.warn("Turning Badlion off: {}", e.getMessage());
            noAccount = true;
        } catch (Exception e) {
            ClientHealth.failed(ClientIcon.BADLION, e);
            LOGGER.warn("Badlion lookup failed ({}), retrying in {}s", e.toString(), backoff / 1000);
            nextAttempt = now + backoff;
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

}
