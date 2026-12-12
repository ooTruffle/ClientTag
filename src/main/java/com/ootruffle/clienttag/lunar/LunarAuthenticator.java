package com.ootruffle.clienttag.lunar;

import com.ootruffle.clienttag.platform.SessionJoins;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Gets a Lunar-issued JWT from Lunar's launcher websocket authenticator.
 * <p>
 * The exchange mirrors Minecraft's own login encryption handshake: Lunar sends an RSA
 * public key and a nonce, we prove account ownership through the Mojang session server
 * {@code join} call (hash of a random shared secret + that public key), then send back
 * the secret and nonce RSA-encrypted. Lunar replies with {@code auth_success}: a JWT
 * string and/or the same JWT as AES-128-GCM ({@code iv[12] | ciphertext | tag[16]}).
 * <p>
 * The session join is the slow, rate-limited part, so a token is kept for as long as its own
 * {@code exp} allows: reconnecting the socket reuses it instead of joining Mojang again. A token
 * Lunar refuses is dropped and the next attempt signs in fresh.
 */
public final class LunarAuthenticator {

    private static final String AUTH_URL = "wss://authenticator.lunarclientprod.com/launcher-v3";
    /** The initiator Lunar's own launcher uses; its game client sends its own. */
    private static final String INITIATOR = "LAUNCHER_WEBSOCKET";
    private static final long TIMEOUT_MS = 15_000;
    /** Stop using a token this long before its own expiry, rather than at the moment it's refused. */
    private static final long REFRESH_MARGIN_MS = 60_000;
    /** Used when the JWT carries no {@code exp} we can read. */
    private static final long UNKNOWN_LIFETIME_MS = 30 * 60_000L;

    /** Tokens issued this launch, by initiator; guard with the class lock. */
    private static final Map<String, Cached> TOKENS = new HashMap<>();

    private static final class Cached {
        final String jwt;
        final long expiresAt;

        Cached(String jwt, long expiresAt) {
            this.jwt = jwt;
            this.expiresAt = expiresAt;
        }
    }

    /** Performs the Mojang session server join for the given server ID hash. */
    @FunctionalInterface
    public interface SessionJoiner {
        void join(String serverId) throws Exception;
    }

    private LunarAuthenticator() {}

    public static String fetchToken(UUID uuid, String name, SessionJoiner joiner) throws Exception {
        return fetchToken(uuid, name, joiner, INITIATOR);
    }

    /**
     * The same exchange, for whichever of Lunar's services wants the token: the {@code initiator}
     * says which one (e.g. {@code LAUNCHER_BADLION_AUTHENTICATE} for a token to trade with Badlion,
     * see {@link com.ootruffle.clienttag.badlion.BadlionAuth}).
     */
    public static synchronized String fetchToken(UUID uuid, String name, SessionJoiner joiner, String initiator) throws Exception {
        final Cached cached = usable(initiator);
        if (cached != null) {
            return cached.jwt;
        }
        // Wait for the join queue before opening the socket: Lunar drops it if the join comes late.
        final String jwt = SessionJoins.turn(() -> authenticate(uuid, name, joiner, initiator));
        TOKENS.put(initiator, new Cached(jwt, expiryOf(jwt)));
        return jwt;
    }

    /** Whether the game socket's token is cached, so a failed connect knows to drop it. */
    public static synchronized boolean hasCachedToken() {
        return usable(INITIATOR) != null;
    }

    /** Drops the game socket's token; the next {@link #fetchToken} joins Mojang again. */
    public static synchronized void invalidate() {
        TOKENS.remove(INITIATOR);
    }

    private static String authenticate(UUID uuid, String name, SessionJoiner joiner, String initiator) throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", LunarSocket.LAUNCHER_USER_AGENT);
        headers.put("Accept", "application/x-protobuf");
        headers.put("X-Initiator", initiator);

        final WsConnection ws = WsConnection.open(AUTH_URL, headers);
        try {
            // Serverbound hello: { 1: { 1: {uuid, name}, 2: initiator } }
            ws.send(new ProtoWriter()
                    .message(1, new ProtoWriter()
                            .message(1, ProtoWriter.uuidAndUsername(uuid, name))
                            .string(2, initiator))
                    .toByteArray());

            // <- { 1: { 1: RSA public key (DER), 2: random_bytes } }
            final ProtoMessage challenge = ProtoMessage.parse(ws.nextMessage(TIMEOUT_MS)).message(1);
            if (challenge == null || challenge.bytes(1) == null || challenge.bytes(2) == null) {
                throw new IOException("authenticator sent no key challenge");
            }
            final byte[] publicKeyDer = challenge.bytes(1);
            final byte[] nonce = challenge.bytes(2);

            final byte[] secret = new byte[16];
            new SecureRandom().nextBytes(secret);
            joiner.join(minecraftDigest(secret, publicKeyDer));

            // -> { 2: { 1: rsa(shared secret), 2: rsa(random_bytes) } }
            final PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(publicKeyDer));
            ws.send(new ProtoWriter()
                    .message(2, new ProtoWriter().bytes(1, rsaEncrypt(key, secret)).bytes(2, rsaEncrypt(key, nonce)))
                    .toByteArray());

