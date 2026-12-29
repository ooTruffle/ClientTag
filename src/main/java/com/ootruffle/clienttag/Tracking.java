package com.ootruffle.clienttag;

import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** What the tag managers share: the players around us to ask about, and a thread to ask on. */
public final class Tracking {

    /** The most players a manager asks about at once. */
    public static final int MAX_TRACKED = 512;

    private Tracking() {}

    /**
     * The players to ask a client about, in order: players asked about with
     * {@code /clienttag who} first, so they're never past the limit, then world players and
     * the tab list (or the tab list first, with {@code tabListFirst}). Only real accounts (v4
     * UUIDs - server-side NPCs can't be running any client) other than ourselves, and none that
     * {@code skip} turns down. Client thread only.
     */
    public static Set<UUID> players(int max, boolean tabListFirst, Predicate<UUID> skip) {
        final Platform platform = Platform.get();
        final UUID self = platform.localPlayerId();
        final Set<UUID> tracked = new LinkedHashSet<>();
        final Consumer<UUID> add = uuid -> {
            if (uuid != null && uuid.version() == 4 && !uuid.equals(self) && tracked.size() < max
                    && !tracked.contains(uuid) && !skip.test(uuid)) {
                tracked.add(uuid);
            }
        };
        for (UUID uuid : WhoCommand.wanted()) {
            add.accept(uuid);
        }
        if (tabListFirst) {
            platform.forEachTabListPlayer((uuid, textures) -> add.accept(uuid));
            platform.forEachWorldPlayer((uuid, textures) -> add.accept(uuid));
        } else {
            platform.forEachWorldPlayer((uuid, textures) -> add.accept(uuid));
            platform.forEachTabListPlayer((uuid, textures) -> add.accept(uuid));
        }
        return tracked;
    }

    /** {@link #players(int, boolean, Predicate)} with the usual limit, world players first. */
    public static Set<UUID> players() {
        return players(MAX_TRACKED, false, uuid -> false);
    }

    /** Players {@link ClientTagUsers} says {@code icon} would be wrong for are left out. */
    public static Set<UUID> playersNotHiddenFrom(ClientIcon icon, int max, boolean tabListFirst) {
        return players(max, tabListFirst, uuid -> ClientTagUsers.hides(uuid, icon));
    }

    /** A single background thread for a manager's network work; a daemon, so it never holds the game open. */
    public static ExecutorService worker(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            final Thread thread = new Thread(r, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Retries after a failure, waiting twice as long after each one in a row, from
     * {@code min} up to {@code max}. Not thread-safe: use it from one thread.
     */
    public static final class Backoff {
        private final long min;
        private final long max;
        private long delay;
        private long nextAttempt;

        public Backoff(long min, long max) {
            this.min = min;
            this.max = max;
            this.delay = min;
        }

        /** Whether it's still too soon after a failure to try again. */
        public boolean waiting(long now) {
            return now < nextAttempt;
        }

        /** Records a failure; returns how long until the next try, in seconds, for the log. */
        public long failed(long now) {
            final long wait = delay;
            nextAttempt = now + wait;
            delay = Math.min(delay * 2, max);
            return wait / 1000;
        }

        public void succeeded() {
            delay = min;
        }

        /** Forgets earlier failures, e.g. on a new server. */
        public void reset() {
            nextAttempt = 0L;
            delay = min;
        }
    }

}
