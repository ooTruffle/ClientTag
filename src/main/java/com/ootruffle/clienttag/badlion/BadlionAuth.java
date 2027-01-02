package com.ootruffle.clienttag.badlion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.ootruffle.clienttag.lunar.LunarAuthenticator;
import com.ootruffle.clienttag.platform.SessionJoins;
import com.ootruffle.clienttag.presence.PresenceApi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Badlion's own JWT, got the way its launcher gets it: ask Lunar's authenticator for a token with
 * the Badlion initiator, then trade that over Badlion's socket.io connection for one of Badlion's.
 * The trade is a gRPC call tunnelled through the socket, so it is an event and a reply, not a
 * request and a response.
 * <p>
 * The JWT is cached until it's close to expiring, and dropped when {@link BadlionApi} is told it
 * was rejected. Blocking; only call from a worker thread.
 */
public final class BadlionAuth {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    private static final String SOCKET = "wss://owlmessenger.badlion.net/socket.io/?EIO=4&transport=websocket";
    /** The gRPC method behind the socket that swaps a Lunar token for a Badlion one. */
    private static final String EXCHANGE = "auth-Auth-moonsworthAuth";
    /** What Lunar's authenticator should issue the token for; Badlion's own launcher asks for this too. */
    private static final String INITIATOR = "LAUNCHER_BADLION_AUTHENTICATE";
    /** The exchange's error for a Minecraft account that has no Badlion account. */
    private static final String NO_ACCOUNT = "NO_ACCOUNT";
    /** Badlion's gateway starts refusing the JWT after this; better to fetch a new one early. */
    private static final long TTL_MS = 20L * 60L * 1000L;
    private static final long TIMEOUT_SECONDS = 20L;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS))
            .build();

    private static volatile String jwt;
    private static volatile long fetchedAt;

    /** The Minecraft account has never been used with Badlion, so it has nothing to give a JWT for. */
    public static final class NoAccountException extends Exception {
        NoAccountException() {
            super("this Minecraft account has no Badlion account");
        }
    }

    private BadlionAuth() {}

    /** The cached Badlion JWT, or null if there isn't one to reuse. */
    public static String cached() {
        final String token = jwt;
        return token != null && System.currentTimeMillis() - fetchedAt < TTL_MS ? token : null;
    }

    /** Forgets the JWT, so the next {@link #jwt} fetches a new one. */
    public static synchronized void invalidate() {
        jwt = null;
        fetchedAt = 0L;
    }

    /** Returns a Badlion JWT, fetching one if there isn't a fresh cached one. Blocking. */
    public static synchronized String jwt(UUID uuid, String name) throws Exception {
        final String token = cached();
        if (token != null) {
            return token;
        }
        final String lunar = LunarAuthenticator.fetchToken(uuid, name, SessionJoins::join, INITIATOR);
        final String exchanged = exchange(lunar);
        jwt = exchanged;
        fetchedAt = System.currentTimeMillis();
        LOGGER.info("Authenticated with Badlion");
        return exchanged;
    }

    /** Engine.IO v4: an open packet, a namespace join, then one socket.io gRPC event and its reply. */
    private static String exchange(String lunar) throws Exception {
        final Listener listener = new Listener();
        final WebSocket socket = HTTP.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .header("User-Agent", PresenceApi.USER_AGENT)
                .buildAsync(URI.create(SOCKET), listener)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        final BlockingQueue<String> messages = listener.messages;
        try {
            final String open = poll(messages);
            if (open == null || !open.startsWith("0")) {
                throw new IllegalStateException("Badlion socket: unexpected engine.io open " + trim(open));
            }
            socket.sendText("40", true);
            final String namespace = poll(messages);
            if (namespace == null || !namespace.startsWith("40")) {
                throw new IllegalStateException("Badlion socket: namespace failed " + trim(namespace));
            }

            final JsonObject payload = new JsonObject();
            payload.addProperty("jwt", lunar);
            final JsonObject reply = rpc(socket, messages, payload);
            final JsonElement result = reply.get("payload");
            if (result == null || !result.isJsonObject()) {
                throw new IllegalStateException("Badlion auth refused: " + trim(reply.toString()));
            }
            final JsonObject issued = result.getAsJsonObject();
            final JsonElement error = issued.get("error");
            if (error != null && error.isJsonPrimitive() && NO_ACCOUNT.equals(error.getAsString())) {
                throw new NoAccountException();
            }
            if (!issued.has("success") || !issued.get("success").getAsBoolean() || !issued.has("jwt")) {
                throw new IllegalStateException("Badlion auth refused: " + trim(reply.toString()));
            }
            final String badlionJwt = issued.get("jwt").getAsString();
            if (badlionJwt.length() < 100) {
                throw new IllegalStateException("Badlion issued a suspiciously short token");
            }
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").whenComplete((w, e) -> socket.abort());
            return badlionJwt;
        } catch (Exception e) {
            // Nothing to reuse on a failed exchange; don't leave the socket half-open.
            socket.abort();
            throw e;
        }
    }

    /** Sends the gRPC event and waits for the reply carrying our uid. */
    private static JsonObject rpc(WebSocket socket, BlockingQueue<String> messages, JsonObject payload)
            throws Exception {
        final String uid = UUID.randomUUID().toString();
        final JsonObject request = new JsonObject();
        request.addProperty("event", EXCHANGE);
        request.addProperty("uid", uid);
        // Badlion wants to see our address as the launcher would.
        payload.addProperty("fill_ip", true);
        request.add("payload", payload);
        final JsonArray array = new JsonArray();
        array.add(new JsonPrimitive("grpc"));
        array.add(request);
        socket.sendText("42" + array.toString(), true);

        final long deadline = System.nanoTime() + Duration.ofSeconds(TIMEOUT_SECONDS).toNanos();
        while (System.nanoTime() < deadline) {
            final long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            final String message = messages.poll(Math.max(1L, remaining), TimeUnit.MILLISECONDS);
            if (message == null) {
                break;
            }
            if (!message.startsWith("42")) {
                continue;
            }
            final JsonElement parsed;
            try {
                parsed = new JsonParser().parse(message.substring(2));
            } catch (RuntimeException e) {
                // Something else on the socket; not our reply.
                continue;
            }
            if (!parsed.isJsonArray() || parsed.getAsJsonArray().size() < 2) {
                continue;
            }
            final JsonArray body = parsed.getAsJsonArray();
            if (!body.get(0).isJsonPrimitive() || !"grpc".equals(body.get(0).getAsString())
                    || !body.get(1).isJsonObject()) {
                continue;
            }
            final JsonObject grpc = body.get(1).getAsJsonObject();
            if (grpc.has("uid") && grpc.get("uid").isJsonPrimitive() && uid.equals(grpc.get("uid").getAsString())) {
                return grpc;
            }
        }
        throw new IllegalStateException("Badlion socket: no reply to " + EXCHANGE);
    }

    private static String poll(BlockingQueue<String> messages) throws InterruptedException {
        return messages.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Enough of a message to tell what it was, without logging anything it carries. */
    private static String trim(String value) {
        if (value == null) {
            return "null";
        }
        return value.length() > 200 ? value.substring(0, 200) + "..." : value;
    }

    /** Collects text frames into whole messages, answering engine.io's pings. */
    private static final class Listener implements WebSocket.Listener {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final StringBuilder partial = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                final String message = partial.toString();
                partial.setLength(0);
                if ("2".equals(message)) {
                    // Engine.IO heartbeat: a ping is answered with a pong, not passed on.
                    webSocket.sendText("3", true);
                } else {
                    messages.add(message);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            messages.add("ERROR " + error);
        }
    }

}