            // <- { 2: { 1: jwt, 2: encrypted_jwt } }, then the server closes.
            final byte[] reply = ws.nextMessage(TIMEOUT_MS);
            final ProtoMessage parsed = ProtoMessage.parse(reply);
            final String jwt = findJwt(parsed.message(2), secret);
            if (jwt == null) {
                throw new IOException("authenticator did not issue a token (reply " + parsed.describe()
                        + ", starts " + prefixes(parsed.message(2)) + ", " + closeReason(ws) + ")");
            }
            return jwt;
        } finally {
            ws.close();
        }
    }

    /** A cached token that isn't about to expire, or null (removing it on the way). */
    private static Cached usable(String initiator) {
        final Cached token = TOKENS.get(initiator);
        if (token == null) {
            return null;
        }
        if (System.currentTimeMillis() >= token.expiresAt - REFRESH_MARGIN_MS) {
            TOKENS.remove(initiator);
            return null;
        }
        return token;
    }

    /** The JWT's own {@code exp} in milliseconds, or a conservative default when it has none we can read. */
    private static long expiryOf(String jwt) {
        try {
            final String[] parts = jwt.split("\\.");
            if (parts.length >= 2) {
                String payload = parts[1];
                while (payload.length() % 4 != 0) {
                    payload += "=";
                }
                final JsonElement exp = new JsonParser()
                        .parse(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8))
                        .getAsJsonObject().get("exp");
                if (exp != null && exp.isJsonPrimitive()) {
                    return exp.getAsLong() * 1000L;
                }
            }
        } catch (RuntimeException ignored) {
            // Not a JWT we can read: fall through to the default.
        }
        return System.currentTimeMillis() + UNKNOWN_LIFETIME_MS;
    }

    /** Plaintext {@code jwt}, or AES-128-GCM {@code encrypted_jwt}. */
    private static String findJwt(ProtoMessage issued, byte[] secret) {
        if (issued == null) {
            return null;
        }
        final String plain = asJwt(issued.string(1));
        if (plain != null) {
            return plain;
        }
        final byte[] encrypted = issued.bytes(2);
        if (encrypted == null || encrypted.length <= 28) {
            return null;
        }
        try {
            final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOfRange(encrypted, 0, 12)));
            return asJwt(cipher.doFinal(Arrays.copyOfRange(encrypted, 12, encrypted.length)));
        } catch (Exception e) {
            return null;
        }
    }

    /** The first 4 bytes of each byte field, enough to spot a format and too little to leak a token. */
    private static String prefixes(ProtoMessage issued) {
        if (issued == null) {
            return "none";
        }
        final StringBuilder out = new StringBuilder();
        for (byte[] value : issued.allBytes()) {
            if (out.length() > 0) {
                out.append(", ");
            }
            for (int i = 0; i < Math.min(4, value.length); i++) {
                out.append(String.format("%02x", value[i]));
            }
        }
        return out.toString();
    }

    /** {@code data} as a JWT (three base64url parts, starting with an encoded "{"), or null. */
    private static String asJwt(byte[] data) {
        return data == null ? null : asJwt(new String(data, StandardCharsets.US_ASCII).trim());
    }

    private static String asJwt(String s) {
        return s != null && s.startsWith("eyJ") && s.chars().filter(c -> c == '.').count() == 2
                && s.matches("[A-Za-z0-9_\\-.=]+") ? s : null;
    }

    /** Lunar usually closes right after replying; its close reason says why it refused. */
    private static String closeReason(WsConnection ws) {
        try {
            ws.nextMessage(1_000);
            return "socket still open";
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    /** Minecraft's signed SHA-1 hex digest, as used for session server IDs. */
    static String minecraftDigest(byte[]... parts) throws Exception {
        final MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        for (byte[] part : parts) {
            sha1.update(part);
        }
        return new BigInteger(sha1.digest()).toString(16);
    }

    private static byte[] rsaEncrypt(PublicKey key, byte[] data) throws Exception {
        final Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return cipher.doFinal(data);
    }

}
