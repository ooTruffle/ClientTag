package com.ootruffle.clienttag.render;

import com.ootruffle.clienttag.AlpineTagManager;
import com.ootruffle.clienttag.AxolotlTagManager;
import com.ootruffle.clienttag.BadlionTagManager;
import com.ootruffle.clienttag.CMClientTagManager;
import com.ootruffle.clienttag.ClientTagUsers;
import com.ootruffle.clienttag.CosmeticaTagManager;
import com.ootruffle.clienttag.DawnTagManager;
import com.ootruffle.clienttag.DebugTags;
import com.ootruffle.clienttag.EssentialTagManager;
import com.ootruffle.clienttag.GalaTagManager;
import com.ootruffle.clienttag.LabyModTagManager;
import com.ootruffle.clienttag.LimyrxTagManager;
import com.ootruffle.clienttag.LocalFlags;
import com.ootruffle.clienttag.LukaTagManager;
import com.ootruffle.clienttag.LunarTagManager;
import com.ootruffle.clienttag.NativeClients;
import com.ootruffle.clienttag.NoRiskTagManager;
import com.ootruffle.clienttag.OneConfigCompat;
import com.ootruffle.clienttag.OneConfigTagManager;
import com.ootruffle.clienttag.SolarTagManager;
import com.ootruffle.clienttag.SourClientTagManager;
import com.ootruffle.clienttag.VeloTagManager;
import com.ootruffle.clienttag.config.ClientTagSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Every client ClientTag knows about, in their default left-to-right drawing order (users can
 * rearrange them, see {@link ClientTagSettings#iconOrder()}) - the one place a client
 * is wired up. Adding one takes its tag manager, an entry here, its three config fields in
 * {@link com.ootruffle.clienttag.config.ClientTagConfig} (named after {@link Spec#config}), and its
 * glyph in assets/clienttag/font/icons.json (plus {@link IconArt#main} if it's drawn in code).
 * <p>
 * Lunar, Dawn, Essential, NoRisk, LabyMod, Badlion, Alpine, CMClient, Velo, Solar, Solar Tweaks, Gala, Luka, AxolotlClient and SourClient icons are generated in code rather than shipped as
 * assets, so none of those clients' artwork is used: Lunar gets a crescent moon, Dawn a rising sun,
 * Essential a sparkle, NoRisk a lightning bolt, LabyMod a wolf head, Badlion a paw print, Alpine a mountain, CMClient a cube, Velo a chevron, Solar a full sun, Solar Tweaks a sun under its roof, Gala a "G", Luka a ringed "L", AxolotlClient an axolotl head, SourClient a lemon slice,
 * and ClientTag itself a name tag.
 * The last entry, {@link #FLAGGED}, isn't a client at all but the warning triangle for players
 * the user flagged locally, so it can be ordered, hidden and recolored like the rest.
 * PolyPlus gets its own badge (used with Polyfrost's permission), Cosmetica its halo (at its
 * lead dev's request) and Limyrx its cat badge - the sprite its client draws by players' names -
 * but the first two only when PolyPlus isn't installed to draw them.
 * <p>
 * 1.8.9 loads each icon's {@link #texture} into a dynamic texture (or paints it if that's missing); modern versions draw them as
 * glyphs of the {@code clienttag:icons} bitmap font, whose textures {@link IconArt} paints at build time.
 */
public enum ClientIcon {

    POLYPLUS(new Spec("polyplus", "OneClient", '\uE000')
            .color(OneConfigCompat::getBadgeColor)
            .art(IconArt.image("/assets/clienttag/textures/polyplus_badge.png")).texture("polyplus_badge")
            .tick(OneConfigTagManager::onClientTick)
            .answered(OneConfigTagManager::hasAnswered)
            .config("polyPlus", "PolyPlus mod not installed")
            .runningWhen(OneConfigCompat::isInstalled)),
    LUNAR(new Spec("lunar", "Lunar Client", '\uE001')
            .color(LunarTagManager::getLunarColor)
            .art(IconArt::crescent)
            .tick(LunarTagManager::onClientTick)
            .answered(LunarTagManager::hasAnswered)
            .config("lunar", "Not running on Lunar Client")
            // Lunar loads mods through its own Ichor loader without registering a mod ID, but its
            // launcher (genesis) is on the classpath of every version it runs. These names survive its obfuscation.
            .runningWhen(() -> NativeClients.anyClass("com/moonsworth/lunar/genesis/Genesis.class",
                    "com/moonsworth/lunar/ichor/api/IchorAPI.class"))),
    // Badlion's own launcher runs the game, so ClientTag never runs on it (like CMClient below).
    BADLION(new Spec("badlion", "Badlion Client", '\uE00C')
            .color(BadlionTagManager::getBadlionColor)
            .preview(0x2D7FF9)
            .art(IconArt::paw)
            .tick(BadlionTagManager::onClientTick)
            .answered(BadlionTagManager::hasAnswered)
            .config("badlion", null)),
    DAWN(new Spec("dawn", "Dawn Client", '\uE002')
            .color(DawnTagManager::getDawnColor)
            .art(IconArt::sunrise)
            .tick(DawnTagManager::onClientTick)
            .answered(DawnTagManager::hasAnswered)
            .config("dawn", "Not running on Dawn Client")
            // Dawn is the former Feather Client and still ships Feather's entrypoint, which is the fallback.
            .runningWhen(() -> NativeClients.isDawnClient()
                    || NativeClients.anyClass("net/digitalingot/feather/FeatherMod.class"))),
    ESSENTIAL(new Spec("essential", "Essential", '\uE003')
            .color(EssentialTagManager::getEssentialColor)
            .preview(0x47A3FF)
            .art(IconArt::sparkle)
            .tick(EssentialTagManager::onClientTick)
            .answered(EssentialTagManager::hasAnswered)
            .config("essential", "Essential not installed")
            // Essential's loader stub registers as a mod, while the real mod is downloaded and loaded later.
            .runningWhen(() -> NativeClients.anyMod("essential", "essential-container")
                    || NativeClients.anyClass("gg/essential/Essential.class"))),
    NORISK(new Spec("norisk", "NoRiskClient", '\uE004')
            .color(NoRiskTagManager::getNoRiskColor)
            .preview(0xFF5A5A)
            .art(IconArt::bolt)
            .tick(NoRiskTagManager::onClientTick)
            .answered(NoRiskTagManager::hasAnswered)
            .config("noRisk", "Not running on NoRiskClient")
            .runningWhen(() -> NativeClients.anyMod("nrcclient")
                    || NativeClients.anyClass("gg/norisk/client/bootstrap/ClientBootstrap.class"))),
    LABYMOD(new Spec("labymod", "LabyMod", '\uE005')
            .color(LabyModTagManager::getLabyModColor)
            .preview(0xD8D8D8)
            .art(IconArt::wolf)
            .tick(LabyModTagManager::onClientTick)
            .answered(LabyModTagManager::hasAnswered)
            .config("labyMod", "Not running on LabyMod")
            .runningWhen(() -> NativeClients.anyMod("labymod") || NativeClients.anyClass("net/labymod/api/Laby.class"))),
    COSMETICA(new Spec("cosmetica", "Cosmetica", '\uE007')
            .color(CosmeticaTagManager::getCosmeticaColor)
            .art(IconArt.image("/assets/clienttag/textures/cosmetica_halo.png")).texture("cosmetica_halo")
            .tick(CosmeticaTagManager::onClientTick)
            .answered(CosmeticaTagManager::hasAnswered)
            .config("cosmetica", "Cosmetica not installed")
            .runningWhen(() -> NativeClients.anyMod("cosmetica"))),
    ALPINE(new Spec("alpine", "Alpine Client", '\uE009')
            .color(AlpineTagManager::getAlpineColor)
            .preview(0x4FD1C5)
            .art(IconArt::mountain)
            .tick(AlpineTagManager::onClientTick)
            .answered(AlpineTagManager::hasAnswered)
            .config("alpine", "Not running on Alpine Client")
            .runningWhen(NativeClients::isAlpineClient)),
    // CMClient is its own 1.8.9 jar that can't load Fabric mods, so ClientTag never runs on it.
    CMCLIENT(new Spec("cmclient", "CMClient", '\uE00A')
            .color(CMClientTagManager::getCMClientColor)
            .preview(0xC77DFF)
            .art(IconArt::cube)
            .tick(CMClientTagManager::onClientTick)
            .answered(CMClientTagManager::hasAnswered)
            .config("cmClient", null)),
    VELO(new Spec("velo", "Velo Client", '\uE00B')
            .color(VeloTagManager::getVeloColor)
            .preview(0x4DA6FF)
            .art(IconArt::chevron)
            .tick(VeloTagManager::onClientTick)
            .answered(VeloTagManager::hasAnswered)
            .config("velo", "Not running on Velo Client")
            .runningWhen(() -> NativeClients.anyMod("velo-client"))),
    // Solar Client is a OneClient fork; its bundled mod keeps the project's earlier id, "rclient".
    SOLAR(new Spec("solar", "Solar Client", '\uE00D')
            .color(SolarTagManager::getSolarColor)
            .preview(0xFFC21A)
            .art(IconArt::sun)
            .tick(SolarTagManager::onClientTick)
            .answered(SolarTagManager::hasAnswered)
            .config("solar", "Not running on Solar Client")
            .runningWhen(() -> NativeClients.anyMod("rclient"))),
    // Solar Tweaks runs inside Lunar, so it isn't one of the native clients ClientTag can be on.
    SOLARTWEAKS(new Spec("solartweaks", "Solar Tweaks", '\uE012')
            .color(ClientTagUsers::getSolarTweaksColor)
            .preview(0xE74C3C)
            .art(IconArt.image("/assets/clienttag/textures/solartweaks.png"))
            .answered(uuid -> !ClientTagSettings.useServer() || ClientTagUsers.hasAnswered(uuid))
            .config("solarTweaks", null)),
    // Gala Client is PolyPlus rebranded, still under the "polyplus" mod id (see OneConfigCompat).
    GALA(new Spec("gala", "Gala Client", '\uE00E')
            .color(GalaTagManager::getGalaColor)
            .preview(0x9E5BFF)
            .art(IconArt::letterG)
            .tick(GalaTagManager::onClientTick)
            .answered(GalaTagManager::hasAnswered)
            .config("gala", "Not running on Gala Client")
            .runningWhen(OneConfigCompat::isGalaInstalled)),
    // Limyrx is a Fabric client (mod id "limyrx") whose own badge is the cat sprite we ship.
    LIMYRX(new Spec("limyrx", "Limyrx", '\uE00F')
            .color(LimyrxTagManager::getLimyrxColor)
            .preview(0x0091FF)
            .art(IconArt.image("/assets/clienttag/textures/limyrx_badge.png")).texture("limyrx_badge")
            .tick(LimyrxTagManager::onClientTick)
            .answered(LimyrxTagManager::hasAnswered)
            .config("limyrx", "Not running on Limyrx")
            .runningWhen(() -> NativeClients.anyMod("limyrx"))),
    // luka is a Fabric client: mod id "luka" on 1.21, "cbui" (its earlier name) on its 1.8.9 and 1.7.10 Ornithe builds.
    LUKA(new Spec("luka", "Luka Client", '\uE010')
            .color(LukaTagManager::getLukaColor)
            .preview(0x9655F5)
            .art(IconArt::ringedL)
            .tick(LukaTagManager::onClientTick)
            .answered(LukaTagManager::hasAnswered)
            .config("luka", "Not running on Luka Client")
            .runningWhen(() -> NativeClients.anyMod("luka", "cbui"))),
    // AxolotlClient is a Fabric/Ornithe mod: mod id "axolotlclient" on every version it ships for.
    AXOLOTL(new Spec("axolotl", "AxolotlClient", '\uE011')
            .color(AxolotlTagManager::getAxolotlColor)
            .preview(0xE8467C)
            .art(IconArt::axolotl)
            .tick(AxolotlTagManager::onClientTick)
            .answered(AxolotlTagManager::hasAnswered)
            .config("axolotl", "Not running on AxolotlClient")
            .runningWhen(() -> NativeClients.anyMod("axolotlclient"))),
    // SourClient is a Forge 1.8.9 client, so ClientTag never runs on it (like Badlion above).
    SOURCLIENT(new Spec("sourclient", "SourClient", '\uE013')
            .color(SourClientTagManager::getSourClientColor)
            .preview(0x31D11F)
            .art(IconArt::lemonSlice)
            .tick(SourClientTagManager::onClientTick)
            .answered(SourClientTagManager::hasAnswered)
            .config("sourClient", null)),
    // ClientTag is never "running natively" from its own point of view, and ClientTagUsers is
    // ticked by ClientTag itself, since it also tells the other managers who to hide.
    CLIENTTAG(new Spec("clienttag", "ClientTag", '\uE006')
            .color(ClientTagUsers::getClientTagColor)
            .answered(uuid -> !ClientTagSettings.useServer() || ClientTagUsers.hasAnswered(uuid))
            .art(IconArt::nametag)
            .config("clientTag", null)),
    // Not a client: a warning triangle for players the user flagged themselves (see LocalFlags).
    FLAGGED(new Spec("flagged", "Flagged", '\uE008')
            .color(LocalFlags::getFlagColor)
            .art(IconArt::warning)
            .config("flagged", null));

    public static final int TEXTURE_SIZE = 32;

    /** An icon to draw for one player, tinted with its client's color for them. */
    public static final class Tinted {
        private final ClientIcon icon;
        private final int color;

        Tinted(ClientIcon icon, int color) {
            this.icon = icon;
            this.color = color;
        }

        public ClientIcon icon() {
            return icon;
        }

        /** RGB. */
        public int color() {
            return color;
        }
    }

    /** How a client is wired up; see the entries above. */
    private static final class Spec {
        private final String id;
        private final String displayName;
        private final char glyph;
        private Function<UUID, Integer> colorLookup;
        private int previewColor = 0xFFFFFF;
        private Consumer<int[]> painter;
        private String texture;
        private Runnable ticker;
        private Predicate<UUID> answered = uuid -> true;
        private BooleanSupplier running;
        private String configKey;
        private String notRunningLabel;

        Spec(String id, String displayName, char glyph) {
            this.id = id;
            this.displayName = displayName;
            this.glyph = glyph;
            this.texture = "font/" + id;
        }

        /** The player's indicator color (RGB), or null if they're not on the client. */
        Spec color(Function<UUID, Integer> colorLookup) {
            this.colorLookup = colorLookup;
            return this;
        }

        /** The color (RGB) to show the icon in for a {@link DebugTags} player its client knows nothing about; white by default. */
        Spec preview(int previewColor) {
            this.previewColor = previewColor;
            return this;
        }

        /** Whether the client has said if a player is on it yet; by default it always knows. */
        Spec answered(Predicate<UUID> answered) {
            this.answered = answered;
            return this;
        }

        /** Paints the white (or full-color) icon; see {@link ClientIcon#paint}. */
        Spec art(Consumer<int[]> painter) {
            this.painter = painter;
            return this;
        }

        /** The name of the icon's texture, if it's not {@code font/<id>}; see {@link ClientIcon#texture}. */
        Spec texture(String texture) {
            this.texture = texture;
            return this;
        }

        /** Run every client tick, unless the game is running on this client. */
        Spec tick(Runnable ticker) {
            this.ticker = ticker;
            return this;
        }

        /**
         * The prefix of its {@code <key>Enabled}, {@code <key>CustomColor} and {@code <key>Color}
         * config fields, and what the config says while the game runs on it (null if it never can).
         */
        Spec config(String configKey, String notRunningLabel) {
            this.configKey = configKey;
            this.notRunningLabel = notRunningLabel;
            return this;
        }

        /** Whether this game is itself running on (or has installed) the client; see {@link NativeClients}. */
        Spec runningWhen(BooleanSupplier running) {
            this.running = running;
            return this;
        }
    }

    static {
        final Set<String> ids = new HashSet<>();
        final Set<String> names = new HashSet<>();
        final Set<Character> glyphs = new HashSet<>();
        for (ClientIcon icon : values()) {
            if (!ids.add(icon.id) || !names.add(icon.displayName) || !glyphs.add(icon.glyph)) {
                throw new IllegalStateException("Duplicate client id, name or glyph: " + icon);
            }
        }
    }

    private final String id;
    private final String displayName;
    private final char glyph;
    private final Function<UUID, Integer> colorLookup;
    private final int previewColor;
    private final Consumer<int[]> painter;
    private final String texture;
    private final Runnable ticker;
    private final Predicate<UUID> answered;
    private final BooleanSupplier running;
    private final String configKey;
    private final String notRunningLabel;

    ClientIcon(Spec spec) {
        this.id = spec.id;
        this.displayName = spec.displayName;
        this.glyph = spec.glyph;
        this.colorLookup = spec.colorLookup;
        this.previewColor = spec.previewColor;
        this.painter = spec.painter;
        this.texture = "textures/" + spec.texture + ".png";
        this.ticker = spec.ticker;
        this.answered = spec.answered;
        this.running = spec.running;
        this.configKey = spec.configKey;
        this.notRunningLabel = spec.notRunningLabel;
    }

    /** Every enabled icon the player should get, in the user's drawing order; empty if they're on none of the clients. */
    public static List<Tinted> iconsFor(UUID uuid) {
        final List<Tinted> icons = new ArrayList<>(values().length);
        if (uuid == null) {
            return icons;
        }
        final boolean debug = DebugTags.isShown(uuid);
        for (ClientIcon icon : ClientTagSettings.iconOrder()) {
            // A debug player gets every client, even ones that are off; the flag stays real.
            if (debug && icon != FLAGGED) {
                final Integer color = icon.reportedColor(uuid);
                icons.add(new Tinted(icon, icon.drawnColor(color != null ? color : icon.previewColor)));
                continue;
            }
            if (!ClientTagSettings.isEnabled(icon)) {
                continue;
            }
            final Integer color = icon.reportedColor(uuid);
            if (color != null) {
                icons.add(new Tinted(icon, icon.drawnColor(color)));
            }
        }
        return icons;
    }

    /** The RGB color to draw the icon in: the user's custom color, white if a resource pack turned tinting off, or the reported one. */
    private int drawnColor(int reportedColor) {
        return ClientTagSettings.color(this, PackIcons.isUntinted(this) ? 0xFFFFFF : reportedColor);
    }

    /**
     * The player's indicator color (RGB) as their client reported it, or null if they're not
     * known to be on it. Ignores the settings - see {@link #iconsFor} for what's drawn.
     */
    public Integer reportedColor(UUID uuid) {
        return colorLookup.apply(uuid);
    }

    /** Whether this client has said if the player is on it, since we joined this server (see {@link com.ootruffle.clienttag.WhoCommand}). */
    public boolean hasAnswered(UUID uuid) {
        return answered.test(uuid);
    }

    /** The icon with this {@link #displayName()}, or null. */
    public static ClientIcon byDisplayName(String displayName) {
        for (ClientIcon icon : values()) {
            if (icon.displayName.equals(displayName)) {
                return icon;
            }
        }
        return null;
    }

    /** The icon with this {@link #id()}, or null. */
    public static ClientIcon byId(String id) {
        for (ClientIcon icon : values()) {
            if (icon.id.equals(id)) {
                return icon;
            }
        }
        return null;
    }

    /** Short lowercase name, e.g. "lunar". Sent to the ClientTag server, so it must never change. */
    public String id() {
        return id;
    }

    /** The client's name as players know it, e.g. "Lunar Client". Shown in, and saved by, the icon order setting. */
    public String displayName() {
        return displayName;
    }

    /**
     * The icon's character in the {@code clienttag:icons} font (see assets/clienttag/font/icons.json).
     * Fixed per client, independent of drawing order.
     */
    public char glyph() {
        return glyph;
    }

    /**
     * Where resource packs can replace the icon, in the {@code clienttag} namespace: the texture
     * icons.json uses for its glyph. The same path works on every version.
     */
    public String texture() {
        return texture;
    }

    /** Paints the white (or, for PolyPlus and Cosmetica, full-color) icon into TEXTURE_SIZE x TEXTURE_SIZE ARGB pixels. */
    public void paint(int[] pixels) {
        painter.accept(pixels);
    }

    /** Runs the client's tag manager for one client tick, if it has one. */
    public void tick() {
        if (ticker != null) {
            ticker.run();
        }
    }

    /** Looks for the client in this game, uncached; use {@link NativeClients#isRunning} instead. */
    public boolean detectRunning() {
        return running != null && running.getAsBoolean();
    }

    /** The prefix of the client's config fields, e.g. "noRisk". */
    public String configKey() {
        return configKey;
    }

    /** What the config shows while the game runs on this client, e.g. "Not running on LabyMod"; null if it never can. */
    public String notRunningLabel() {
        return notRunningLabel;
    }

}
