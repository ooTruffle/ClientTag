package com.ootruffle.clienttag.legacy.render;

import com.ootruffle.clienttag.config.ClientTagSettings;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.List;
import net.minecraft.client.network.NetworkPlayerInfo;

/**
 * Adds the client icons in front of players' names in the tab list as {@link IconGlyphs}
 * characters, the same way nametags get them. Being text, they're counted in vanilla's
 * column-width calculation and drawn wherever the name is.
 */
public final class TabIconRenderer {

    private TabIconRenderer() {}

    /** {@code name} with the player's icons in front, or {@code name} itself. */
    public static String withIcons(NetworkPlayerInfo info, String name) {
        if (name == null || !ClientTagSettings.showInTab()) {
            return name;
        }
        final List<ClientIcon.Tinted> icons = ClientIcon.iconsFor(info.getGameProfile().getId());
        return icons.isEmpty() ? name : IconGlyphs.of(icons) + name;
    }

}
