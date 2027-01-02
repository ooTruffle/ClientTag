package com.ootruffle.clienttag.config;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.ootruffle.clienttag.DebugTags;
import com.ootruffle.clienttag.NativeClients;
import com.ootruffle.clienttag.WhoCommand;
import com.ootruffle.clienttag.render.ClientIcon;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import net.fabricmc.loader.api.FabricLoader;
import org.polyfrost.oneconfig.api.commands.v1.CommandManager;
import org.polyfrost.oneconfig.utils.v1.dsl.ScreensKt;

/**
 * The mod's settings, editable through OneConfig when it's installed (also via /clienttag or /ct,
 * which also has {@code who <player>}, {@code debug [player]} and the {@code flag}, {@code unflag} and {@code flags} commands).
 * Without OneConfig every client is shown everywhere in its reported color, and there are no
 * commands (config/clienttag/flags.json can still be edited by hand).
 * <p>
 * A client is always off while the game is running on it (see {@link NativeClients}) - it
 * draws its own indicators then, e.g. the PolyPlus mod draws its own badge.
 * <p>
 * {@link Present} (with {@link FlagCommands}) is the only class touching OneConfig, and is never loaded without it.
 */
public final class ClientTagSettings {

    private static final boolean LOADED = FabricLoader.getInstance().isModLoaded("oneconfigv1");
    private static final List<ClientIcon> DEFAULT_ORDER = Collections.unmodifiableList(Arrays.asList(ClientIcon.values()));

    private ClientTagSettings() {}

    /** Loads the config and registers /clienttag; call once from the mod initializer. */
    public static void init() {
        if (LOADED) {
            Present.init();
        }
    }

    public static boolean showOnNametags() {
        return !LOADED || Present.showOnNametags();
    }

    public static boolean showInTab() {
        return !LOADED || Present.showInTab();
    }

    /** Whether to share our real client with, and look players up on, the ClientTag server. */
    public static boolean useServer() {
        return !LOADED || Present.useServer();
    }

    /**
     * Whether to sign in to SourClient as this player, to learn which of their SourClient friends
     * are on it right now. Off unless chosen in the config, so off without OneConfig too.
     */
    public static boolean sourClientSignIn() {
        return LOADED && Present.sourClientSignIn();
    }

    /** Whether to ask the ClientTag server to show other ClientTag users a ClientTag icon by our name. */
    public static boolean showOwnTag() {
        return !LOADED || Present.showOwnTag();
    }

    /** Whether to tell the ClientTag server which clients we've seen other players on, for its statistics. */
    public static boolean shareSeen() {
        return !LOADED || Present.shareSeen();
    }

    /** Whether to tell the ClientTag server which clients' lookups work or keep failing (see {@link com.ootruffle.clienttag.ClientHealth}). */
    public static boolean reportProblems() {
        return !LOADED || Present.reportProblems();
    }

    /** Whether to say in chat when a flagged player is on the same server (see {@link com.ootruffle.clienttag.LocalFlags}). */
    public static boolean flagAlerts() {
        return !LOADED || Present.flagAlerts();
    }

    /** Whether to look for a newer ClientTag on GitHub once per launch (see {@link com.ootruffle.clienttag.update.Updater}). */
    public static boolean checkForUpdates() {
        return !LOADED || Present.checkForUpdates();
    }

    /** The "name reason" rows of the flagged players list in the settings, or null without OneConfig. */
    public static String[] flagList() {
        return LOADED ? Present.flagList() : null;
    }

    /** Replaces the flagged players list in the settings; does nothing without OneConfig. */
    public static void setFlagList(String[] rows) {
        if (LOADED) {
            Present.setFlagList(rows);
        }
    }

    /** Every client, in the order their icons are drawn, left to right. Leaves out the other clients while the user has those off. */
    public static List<ClientIcon> iconOrder() {
        return LOADED ? Present.iconOrder() : DEFAULT_ORDER;
    }

    /** Whether the user turned the client off. Unlike {@link #isEnabled}, says nothing about whether the game runs on it. */
    public static boolean isTurnedOff(ClientIcon icon) {
        return LOADED && !Present.isEnabled(icon);
    }

