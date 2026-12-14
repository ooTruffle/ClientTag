package com.ootruffle.clienttag.axolotl;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * AxolotlClient's player lookup: {@code GET https://api.axolotlclient.com/v1/user/<uuid>} answers
 * 404 for players who never used AxolotlClient's online features, and otherwise
 * {@code {"uuid", "username", "status": {"type": "online" | "offline", ...}, ...}}. The status is
 * "online" exactly while that player's AxolotlClient is connected to Axolotl's servers - the same
 * lookup AxolotlClient itself draws its badge by players' names from ({@code UserRequest.getOnline}).
 * It needs no sign-in, and nothing but the UUID is sent; of the answer, only the status type is read.
 */
public final class AxolotlApi {

    private static final String BASE = System.getProperty("clienttag.axolotlApi", "https://api.axolotlclient.com/v1");
    /** "clienttag/1.0.0" - honest about which client is asking. */
    private static final String USER_AGENT = "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    /** What Axolotl knows about a player. */
    public enum Presence {
        /** Never used AxolotlClient's online features. */
        UNKNOWN,
        /** Has used AxolotlClient, but isn't connected right now. */
        OFFLINE,
        /** Connected to Axolotl's servers right now. */
        ONLINE
    }

    private AxolotlApi() {}

    public static Presence lookup(UUID uuid) throws IOException {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + "/user/" + uuid))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        final HttpResponse<String> response;
        try {
            response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (response.statusCode() == 404) {
            return Presence.UNKNOWN;
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("AxolotlClient returned HTTP " + response.statusCode());
        }
        final String body = response.body();
        final JsonElement json = body == null || body.isEmpty() ? null : new JsonParser().parse(body);
        final JsonElement status = json != null && json.isJsonObject() ? json.getAsJsonObject().get("status") : null;
        if (!(status instanceof JsonObject)) {
            throw new IOException("AxolotlClient sent no status");
        }
        final JsonElement type = ((JsonObject) status).get("type");
        return type != null && type.isJsonPrimitive() && "online".equals(type.getAsString()) ? Presence.ONLINE : Presence.OFFLINE;
    }

}
