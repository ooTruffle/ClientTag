// The ClientTag server: ClientTag users say which client they're really on, and look up the
// players around them. No dependencies - Node 18+ only. Everything is kept in memory; a restart
// just means everyone logs in again on their next sync.
//
//   POST /v1/login  { name, serverId }  -> { token, uuid, expiresIn }
//        after the client did a Mojang session server join with serverId (checked via hasJoined)
//   POST /v1/sync   { clients: [id], showTag, lookup: [uuid], seen?: { uuid: [id] }, health? } -> { users: { uuid: [id] }, tags: { uuid: rgb } }
//        (Authorization: Bearer <token>) - refreshes our presence, answers for live users only;
//        tags are the users whose ClientTag icon is drawn, in their color (white unless the admin set one);
//        seen is the clients the user spotted other players on (empty lists are ignored), for the statistics;
//        health is { ok: [id], failing: { id: { error, forMs } } }: which clients' lookups work for the user, for the admin page
//   POST /v1/leave  -> drops our presence
//   GET  /health    -> ok
//   GET  /admin     -> request log and User-Agent stats (HTTP Basic auth, password = ADMIN_PASSWORD)
//   POST /admin/color { uuid, color: "#rrggbb" | null } -> sets a player's ClientTag icon color
//   POST /admin/limit { match, exact, perMinute: n | null } -> limits (0 blocks) the requests a User-Agent may make; null removes it
//   POST /admin/block { ip, blocked } -> refuses everything from an IP (for IPv6, its /64), or stops refusing it
//   GET  /admin/history?range=day|week|month|all -> live and spotted players per client over time, for the graphs
//
// Written to disk: the list of players who ever logged in (name, UUID, first/last seen, color,
// clients they've reported, Minecraft version) in PLAYERS_FILE, so the admin can give them colors; a count of live
// users and spotted players per client every SAMPLE_MS in HISTORY_FILE (counts only, no names or
// UUIDs); the User-Agent limits set on the admin page in LIMITS_FILE; the IPs of visitors that aren't the
// mod, or only pretend to be, with what they asked for, in VISITORS_FILE; the IPs blocked there in BLOCKS_FILE; and in SEEN_FILE, the clients
// each spotted player was ever seen on, under a salted hash of their UUID rather than the UUID itself, since they never signed up for any of this.

import { createServer } from "node:http";
import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import { readFileSync, renameSync, writeFileSync } from "node:fs";
import { isIP } from "node:net";
import { fileURLToPath } from "node:url";

const HOST = process.env.HOST ?? "127.0.0.1";
const PORT = Number(process.env.PORT ?? 8787);
// Behind a Cloudflare Tunnel every request comes from cloudflared, so the real address is in
// CF-Connecting-IP. It's only believed from the machines in TRUSTED_PROXIES (where cloudflared
// runs; this machine by default), so other devices on the network can't fake it.
const TRUST_CF = (process.env.TRUST_CF ?? "1") === "1";
const TRUSTED_PROXIES = new Set(["127.0.0.1", "::1", ...(process.env.TRUSTED_PROXIES ?? "").split(",")]
  .map((ip) => ip.trim())
  .filter(Boolean)
  .flatMap((ip) => (ip.includes(":") ? [ip] : [ip, `::ffff:${ip}`])));

// The /admin page is off unless a password is set.
const ADMIN_PASSWORD = process.env.ADMIN_PASSWORD ?? "";
const ADMIN_PAGE = readFileSync(new URL("./admin.html", import.meta.url), "utf8");
const PLAYERS_FILE = process.env.PLAYERS_FILE ?? fileURLToPath(new URL("./players.json", import.meta.url));
const HISTORY_FILE = process.env.HISTORY_FILE ?? fileURLToPath(new URL("./history.json", import.meta.url));
const SEEN_FILE = process.env.SEEN_FILE ?? fileURLToPath(new URL("./seen.json", import.meta.url));
const LIMITS_FILE = process.env.LIMITS_FILE ?? fileURLToPath(new URL("./limits.json", import.meta.url));
const VISITORS_FILE = process.env.VISITORS_FILE ?? fileURLToPath(new URL("./visitors.json", import.meta.url));
const BLOCKS_FILE = process.env.BLOCKS_FILE ?? fileURLToPath(new URL("./blocked.json", import.meta.url));
// Requests a minute one IP may make without being signed in. A player needs two or three to sign back in
// after a restart, so this leaves room for many behind one address.
const ANON_PER_MINUTE = Number(process.env.ANON_PER_MINUTE ?? 60);
// What the User-Agents of the mod, and of clients with it built in, start with (ignoring case).
const MOD_AGENTS = (process.env.MOD_AGENTS ?? "ClientTag/,Luka").split(",").map((s) => s.trim().toLowerCase()).filter(Boolean);
const MAX_SEEN_PLAYERS = 500_000;
const SAMPLE_MS = 5 * 60 * 1000;
const HISTORY_MS = 90 * 24 * 60 * 60 * 1000;
// Each graph range is drawn from at most this many points; each one is the peak of the samples in it.
const GRAPH_POINTS = 300;
// Point sizes a range can use, smallest first: 5 min, 10 min, 15 min, 30 min, 1, 2, 3, 6, 12, 24 h.
const GRAPH_STEPS = [5, 10, 15, 30, 60, 120, 180, 360, 720, 1440].map((m) => m * 60 * 1000);
const RANGES = { day: 24 * 60 * 60 * 1000, week: 7 * 24 * 60 * 60 * 1000, month: 30 * 24 * 60 * 60 * 1000, all: HISTORY_MS };

