package com.ootruffle.clienttag;

import com.ootruffle.clienttag.oneconfig.OneConfigSocket;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.UUID;

/**
 * Finds Gala Client users. Gala is PolyPlus rebranded, with its own backend at galaclient.com
 * speaking PolyPlus's protocol, so its users are found the way PolyPlus users are (see
 * {@link PolyPlusPresence}): players around us are subscribed on Gala's websocket, which says
 * who is online on Gala right now. Gala draws its purple badge for exactly those players.
 * <p>
 * Only runs without Gala installed - with it, {@link OneConfigCompat} asks Gala directly and
 * Gala draws its own badge.
 */
public final class GalaTagManager {

    /** Gala's purple, the color of its own badge. Our own "G" is drawn rather than Gala's art. */
    private static final int COLOR = 0x9E5BFF;

    private static final PolyPlusPresence PRESENCE = new PolyPlusPresence(
            OneConfigSocket.Endpoint.GALA, ClientIcon.GALA, Warmup.Service.GALA, "ClientTag-Gala");

    private GalaTagManager() {}

    /** Whether Gala has said if this player is on it (see {@link WhoCommand}). */
    public static boolean hasAnswered(UUID uuid) {
        return PRESENCE.hasAnswered(uuid);
    }

    /** Whether Gala's backend reports the player online right now (only tracked without Gala installed). */
    static boolean isOnline(UUID uuid) {
        return PRESENCE.isOnline(uuid);
    }

    /** The player's Gala indicator color (RGB), or null if they're not on Gala Client (or aren't known yet). */
    public static Integer getGalaColor(UUID uuid) {
        // With Gala installed it draws its own badge. ClientTag logs its users into Gala too, so
        // theirs is only shown if they said they're really on it.
        return uuid != null && !OneConfigCompat.isGalaInstalled() && PRESENCE.isOnline(uuid)
                && !ClientTagUsers.hides(uuid, ClientIcon.GALA) ? COLOR : null;
    }

    public static void onClientTick() {
        PRESENCE.onClientTick();
    }

}
