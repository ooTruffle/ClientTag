# Badlion Client

Players with a Badlion nametag icon get a paw print next to their name, in the same place and with
the same settings as every other client's icon (see the README).

## What the icon means

It means a player has a Badlion nametag icon equipped (`BLC_NAMETAG_ICON` or
`INSIDER_NAMETAG_ICON`), which is the icon Badlion itself draws beside their name. It does not mean
they're on Badlion right now, and nothing can tell you that:

- Badlion stores an account's outfit, not its session, so the outfit outlives any one session.
- Its gateway routes exactly one method. Every candidate presence or session path - for example
  `/presence.PresenceService/HasPresenceBulk`, `/session.SessionService/HasSessionBulk` - is
  answered `503` by the load balancer, the same way unknown paths are, so there is nothing to ask.

Badlion's own client is in the same position: it draws those icons from the same outfit data. So
this icon claims no more than a Badlion user sees, and any player whose icon a Badlion user sees
gets ours too. Anyone with only a cape, a hat or no cosmetics gets no icon - owning a cosmetic says
far less than equipping an icon.

A player who is a ClientTag user is a separate question, and one ClientTag can answer: the
ClientTag server reports which clients they're really on, so their Badlion icon is hidden unless
Badlion is among them.

## Showing your own icon to Badlion users

The icon a Badlion user sees beside your name is the one equipped on your account, and only Badlion
can change it: its gateway routes the read (`HasCosmeticBulk`) and nothing that writes, so no mod
can equip anything for you. Equip one once and it stays on the account:

1. Open the Badlion Client launcher and sign in with the account you play on.
2. Go to **Cosmetics → Nametag Icons** - the in-game Badlion menu (Right Shift by default) has the
   same tab.
3. Equip **BLC Icon** (free on every Badlion account), or an Insider icon if you have Insider.

That is account state rather than session state, so it keeps applying when you play Fabric or
vanilla, and every Badlion user sees it next to your name from then on. It is also exactly what
ClientTag's own icon follows, so the two agree: equip an icon and Badlion users see theirs,
ClientTag users see the paw.

## Finding players

1. **A JWT.** Badlion's launcher gets one by asking Lunar's authenticator for a token with the
   `LAUNCHER_BADLION_AUTHENTICATE` initiator (`LunarAuthenticator.fetchToken(..., initiator)`), then
   trading it over Badlion's socket.io connection for a Badlion one. It's cached for 20 minutes and
   fetched again when the gateway rejects it. A Minecraft account without a Badlion account is
   refused with `NO_ACCOUNT`; ClientTag then turns *Show Badlion Client* off and says so in a
   OneConfig notification. Without OneConfig, Badlion is off until the game restarts.
2. **One bulk call.** `POST /cosmetics.CosmeticsService/HasCosmeticBulk` on
   `https://launchermessenger.badlion.net` asks about every visible player at once. The request and
   reply are gRPC frames wrapping a JSON string in protobuf field 1; the reply's `d` array lines up
   with the UUIDs in the request, and each entry's own `d` array lists that player's cosmetics.
   Only an entry whose type ends in `NAMETAG_ICON` counts.

Every player in the tab list and the world is asked about together, at most once every 15 seconds,
and only when the set of visible players has changed. There is deliberately no per-player call: the
endpoint is rate limited, and the native client asks in bulk for the same reason.

`CheckCosmeticsBulk` and the other paths on that host are not routed by its load balancer and return
`503`; only `HasCosmeticBulk` works.

## Where it lives

- `badlion/BadlionAuth` - Lunar token to Badlion JWT, cached.
- `badlion/BadlionApi` - `HasCosmeticBulk`, gRPC framing, field-1 JSON.
- `BadlionTagManager` - the visible-player snapshot, the bulk call, the cache and its backoff.
- `render/IconArt#paw` - the icon, drawn like every other icon here rather than using Badlion's
  artwork (see `render/ClientIcon`).

Failures back off from 10 seconds to 5 minutes, and everything is forgotten when you change servers,
leave the world or turn the icon off.