const TOKEN_TTL_MS = 6 * 60 * 60 * 1000;
const PRESENCE_TTL_MS = 90 * 1000; // clients sync every 30 s
// The mod sends spotted players in a batch every 5 minutes (plus up to a 30 s wait for its next
// heartbeat), so each batch counts until the next one is due.
const SIGHTING_TTL_MS = 6 * 60 * 1000;
const SERVER_ID_TTL_MS = 5 * 60 * 1000;
const MAX_BODY = 128 * 1024; // a full lookup plus a full seen
const MAX_LOOKUP = 512;
const LOG_SIZE = 2000;
const MAX_AGENTS = 5000;
const MAX_PROBLEMS = 500;
const MAX_UNKNOWN = 2000;
const MAX_UNKNOWN_AGENTS = 20; // per unknown endpoint
const MAX_LIMITS = 200;
const MAX_VISITORS = 5000;
const MAX_BLOCKS = 5000;
const MAX_VISITOR_PATHS = 50;
const MAX_VISITOR_AGENTS = 10;
const VISITOR_TTL_MS = 30 * 24 * 60 * 60 * 1000;
// A real mod's requests can fail until it has signed in, e.g. just after a restart. One still failing this
// long after its first request is listed as a visitor.
const SIGN_IN_GRACE_MS = 5 * 60 * 1000;
// One that stops before that is forgotten after this long, so failures days apart don't add up. Longer than
// the mod's longest wait between tries (5 minutes).
const UNLISTED_TTL_MS = 15 * 60 * 1000;
const VERIFIED_TTL_MS = 24 * 60 * 60 * 1000;
const MAX_UA = 300;
// Everything this server answers. Any other method and path is listed as an unknown endpoint.
const ENDPOINTS = new Set(["GET /health", "POST /v1/login", "POST /v1/sync", "POST /v1/leave"]);
const ADMIN_ENDPOINTS = new Set(["GET /admin", "GET /admin/api", "GET /admin/history", "POST /admin/color", "POST /admin/limit", "POST /admin/block"]);
const CLIENT_IDS = new Set(["polyplus", "lunar", "badlion", "dawn", "essential", "norisk", "labymod", "cosmetica", "alpine", "cmclient", "velo", "solar", "solartweaks", "gala", "limyrx", "luka", "axolotl", "sourclient"]);
const DEFAULT_TAG_COLOR = 0xffffff;

// token -> { uuid, expires }
const tokens = new Map();
// uuid -> { clients, showTag, health, expires }
const presence = new Map();
// uuid -> { name, first, last, color?, clients?, version? } for everyone who ever logged in; kept in PLAYERS_FILE
const players = loadPlayers();
let playersSaveTimer = null;
// { t, live, c: { id: count }, seen, s: { id: count } } every SAMPLE_MS, oldest first: live ClientTag
// users (live, c) and spotted players (seen, s) per client, "none" for ClientTag users on no other client;
// kept in HISTORY_FILE
const history = loadHistory();
// spotted players (never ClientTag users) -> { clients, expires }, refreshed by whoever last saw them
const sightings = new Map();
// { salt, players: { hash: [id] } }: every client each spotted player was ever seen on; kept in SEEN_FILE
const seen = loadSeen();
let seenSaveTimer = null;
// serverIds already used for a login, so a join can't be replayed
const usedServerIds = new Map();
// rate limit buckets: key -> { count, resetAt }
const buckets = new Map();
// the last LOG_SIZE requests, oldest first: { time, method, path, status, ms, ua }
const requestLog = [];
// User-Agent -> { count, first, last, users }, since startup; users is uuid -> { count, last } for the
// signed-in players whose requests carried it
const agents = new Map();
// "id\nerror" -> { id, error, first, last, users, versions }: every error a client's lookups were reported
// failing with, since startup; users is a set of uuids (only ever counted), versions the ClientTag and
// Minecraft versions it was reported from
const problems = new Map();
// "METHOD /path" -> { method, path, count, first, last, agents }: requests for anything not in ENDPOINTS, since
// startup, least recently hit first; agents is User-Agent -> count
const unknown = new Map();
// { match, exact, perMinute, blocked, lastBlocked }: User-Agents limited from the admin page; kept in LIMITS_FILE
// (except blocked and lastBlocked, which count since startup)
const limits = loadLimits();
// "kind ip" -> { ip, kind, count, first, last, agents: { ua: count }, paths: { "METHOD /path": { count, last, status } } },
// least recently seen first; kept in VISITORS_FILE. kind is "other" (not the mod's User-Agent), "fake" (the mod's,
// but asking for something the mod never does) or "unsigned" (the mod's, but never signed in)
const visitors = loadVisitors();
let visitorsSaveTimer = null;
// network(ip) -> { since, refused, last }: blocked from the admin page; since is kept in BLOCKS_FILE, the rest
// counts since startup
const blocks = loadBlocks();
// network(ip) -> when a signed-in mod last used it; only in memory, so mod users' IPs are never written down
const verifiedIps = new Map();
const startedAt = Date.now();

// uuid is the signed-in player who sent the request, if any; it's only kept per User-Agent, not in the log.
function record(entry, uuid) {
  requestLog.push(entry);
  if (requestLog.length > LOG_SIZE) requestLog.shift();
  let agent = agents.get(entry.ua);
  if (!agent) {
    // Forget the agent quiet the longest rather than grow forever on junk User-Agents.
    if (agents.size >= MAX_AGENTS) agents.delete(agents.keys().next().value);
    agent = { count: 0, first: entry.time, users: new Map() };
  }
  // Put back at the end, so junk pushes out other junk and not the agents still in use.
  agents.delete(entry.ua);
  agents.set(entry.ua, agent);
  agent.count++;
  agent.last = entry.time;
  if (!uuid) return;
  const user = agent.users.get(uuid) ?? { count: 0 };
  user.count++;
  user.last = entry.time;
  agent.users.set(uuid, user);
}

