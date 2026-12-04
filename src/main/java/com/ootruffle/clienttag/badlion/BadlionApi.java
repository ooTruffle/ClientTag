package com.ootruffle.clienttag.badlion;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.ootruffle.clienttag.presence.PresenceApi;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Badlion's cosmetic lookup, {@code cosmetics.CosmeticsService/HasCosmeticBulk}: one call asks
 * about every player at once, which is the only affordable way to do it (a call per player is
 * not, and the guide says so). Like the native client, it speaks gRPC over HTTP/2 and wraps the
 * actual JSON in protobuf field 1:
 *
 * <pre>
 * request:  gRPC frame { protobuf 1: string({"uuids":["…"]}) }
 * response: gRPC frame { protobuf 1: string({"d":[{"d":[{"i":1438,"t":"CAPE","o":{}}]}]}) }
 * </pre>
 *
 * {@code d} lines up with the UUIDs in the request, and an entry's own {@code d} array holds the
 * cosmetics the player has equipped. Other paths on that host (including {@code CheckCosmeticsBulk})
 * aren't routed by its load balancer, so only this one is used.
 */
public final class BadlionApi {

    private static final Logger LOGGER = LogManager.getLogger("ClientTag");

    public static final String HOST = "https://launchermessenger.badlion.net";
    public static final String METHOD = "/cosmetics.CosmeticsService/HasCosmeticBulk";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private BadlionApi() {}

    /**
     * The players, out of {@code players}, who have a Badlion nametag icon equipped - the one thing
     * Badlion itself draws next to a name, and so the closest thing to "this player is on Badlion"
     * that its API can say. Blocking; call from a worker thread. Refreshes the JWT once if Badlion
     * rejects it.
     */
    public static Set<UUID> playersWithNametagIcons(UUID self, String name, List<UUID> players) throws Exception {
        return nametagIcons(outfits(self, name, players), players);
    }

    /**
     * The full outfit response for {@code players}, aligned by index: {@code d[i]} belongs to
     * {@code players.get(i)}. Shared with Clientmetics so both mods use one JWT and one request.
     * Blocking; call from a worker thread.
     */
    public static JsonObject outfits(UUID self, String name, List<UUID> players) throws Exception {
        String jwt = BadlionAuth.cached();
        if (jwt == null) {
            jwt = BadlionAuth.jwt(self, name);
        }
        try {
            return request(jwt, players);
        } catch (TokenRejected e) {
            LOGGER.info("Badlion rejected the token ({}), fetching a new one", e.getMessage());
            BadlionAuth.invalidate();
            return request(BadlionAuth.jwt(self, name), players);
        }
    }

    private static JsonObject request(String jwt, List<UUID> players) throws Exception {
        final JsonArray uuids = new JsonArray();
        for (UUID uuid : players) {
            uuids.add(new JsonPrimitive(uuid.toString()));
        }
        final JsonObject body = new JsonObject();
        body.add("uuids", uuids);
        final byte[] json = body.toString().getBytes(StandardCharsets.UTF_8);

        final ByteArrayOutputStream message = new ByteArrayOutputStream();
        message.write(0x0A);
        writeVarint(message, json.length);
        message.write(json);
        final byte[] payload = message.toByteArray();

        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0);
        frame.write(payload.length >>> 24 & 0xFF);
        frame.write(payload.length >>> 16 & 0xFF);
        frame.write(payload.length >>> 8 & 0xFF);
        frame.write(payload.length & 0xFF);
        frame.write(payload);

        final HttpRequest request = HttpRequest.newBuilder(URI.create(HOST + METHOD))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + jwt)
                .header("Content-Type", "application/grpc")
                .header("te", "trailers")
                .header("User-Agent", PresenceApi.USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofByteArray(frame.toByteArray()))
                .build();
        final HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new TokenRejected("HTTP " + response.statusCode());
        }
        if (response.statusCode() != 200) {
            throw new IOException("Badlion lookup returned HTTP " + response.statusCode());
        }
        // The JDK client doesn't expose trailers, so this is only ever set if it arrives as a header.
        final String grpcStatus = response.headers().firstValue("grpc-status").orElse("0");
        if ("16".equals(grpcStatus) || "7".equals(grpcStatus)) {
            throw new TokenRejected("grpc-status " + grpcStatus);
        }
        if (!"0".equals(grpcStatus)) {
            throw new IOException("Badlion lookup returned grpc-status " + grpcStatus);
        }
        return parseFrame(response.body());
    }

    /** Pulls the JSON out of the gRPC frame. */
    private static JsonObject parseFrame(byte[] body) throws IOException {
        if (body.length < 7 || body[0] != 0) {
            throw new IOException("Badlion lookup: not a gRPC frame (" + body.length + " bytes)");
        }
        final int frameLength = (body[1] & 0xFF) << 24 | (body[2] & 0xFF) << 16 | (body[3] & 0xFF) << 8 | body[4] & 0xFF;
        if (frameLength <= 0 || 5 + frameLength > body.length) {
            throw new IOException("Badlion lookup: bad frame length " + frameLength);
        }
        int index = 5;
        if ((body[index] & 0xFF) != 0x0A) {
            throw new IOException("Badlion lookup: unexpected field " + (body[index] & 0xFF));
        }
        index++;
        int length = 0;
        int shift = 0;
        while (index < body.length) {
            final int b = body[index++] & 0xFF;
            length |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
            if (shift > 28) {
                throw new IOException("Badlion lookup: bad protobuf length");
            }
        }
        if (length < 0 || index + length > body.length) {
            throw new IOException("Badlion lookup: truncated JSON");
        }

        final JsonElement parsed = new JsonParser().parse(new String(body, index, length, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) {
            throw new IOException("Badlion lookup: response isn't an object");
        }
        return parsed.getAsJsonObject();
    }

    /**
     * Keeps the players whose outfit includes a nametag icon: {@code BLC_NAMETAG_ICON} or
     * {@code INSIDER_NAMETAG_ICON}. Any other cosmetic says much less - most Badlion users have a
     * cape, equipped long ago - while an icon is the one Badlion draws beside a name, so this is
     * what the icon in ClientTag stands for too.
     */
    private static Set<UUID> nametagIcons(JsonObject parsed, List<UUID> players) {
        final JsonElement results = parsed.get("d");
        if (results == null || !results.isJsonArray()) {
            return new HashSet<>();
        }
        // Aligned by index, not by UUID: that's how Badlion answers.
        final JsonArray entries = results.getAsJsonArray();
        final Set<UUID> found = new HashSet<>();
        for (int i = 0; i < players.size() && i < entries.size(); i++) {
            final JsonElement entry = entries.get(i);
            if (!entry.isJsonObject()) {
                continue;
            }
            final JsonElement equipped = entry.getAsJsonObject().get("d");
            if (equipped == null || !equipped.isJsonArray()) {
                continue;
            }
            for (JsonElement cosmetic : equipped.getAsJsonArray()) {
                if (!cosmetic.isJsonObject()) {
                    continue;
                }
                final JsonElement type = cosmetic.getAsJsonObject().get("t");
                if (type != null && type.isJsonPrimitive() && type.getAsString().endsWith("NAMETAG_ICON")) {
                    found.add(players.get(i));
                    break;
                }
            }
        }
        return found;
    }

    private static void writeVarint(ByteArrayOutputStream out, int value) {
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            out.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        out.write(remaining);
    }

    /** The gateway won't accept the JWT (HTTP 401/403, or gRPC UNAUTHENTICATED/PERMISSION_DENIED). */
    private static final class TokenRejected extends IOException {
        TokenRejected(String message) {
            super(message);
        }
    }

}
