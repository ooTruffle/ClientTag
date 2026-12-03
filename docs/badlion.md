# Badlion Client

Players who use Badlion Client get a paw print next to their name, in the same place and with the
same settings as every other client's icon (see the README).

## What the icon means

Badlion stores an account's cosmetic outfit, not its current session, so the lookup can only say
whether a player **uses** Badlion - not whether they're on it right now. Anyone with at least one
Badlion cosmetic equipped is marked; a player who uses Badlion but has nothing equipped can't be
told apart from one who has never used it. They get no icon.

That reading is the same one ClientTag takes of a Cosmetica user, and it's the only one Badlion's
API offers.

## Finding players

1. **A JWT.** Badlion's launcher gets one by asking Lunar's authenticator for a token with the
   `LAUNCHER_BADLION_AUTHENTICATE` initiator (`LunarAuthenticator.fetchToken(..., initiator)`), then
   trading it over Badlion's socket.io connection for a Badlion one. It's cached for 20 minutes and
   fetched again when the gateway rejects it.
2. **One bulk call.** `POST /cosmetics.CosmeticsService/HasCosmeticBulk` on
   `https://launchermessenger.badlion.net` asks about every visible player at once. The request and
   reply are gRPC frames wrapping a JSON string in protobuf field 1; the reply's `d` array lines up
   with the UUIDs in the request, and each entry's own `d` array lists that player's cosmetics.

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