function recordUnknown({ time, method, path, ua }) {
  const key = `${method} ${path}`;
  const entry = unknown.get(key) ?? { method, path, count: 0, first: time, agents: new Map() };
  // Put back at the end, so a scan of random paths pushes out the ones nobody asks for any more.
  unknown.delete(key);
  if (unknown.size >= MAX_UNKNOWN) unknown.delete(unknown.keys().next().value);
  unknown.set(key, entry);
  entry.count++;
  entry.last = time;
  if (!entry.agents.has(ua) && entry.agents.size >= MAX_UNKNOWN_AGENTS) entry.agents.delete(entry.agents.keys().next().value);
  entry.agents.set(ua, (entry.agents.get(ua) ?? 0) + 1);
}

const isModAgent = (ua) => MOD_AGENTS.some((prefix) => ua.toLowerCase().startsWith(prefix));

// Keeps the IP of anyone who isn't the mod. A signed-in request with the mod's User-Agent is the mod: signing
// in takes a real Minecraft account.
function recordVisitor({ time, method, path, status, ua }, ip, known, signedIn) {
  let kind = "other";
  if (isModAgent(ua)) {
    if (!known) {
      kind = "fake";
    } else if (signedIn) {
      verifiedIps.set(network(ip), time);
      if (visitors.delete(`unsigned ${ip}`)) saveVisitors();
      return;
    } else if (verifiedIps.has(network(ip))) {
      return;
    } else {
      kind = "unsigned";
    }
  }
  const key = `${kind} ${ip}`;
  const visitor = visitors.get(key) ?? { ip, kind, count: 0, first: time, agents: new Map(), paths: new Map() };
  visitors.delete(key);
  if (visitors.size >= MAX_VISITORS) visitors.delete(visitors.keys().next().value);
  visitors.set(key, visitor);
  visitor.count++;
  visitor.last = time;
  const agentCount = (visitor.agents.get(ua) ?? 0) + 1;
  putLast(visitor.agents, ua, agentCount, MAX_VISITOR_AGENTS);
  const request = `${method} ${path}`;
  putLast(visitor.paths, request, { count: (visitor.paths.get(request)?.count ?? 0) + 1, last: time, status }, MAX_VISITOR_PATHS);
  saveVisitors();
}

// Sets a key as the newest in the map, dropping the oldest if that makes it too big.
function putLast(map, key, value, max) {
  map.delete(key);
  if (map.size >= max) map.delete(map.keys().next().value);
  map.set(key, value);
}

// By its last request, not the time now: someone who quit before signing back in may well be a mod user.
const isListed = (visitor) => visitor.kind !== "unsigned" || visitor.last - visitor.first >= SIGN_IN_GRACE_MS;

function visitorList() {
  return [...visitors.values()].filter(isListed).reverse().map((v) => ({
    ...v,
    blocked: blocks.has(network(v.ip)),
    modUser: verifiedIps.has(network(v.ip)),
    agents: [...v.agents].reverse().map(([ua, count]) => ({ ua, count })),
    paths: [...v.paths].reverse().map(([request, p]) => ({ request, ...p })),
  }));
}

function loadVisitors() {
  try {
    const list = JSON.parse(readFileSync(VISITORS_FILE, "utf8"));
    if (!Array.isArray(list)) throw new Error("not a list");
    return new Map(list.map((v) => [`${v.kind} ${v.ip}`, { ...v, agents: new Map(v.agents), paths: new Map(v.paths) }]));
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${VISITORS_FILE}:`, e);
    return new Map();
  }
}

function saveVisitors() {
  if (visitorsSaveTimer) return;
  visitorsSaveTimer = setTimeout(writeVisitors, 30_000);
}

function writeVisitors() {
  clearTimeout(visitorsSaveTimer);
  visitorsSaveTimer = null;
  try {
    // Those not listed (yet) may well be mod users, so their IPs aren't written yet.
    writeAtomic(VISITORS_FILE, JSON.stringify([...visitors.values()].filter(isListed)
      .map((v) => ({ ...v, agents: [...v.agents], paths: [...v.paths] }))));
  } catch (e) {
    console.error(`Couldn't write ${VISITORS_FILE}:`, e);
  }
}

// What limits and blocks go by: an IPv4 address as it is, or an IPv6 one's /64, since one connection
// usually has all of that to pick addresses from.
function network(ip) {
  const address = ip.replace(/^::ffff:(?=\d+\.)/i, "");
  if (isIP(address) !== 6) return address;
  try {
    const [head, tail] = new URL(`http://[${address}]`).hostname.slice(1, -1).split("::");
    const groups = head ? head.split(":") : [];
    if (tail !== undefined) {
      const end = tail ? tail.split(":") : [];
      groups.push(...Array(8 - groups.length - end.length).fill("0"), ...end);
    }
    return `${groups.slice(0, 4).join(":")}::/64`;
  } catch {
    return address;
  }
}

function loadBlocks() {
  try {
    const list = JSON.parse(readFileSync(BLOCKS_FILE, "utf8"));
    if (!Array.isArray(list)) throw new Error("not a list");
    return new Map(list.filter((b) => typeof b?.ip === "string").map((b) => [b.ip, { since: b.since, refused: 0, last: null }]));
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${BLOCKS_FILE}:`, e);
    return new Map();
  }
}

function writeBlocks() {
  try {
    writeAtomic(BLOCKS_FILE, JSON.stringify([...blocks].map(([ip, { since }]) => ({ ip, since })), null, 1));
  } catch (e) {
    console.error(`Couldn't write ${BLOCKS_FILE}:`, e);
  }
}

function loadLimits() {
  try {
    const list = JSON.parse(readFileSync(LIMITS_FILE, "utf8"));
    if (!Array.isArray(list)) throw new Error("not a list");
    return list.filter((l) => typeof l?.match === "string" && l.match && Number.isInteger(l.perMinute) && l.perMinute >= 0)
      .map((l) => ({ match: l.match, exact: l.exact === true, perMinute: l.perMinute, blocked: 0, lastBlocked: null }));
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${LIMITS_FILE}:`, e);
    return [];
  }
}

function writeLimits() {
  try {
    writeAtomic(LIMITS_FILE, JSON.stringify(limits.map(({ match, exact, perMinute }) => ({ match, exact, perMinute })), null, 1));
  } catch (e) {
    console.error(`Couldn't write ${LIMITS_FILE}:`, e);
  }
}

