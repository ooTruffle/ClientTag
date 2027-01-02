package com.ootruffle.clienttag.config;

import com.ootruffle.clienttag.NativeClients;
import com.ootruffle.clienttag.render.ClientIcon;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.polyfrost.compose.render.PolyColor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.polyfrost.oneconfig.api.config.v1.Config;
import org.polyfrost.oneconfig.api.config.v1.ConfigManager;
import org.polyfrost.oneconfig.api.config.v1.Node;
import org.polyfrost.oneconfig.api.config.v1.Property;
import org.polyfrost.oneconfig.api.config.v1.Tree;
import org.polyfrost.oneconfig.api.config.v1.annotations.Color;
import org.polyfrost.oneconfig.api.config.v1.annotations.DraggableList;
import org.polyfrost.oneconfig.api.config.v1.annotations.Switch;
import org.polyfrost.oneconfig.api.config.v1.annotations.TextList;

/**
 * The OneConfig settings page. Only ever loaded through {@link ClientTagSettings} when
 * OneConfig is installed - everything else reads settings through that class.
 * <p>
 * Display options are on the General tab. Each client has its own tab (smaller ones share
 * the Other Clients tab, a section each, which one switch turns off and hides), where it can be
 * hidden, or have its icon drawn in one fixed color instead of the color its client
 * reports for each player.
 * <p>
 * Every {@link ClientIcon} needs {@code <key>Enabled}, {@code <key>CustomColor} and
 * {@code <key>Color} fields here, named after its {@link ClientIcon#configKey()}.
 */
public final class ClientTagConfig extends Config {

    /** The tab the smaller clients share. A client is one of them if its options are on it. */
    private static final String OTHER_CLIENTS = "Other Clients";

    public static final ClientTagConfig INSTANCE = new ClientTagConfig();

    @Switch(title = "Show on Nametags", subcategory = "Display")
    public boolean showOnNametags = true;

    @Switch(title = "Show in Tab List", subcategory = "Display")
    public boolean showInTab = true;

    @DraggableList(title = "Icon Order", description = "Drag clients into the order their icons are drawn in, left to right.", subcategory = "Display")
    public String[] iconOrder = IconOrder.names(IconOrder.resolve(null));

    // Shown instead of the list above while the other clients are off. Dragging it reorders that
    // one, which stays the order that counts, so the other clients keep their places in it.
    @DraggableList(title = "Icon Order", description = "Drag clients into the order their icons are drawn in, left to right.", subcategory = "Display")
    public String[] mainIconOrder = IconOrder.names(IconOrder.withoutOthers(IconOrder.resolve(null)));

    @Switch(title = "Show Other Clients", description = "Turn off to disable every client on the Other Clients tab at once, and remove the tab and those clients from the icon order. Their own settings are kept for when you turn it back on.", subcategory = "Display")
    public boolean showOtherClients = true;

    @Switch(title = "Use ClientTag Server", description = "Share which client you're really on with other ClientTag users, and learn theirs, so only real tags are shown. Anyone can look players up on this server.", subcategory = "ClientTag Server")
    public boolean useServer = true;

    @Switch(title = "Show My ClientTag Icon", description = "Show other ClientTag users a ClientTag icon by your name, next to the icon of the client you're on. It's always shown when you're on none.", subcategory = "ClientTag Server")
    public boolean showOwnTag = true;

    @Switch(title = "Share Spotted Clients", description = "Tell the ClientTag server which clients you've seen other players on, for its statistics of which clients people use.", subcategory = "ClientTag Server")
    public boolean shareSeen = true;

    @Switch(title = "Report Client Problems", description = "Tell the ClientTag server when a client's lookups keep failing, with the error, so it can be fixed. Your name, IDs and file paths are removed from the error first.", subcategory = "ClientTag Server")
    public boolean reportProblems = true;

    @Switch(title = "Check for Updates", description = "Look for a newer ClientTag on GitHub when the game starts, and offer to install it. Off while Mod Update Checker is installed, which handles it instead.", subcategory = "Updates")
    public boolean checkForUpdates = true;

    @Switch(title = "Show Lunar Client", category = "Lunar Client")
    public boolean lunarEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of the color Lunar reports.", category = "Lunar Client")
    public boolean lunarCustomColor = false;
    @Color(title = "Color", category = "Lunar Client", alpha = false)
    public PolyColor lunarColor = new PolyColor(0xFF8FB8FF);

