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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * SourClient's player lookup: {@code POST https://api.sourclient.com/players/query} with
 * {@code {"uuids":["<dashless uuid>", ...]}} answers, keyed by dashless UUID, whether each player
 * is a SourClient user ({@code "sour":true}) and the standing and name color SourClient picks
 * their badge from. That is the lookup SourClient itself draws its nametag badge from. It needs
 * no sign-in, and nothing but the UUIDs is sent; of the answer, only {@code sour}, the standing
 * flags and {@code nameColor} are read (not the cosmetics).
 */
public final class SourClientApi {

    static final String BASE = System.getProperty("clienttag.sourclientApi", "https://api.sourclient.com");
    /** SourClient itself asks about at most 200 players at once; we stay well under that. */
    public static final int MAX_PER_REQUEST = 100;
    /** "clienttag/1.0.0" - honest about which client is asking. */
    static final String USER_AGENT = "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    /** The color SourClient gives a player who has no badge color of their own. */
    public static final int DEFAULT_COLOR = 0x31D11F;

    /** Badge color marker for SourClient's animated "prismatic" mark, which cycles through every hue. */
    public static final int PRISMATIC = -1;

    // SourClient's reserved standing colors, and its default green.
    private static final int DEVELOPER = 0xB0303C;
    private static final int STAFF = 0xE5484D;
    private static final int BETA = 0x2AA9A0;
    private static final int GREEN = 0x31D11F;
    /** What SourClient falls back to for a gold user whose color it can't read. */
    private static final int GOLD_FALLBACK = 0xE7C46B;

    /** The gold "ladder" of name colors, by id. Prismatic has no fixed color. */
    private static final Map<String, Integer> LADDER = new HashMap<>();
    static {
        LADDER.put("classic", 0xD1A74B);
        LADDER.put("amber", 0xD19532);
        LADDER.put("ember", 0xD16100);
        LADDER.put("rose", 0xE870E0);
        LADDER.put("sky", 0x68C8F8);
        LADDER.put("violet", 0xA769D1);
        LADDER.put("platinum", 0xC0C0D1);
    }

    private SourClientApi() {}