const limitKey = (limit) => `ua:${limit.exact ? "is" : "has"}:${limit.match}`;

function matchesLimit(limit, ua) {
  return limit.exact ? ua === limit.match : ua.toLowerCase().includes(limit.match.toLowerCase());
}

// Seconds until this User-Agent may try again, or 0 if it's within every limit that matches it. A limit
// is shared by everyone it matches, whatever their address.
function agentLimited(ua) {
  let wait = 0;
  for (const limit of limits) {
    if (!matchesLimit(limit, ua) || !limited(limitKey(limit), limit.perMinute, 60_000)) continue;
    const now = Date.now();
    limit.blocked++;
    limit.lastBlocked = now;
    wait = Math.max(wait, 1, Math.ceil((buckets.get(limitKey(limit)).resetAt - now) / 1000));
  }
  return wait;
}

function loadPlayers() {
  try {
    return new Map(Object.entries(JSON.parse(readFileSync(PLAYERS_FILE, "utf8"))));
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${PLAYERS_FILE}:`, e);
    return new Map();
  }
}

function loadHistory() {
  try {
    const list = JSON.parse(readFileSync(HISTORY_FILE, "utf8"));
    return Array.isArray(list) ? list.filter((s) => typeof s?.t === "number" && s.c && typeof s.c === "object") : [];
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${HISTORY_FILE}:`, e);
    return [];
  }
}

function loadSeen() {
  try {
    const data = JSON.parse(readFileSync(SEEN_FILE, "utf8"));
    if (typeof data?.salt === "string" && data.players && typeof data.players === "object") {
      return { salt: data.salt, players: new Map(Object.entries(data.players)) };
    }
    console.error(`${SEEN_FILE} isn't in the expected shape; starting a new one`);
  } catch (e) {
    if (e.code !== "ENOENT") console.error(`Couldn't read ${SEEN_FILE}:`, e);
  }
  return { salt: randomBytes(16).toString("hex"), players: new Map() };
}

// Batched: sightings arrive with every heartbeat.
function saveSeen() {
  if (seenSaveTimer) return;
  seenSaveTimer = setTimeout(writeSeen, 30_000);
}

function writeSeen() {
  clearTimeout(seenSaveTimer);
  seenSaveTimer = null;
  try {
    writeAtomic(SEEN_FILE, JSON.stringify({ salt: seen.salt, players: Object.fromEntries(seen.players) }));
  } catch (e) {
    console.error(`Couldn't write ${SEEN_FILE}:`, e);
  }
}

function seenHash(uuid) {
  return createHash("sha256").update(seen.salt).update(uuid).digest("hex").slice(0, 20);
}

function writeAtomic(file, text) {
  const tmp = `${file}.tmp`;
  writeFileSync(tmp, text);
  renameSync(tmp, file);
}

// Live users per client right now; a user on several clients counts once for each.
function liveCounts(now) {
  return count(presence, now, () => true);
}

// Spotted players per client right now, leaving out any who have since turned out to run ClientTag.
function seenCounts(now) {
  return count(sightings, now, (uuid) => !isLive(presence.get(uuid), now));
}

function count(map, now, include) {
  const clients = {};
  let live = 0;
  for (const [uuid, entry] of map) {
    if (entry.expires <= now || !include(uuid)) continue;
    live++;
    for (const id of entry.clients.length ? entry.clients : ["none"]) clients[id] = (clients[id] ?? 0) + 1;
  }
  return { live, clients };
}

function isLive(entry, now) {
  return !!entry && entry.expires > now;
}

function takeSample() {
  const now = Date.now();
  // Right after a restart nobody has synced yet; that dip to zero isn't real.
  if (now - startedAt < PRESENCE_TTL_MS) return;
  const { live, clients } = liveCounts(now);
  const spotted = seenCounts(now);
  history.push({ t: now, live, c: clients, seen: spotted.live, s: spotted.clients });
  while (history.length && history[0].t < now - HISTORY_MS) history.shift();
  try {
    writeAtomic(HISTORY_FILE, JSON.stringify(history));
  } catch (e) {
    console.error(`Couldn't write ${HISTORY_FILE}:`, e);
  }
}

// The samples in a range, merged into at most GRAPH_POINTS buckets that keep each client's peak.
function graph(range) {
  const now = Date.now();
  const span = RANGES[range] ?? RANGES.day;
  const from = now - span;
  const step = GRAPH_STEPS.find((s) => s >= span / GRAPH_POINTS) ?? GRAPH_STEPS.at(-1);
  const points = [];
  let bucket = null;
  for (const sample of history) {
    if (sample.t < from) continue;
    const t = Math.floor(sample.t / step) * step;
    if (!bucket || bucket.t !== t) {
      bucket = { t, live: 0, c: {}, seen: 0, s: {} };
      points.push(bucket);
    }
    bucket.live = Math.max(bucket.live, sample.live ?? 0);
    bucket.seen = Math.max(bucket.seen, sample.seen ?? 0);
    for (const [id, n] of Object.entries(sample.c)) bucket.c[id] = Math.max(bucket.c[id] ?? 0, n);
    for (const [id, n] of Object.entries(sample.s ?? {})) bucket.s[id] = Math.max(bucket.s[id] ?? 0, n);
  }
  return { now, from, step, sampleMs: SAMPLE_MS, points };
}

// Batches writes: a burst of logins (or a restart's worth of re-logins) is one write.
function savePlayers() {
  if (playersSaveTimer) return;
  playersSaveTimer = setTimeout(writePlayers, 2000);
}

