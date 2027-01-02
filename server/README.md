# ClientTag server

ClientTag users tell this server which client they're really on (Lunar, NoRisk, ... or none),
and look up the players around them, so other ClientTag users only see their real tag. They also
say which clients they've spotted other players on, for the admin page's statistics.

It's one file with no dependencies and keeps everything in memory, except the list of players
who have logged in (see `PLAYERS_FILE`), the client history for the admin graphs (see
`HISTORY_FILE`), which clients spotted players were seen on (see `SEEN_FILE`), User-Agent rate
limits (see `LIMITS_FILE`) and visitors that aren't the mod (see `VISITORS_FILE`). Node 18 or newer.

```bash
node server.mjs
```

| Variable   | Default     | Meaning                                                                       |
|------------|-------------|-------------------------------------------------------------------------------|
| `HOST`     | `127.0.0.1` | Address to listen on. `0.0.0.0` also lets devices on your network open it (e.g. the admin page at `http://<LAN IP>:8787/admin`); don't port-forward it. |
| `PORT`     | `8787`      | Port to listen on.                                                            |
| `TRUST_CF` | `1`         | Read the client IP from `CF-Connecting-IP` (for login rate limits), only on requests from cloudflared - see `TRUSTED_PROXIES`. |
| `TRUSTED_PROXIES` | (unset) | Comma-separated IPs of other machines running cloudflared for this server, e.g. a Proxmox host `192.168.40.100`. This machine is always trusted. |
| `ADMIN_PASSWORD` | (unset) | Turns on the `/admin` page, behind HTTP Basic auth with this password (any username). |
| `PLAYERS_FILE` | `players.json` next to `server.mjs` | Every player who has ever logged in (name, UUID, first seen, last login, ClientTag icon color, every client they've reported, last Minecraft version). |
| `HISTORY_FILE` | `history.json` next to `server.mjs` | The number of live ClientTag users and spotted players on each client, every 5 minutes, for the last 90 days (counts only, no names or UUIDs). About 5 MB when full. |
| `SEEN_FILE` | `seen.json` next to `server.mjs` | Every client each spotted player was ever seen on, keyed by a salted hash of their UUID (the salt is in the file). It can't be turned back into a list of players, but someone with the file and a UUID could check that one player. At most 500,000 players. |
| `LIMITS_FILE` | `limits.json` next to `server.mjs` | The User-Agent rate limits set on the admin page. |
| `VISITORS_FILE` | `visitors.json` next to `server.mjs` | The IPs of visitors that aren't the mod, or fake it, with what they asked for and their User-Agents. Each is deleted 30 days after its last request. |
| `BLOCKS_FILE` | `blocked.json` next to `server.mjs` | The IPs blocked on the admin page. |
| `ANON_PER_MINUTE` | `60` | Requests a minute one IP may make without being signed in. |
| `MOD_AGENTS` | `ClientTag/,Luka` | Comma-separated: what the User-Agents of the mod, and of clients with it built in, start with (ignoring case). |

## Deploying an update

From the repo root on Windows, in PowerShell:

```powershell
./server/deploy.ps1
```

It uploads `server.mjs` and `admin.html` to the live server, syntax-checks `server.mjs` there,
backs up the current files as `*.bak-<time>` (the newest 10 are kept), swaps the new ones in and
restarts the pm2 app. If `/health` doesn't answer within 10 seconds, it puts the backups back and
restarts again. It skips everything if the server already has the same files; add `-Force` to
deploy anyway. `-RemoteHost` and `-RemoteDir` change where it deploys to.

## Admin page

`https://clienttags.fluffykiwi.net/admin` shows the live users per client, every User-Agent
seen since startup with its request count and the signed-in players who sent it, and the last
2000 requests (time, path, status, duration, User-Agent), each in its own tab. ClientTag reports
itself as `ClientTag/<version> (Minecraft <version>; Fabric|Ornithe)` and Luka Client as `luka/<version> (Minecraft <version>)`, so anything else stands
out. A User-Agent only lists players for requests that were signed in; hover a name for its UUID,
request count and last request. The request log itself has no names, UUIDs or IPs,
and all of this is in memory, gone on restart. IPs are only kept for [visitors that aren't the
mod](#not-the-mod).

It also lists every player who has logged in (from `PLAYERS_FILE`), whether they're online and
showing their ClientTag icon, with a color picker for that icon. Their Client column shows the
client they're on now if they're online, then in grey every other client they've used (the
filter box matches client names and game versions too). Game version is the Minecraft version from
their User-Agent, in grey if they're offline (the last one they were on); players from before this
was added show – until they next play. Players are white until given a
color; other ClientTag users pick up a change on their next heartbeat (~30 s).

Graphs show which clients people use, both for ClientTag users (what they say they're on) and
for **spotted players**: everyone else ClientTag users see, by the tags ClientTag found on them.

- **Clients over time**: a line per client, from a count taken every 5 minutes (on the clock,
  skipped in the first 90 s after a restart while everyone signs back in). Switch between
  *ClientTag users* and *Spotted players* above it. Day shows every count; Week, Month and 90
  days show the peak per 1, 3 and 12 hours. Hover for the numbers at a point, click a client below
  the graph to hide or show it. Gaps are times the server was off.
- **Players who have used each client**: every known ClientTag user counted once for each client
  they've ever reported, `none` meaning ClientTag on its own. Players from before this was added
  are counted once they next sign in.
- **Spotted players on each client**: every spotted player counted once for each client they've
  ever been seen on. Players seen on none of them aren't counted, here or in the graph.

A spotted player is counted once however many ClientTag users see them. Anyone who has ever
signed in to this server is left out, since they report their own clients and the tags others
see on them are mostly ClientTag's own. Like everything a client sends, sightings are taken on
trust: a signed-in user could send made-up ones.

For a second lock, put `/admin*` behind Cloudflare Access too.

### Unknown endpoints

*Unknown endpoints*, in the Requests tab, lists every request since startup for something this server doesn't have
(`GET /wp-login.php`, but also the wrong method on a real path), with how often it was hit and by
which User-Agents (the 20 newest per endpoint). They all get a 404, or a 429 if limited. It keeps the 2000 most recently hit; query strings
aren't kept.

### Not the mod

*Not the mod*, in the Requests tab, lists, by IP, everyone who isn't a real mod user, with what they hit (the 50 most recent
paths), the last status they got and their User-Agents (the 10 most recent):

- **Not the mod**: the User-Agent isn't one of `MOD_AGENTS` (ClientTag or Luka Client), signed in or not.
- **Fake mod**: a mod User-Agent, but it asked for something the mod never does.
- **Never signed in**: a mod User-Agent still making requests 5 minutes after its first one without having signed in. It can be a real user whose
  sign-in keeps failing, e.g. on an offline account; it's removed as soon as that IP signs in.

A signed-in request with a mod User-Agent counts as the mod, as signing in takes a real Minecraft
account. Someone who signs in and copies the User-Agent too can't be told apart. Mod users' IPs are
only held in memory, for up to a day, to leave them out of this list; they're never written to disk
or shown. The admin page and this machine's own health checks aren't listed.

Block refuses everything from an IP with a 403, except the admin page, until it's unblocked in the list
below; blocks are kept across restarts, in `BLOCKS_FILE`. An IPv6 address is blocked with its whole /64,
as one connection can usually pick any address in it. Other people can share an IP, so the page says when
a mod user signed in from it in the last day (as far as it knows since the last restart).

### Rate limits

Anyone not signed in gets `ANON_PER_MINUTE` requests a minute per IP (per /64 for IPv6), then a 429.
Unknown endpoints count even when signed in; signed-in syncs have their own limit per player.

The User agents tab can limit a User-Agent to a number of requests per minute, or block it with 0.
A limit matches either the exact User-Agent or any that contains some text (ignoring case); requests
without one count as `(none)`. The Limit buttons next to a User-Agent fill in the form. Requests over
the limit get a 429 with `Retry-After`. Limits are kept across restarts, in `LIMITS_FILE`.

A limit is shared by everyone it matches, not per person, so limiting a ClientTag version limits all
of its users together; the form warns about that. A User-Agent is also easy to change, so this stops
careless scripts, not someone determined (use Cloudflare's rules for that). The admin page and health
checks from this machine are never limited.

### Problems

The Problems tab shows which clients' lookups are broken, as reported by the mod: how many live
users each client works and fails for right now, and every error reported since startup with the
number of users and the ClientTag and Minecraft versions it came from. One user failing is usually
their own connection or account; everyone failing means the client changed something.

The mod only reports a client after 3 failures in a row over at least a minute (or straight away
if it has given up on it until a restart), and leaves out failed Mojang logins and times when it couldn't reach this
server either. It can't notice a service that still answers but with wrong or empty results. Names,
UUIDs, tokens, IPs and file paths are removed from errors before they're sent. Reports are kept in memory
only and the page shows no names with them. Users can turn this off (*Report Client Problems*).

## Running it behind a Cloudflare Tunnel

```yaml
# ~/.cloudflared/config.yml
tunnel: <tunnel id>
credentials-file: /path/to/<tunnel id>.json
ingress:
  - hostname: clienttags.fluffykiwi.net
    service: http://127.0.0.1:8787
  - service: http_status:404
```

The mod uses `https://clienttags.fluffykiwi.net` (`PresenceApi.DEFAULT_URL`); launch with
`-Dclienttag.server=http://127.0.0.1:8787` to test against a local copy instead.

## Protocol

| Request | Body | Response |
|---|---|---|
| `POST /v1/login` | `{ name, serverId }`, sent after a Mojang session join with `serverId` | `{ token, uuid, expiresIn }` |
| `POST /v1/sync` (Bearer token) | `{ clients: ["lunar", ...], showTag, lookup: [uuid, ...], seen?: { uuid: ["lunar", ...] }, health?: { ok: ["lunar", ...], failing: { dawn: { error, forMs } } } }` (at most 512 each) | `{ users: { uuid: ["lunar"] }, tags: { uuid: rgb } }` |
| `POST /v1/leave` (Bearer token) | `{}` | `{}` |
| `GET /health` | | `{ ok: true }` |
| `POST /admin/color` (Basic auth, JSON from the admin page only) | `{ uuid, color: "#rrggbb" \| null }` | `{}` |
| `POST /admin/limit` (Basic auth, JSON from the admin page only) | `{ match, exact, perMinute: 0 or more \| null }` (`null` removes it) | `{}` |
| `POST /admin/block` (Basic auth, JSON from the admin page only) | `{ ip, blocked: true \| false }` (for IPv6, its whole /64) | `{}` |
| `GET /admin/history?range=day\|week\|month\|all` (Basic auth) | | `{ from, now, step, sampleMs, points: [{ t, live, c: { client: peak }, seen, s: { client: peak } }] }` |

`tags` holds the looked-up users whose ClientTag icon should be drawn - those who turned on
*Show My ClientTag Icon* (`showTag`), and those on no other client - in their color (white,
`0xffffff`, unless the admin set one).

`seen` is the players around you the mod has found on at least one client, with those clients
(never ClientTag users). The mod collects them and sends one batch every 5 minutes (at most 512
players), riding along with its next heartbeat sync rather than a request of its own; most syncs
have no `seen`. Each batch counts as live for 6 minutes, until the next one is due, so the graph's
spotted numbers are "spotted in about the last 5 minutes". Client ids the server doesn't know are
dropped, and entries left with no client are ignored.

A sync refreshes your own presence for 90 seconds. The mod syncs at most every 5 seconds and at
least every 30 while you're on a server, and leaves when you disconnect. Only live users are ever
returned.