    public static boolean isEnabled(ClientIcon icon) {
        // A client we're running on draws its own indicators.
        if (NativeClients.isRunning(icon)) {
            return false;
        }
        return !LOADED || Present.isEnabled(icon);
    }

    /** Turns the client off in the settings, as the user could. False without OneConfig: there's no setting then. */
    public static boolean turnOff(ClientIcon icon) {
        if (LOADED) {
            Present.turnOff(icon);
        }
        return LOADED;
    }

    /** The RGB color to draw the icon in, given the color its client reported for the player. */
    public static int color(ClientIcon icon, int reportedColor) {
        return LOADED ? Present.color(icon, reportedColor) : reportedColor;
    }

    private static final class Present {
        private static ClientTagConfig config() {
            return ClientTagConfig.INSTANCE;
        }

        static void init() {
            config().preload();
            config().normalizeIconOrder();
            // /ct is short for /clienttag. Each gets the whole tree: a redirect wouldn't run bare /ct.
            for (String name : new String[] {"clienttag", "ct"}) {
                CommandManager.INSTANCE.register(FlagCommands.addTo(withDebug(withWho(ScreensKt.addDefaultCommand(config(), name)))));
            }
        }

        /**
         * Adds {@code who <player>} (see {@link WhoCommand}) to /clienttag. Generic because
         * the command source type differs between Minecraft versions.
         */
        private static <S> LiteralArgumentBuilder<S> withWho(LiteralArgumentBuilder<S> root) {
            return root.then(LiteralArgumentBuilder.<S>literal("who")
                    .executes(context -> {
                        WhoCommand.usage("/" + root.getLiteral() + " who <player>");
                        return 1;
                    })
                    .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                            .suggests((context, builder) -> {
                                final String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                                for (String name : WhoCommand.playerNames()) {
                                    if (name.toLowerCase(Locale.ROOT).startsWith(typed)) {
                                        builder.suggest(name);
                                    }
                                }
                                return builder.buildFuture();
                            })
                            .executes(context -> {
                                WhoCommand.run(StringArgumentType.getString(context, "player"));
                                return 1;
                            })));
        }

        /** Adds {@code debug [player]} (see {@link DebugTags}) to /clienttag. */
        private static <S> LiteralArgumentBuilder<S> withDebug(LiteralArgumentBuilder<S> root) {
            return root.then(LiteralArgumentBuilder.<S>literal("debug")
                    .executes(context -> {
                        DebugTags.clear();
                        return 1;
                    })
                    .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                            .suggests((context, builder) -> {
                                final String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                                for (String name : WhoCommand.playerNames()) {
                                    if (name.toLowerCase(Locale.ROOT).startsWith(typed)) {
                                        builder.suggest(name);
                                    }
                                }
                                return builder.buildFuture();
                            })
                            .executes(context -> {
                                DebugTags.toggle(StringArgumentType.getString(context, "player"));
                                return 1;
                            })));
        }

        static boolean showOnNametags() {
            return config().showOnNametags;
        }

        static boolean showInTab() {
            return config().showInTab;
        }

        static boolean useServer() {
            return config().useServer;
        }

        static boolean sourClientSignIn() {
            return config().sourClientSignIn;
        }

        static boolean showOwnTag() {
            return config().showOwnTag;
        }

        static boolean shareSeen() {
            return config().shareSeen;
        }

        static boolean reportProblems() {
            return config().reportProblems;
        }

        static boolean flagAlerts() {
            return config().flagAlerts;
        }

        static boolean checkForUpdates() {
            return config().checkForUpdates;
        }

        static String[] flagList() {
            return config().flagList;
        }

        static void setFlagList(String[] rows) {
            config().setFlagList(rows);
        }

        static List<ClientIcon> iconOrder() {
            return config().iconOrder();
        }

        static boolean isEnabled(ClientIcon icon) {
            return config().isEnabled(icon);
        }

        static void turnOff(ClientIcon icon) {
            config().turnOff(icon);
        }

        static int color(ClientIcon icon, int reportedColor) {
            return config().color(icon, reportedColor);
        }
    }

}