function writePlayers() {
  clearTimeout(playersSaveTimer);
  playersSaveTimer = null;
  try {
    writeAtomic(PLAYERS_FILE, JSON.stringify(Object.fromEntries(players), null, 1));
  } catch (e) {
    console.error(`Couldn't write ${PLAYERS_FILE}:`, e);
  }
}

function sha256(text) {
  return createHash("sha256").update(text).digest();
}

function isAdmin(req) {
  const header = req.headers.authorization ?? "";
  if (!header.startsWith("Basic ")) return false;
  const decoded = Buffer.from(header.slice(6), "base64").toString("utf8");
  const password = decoded.slice(decoded.indexOf(":") + 1);
  return timingSafeEqual(sha256(password), sha256(ADMIN_PASSWORD));
}

// Failed admin logins per address (per /64 for IPv6), so the password can't be guessed at speed.
const ADMIN_FAILURES = 10;
const ADMIN_LOCKOUT_MS = 15 * 60 * 1000;

// "ok", "denied" (wrong or no password) or "locked" (too many wrong ones lately).
function adminAuth(req, ip) {
  const key = `admin:${network(ip)}`;
  const bucket = buckets.get(key);
  if (bucket && bucket.count >= ADMIN_FAILURES && Date.now() < bucket.resetAt) return "locked";
  if (isAdmin(req)) return "ok";
  // A browser's first request carries no password; only count actual guesses.
  if (req.headers.authorization) limited(key, ADMIN_FAILURES, ADMIN_LOCKOUT_MS);
  return "denied";
}

function admin(req, res, path, ip) {
  if (!ADMIN_PASSWORD) return send(res, 404, { error: "not found" });
  const auth = adminAuth(req, ip);
  if (auth === "locked") return send(res, 429, { error: "too many attempts, try again later" });
  if (auth !== "ok") {
    res.writeHead(401, { "WWW-Authenticate": 'Basic realm="ClientTag admin", charset="UTF-8"' });
    return res.end();
  }
  if (path === "/admin") {
    res.writeHead(200, {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "Content-Security-Policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; img-src data:",
    });
    return res.end(ADMIN_PAGE);
  }
  if (path === "/admin/api") {
    const now = Date.now();
    const { live, clients } = liveCounts(now);
    const spotted = seenCounts(now);
    // How many known players have ever been seen on each client.
    const everUsed = {};
    for (const p of players.values()) for (const id of p.clients ?? []) everUsed[id] = (everUsed[id] ?? 0) + 1;
    const everSeen = {};
    for (const ids of seen.players.values()) for (const id of ids) everSeen[id] = (everSeen[id] ?? 0) + 1;
    return send(res, 200, {
      startedAt,
      now,
      live,
      tokens: tokens.size,
      clients,
      everUsed,
      seenLive: spotted.live,
      seenClients: spotted.clients,
      everSeen,
      seenPlayers: seen.players.size,
      health: healthCounts(now),
      problems: problemList(now),
      players: [...players].map(([uuid, p]) => {
        const entry = presence.get(uuid);
        const online = !!entry && entry.expires > now;
        // clients: every client they've ever reported; onClients: what they're on now, if online.
        return { uuid, ...p, online, showsTag: online && showsTag(entry), onClients: online ? entry.clients : null };
      }).sort((x, y) => y.last - x.last),
      agents: [...agents].map(([ua, a]) => ({
        ua,
        ...a,
        users: [...a.users].map(([uuid, u]) => ({ uuid, name: players.get(uuid)?.name ?? uuid, ...u }))
          .sort((x, y) => y.last - x.last),
      })).sort((x, y) => y.count - x.count),
      requests: requestLog.slice().reverse(),
      unknown: [...unknown.values()].reverse().map((u) => ({
        ...u,
        agents: [...u.agents].map(([ua, count]) => ({ ua, count })).sort((x, y) => y.count - x.count),
      })),
      limits,
      visitors: visitorList(),
      blocks: [...blocks].reverse().map(([ip, b]) => ({ ip, ...b })),
    }, { "Cache-Control": "no-store" });
  }
  if (path === "/admin/history") {
    const range = new URL(req.url, "http://x").searchParams.get("range");
    return send(res, 200, graph(range), { "Cache-Control": "no-store" });
  }
  return send(res, 404, { error: "not found" });
}

// The JSON body of a change made on the admin page, or null if it was refused (and answered).
async function adminBody(req, res, ip) {
  const refuse = (status, error) => {
    send(res, status, { error });
    return null;
  };
  if (!ADMIN_PASSWORD) return refuse(404, "not found");
  const auth = adminAuth(req, ip);
  if (auth === "locked") return refuse(429, "too many attempts, try again later");
  if (auth !== "ok") return refuse(401, "unauthorized");
  // The browser re-sends Basic auth to any site's form posts, so only take JSON from our own page:
  // cross-site JSON needs a CORS preflight this server never answers.
  const origin = req.headers.origin;
  if (!String(req.headers["content-type"] ?? "").startsWith("application/json")
      || (origin && hostOf(origin) !== req.headers.host)) {
    return refuse(403, "forbidden");
  }
  try {
    return (await readBody(req)) ?? {};
  } catch {
    return refuse(400, "bad body");
  }
}

async function adminLimit(req, res, ip) {
  const body = await adminBody(req, res, ip);
  if (!body) return;
  const match = typeof body.match === "string" ? body.match.trim().slice(0, MAX_UA) : "";
  const exact = body.exact === true;
  if (!match) return send(res, 400, { error: "no user agent given" });
  const index = limits.findIndex((l) => l.match === match && l.exact === exact);
  if (body.perMinute === null) {
    if (index < 0) return send(res, 404, { error: "no such limit" });
    buckets.delete(limitKey(limits[index]));
    limits.splice(index, 1);
  } else if (!Number.isInteger(body.perMinute) || body.perMinute < 0 || body.perMinute > 1_000_000) {
    return send(res, 400, { error: "bad limit" });
  } else if (index >= 0) {
    limits[index].perMinute = body.perMinute;
    buckets.delete(limitKey(limits[index]));
  } else {
    if (limits.length >= MAX_LIMITS) return send(res, 400, { error: "too many limits" });
    limits.push({ match, exact, perMinute: body.perMinute, blocked: 0, lastBlocked: null });
  }
  writeLimits();
  return send(res, 200, {});
}

