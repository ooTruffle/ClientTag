package com.ootruffle.clienttag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Which clients' lookups are working and which keep failing, as told by their tag managers.
 * {@link ClientTagUsers} passes it on to the ClientTag server, so a client that changed its
 * service gets noticed (see {@link ClientTagSettings#reportProblems}).
 * <p>
 * A client only counts as failing after {@link #MIN_FAILURES} failures in a row over at least
 * {@link #MIN_FAILING_MS}, so a dropped connection isn't reported. Failed Mojang logins are left
 * out, since they say nothing about the client. Safe to use from any thread.
 */
public final class ClientHealth {

    private static final int MIN_FAILURES = 3;
    private static final long MIN_FAILING_MS = 60_000;
    /** A connection that has held this long works; one that closes sooner counts as a failure. */
    private static final long STABLE_MS = 60_000;
    private static final int MAX_ERROR_LENGTH = 200;

    private static final Pattern PACKAGE = Pattern.compile("\\b(?:[a-z][a-z0-9]*\\.)+(?=[A-Z])");
    private static final Pattern URL_QUERY = Pattern.compile("(\\b(?:https?|wss?)://[^\\s?]*)\\?\\S*");
    /** To the end of the text: a path can have spaces in it. */
    private static final Pattern PATH = Pattern.compile("(?:\\b[A-Za-z]:\\\\|/home/|/Users/).*", Pattern.DOTALL);
    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b");
    /** UUIDs, tokens and the like: long runs with a digit in them. */
    private static final Pattern TOKEN = Pattern.compile("(?<![A-Za-z0-9_+=-])(?=[A-Za-z_+=-]*\\d)[A-Za-z0-9_+=-]{16,}");
    private static final Pattern LONG_NUMBER = Pattern.compile("\\d{5,}");

    private static final Map<ClientIcon, State> states = new HashMap<>();

    private static final class State {
        boolean working;
        int failures;
        long failingSince;
        /** The last failure of any kind, including ones that aren't the client's fault. */
        long lastFailure;
        String error;
        boolean gaveUp;
    }

    private ClientHealth() {}

    /** The client answered. */
    public static synchronized void worked(ClientIcon icon) {
        final State state = state(icon);
        if (state.gaveUp) {
            return;
        }
        state.working = true;
        state.failures = 0;
        state.error = null;
    }

    /** A lookup or connection attempt failed. */
    public static synchronized void failed(ClientIcon icon, Throwable error) {
        final State state = state(icon);
        state.lastFailure = System.currentTimeMillis();
        if (!isMojangFailure(error)) {
            fail(state, String.valueOf(error));
        }
    }

    /** As {@link #failed(ClientIcon, Throwable)}, for failures that aren't exceptions. */
    public static synchronized void failed(ClientIcon icon, String error) {
        final State state = state(icon);
        state.lastFailure = System.currentTimeMillis();
        fail(state, error);
    }

    /** The client's manager won't try again until the game restarts, so this counts right away. */
    public static synchronized void gaveUp(ClientIcon icon, Throwable error) {
        final State state = state(icon);
        state.lastFailure = System.currentTimeMillis();
        fail(state, String.valueOf(error));
        state.gaveUp = true;
    }

    /** The client's socket is still open; counts as working once it has been for a while without a failure. */
    public static synchronized void open(ClientIcon icon, long connectedAt) {
        if (System.currentTimeMillis() - connectedAt >= STABLE_MS && state(icon).lastFailure < connectedAt) {
            worked(icon);
        }
    }

    /** The client's socket closed by itself; counts as a failure if it didn't hold and nothing said why already. */
    public static synchronized void closed(ClientIcon icon, long connectedAt, String reason) {
        // "duplicate": the real client is running on this account, so nothing is broken.
        if (System.currentTimeMillis() - connectedAt < STABLE_MS && state(icon).lastFailure < connectedAt
                && (reason == null || !reason.toLowerCase(java.util.Locale.ROOT).contains("duplicate"))) {
            failed(icon, "connection closed early: " + reason);
        }
    }

    /** Forgets failures so far: our own connection was down, so they weren't the clients' fault. */
    public static synchronized void connectionWasDown() {
        for (State state : states.values()) {
            if (!state.gaveUp) {
                state.failures = 0;
                state.error = null;
            }
        }
    }

    /**
     * What to tell the ClientTag server: {@code { ok: [id], failing: { id: { error, forMs } } }}.
     * Clients that are turned off, or haven't been tried enough to tell, are left out.
     */
    public static synchronized JsonObject report() {
        final long now = System.currentTimeMillis();
        final JsonArray ok = new JsonArray();
        final JsonObject failing = new JsonObject();
        for (Map.Entry<ClientIcon, State> entry : states.entrySet()) {
            final ClientIcon icon = entry.getKey();
            final State state = entry.getValue();
            if (!ClientTagSettings.isEnabled(icon)) {
                continue;
            }
            final long failingFor = now - state.failingSince;
            if (state.gaveUp || state.failures >= MIN_FAILURES && failingFor >= MIN_FAILING_MS) {
                final JsonObject problem = new JsonObject();
                problem.addProperty("error", state.error);
                problem.addProperty("forMs", failingFor);
                failing.add(icon.id(), problem);
            } else if (state.working && state.failures == 0) {
                // add(JsonPrimitive), not add(String): 1.8.9 ships Gson 2.2.4.
                ok.add(new JsonPrimitive(icon.id()));
            }
        }
        final JsonObject report = new JsonObject();
        report.add("ok", ok);
        report.add("failing", failing);
        return report;
    }

    private static State state(ClientIcon icon) {
        return states.computeIfAbsent(icon, i -> new State());
    }

    private static void fail(State state, String error) {
        if (state.gaveUp) {
            return;
        }
        if (state.failures++ == 0) {
            state.failingSince = state.lastFailure;
        }
        state.error = clean(error, Platform.get().sessionName());
    }

    /** Whether Mojang turned the login down (or we're holding logins back), rather than the client. */
    private static boolean isMojangFailure(Throwable error) {
        int depth = 0;
        for (Throwable e = error; e != null && depth++ < 10; e = e.getCause()) {
            if (e.getClass().getName().startsWith("com.mojang.authlib.")
                    || String.valueOf(e.getMessage()).startsWith("Mojang session joins rate limited")) {
                return true;
            }
        }
        return false;
    }

    /** The error without anything about the player or their computer: their name, UUIDs, tokens, IPs and file paths. */
    static String clean(String error, String playerName) {
        String text = PATH.matcher(String.valueOf(error)).replaceAll("<path>");
        if (playerName != null && !playerName.isEmpty()) {
            text = Pattern.compile("\\b" + Pattern.quote(playerName) + "\\b", Pattern.CASE_INSENSITIVE).matcher(text).replaceAll("<player>");
        }
        text = URL_QUERY.matcher(text).replaceAll("$1");
        text = PACKAGE.matcher(text).replaceAll("");
        text = IP.matcher(text).replaceAll("<ip>");
        text = TOKEN.matcher(text).replaceAll("<id>");
        text = LONG_NUMBER.matcher(text).replaceAll("#");
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }

}
