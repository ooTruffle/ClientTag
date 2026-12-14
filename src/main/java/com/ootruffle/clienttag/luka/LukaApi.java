package com.ootruffle.clienttag.luka;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Luka Online's player lookup: {@code GET https://api.luka.wtf/v1/users?uuids=<uuid>,<uuid>,...}
 * (dashed UUIDs, at most {@link #MAX_PER_REQUEST}) answers {@code {"users":{"<uuid>":{name, rank, cape}}}}
 * with the players among them who are online on luka - its service only counts players it has
 * heard from in the last couple of minutes. That is the lookup luka itself draws its purple mark
 * by players' names from (its {@code LukaNet.lookup}). It needs no sign-in, and nothing but the
 * UUIDs is sent; of the answer, only which UUIDs are in it is read.
 */
public final class LukaApi {

    private static final String BASE = System.getProperty("clienttag.lukaApi", "https://api.luka.wtf");
    /** The most UUIDs luka itself puts in one lookup. */
    public static final int MAX_PER_REQUEST = 40;
    /** "clienttag/1.0.0" - honest about which client is asking. */
    private static final String USER_AGENT = "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private LukaApi() {}

    /** Which of these players (at most {@link #MAX_PER_REQUEST}) are online on luka right now. */
    public static Set<UUID> lukaUsers(Collection<UUID> uuids) throws IOException {
        final StringBuilder ids = new StringBuilder();
        for (UUID uuid : uuids) {
            if (ids.length() > 0) {
                ids.append(',');
            }
            ids.append(uuid);
        }
        final HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + "/v1/users?uuids="
                        + URLEncoder.encode(ids.toString(), StandardCharsets.UTF_8)))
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
        if (response.statusCode() / 100 != 2) {
            throw new IOException("luka returned HTTP " + response.statusCode());
        }
        final String body = response.body();
        final JsonElement json = body == null || body.isEmpty() ? null : new JsonParser().parse(body);
        final JsonElement users = json != null && json.isJsonObject() ? json.getAsJsonObject().get("users") : null;
        if (users == null || !users.isJsonObject()) {
            throw new IOException("luka sent no player list");
        }
        final Set<UUID> online = new HashSet<>();
        for (Map.Entry<String, JsonElement> entry : users.getAsJsonObject().entrySet()) {
            final UUID uuid = parseUuid(entry.getKey());
            if (uuid != null && entry.getValue() instanceof JsonObject) {
                online.add(uuid);
            }
        }
        return online;
    }

    /** luka keys its answer by dashed UUIDs; accepts them without dashes too, and ignores anything else. */
    private static UUID parseUuid(String key) {
        final String hex = key.trim().replace("-", "");
        if (hex.length() != 32) {
            return null;
        }
        try {
            return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
        } catch (NumberFormatException e) {
            return null;
        }
    }

}
