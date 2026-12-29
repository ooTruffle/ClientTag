package com.ootruffle.clienttag.sourclient;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;

/**
 * Signs in to SourClient's service the way SourClient itself does, through the Mojang "server
 * join" proof, so the Minecraft access token only ever goes to Mojang:
 * <ol>
 *     <li>{@code POST /auth/begin} {@code {uuid, name}} -> {@code {challenge}}</li>
 *     <li>Mojang session server join with the challenge as the server ID</li>
 *     <li>{@code POST /auth/complete} {@code {uuid, name, challenge}} -> {@code {token}}</li>
 * </ol>
 * SourClient keeps the token for 12 hours; so do we, less a margin.
 */
public final class SourClientAuth {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final long TOKEN_LIFETIME_MS = 11L * 60 * 60 * 1000;

    /** Performs the Mojang session server join for the given server ID. */
    @FunctionalInterface
    public interface SessionJoiner {
        void join(String serverId) throws Exception;
    }

    /** A bearer token and when we stop using it. */
    public static final class Token {
        public final String bearer;
        public final long expiresAt;

        Token(String bearer, long expiresAt) {
            this.bearer = bearer;
            this.expiresAt = expiresAt;
        }
    }

    private SourClientAuth() {}

    public static Token fetchToken(UUID uuid, String name, SessionJoiner joiner) throws Exception {
        final String id = uuid.toString().replace("-", "").toLowerCase(Locale.ROOT);
        final JsonObject who = new JsonObject();
        who.addProperty("uuid", id);
        who.addProperty("name", name);
        final String challenge = string(post("auth/begin", "/auth/begin", who), "challenge");
        if (challenge == null || challenge.isEmpty()) {
            throw new IOException("SourClient sent no challenge");
        }
        joiner.join(challenge);

        final JsonObject complete = new JsonObject();
        complete.addProperty("uuid", id);
        complete.addProperty("name", name);
        complete.addProperty("challenge", challenge);
        final String bearer = string(post("auth/complete", "/auth/complete", complete), "token");
        if (bearer == null || bearer.isEmpty()) {
            throw new IOException("SourClient did not issue a token");
        }
        return new Token(bearer, System.currentTimeMillis() + TOKEN_LIFETIME_MS);
    }

    /** {@code label} names the endpoint in errors, so the challenge never gets logged. */
    private static JsonObject post(String label, String path, JsonObject body) throws Exception {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(SourClientApi.BASE + path))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", SourClientApi.USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        final HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(label + " returned HTTP " + response.statusCode());
        }
        final String text = response.body();
        final JsonElement json = text == null || text.isEmpty() ? null : new JsonParser().parse(text);
        if (json == null || !json.isJsonObject()) {
            throw new IOException(label + " sent a non-object response");
        }
        return json.getAsJsonObject();
    }

    private static String string(JsonObject object, String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

}
