package com.ootruffle.clienttag.solar;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Solar Client's player lookup: {@code POST /api/v1/players/cosmetics} takes
 * {@code {"uuids":[...]}} (at most 200 UUIDs, without dashes) and answers
 * {@code {"players":{"<uuid>":{online, rank, team, plus, skin, equipped, fit}}}}, leaving out
 * players it doesn't know. Solar Client asks it whenever its websocket is down. The websocket
 * needs a session from Solar's launcher; this lookup needs no login, and nothing but the UUIDs
 * is sent. Only whether a player is online and their badge color are read from the answer.
 * <p>
 * {@code GET /api/v1/ranks} lists the ranks and their colors, also without a login.
 * <p>
 * Layout taken from Solar Client 0.86.68 for 1.8.9.
 */
public final class SolarApi {

    private static final String BASE = System.getProperty("clienttag.solarApi", "https://api.solarclient.net");
    /** The most UUIDs Solar Client itself puts in one lookup. */
    public static final int MAX_PER_REQUEST = 200;
    /** "clienttag/1.0.0" - honest about which client is asking. */
    private static final String USER_AGENT = "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private SolarApi() {}

    /** A player who is on Solar Client right now. */
    public static final class Player {
        /** Their rank's id, or null for none. */
        public final String rank;
        /** The color (RGB) a Solar+ member picked for their badge, or null if they aren't one. */
        public final Integer plusColor;

        Player(String rank, Integer plusColor) {
            this.rank = rank;
            this.plusColor = plusColor;
        }
    }

    /** Which of these players (at most {@link #MAX_PER_REQUEST}) are on Solar Client right now. */
    public static Map<UUID, Player> onlinePlayers(Collection<UUID> uuids) throws IOException {
        final JsonArray ids = new JsonArray();
        for (UUID uuid : uuids) {
            // add(JsonPrimitive), not add(String): 1.8.9 ships Gson 2.2.4.
            ids.add(new JsonPrimitive(uuid.toString().replace("-", "")));
        }
        final JsonObject body = new JsonObject();
        body.add("uuids", ids);
        final JsonElement players = send(request("/api/v1/players/cosmetics")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()).get("players");
        if (players == null || !players.isJsonObject()) {
            throw new IOException("Solar sent no player list");
        }
        final Map<UUID, Player> online = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : players.getAsJsonObject().entrySet()) {
            final UUID uuid = parseUuid(entry.getKey());
            if (uuid == null || !entry.getValue().isJsonObject()) {
                continue;
            }
            final JsonObject player = entry.getValue().getAsJsonObject();
            if (!"true".equals(string(player, "online"))) {
                continue;
            }
            // "team" is the older staff role, used when there's no rank.
            final String rank = string(player, "rank");
            final JsonElement plus = player.get("plus");
            online.put(uuid, new Player(rank != null ? rank : string(player, "team"),
                    plus != null && plus.isJsonObject() ? parseColor(string(plus.getAsJsonObject(), "color")) : null));
        }
        return online;
    }

    /** Every rank's color (RGB), by rank id. */
    public static Map<String, Integer> rankColors() throws IOException {
        final JsonElement ranks = send(request("/api/v1/ranks").GET().build()).get("ranks");
        if (ranks == null || !ranks.isJsonArray()) {
            throw new IOException("Solar sent no rank list");
        }
        final Map<String, Integer> colors = new HashMap<>();
        for (JsonElement element : ranks.getAsJsonArray()) {
            if (element.isJsonObject()) {
                final String id = string(element.getAsJsonObject(), "id");
                final Integer color = parseColor(string(element.getAsJsonObject(), "color"));
                if (id != null && color != null) {
                    colors.put(id, color);
                }
            }
        }
        return colors;
    }

    private static HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(BASE + path))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT);
    }

    private static JsonObject send(HttpRequest request) throws IOException {
        final HttpResponse<String> response;
        try {
            response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("Solar returned HTTP " + response.statusCode());
        }
        final JsonElement json = new JsonParser().parse(response.body());
        if (!json.isJsonObject()) {
            throw new IOException("Solar sent something other than a JSON object");
        }
        return json.getAsJsonObject();
    }

    /** The field as text, or null if it's missing, null or not a plain value. */
    private static String string(JsonObject object, String field) {
        final JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    /** "#RRGGBB" as RGB, or null if it isn't one. */
    private static Integer parseColor(String color) {
        return color != null && color.matches("#[0-9A-Fa-f]{6}") ? Integer.valueOf(color.substring(1), 16) : null;
    }

    /** Solar sends UUIDs without dashes; accepts them with dashes too. */
    private static UUID parseUuid(String text) {
        final String hex = text.replace("-", "");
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
