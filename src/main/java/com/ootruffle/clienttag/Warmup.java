package com.ootruffle.clienttag;

import com.ootruffle.clienttag.platform.Platform;
import java.util.concurrent.Executor;

/**
 * Whether a client connection may be opened before the player is on a server.
 * <p>
 * Every service signs in with its own Mojang session join, and those are rate limited and sent a
 * few seconds apart, so signing them all in on the first tick in a world leaves the last icon to
 * turn up half a minute later. The proof is the account's own session, which exists from launch,
 * so the connections can be opened from the title screen instead and the queue is paid for while a
 * menu is up. Player tracking still waits for a server, and the ClientTag server connection (see
 * {@link ClientTagUsers}) stays server-only.
 * <p>
 * They are opened a few ticks apart in {@link Service} order, so the queue that follows starts with
 * what players notice first instead of whichever thread happened to win. Only once the first-launch
 * warning has been accepted, and only for an account with a real Microsoft session - an offline or
 * dev session can't pass the join, so trying would just queue failures.
 */
public final class Warmup {

    /** The order connections are opened in: the icons players notice first go first. */
    public enum Service {
        LUNAR, DAWN, ESSENTIAL, LABYMOD, NORISK, ALPINE, POLYPLUS, GALA
    }

    /** A Microsoft session token is long; offline and dev sessions use a short placeholder. */
    private static final int MIN_TOKEN_LENGTH = 32;
    /** Ticks in one cycle, after which the services that failed are tried again. */
    private static final int RETRY_TICKS = 40;
    /** Ticks between one service starting to sign in and the next. */
    private static final int STAGGER_TICKS = 3;

    private static volatile boolean ready;
    /** Where the current cycle has got to. Client thread only. */
    private static int tick;

    private Warmup() {}

    /** Called once per client tick, before the managers. */
    static void onClientTick() {
        final Platform platform = Platform.get();
        final String token = platform.sessionToken();
        // In a world (singleplayer included) there's nothing to pre-open: the managers only
        // connect there once they have a server to track players on.
        final boolean nowReady = Consent.accepted() && token != null && token.length() >= MIN_TOKEN_LENGTH
                && platform.localPlayerId() == null;
        if (!nowReady) {
            ready = false;
            tick = 0;
        } else if (!ready) {
            ready = true;
            tick = 0;
        } else {
            tick = (tick + 1) % RETRY_TICKS;
        }
    }

    /**
     * Opens this service's connection when it's its turn in the warmup cycle, once per cycle. A
     * client that's turned off in the settings is skipped.
     */
    public static void connect(Service service, boolean enabled, Executor executor, Runnable connect) {
        if (enabled && ready && tick == service.ordinal() * STAGGER_TICKS) {
            executor.execute(connect);
        }
    }

}
