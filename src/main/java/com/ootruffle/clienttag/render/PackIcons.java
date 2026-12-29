package com.ootruffle.clienttag.render;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ootruffle.clienttag.platform.Platform;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import org.apache.logging.log4j.LogManager;

/**
 * What resource packs say about the icons they replace. A pack overrides an icon by shipping its
 * {@link ClientIcon#texture()}, which is tinted like ours unless the pack puts a {@code .mcmeta}
 * file next to it saying {@code {"clienttag": {"tint": false}}}, for full-color art.
 */
public final class PackIcons {

    private static boolean started;
    private static volatile Set<ClientIcon> untinted = Collections.emptySet();

    private PackIcons() {}

    /** Reads the packs on the first tick, when they're loaded, and from then on whenever they're reloaded. */
    public static void onClientTick() {
        if (!started) {
            started = true;
            Platform.get().onResourceReload(PackIcons::reload);
            reload();
        }
    }

    /** Whether the icon's texture is to be drawn in its own colors, rather than the ones clients report. */
    static boolean isUntinted(ClientIcon icon) {
        return untinted.contains(icon);
    }

    private static void reload() {
        final Set<ClientIcon> found = EnumSet.noneOf(ClientIcon.class);
        for (ClientIcon icon : ClientIcon.values()) {
            try {
                final String meta = Platform.get().textureMeta(icon.texture());
                if (meta != null && !tint(meta)) {
                    found.add(icon);
                }
            } catch (Exception e) {
                LogManager.getLogger("ClientTag").warn("Couldn't read {}.mcmeta from a resource pack: {}", icon.texture(), e.toString());
            }
        }
        untinted = found;
    }

    /** The {@code clienttag.tint} setting in a texture's metadata; true if it's not there. */
    @SuppressWarnings("deprecation") // 1.8.9's Gson has no JsonParser.parseString.
    static boolean tint(String meta) {
        final JsonObject section = new JsonParser().parse(meta).getAsJsonObject().getAsJsonObject("clienttag");
        final JsonElement tint = section == null ? null : section.get("tint");
        return tint == null || tint.getAsBoolean();
    }

}