    @Switch(title = "Show Badlion Client", description = "Badlion keeps an account's cosmetics, not its session, so this marks players who use Badlion.", category = "Badlion Client")
    public boolean badlionEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of Badlion blue.", category = "Badlion Client")
    public boolean badlionCustomColor = false;
    @Color(title = "Color", category = "Badlion Client", alpha = false)
    public PolyColor badlionColor = new PolyColor(0xFF2D7FF9);

    @Switch(title = "Show Dawn Client", category = "Dawn Client")
    public boolean dawnEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of their Dawn rank color.", category = "Dawn Client")
    public boolean dawnCustomColor = false;
    @Color(title = "Color", category = "Dawn Client", alpha = false)
    public PolyColor dawnColor = new PolyColor(0xFFFFA94D);

    @Switch(title = "Show Essential", category = "Essential")
    public boolean essentialEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of the color Essential reports.", category = "Essential")
    public boolean essentialCustomColor = false;
    @Color(title = "Color", category = "Essential", alpha = false)
    public PolyColor essentialColor = new PolyColor(0xFF4AE08A);

    @Switch(title = "Show LabyMod", category = "LabyMod")
    public boolean labyModEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of their LabyMod role color.", category = "LabyMod")
    public boolean labyModCustomColor = false;
    @Color(title = "Color", category = "LabyMod", alpha = false)
    public PolyColor labyModColor = new PolyColor(0xFFD8D8D8);