async function adminBlock(req, res, ip) {
  const body = await adminBody(req, res, ip);
  if (!body) return;
  if (typeof body.ip !== "string" || typeof body.blocked !== "boolean") return send(res, 400, { error: "bad block" });
  // Either an IP or a block as it's listed, which for IPv6 is a /64.
  const target = blocks.has(body.ip) ? body.ip : isIP(body.ip) ? network(body.ip) : null;
  if (!target) return send(res, 400, { error: "not an IP" });
  if (!body.blocked) {
    blocks.delete(target);
  } else if (!blocks.has(target)) {
    if (blocks.size >= MAX_BLOCKS) return send(res, 400, { error: "too many blocks" });
    blocks.set(target, { since: Date.now(), refused: 0, last: null });
  }
  writeBlocks();
  return send(res, 200, {});
}

async function adminColor(req, res, ip) {
  const body = await adminBody(req, res, ip);
  if (!body) return;
  const player = typeof body.uuid === "string" && players.get(body.uuid.toLowerCase());
  if (!player) return send(res, 404, { error: "unknown player" });
  if (body.color === null) {
    delete player.color;
  } else if (typeof body.color === "string" && /^#[0-9a-fA-F]{6}$/.test(body.color)) {
    player.color = body.color.toLowerCase();
  } else {
    return send(res, 400, { error: "bad color" });
  }
  savePlayers();
  return send(res, 200, {});
}

function hostOf(url) {
  try {
    return new URL(url).host;
  } catch {
    return null;
  }
}

// A ClientTag user's icon is drawn if they asked for it, or if they're on no other client.
function showsTag(entry) {
  return entry.showTag || entry.clients.length === 0;
}

