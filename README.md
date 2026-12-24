# Client Tag 


![Powered by OneConfig](https://polyfrost.org/media/branding/badges/badge_1.svg)

# AI Disclosure
This is HEVALY vibecoded mod to cleanroom the various websockets, feel free to pr to clean up the code^^

# What this Mod is

This is a mod to allow you to see client indicators for vaious clients without needing to be on said client

This mod can be used standalone (it Pulls fabric-api) however its recomended to have [OneConfig](https://github.com/Polyfrost/OneConfig) installed as it provides ingame config menus

![img.png](img.png)

# Icons

| Icon | Client |
| :---: | --- |
| <img src="docs/icons/polyplus.png" width="32" alt="PolyPlus"> | PolyPlus (OneClient) |
| <img src="docs/icons/lunar.png" width="32" alt="Lunar Client"> | Lunar Client |
| <img src="docs/icons/badlion.png" width="32" alt="Badlion Client"> | Badlion Client |
| <img src="docs/icons/dawn.png" width="32" alt="Dawn Client"> | Dawn Client (formerly Feather) |
| <img src="docs/icons/essential.png" width="32" alt="Essential"> | Essential |
| <img src="docs/icons/norisk.png" width="32" alt="NoRiskClient"> | NoRiskClient |
| <img src="docs/icons/labymod.png" width="32" alt="LabyMod"> | LabyMod |
| <img src="docs/icons/cosmetica.png" width="32" alt="Cosmetica"> | Cosmetica |
| <img src="docs/icons/alpine.png" width="32" alt="Alpine Client"> | Alpine Client |
| <img src="docs/icons/cmclient.png" width="32" alt="CMClient"> | CMClient |
| <img src="docs/icons/velo.png" width="32" alt="Velo Client"> | Velo Client |
| <img src="docs/icons/solar.png" width="32" alt="Solar Client"> | Solar Client (OneClient fork) |
| <img src="docs/icons/solartweaks.png" width="32" alt="Solar Tweaks"> | Solar Tweaks |
| <img src="docs/icons/gala.png" width="32" alt="Gala Client"> | Gala Client (PolyPlus fork) |
| <img src="docs/icons/limyrx.png" width="32" alt="Limyrx"> | Limyrx |
| <img src="docs/icons/luka.png" width="32" alt="Luka Client"> | Luka Client |
| <img src="docs/icons/axolotl.png" width="32" alt="AxolotlClient"> | AxolotlClient |
| <img src="docs/icons/clienttag.png" width="32" alt="ClientTag"> | ClientTag |
| <img src="docs/icons/flagged.png" width="32" alt="Flagged"> | Flagged player (not a client, see [Flagging Players](#flagging-players)) |

Lunar, Dawn and LabyMod icons take the color the client reports for each player (Dawn by rank, for example), so they can look different in game. Every icon can be recolored, hidden or reordered in `/clienttag`.

The Badlion icon marks players with a Badlion nametag icon equipped - the icon Badlion itself draws next to their name. It can't mean "on Badlion right now": Badlion keeps an account's cosmetics rather than its session, and its gateway has no presence lookup to ask (see [docs/badlion.md](docs/badlion.md)).

The Solar Client icon is similar: Solar's public lookup says which players have a Solar Client account - the players Solar itself draws its sun badge for - not who's on it right now. Solar Tweaks runs inside Lunar and reports itself to the ClientTag server, so its icon means a player is running Solar Tweaks right now; it replaces the Lunar icon for them. It needs no lookup of its own.

Gala Client is PolyPlus rebranded, with its own servers. Its icon works like the OneClient one: players are looked up on Gala's own websocket, which says who is online on Gala right now - the players Gala draws its purple badge for.

Limyrx publishes the list of everyone online on it - the list its client badges players from - so its icon, Limyrx's own cat badge, means "running Limyrx right now". It needs no sign-in. The badge is white in Limyrx itself and drawn in Limyrx blue here; recolor it in `/clienttag` if you'd rather have it white.

Luka Client's service answers which players are online on luka - the players luka marks with its purple logo - so the Luka icon means "on luka right now". It needs no sign-in. The icon is our own ringed "L" in luka purple, not luka's logo file.

AxolotlClient's service answers, for each player, whether their AxolotlClient is connected right now - what AxolotlClient draws its badge from - so the AxolotlClient icon means "on AxolotlClient right now". It needs no sign-in. It answers one player at a time, so on a full server the icons fill in over the first minute (newly seen players are always asked about first). The icon is our own axolotl head in axolotl pink, not AxolotlClient's badge.

# Signing In

Each client needs its own Mojang session join to look players up, and Mojang rate-limits those, so they are sent a few seconds apart. The connections are opened once the first-launch warning is accepted - from the title screen, before you join anything - so that queue is usually finished by the time you're on a server, instead of the last icon turning up half a minute later. They are opened in the order the icons are usually wanted (Lunar, Dawn, Essential, then the smaller clients), a few ticks apart, so a quick join sees those first. The ClientTag server connection still waits until you're on a server. Connections are kept across world changes, so switching servers needs no new sign-in.

With [Clientmetics](https://github.com/ooTruffle/clientmetics) installed, this mod's Dawn connection also supplies the Dawn outfits Clientmetics draws, so both mods make one Dawn sign-in rather than two. Turning the Dawn icon off in `/clienttag` hands Dawn back to Clientmetics.

# Flagging Players

You can flag players for your own reasons. They get a warning triangle by their name, and chat tells you (with your reason) when one of them shows up on your server, and again if they come back after a minute or more away. Flags stay on your computer, in `config/clienttag/flags.json`, and are never shared.

- `/clienttag flag <player> [reason]` - flag a player, or change their reason
- `/clienttag unflag <player>` - remove a flag
- `/clienttag flags` - list everyone you've flagged

`/ct` works as a short form of `/clienttag` everywhere. The commands need OneConfig. Without it you can still edit `flags.json` by hand while the game is closed. The "Flagged Players" tab of `/clienttag` also lists everyone you've flagged, one `name reason` row each: edit a reason, delete a row or add one, and the changes apply when you close the settings. The triangle and the chat alerts can be turned off or recolored there too.

# Previewing Icons

`/clienttag debug <player>` shows every client's icon by a player in the tab list or nearby, as if they were on all of them, so you can see how the icons look and line up with your order and colors. Run it again to turn it off for them, or `/clienttag debug` to turn it off for everyone. Only you see it, nothing is sent anywhere, and it's forgotten when the game closes.

# The ClientTag Server

ClientTag tells the ClientTag server which client you're really on, so other ClientTag users see your real tag rather than every client's. It also tells the server which clients it has seen other players on, for statistics of which clients people use. Turn either off in the "ClientTag Server" section of `/clienttag` ("Use ClientTag Server" turns off both, "Share Spotted Clients" just the second). See [server/README.md](server/README.md) for what the server keeps.

# Updates

Once per launch (after the first-launch warning), ClientTag asks GitHub for the latest release. If it's newer, you're offered it: as a OneConfig notification with OneConfig installed, otherwise on the title screen. **Update** downloads the release's jar for your Minecraft version into `config/clienttag/update` (outside `mods`) and checks it against the SHA-256 GitHub lists for it. The new jar is installed when you close the game: a small helper process waits for the game to exit, puts it in `mods` and deletes the old jar. If the old jar can't be deleted, the new one is taken back out so two versions are never loaded, and the next exit tries again (see `config/clienttag/update/update.log`).

Nothing is installed without clicking **Update**. Turn the check off with "Check for Updates" in `/clienttag` (needs OneConfig).

# Building

The build needs a **Java 25** JDK (Loom and Ploceus require it), even for the 1.8.9 jar. Build every version with `./gradlew build`, or just some with `./gradlew build -Pclienttag.versions=1.8.9,1.21.11`.

# Warning

This mod possibly breaks various services TOS, by installing this mod you agree that you may get your account banned on these services