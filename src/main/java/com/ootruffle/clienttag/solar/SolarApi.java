package com.ootruffle.clienttag.solar;

import com.google.gson.JsonArray;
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
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Solar Client's public player lookup: its Supabase function takes
 * {@code {"action":"lookup","uuids":[...]}} (at most 200 UUIDs, without dashes) and answers with
 * the cosmetics those players wear plus {@code "solar":[uuid, ...]}, everyone among them with a
 * Solar Client account. That list is what Solar Client itself puts its sun badge on. It needs
 * no login, and nothing but the UUIDs is sent.
 */
public final class SolarApi {

    private static final String URL = "https://ovuqtzkvkpfdubvoejvx.supabase.co/functions/v1/rclient";
    /** The most UUIDs the server reads from one lookup. */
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

    /**
     * Solar's Supabase project has been shut off by Supabase (spend cap or quota hit): it answers
     * 402 with "Service for this project is restricted ...". Only Solar's owner can lift that, so
     * retrying within the same launch is pointless.
     */
    public static final class RestrictedException extends IOException {
        RestrictedException(int status) {
            super("Solar's server is restricted by its host (HTTP " + status + ")");
        }
    }

    static boolean isRestricted(int status, String body) {
        return status == 402 || (status / 100 != 2 && body != null
                && body.contains("Service for this project is restricted"));
    }

    /** Which of these players (at most {@link #MAX_PER_REQUEST}) use Solar Client. */
    public static Set<UUID> solarUsers(Collection<UUID> uuids) throws IOException {
        final JsonArray ids = new JsonArray();
        for (UUID uuid : uuids) {
            ids.add(uuid.toString().replace("-", ""));
        }
        final JsonObject body = new JsonObject();
        body.addProperty("action", "lookup");
        body.add("uuids", ids);
        final HttpRequest request = HttpRequest.newBuilder(URI.create(URL))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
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
        if (isRestricted(response.statusCode(), response.body())) {
            throw new RestrictedException(response.statusCode());
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("Solar returned HTTP " + response.statusCode());
        }
        final JsonElement json = new JsonParser().parse(response.body());
        final JsonElement solar = json.isJsonObject() ? json.getAsJsonObject().get("solar") : null;
        if (solar == null || !solar.isJsonArray()) {
            throw new IOException("Solar sent no player list");
        }
        final Set<UUID> users = new HashSet<>();
        for (JsonElement element : solar.getAsJsonArray()) {
            final UUID uuid = parseUuid(element);
            if (uuid != null) {
                users.add(uuid);
            }
        }
        return users;
    }

    /** Solar sends UUIDs without dashes; accepts them with dashes too. */
    private static UUID parseUuid(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        final String hex = element.getAsString().replace("-", "");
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