function tagColor(uuid) {
  const color = players.get(uuid)?.color;
  return color ? parseInt(color.slice(1), 16) : DEFAULT_TAG_COLOR;
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

function limited(key, max, windowMs) {
  const now = Date.now();
  let bucket = buckets.get(key);
  if (!bucket || now >= bucket.resetAt) {
    bucket = { count: 0, resetAt: now + windowMs };
    buckets.set(key, bucket);
  }
  return ++bucket.count > max;
}

function dashed(id) {
  return `${id.slice(0, 8)}-${id.slice(8, 12)}-${id.slice(12, 16)}-${id.slice(16, 20)}-${id.slice(20)}`.toLowerCase();
}

async function login(body, ip) {
  if (limited(`login:${ip}`, 10, 60_000)) return [429, { error: "slow down" }];
  const { name, serverId } = body;
  if (typeof name !== "string" || !/^\w{1,16}$/.test(name)) return [400, { error: "bad name" }];
  if (typeof serverId !== "string" || !/^[A-Za-z]{32}$/.test(serverId)) return [400, { error: "bad serverId" }];
  if (usedServerIds.has(serverId)) return [401, { error: "serverId already used" }];
  usedServerIds.set(serverId, Date.now() + SERVER_ID_TTL_MS);

  const url = `https://sessionserver.mojang.com/session/minecraft/hasJoined?username=${encodeURIComponent(name)}&serverId=${serverId}`;
  let response, profile;
  try {
    response = await fetch(url, { signal: AbortSignal.timeout(10_000) });
    if (response.status !== 200) return [401, { error: "session not verified" }];
    profile = await response.json();
  } catch (e) {
    // Mojang down or slow: say so rather than log a stack trace for every login meanwhile.
    console.warn(`Couldn't check a login with Mojang: ${e}`);
    return [502, { error: "couldn't reach Mojang" }];
  }
  if (typeof profile?.id !== "string" || !/^[0-9a-fA-F]{32}$/.test(profile.id)) return [502, { error: "bad Mojang response" }];

  const uuid = dashed(profile.id);
  const now = Date.now();
  const player = players.get(uuid) ?? { first: now };
  player.name = typeof profile.name === "string" ? profile.name.slice(0, 16) : name;
  player.last = now;
  players.set(uuid, player);
  savePlayers();

  const token = randomBytes(32).toString("base64url");
  tokens.set(token, { uuid, expires: Date.now() + TOKEN_TTL_MS });
  return [200, { token, uuid, expiresIn: TOKEN_TTL_MS / 1000 }];
}

function sync(session, body, ua) {
  if (limited(`sync:${session.uuid}`, 30, 60_000)) return [429, { error: "slow down" }];
  const clients = Array.isArray(body.clients)
    ? [...new Set(body.clients.filter((id) => CLIENT_IDS.has(id)))]
    : [];
  const health = readHealth(body.health);
  if (health) recordProblems(session.uuid, health, ua);
  presence.set(session.uuid, { clients, showTag: body.showTag === true, health, expires: Date.now() + PRESENCE_TTL_MS });
  rememberClients(session.uuid, clients);
  rememberVersion(session.uuid, ua);
  if (body.seen && typeof body.seen === "object" && !Array.isArray(body.seen)) recordSightings(session.uuid, body.seen);

  const users = {};
  const tags = {};
  if (Array.isArray(body.lookup)) {
    const now = Date.now();
    for (const raw of body.lookup.slice(0, MAX_LOOKUP)) {
      if (typeof raw !== "string") continue;
      const uuid = raw.toLowerCase();
      if (!UUID_RE.test(uuid)) continue;
      const entry = presence.get(uuid);
      if (!entry || entry.expires <= now) continue;
      users[uuid] = entry.clients;
      if (showsTag(entry)) tags[uuid] = tagColor(uuid);
    }
  }
  return [200, { users, tags }];
}

// Adds the clients a player reports to the ones they've ever used ("none" for no other client).
function rememberClients(uuid, clients) {
  const player = players.get(uuid);
  if (!player) return;
  const used = new Set(player.clients ?? []);
  const before = used.size;
  for (const id of clients.length ? clients : ["none"]) used.add(id);
  if (used.size !== before) {
    player.clients = [...used].sort();
    savePlayers();
  }
}

// The versions in "ClientTag/1.2.16 (Minecraft 1.21.8; Fabric)" or "luka/5.1.0 (Minecraft 1.8.9)", or null for any other User-Agent.
function versions(ua) {
  const match = /^(ClientTag|luka)\/(\S{1,40}) \(Minecraft ([^;()]{1,40})[;)]/i.exec(ua ?? "");
  return match && { mod: /^luka$/i.test(match[1]) ? `Luka ${match[2]}` : match[2], minecraft: match[3] };
}

// A sync's health, with only clients we know and errors cut to size; null if it has none (older
// versions of the mod, or reporting turned off).
function readHealth(raw) {
  if (!raw || typeof raw !== "object") return null;
  const failing = {};
  if (raw.failing && typeof raw.failing === "object") {
    for (const id of CLIENT_IDS) {
      const problem = Object.hasOwn(raw.failing, id) ? raw.failing[id] : null;
      if (!problem || typeof problem !== "object") continue;
      const error = String(typeof problem.error === "string" ? problem.error : "").replace(/[\x00-\x1f\x7f]+/g, " ").trim().slice(0, 200);
      failing[id] = { error: error || "unknown error", forMs: Number.isFinite(problem.forMs) ? Math.max(0, problem.forMs) : 0 };
    }
  }
  const ok = Array.isArray(raw.ok) ? [...new Set(raw.ok.filter((id) => CLIENT_IDS.has(id) && !failing[id]))] : [];
  return { ok, failing };
}

function recordProblems(uuid, health, ua) {
  const now = Date.now();
  const from = versions(ua);
  for (const [id, { error, forMs }] of Object.entries(health.failing)) {
    const key = `${id}\n${error}`;
    let problem = problems.get(key);
    if (!problem) {
      // Forget the oldest rather than grow forever on errors that are never the same twice.
      if (problems.size >= MAX_PROBLEMS) problems.delete(problems.keys().next().value);
      problem = { id, error, first: now, users: new Set(), versions: new Set() };
      problems.set(key, problem);
    }
    problem.first = Math.min(problem.first, now - Math.min(forMs, 24 * 60 * 60 * 1000));
    problem.last = now;
    problem.users.add(uuid);
    if (from && problem.versions.size < 50) problem.versions.add(`${from.mod} on ${from.minecraft}`);
  }
}

// Per client, how many live users its lookups work and fail for right now.
function healthCounts(now) {
  const counts = {};
  for (const { health, expires } of presence.values()) {
    if (!health || expires <= now) continue;
    for (const id of health.ok) (counts[id] ??= { ok: 0, failing: 0 }).ok++;
    for (const id of Object.keys(health.failing)) (counts[id] ??= { ok: 0, failing: 0 }).failing++;
  }
  return counts;
}

// Every error reported since startup, those failing for someone right now first.
function problemList(now) {
  const live = new Map();
  for (const { health, expires } of presence.values()) {
    if (!health || expires <= now) continue;
    for (const [id, { error }] of Object.entries(health.failing)) live.set(`${id}\n${error}`, (live.get(`${id}\n${error}`) ?? 0) + 1);
  }
  return [...problems].map(([key, p]) => ({ ...p, users: p.users.size, versions: [...p.versions].sort(), now: live.get(key) ?? 0 }))
    .sort((x, y) => y.now - x.now || y.last - x.last);
}

// The Minecraft version a player is on (or was last).
function rememberVersion(uuid, ua) {
  const player = players.get(uuid);
  const version = versions(ua)?.minecraft;
  if (!player || !version || version === "unknown" || version === player.version) return;
  player.version = version;
  savePlayers();
}

// What a ClientTag user spotted other players on. ClientTag users are skipped: they report their
// own clients, and the tags others see on them are mostly ClientTag's doing.
function recordSightings(reporter, reported) {
  const now = Date.now();
  let changed = false;
  for (const [raw, ids] of Object.entries(reported).slice(0, MAX_LOOKUP)) {
    const uuid = raw.toLowerCase();
    if (!UUID_RE.test(uuid) || uuid === reporter || !Array.isArray(ids) || players.has(uuid)) continue;
    // Only players seen on a client we know count; not being seen on one says nothing.
    const clients = [...new Set(ids.filter((id) => CLIENT_IDS.has(id)))].sort();
    if (!clients.length) continue;
    sightings.set(uuid, { clients, expires: now + SIGHTING_TTL_MS });

    const hash = seenHash(uuid);
    const known = seen.players.get(hash);
    if (!known && seen.players.size >= MAX_SEEN_PLAYERS) continue;
    const all = new Set(known ?? []);
    const before = all.size;
    for (const id of clients) all.add(id);
    if (all.size !== before) {
      seen.players.set(hash, [...all].sort());
      changed = true;
    }
  }
  if (changed) saveSeen();
}

function authenticate(req) {
  const header = req.headers.authorization ?? "";
  const token = header.startsWith("Bearer ") ? header.slice(7) : null;
  const session = token && tokens.get(token);
  if (!session || session.expires <= Date.now()) return null;
  return session;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY) {
        reject(new Error("too large"));
        req.destroy();
      } else {
        chunks.push(chunk);
      }
    });
    req.on("end", () => {
      try {
        const text = Buffer.concat(chunks).toString("utf8");
        resolve(text ? JSON.parse(text) : {});
      } catch (e) {
        reject(e);
      }
    });
    req.on("error", reject);
  });
}

