package com.ootruffle.clienttag;

import com.ootruffle.clienttag.oneconfig.OneConfigSocket;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.UUID;

/**
 * Finds PolyPlus users when PolyPlus itself isn't installed, through PolyPlus's own websocket
 * (see {@link PolyPlusPresence}).
 * <p>
 * Only runs without PolyPlus - with it installed, {@link OneConfigCompat} asks PolyPlus
 * directly and PolyPlus draws its own badge.
 */
public final class OneConfigTagManager {

    private static final PolyPlusPresence PRESENCE = new PolyPlusPresence(
            OneConfigSocket.Endpoint.POLYPLUS, ClientIcon.POLYPLUS, Warmup.Service.POLYPLUS, "ClientTag-PolyPlus");

    private OneConfigTagManager() {}

    /** Whether the client has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return PRESENCE.hasAnswered(uuid);
    }

    /** Whether PolyPlus reports the player online right now (only tracked without PolyPlus installed). */
    static boolean isOnline(UUID uuid) {
        return PRESENCE.isOnline(uuid);
    }

    public static void onClientTick() {
        PRESENCE.onClientTick();
    }

}