    /**
     * The badge color (RGB, or {@link #PRISMATIC}) of each of these players (at most
     * {@link #MAX_PER_REQUEST}) that SourClient says is a SourClient user; others are left out.
     */
    public static Map<UUID, Integer> sourUsers(Collection<UUID> uuids) throws IOException {
        final StringBuilder body = new StringBuilder("{\"uuids\":[");
        boolean first = true;
        for (UUID uuid : uuids) {
            if (!first) {
                body.append(',');
            }
            first = false;
            body.append('"').append(uuid.toString().replace("-", "")).append('"');
        }
        body.append("]}");
        final HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + "/players/query"))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        final HttpResponse<String> response;
        try {
            response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("SourClient returned HTTP " + response.statusCode());
        }
        final String text = response.body();
        final JsonElement json = text == null || text.isEmpty() ? null : new JsonParser().parse(text);
        if (json == null || !json.isJsonObject()) {
            throw new IOException("SourClient sent no player list");
        }
        final Map<UUID, Integer> users = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
            final UUID uuid = parseUuid(entry.getKey());
            if (uuid != null && entry.getValue() instanceof JsonObject) {
                final Integer color = badgeColor((JsonObject) entry.getValue());
                if (color != null) {
                    users.put(uuid, color);
                }
            }
        }
        return users;
    }

    /**
     * The color SourClient draws a player's badge in, or null if they aren't a SourClient user.
     * Like SourClient: a developer, staff or beta tester who hasn't picked a mark gets their
     * standing's color; gold users (and staff, who have every rung) get their name color; anyone
     * else SourClient's green.
     */
    static Integer badgeColor(JsonObject player) {
        if (!flag(player, "sour")) {
            return null;
        }
        final int standing = flag(player, "developer") ? 3 : flag(player, "staff") ? 2 : flag(player, "betaTester") ? 1 : 0;
        final boolean gold = flag(player, "gold");
        final boolean explicit = flag(player, "explicit");
        String id = null;
        Integer hex = null;
        final JsonElement nameColor = player.get("nameColor");
        if (nameColor instanceof JsonObject) {
            id = string((JsonObject) nameColor, "id");
            hex = parseHex(string((JsonObject) nameColor, "hex"));
        }
        id = id == null ? null : id.toLowerCase(Locale.ROOT);

        if (standing > 0 && !explicit) {
            return standingColor(standing);
        }
        if (id != null) {
            final int reserved = "maroon".equals(id) ? 3 : "crimson".equals(id) ? 2 : "teal".equals(id) ? 1 : 0;
            if (reserved > 0 && reserved <= standing) {
                return standingColor(reserved);
            }
            if ("green".equals(id)) {
                return GREEN;
            }
            if (gold || standing >= 2) {
                if ("prismatic".equals(id)) {
                    return PRISMATIC;
                }
                final Integer rung = LADDER.get(id);
                if (rung != null) {
                    return rung;
                }
            }
        }
        if (standing > 0) {
            return standingColor(standing);
        }
        if (gold) {
            return hex != null ? hex : GOLD_FALLBACK;
        }
        return GREEN;
    }

    private static int standingColor(int standing) {
        return standing >= 3 ? DEVELOPER : standing == 2 ? STAFF : BETA;
    }

    private static boolean flag(JsonObject object, String key) {
        final JsonElement value = object.get(key);
        try {
            return value != null && value.isJsonPrimitive() && value.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String string(JsonObject object, String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static Integer parseHex(String hex) {
        if (hex == null) {
            return null;
        }
        final String digits = hex.trim().startsWith("#") ? hex.trim().substring(1) : hex.trim();
        if (digits.length() != 6) {
            return null;
        }
        try {
            return Integer.parseInt(digits, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The signed-in account's token was refused, so it should sign in again. */
    public static final class Unauthorized extends IOException {
        Unauthorized() {
            super("SourClient refused the sign-in token");
        }
    }

    /** What the signed-in account's SourClient friends list says about each friend. */
    public static final class Friends {
        /** Every friend on the list. */
        public final Set<UUID> all;
        /** The friends SourClient reports as in-game, that is running SourClient right now. */
        public final Set<UUID> inGame;

        Friends(Set<UUID> all, Set<UUID> inGame) {
            this.all = all;
            this.inGame = inGame;
        }
    }

    /**
     * The signed-in account's friends list, {@code GET /friends}: each friend's UUID and
     * {@code presence.state} ({@code in-game}, {@code online} or {@code offline}), as SourClient
     * shows them in its friends list. Only reads; it doesn't report any presence of our own.
     */
    public static Friends friends(String bearer) throws IOException {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + "/friends"))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearer)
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
        if (response.statusCode() == 401) {
            throw new Unauthorized();
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("SourClient friends returned HTTP " + response.statusCode());
        }
        final String text = response.body();
        final JsonElement json = text == null || text.isEmpty() ? null : new JsonParser().parse(text);
        // The same shape as the friends stream's snapshot, {"friends":[...]}; a bare list is accepted too.
        final JsonElement list = json != null && json.isJsonObject() ? json.getAsJsonObject().get("friends") : json;
        if (list == null || !list.isJsonArray()) {
            throw new IOException("SourClient sent no friends list");
        }
        final Set<UUID> all = new HashSet<>();
        final Set<UUID> inGame = new HashSet<>();
        for (JsonElement element : list.getAsJsonArray()) {
            if (!(element instanceof JsonObject)) {
                continue;
            }
            final JsonObject friend = (JsonObject) element;
            final String id = string(friend, "uuid");
            final UUID uuid = id == null ? null : parseUuid(id);
            if (uuid == null) {
                continue;
            }
            all.add(uuid);
            final JsonElement presence = friend.get("presence");
            final String state = presence instanceof JsonObject ? string((JsonObject) presence, "state") : null;
            if ("in-game".equals(state)) {
                inGame.add(uuid);
            }
        }
        return new Friends(all, inGame);
    }

    /** SourClient keys its answer by dashless UUIDs; accepts dashed ones too, and ignores anything else. */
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