function send(res, status, body, headers = {}) {
  const text = JSON.stringify(body);
  res.writeHead(status, { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(text), ...headers });
  res.end(text);
}

const server = createServer(async (req, res) => {
  const viaTunnel = TRUSTED_PROXIES.has(req.socket.remoteAddress);
  const ip = String((TRUST_CF && viaTunnel && req.headers["cf-connecting-ip"]) || req.socket.remoteAddress).slice(0, 64);
  const path = (req.url ?? "/").split("?")[0];
  const start = Date.now();
  let uuid = null; // who sent it, once we know
  const endpoint = `${req.method} ${path}`;
  const isAdminPage = ADMIN_ENDPOINTS.has(endpoint);
  // Trimmed so an exact limit, whose text is trimmed too, still matches after the cut.
  const ua = String(req.headers["user-agent"] || "(none)").slice(0, MAX_UA).trim();
  // This machine's own health checks, such as deploy.ps1's. Anything through the tunnel has a CF-Connecting-IP.
  const ownHealthCheck = endpoint === "GET /health" && viaTunnel && !req.headers["cf-connecting-ip"];
  // Everything but the admin page itself goes in the request log - by User-Agent, not by player.
  if (!isAdminPage) {
    res.on("finish", () => {
      const entry = {
        time: start,
        method: String(req.method).slice(0, 10),
        path: path.slice(0, 200),
        status: res.statusCode,
        ms: Date.now() - start,
        ua,
      };
      record(entry, uuid);
      const known = ENDPOINTS.has(endpoint);
      if (!known) recordUnknown(entry);
      // Browsers ask for the icon by themselves, even at the admin login, which would list the admin.
      if (!ownHealthCheck && path !== "/favicon.ico") recordVisitor(entry, ip, known, uuid !== null);
    });
  }
  try {
    const session = authenticate(req);
    // Never the admin page, so a limit or block can't lock the admin out, nor this machine's own health checks
    // (deploy.ps1 rolls back if they fail).
    if (!isAdminPage && !ownHealthCheck) {
      const from = network(ip);
      const block = blocks.get(from);
      if (block) {
        block.refused++;
        block.last = start;
        return send(res, 403, { error: "blocked" });
      }
      const wait = agentLimited(ua);
      if (wait) return send(res, 429, { error: "slow down" }, { "Retry-After": wait });
      // Signed-in syncs have their own limit, per player.
      if ((!session || !ENDPOINTS.has(endpoint)) && limited(`anon:${from}`, ANON_PER_MINUTE, 60_000)) {
        return send(res, 429, { error: "slow down" }, { "Retry-After": 60 });
      }
    }
    if (!isAdminPage && !ENDPOINTS.has(endpoint)) return send(res, 404, { error: "not found" });
    if (req.method === "GET" && (path === "/admin" || path === "/admin/api" || path === "/admin/history")) return admin(req, res, path, ip);
    if (req.method === "POST" && path === "/admin/color") return await adminColor(req, res, ip);
    if (req.method === "POST" && path === "/admin/limit") return await adminLimit(req, res, ip);
    if (req.method === "POST" && path === "/admin/block") return await adminBlock(req, res, ip);
    if (req.method === "GET" && path === "/health") return send(res, 200, { ok: true });
    if (req.method !== "POST") return send(res, 404, { error: "not found" });

    let body;
    try {
      body = await readBody(req);
    } catch {
      return send(res, 400, { error: "bad body" });
    }
    if (typeof body !== "object" || body === null) return send(res, 400, { error: "bad body" });

    if (path === "/v1/login") {
      const [status, reply] = await login(body, ip);
      if (status === 200) uuid = reply.uuid;
      return send(res, status, reply);
    }

    if (!session) return send(res, 401, { error: "unauthorized" });
    uuid = session.uuid;
    if (path === "/v1/sync") return send(res, ...sync(session, body, req.headers["user-agent"]));
    if (path === "/v1/leave") {
      presence.delete(session.uuid);
      return send(res, 200, {});
    }
    return send(res, 404, { error: "not found" });
  } catch (e) {
    console.error(`${req.method} ${req.url} failed:`, e);
    if (!res.headersSent) send(res, 500, { error: "internal error" });
  }
});

// Drop everything that has expired once a minute.
setInterval(() => {
  const now = Date.now();
  for (const map of [tokens, presence, sightings]) {
    for (const [key, value] of map) if (value.expires <= now) map.delete(key);
  }
  for (const [key, expires] of usedServerIds) if (expires <= now) usedServerIds.delete(key);
  for (const [ip, last] of verifiedIps) if (now - last > VERIFIED_TTL_MS) verifiedIps.delete(ip);
  for (const [key, visitor] of visitors) {
    if (now - visitor.last <= (isListed(visitor) ? VISITOR_TTL_MS : UNLISTED_TTL_MS)) continue;
    visitors.delete(key);
    saveVisitors();
  }
  for (const [key, bucket] of buckets) if (bucket.resetAt <= now) buckets.delete(key);
}, 60_000).unref();

// Samples line up on the clock (:00, :05, ...) so restarts don't shift the graph.
setTimeout(() => {
  takeSample();
  setInterval(takeSample, SAMPLE_MS).unref();
}, SAMPLE_MS - (Date.now() % SAMPLE_MS)).unref();

// pm2 restarts with SIGINT: write out what's still waiting on a save timer before going.
for (const signal of ["SIGINT", "SIGTERM"]) {
  process.once(signal, () => {
    if (playersSaveTimer) writePlayers();
    if (seenSaveTimer) writeSeen();
    if (visitorsSaveTimer) writeVisitors();
    process.exit(0);
  });
}

server.listen(PORT, HOST, () => {
  console.log(`ClientTag server listening on http://${HOST}:${PORT}`);
  if (!ADMIN_PASSWORD) console.log("Set ADMIN_PASSWORD to turn on the /admin page.");
});