    // Smaller clients share the Other Clients tab, one section each.
    @Switch(title = "Show NoRiskClient", category = "Other Clients", subcategory = "NoRiskClient")
    public boolean noRiskEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of the color NoRisk reports.", category = "Other Clients", subcategory = "NoRiskClient")
    public boolean noRiskCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "NoRiskClient", alpha = false)
    public PolyColor noRiskColor = new PolyColor(0xFFFF5555);

    @Switch(title = "Show Cosmetica", category = "Other Clients", subcategory = "Cosmetica")
    public boolean cosmeticaEnabled = true;
    @Switch(title = "Custom Color", description = "Tint the Cosmetica halo.", category = "Other Clients", subcategory = "Cosmetica")
    public boolean cosmeticaCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Cosmetica", alpha = false)
    public PolyColor cosmeticaColor = new PolyColor(0xFFFFFFFF);

    @Switch(title = "Show Alpine Client", category = "Other Clients", subcategory = "Alpine Client")
    public boolean alpineEnabled = true;
    @Switch(title = "Custom Color", description = "Use another color than teal for the Alpine mountain.", category = "Other Clients", subcategory = "Alpine Client")
    public boolean alpineCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Alpine Client", alpha = false)
    public PolyColor alpineColor = new PolyColor(0xFF4FD1C5);

    @Switch(title = "Show CMClient", category = "Other Clients", subcategory = "CMClient")
    public boolean cmClientEnabled = true;
    @Switch(title = "Custom Color", description = "Use another color than violet for the CMClient cube.", category = "Other Clients", subcategory = "CMClient")
    public boolean cmClientCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "CMClient", alpha = false)
    public PolyColor cmClientColor = new PolyColor(0xFFC77DFF);

    @Switch(title = "Show Velo Client", category = "Other Clients", subcategory = "Velo Client")
    public boolean veloEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of blue, and gold for Velo Plus users.", category = "Other Clients", subcategory = "Velo Client")
    public boolean veloCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Velo Client", alpha = false)
    public PolyColor veloColor = new PolyColor(0xFF4DA6FF);

    @Switch(title = "Show Solar Client", description = "Marks players who are on Solar Client right now, in the color of their Solar rank.", category = "Other Clients", subcategory = "Solar Client")
    public boolean solarEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for every Solar sun instead of the player's rank color.", category = "Other Clients", subcategory = "Solar Client")
    public boolean solarCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Solar Client", alpha = false)
    public PolyColor solarColor = new PolyColor(0xFFFFC21A);

    @Switch(title = "Show Solar Tweaks", description = "Solar Tweaks runs inside Lunar and reports itself here, so this marks players running it right now. Needs the ClientTag server.", category = "Other Clients", subcategory = "Solar Tweaks")
    public boolean solarTweaksEnabled = true;
    @Switch(title = "Custom Color", description = "Use another color than Solar Tweaks red for the roof-and-sun icon.", category = "Other Clients", subcategory = "Solar Tweaks")
    public boolean solarTweaksCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Solar Tweaks", alpha = false)
    public PolyColor solarTweaksColor = new PolyColor(0xFFE74C3C);

    @Switch(title = "Show Gala Client", description = "Gala Client is a rebranded PolyPlus with its own servers; this marks players online on Gala.", category = "Other Clients", subcategory = "Gala Client")
    public boolean galaEnabled = true;
    @Switch(title = "Custom Color", description = "Use another color than purple for the Gala G.", category = "Other Clients", subcategory = "Gala Client")
    public boolean galaCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Gala Client", alpha = false)
    public PolyColor galaColor = new PolyColor(0xFF9E5BFF);

    @Switch(title = "Show Limyrx", description = "Limyrx publishes who is online on it, so this marks players running Limyrx right now. Its cat badge is drawn in Limyrx blue.", category = "Other Clients", subcategory = "Limyrx")
    public boolean limyrxEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of Limyrx blue.", category = "Other Clients", subcategory = "Limyrx")
    public boolean limyrxCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Limyrx", alpha = false)
    public PolyColor limyrxColor = new PolyColor(0xFF0091FF);

    @Switch(title = "Show Luka Client", description = "Luka Online says which players are on luka right now - the players luka marks with its purple logo.", category = "Other Clients", subcategory = "Luka Client")
    public boolean lukaEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of luka purple.", category = "Other Clients", subcategory = "Luka Client")
    public boolean lukaCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "Luka Client", alpha = false)
    public PolyColor lukaColor = new PolyColor(0xFF9655F5);

    @Switch(title = "Show AxolotlClient", description = "AxolotlClient says which players are connected to it right now - the players it draws its badge for.", category = "Other Clients", subcategory = "AxolotlClient")
    public boolean axolotlEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of axolotl pink.", category = "Other Clients", subcategory = "AxolotlClient")
    public boolean axolotlCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "AxolotlClient", alpha = false)
    public PolyColor axolotlColor = new PolyColor(0xFFE8467C);

    @Switch(title = "Show SourClient", description = "SourClient says which players are SourClient users - the players it draws its badge for - and the icon takes each player's badge color.", category = "Other Clients", subcategory = "SourClient")
    public boolean sourClientEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of each player's SourClient badge color.", category = "Other Clients", subcategory = "SourClient")
    public boolean sourClientCustomColor = false;
    @Color(title = "Color", category = "Other Clients", subcategory = "SourClient", alpha = false)
    public PolyColor sourClientColor = new PolyColor(0xFF31D11F);
    @Switch(title = "Sign In to SourClient", description = "Signs in to SourClient with your Minecraft account (like SourClient does, through Mojang) to read your SourClient friends list. Friends who are in-game on SourClient right now keep the icon and friends who aren't lose it. Other players can't be checked this way.", category = "Other Clients", subcategory = "SourClient")
    public boolean sourClientSignIn = false;

    @Switch(title = "Show ClientTag", description = "For ClientTag users who chose to show it, or aren't on any other client. Needs the ClientTag server.", category = "ClientTag")
    public boolean clientTagEnabled = true;
    @Switch(title = "Custom Color", description = "Use one color for everyone instead of the color the ClientTag server gives each player.", category = "ClientTag")
    public boolean clientTagCustomColor = false;
    @Color(title = "Color", category = "ClientTag", alpha = false)
    public PolyColor clientTagColor = new PolyColor(0xFFFFFFFF);

    @Switch(title = "Show OneClient", description = "Unavailable while the PolyPlus mod is installed - it draws the OneClient badge itself.", category = "OneClient")
    public boolean polyPlusEnabled = true;
    @Switch(title = "Custom Color", description = "Tint the OneClient badge.", category = "OneClient")
    public boolean polyPlusCustomColor = false;
    @Color(title = "Color", category = "OneClient", alpha = false)
    public PolyColor polyPlusColor = new PolyColor(0xFFFFFFFF);

    @Switch(title = "Show Flag Icon", description = "Show a warning triangle by players you flagged with /clienttag flag <player> <reason>.", category = "Flagged Players")
    public boolean flaggedEnabled = true;
    @Switch(title = "Custom Color", description = "Use another color than gold for the warning triangle.", category = "Flagged Players")
    public boolean flaggedCustomColor = false;
    @Color(title = "Color", category = "Flagged Players", alpha = false)
    public PolyColor flaggedColor = new PolyColor(0xFFFFAA00);
    @Switch(title = "Chat Alerts", description = "Say in chat, with your reason, when a player you flagged shows up - again if they come back after a minute away.", category = "Flagged Players")
    public boolean flagAlerts = true;
    @TextList(title = "Flagged Players", description = "One player per row: their name, a space, then your reason. Changes apply once you close the settings.", category = "Flagged Players",
            placeholder = "Name reason", regex = "\\w{1,16}( .*)?", reorderable = false, addText = "Flag a player")
    public String[] flagList = new String[0];

    private ClientTagConfig() {
        super("clienttag.json", "/assets/clienttag/oneconfig_icon.svg", "ClientTag", Category.VISUALS);
        // The mod used to be called LunerTag: carry its settings over until ours are first saved.
        final Path folder = ConfigManager.active().getFolder();
        if (!Files.exists(folder.resolve("clienttag.json")) && Files.exists(folder.resolve("lunertag.json"))) {
            loadFrom(folder.resolve("lunertag.json"));
        }
        hideIf("showOwnTag", () -> !useServer);
        hideIf("shareSeen", () -> !useServer);
        hideIf("reportProblems", () -> !useServer);
        hideIf("sourClientSignIn", () -> !sourClientEnabled);
        hideIf("iconOrder", () -> !showOtherClients);
        hideIf("mainIconOrder", () -> showOtherClients);
        addCallback("mainIconOrder", () -> {
            if (!showOtherClients) {
                getProperty("iconOrder").setAs(IconOrder.names(
                        IconOrder.reorderMain(IconOrder.resolve(iconOrder), IconOrder.resolve(mainIconOrder))));
            }
        });
        addCallback("showOtherClients", () -> {
            applyShowOtherClients(tree);
            SettingsPage.rebuild(tree);
        });
        for (ClientIcon icon : ClientIcon.values()) {
            final String key = icon.configKey();
            hideIf(key + "Color", () -> !Options.of(icon).customColor(this));
            // A client we're running on draws its own indicators, so its options here don't apply.
            if (icon.notRunningLabel() != null) {
                for (String option : new String[] {key + "Enabled", key + "CustomColor", key + "Color"}) {
                    addDependency(option, icon.notRunningLabel(),
                            () -> NativeClients.isRunning(icon) ? Property.Display.DISABLED : Property.Display.SHOWN);
                }
            }
        }
    }

    /** Also runs after a profile switch, which rebuilds the tree. */
    @Override
    protected void onInitialized(Tree tree) {
        applyShowOtherClients(tree);
    }

    /**
     * Leaves the Other Clients tab out of the settings page while those clients are off, and
     * brings the shorter icon order list up to date. OneConfig drops a tab only if all its options
     * are marked hidden: with {@link #hideIf} it would stay, empty.
     */
    private void applyShowOtherClients(Tree tree) {
        for (Node option : tree.map.values()) {
            if (OTHER_CLIENTS.equals(option.<Object>getMetadata("category"))) {
                option.addMetadata("hidden", !showOtherClients);
            }
        }
        getProperty(tree, "mainIconOrder").setAsSilently(
                IconOrder.names(IconOrder.withoutOthers(IconOrder.resolve(iconOrder))));
    }

    /**
     * Puts every client in the saved icon order exactly once: clients added since it was saved
     * go at the end, and names that no longer match a client are dropped. Call after loading.
     */
    void normalizeIconOrder() {
        final String[] names = IconOrder.names(IconOrder.resolve(iconOrder));
        if (!Arrays.equals(names, iconOrder)) {
            getProperty("iconOrder").setAs(names);
            save();
        }
    }

    /** Replaces the flagged players list, as LocalFlags keeps it. */
    public void setFlagList(String[] rows) {
        getProperty("flagList").setAs(rows);
    }

    /** Every client, less the other clients if those are off, in the order the user wants their icons drawn. */
    public List<ClientIcon> iconOrder() {
        return IconOrder.of(iconOrder, showOtherClients);
    }

    /** Whether the user wants this client's icon shown. */
    public boolean isEnabled(ClientIcon icon) {
        final Options options = Options.of(icon);
        return options.enabled(this) && (showOtherClients || !options.other);
    }

    /** Turns this client's own switch off, and saves that. */
    void turnOff(ClientIcon icon) {
        getProperty(icon.configKey() + "Enabled").setAs(false);
        save();
    }

    /** The RGB color to draw the icon in, given the color its client reported for the player. */
    public int color(ClientIcon icon, int reportedColor) {
        final Options options = Options.of(icon);
        final PolyColor color = options.customColor(this) ? options.color(this) : null;
        // getArgb() follows chroma, so a chroma color animates.
        return color != null ? color.getArgb() & 0xFFFFFF : reportedColor;
    }

    /** Turns the saved icon order into clients, cached until it changes. Kept out of the config class so OneConfig never sees it. */
    private static final class IconOrder {
        // Render thread only.
        private static String[] source;
        private static List<ClientIcon> order;
        private static List<ClientIcon> mainOrder;

        static List<ClientIcon> of(String[] names, boolean withOthers) {
            // OneConfig may edit the array in place, so compare against a copy rather than by reference.
            if (order == null || !Arrays.equals(names, source)) {
                source = names == null ? null : names.clone();
                order = resolve(names);
                mainOrder = withoutOthers(order);
            }
            return withOthers ? order : mainOrder;
        }

        /** The icons that aren't on the Other Clients tab, in the same order. */
        static List<ClientIcon> withoutOthers(List<ClientIcon> icons) {
            final List<ClientIcon> main = new ArrayList<>(icons);
            main.removeIf(icon -> Options.of(icon).other);
            return Collections.unmodifiableList(main);
        }

        /** {@code icons} with the main clients in the order {@code main} has them, and the other clients left where they are. */
        static List<ClientIcon> reorderMain(List<ClientIcon> icons, List<ClientIcon> main) {
            final Iterator<ClientIcon> next = withoutOthers(main).iterator();
            final List<ClientIcon> reordered = new ArrayList<>(icons);
            reordered.replaceAll(icon -> Options.of(icon).other ? icon : next.next());
            return reordered;
        }

        /** The clients named, in order, followed by any left out in their default order. */
        static List<ClientIcon> resolve(String[] names) {
            final Set<ClientIcon> icons = new LinkedHashSet<>();
            if (names != null) {
                for (String name : names) {
                    final ClientIcon icon = ClientIcon.byDisplayName(name);
                    if (icon != null) {
                        icons.add(icon);
                    }
                }
            }
            icons.addAll(Arrays.asList(ClientIcon.values()));
            return Collections.unmodifiableList(new ArrayList<>(icons));
        }

        static String[] names(List<ClientIcon> icons) {
            final String[] names = new String[icons.size()];
            for (int i = 0; i < names.length; i++) {
                names[i] = icons.get(i).displayName();
            }
            return names;
        }
    }

    /**
     * Makes an open settings page pick up tabs that came or went. OneConfig works the tabs out once
     * per visit and has no API to redo that, but does when its registry gets a config from another
     * source - so ours is handed over as another source's and straight back. If a OneConfig update
     * breaks this, the tabs are only right the next time the page is opened.
     */
    private static final class SettingsPage {
        private static final Logger LOGGER = LogManager.getLogger("ClientTag");

        static void rebuild(Tree tree) {
            try {
                final String api = "org.polyfrost.oneconfig.internal.ui.api.";
                final Class<?> registry = Class.forName(api + "ConfigRegistry");
                final Class<?> source = Class.forName(api + "ConfigSource");
                final Method register = registry.getMethod("registerTree", Tree.class, source);
                final Object instance = registry.getField("INSTANCE").get(null);
                final Object own = source.getField("OC").get(null);
                try {
                    register.invoke(instance, tree, source.getField("Compat").get(null));
                } finally {
                    register.invoke(instance, tree, own);
                }
            } catch (ReflectiveOperationException | LinkageError e) {
                LOGGER.warn("Couldn't refresh the settings page; its tabs update when it's reopened", e);
            }
        }
    }

    /**
     * A client's three option fields, found by {@link ClientIcon#configKey()}. Kept out of the
     * config class itself so OneConfig never sees it.
     */
    private static final class Options {
        private static final Map<ClientIcon, Options> ALL = new EnumMap<>(ClientIcon.class);

        static {
            for (ClientIcon icon : ClientIcon.values()) {
                ALL.put(icon, new Options(icon.configKey()));
            }
        }

        private final Field enabled;
        private final Field customColor;
        private final Field color;
        /** Whether they're on the Other Clients tab. */
        private final boolean other;

        private Options(String key) {
            try {
                enabled = ClientTagConfig.class.getField(key + "Enabled");
                customColor = ClientTagConfig.class.getField(key + "CustomColor");
                color = ClientTagConfig.class.getField(key + "Color");
                other = OTHER_CLIENTS.equals(enabled.getAnnotation(Switch.class).category());
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException("ClientTagConfig is missing an option for \"" + key + "\"", e);
            }
        }

        static Options of(ClientIcon icon) {
            return ALL.get(icon);
        }

        boolean enabled(ClientTagConfig config) {
            return get(enabled, config, Boolean.class);
        }

        boolean customColor(ClientTagConfig config) {
            return get(customColor, config, Boolean.class);
        }

        PolyColor color(ClientTagConfig config) {
            return get(color, config, PolyColor.class);
        }

        private static <T> T get(Field field, ClientTagConfig config, Class<T> type) {
            try {
                return type.cast(field.get(config));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

}
