package com.ootruffle.clienttag.limyrx;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Limyrx's presence backend: {@code GET https://api.limyrx.online/api/presence} answers with every
 * player online on Limyrx right now, as {@code [{ uuid, name, act, account }]}. That list is exactly
 * what Limyrx itself badges players from (its {@code LimyrxPresence.isLimyrx}), so it means
 * "running Limyrx now" rather than "has a Limyrx account".
 * <p>
 * Every entry carries both the in-game UUID and the Mojang account UUID, and Limyrx keys its own
 * lookup by either, so both go into the set: on a server where the two differ (offline mode, or a
 * server that hands out its own UUIDs) a player still matches by account.
 * <p>
 * The request needs an {@code X-Auth-Token} header. The token below is the {@code capeToken} from
 * {@code limyrx-tokens.properties} in every Limyrx jar, sent by its client on each backend call:
 * everyone who has the jar has it, so it is not a secret, and it only tells the backend "a client is
 * asking". Replace it with {@code -Dclienttag.limyrxToken=<token>} if Limyrx ever rotates it.
 * <p>
 * Only the UUIDs are read. The entries' {@code act} and {@code name} fields are ignored: they carry
 * the server address and status a Limyrx user is on, which is neither needed nor ours to show.
 */
public final class LimyrxApi {

    private static final String URL = "https://api.limyrx.online/api/presence";
    /** The X-Auth-Token every Limyrx client sends; see the class docs. */
    private static final String DEFAULT_TOKEN = "783928911a9fcdb60cf8009f02e8b0c7";
    private static final String TOKEN = System.getProperty("clienttag.limyrxToken", DEFAULT_TOKEN);
    /** "clienttag/1.0.0" - honest about which client is asking. */
    private static final String USER_AGENT = "clienttag/" + FabricLoader.getInstance().getModContainer("clienttag")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private LimyrxApi() {}

    /** Limyrx no longer takes our token (it was rotated or withdrawn), so asking again is pointless. */
    public static final class TokenRejectedException extends IOException {
        TokenRejectedException(int status) {
            super("Limyrx rejected the shared client token (HTTP " + status + ")");
        }
    }

    /** Every player online on Limyrx right now, by in-game UUID and by account UUID. */
    public static Set<UUID> onlinePlayers() throws IOException {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(URL))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("X-Auth-Token", TOKEN)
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
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new TokenRejectedException(response.statusCode());
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("Limyrx returned HTTP " + response.statusCode());
        }
        final String body = response.body();
        if (body == null || body.isEmpty()) {
            throw new IOException("Limyrx sent no player list");
        }
        final JsonElement json = new JsonParser().parse(body);
        if (!json.isJsonArray()) {
            throw new IOException("Limyrx sent no player list");
        }
        final Set<UUID> online = new HashSet<>();
        for (JsonElement element : json.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            final JsonObject entry = element.getAsJsonObject();
            addUuid(online, entry.get("uuid"));
            addUuid(online, entry.get("account"));
        }
        return online;
    }

    private static void addUuid(Set<UUID> online, JsonElement element) {
        final UUID uuid = parseUuid(element);
        if (uuid != null) {
            online.add(uuid);
        }
    }

    /** Limyrx sends UUIDs with dashes; accepts them without too, and ignores anything else. */
    private static UUID parseUuid(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        final String hex = element.getAsString().trim().replace("-", "");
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
