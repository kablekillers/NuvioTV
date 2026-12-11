// Yahoo Fantasy in the Sports Hub: a TV shows a QR code, the viewer signs in to Yahoo on their
// phone, and this Worker keeps that TV's Yahoo sign-in (the Client Secret never leaves here).
// The TV then asks for a ready-made summary: this week's matchup, the roster with points, and
// the league standings.
//
//   POST /v1/yahoo/start       device key           -> QR link + poll id (15 minutes)
//   GET  /yahoo/go/<state>     (phone, from the QR) -> Yahoo's sign-in page
//   GET  /v1/yahoo/callback    (Yahoo)              -> keeps the sign-in, "Connected" page
//   POST /v1/yahoo/poll        device key + state   -> waiting / connected / failed / expired
//   GET  /v1/yahoo/summary     device key [?team=]  -> matchup, roster, standings
//   POST /v1/yahoo/disconnect  device key           -> forgets this TV's Yahoo sign-in
//
// Secrets: YAHOO_CLIENT_ID, YAHOO_CLIENT_SECRET. Each TV is linked on its own (not the whole
// login), so TVs that share a login never show someone else's team.

import { json, now, randomHex, readJson } from "./util.js";

const STATE_SECONDS = 15 * 60;
const AUTH_URL = "https://api.login.yahoo.com/oauth2/request_auth";
const TOKEN_URL = "https://api.login.yahoo.com/oauth2/get_token";
const API = "https://fantasysports.yahooapis.com/fantasy/v2";

const escapeHtml = (value) => String(value ?? "").replace(/[&<>"']/g, (c) => (
  { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]
));

export const yahooConfigured = (env) => Boolean(env.YAHOO_CLIENT_ID && env.YAHOO_CLIENT_SECRET);
const redirectUri = (env, origin) => env.YAHOO_REDIRECT_URI || `${origin}/v1/yahoo/callback`;

function phonePage(title, body, status = 200) {
  return new Response(`<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>${escapeHtml(title)} · Kable Killers</title>
<style>body{margin:0;background:#0b0b0d;color:#f3f3f3;font:16px/1.5 system-ui,sans-serif}main{max-width:440px;margin:0 auto;padding:28px 18px}
.brand{font-weight:800;letter-spacing:.12em;margin-bottom:18px}.brand span{color:#e9b949}.card{background:#17171b;border:1px solid #2a2a31;border-radius:16px;padding:22px 20px}
h1{font-size:21px;margin:0 0 8px}.ok{color:#5fd38d}.bad{color:#ff6b6b}.muted{color:#a0a0aa;font-size:14px}</style></head>
<body><main><div class="brand">KABLE <span>KILLERS</span></div><div class="card">${body}</div></main></body></html>`, {
    status,
    headers: {
      "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store", "X-Frame-Options": "DENY",
      "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'",
      "Referrer-Policy": "no-referrer",
    },
  });
}

// ---------- Signing in ----------

export async function handleYahooStart(request, env, url, device) {
  if (!yahooConfigured(env)) return json({ error: "Yahoo isn't set up on the server yet" }, 503);
  const at = now();
  await env.DB.prepare("DELETE FROM yahoo_states WHERE created_at < ?").bind(at - STATE_SECONDS * 4).run();
  const state = randomHex(16);
  await env.DB.prepare("INSERT INTO yahoo_states (state, device_id, created_at) VALUES (?, ?, ?)")
    .bind(state, device.id, at).run();
  return json({ ok: true, state, url: `${url.origin}/yahoo/go/${state}`, expires_in: STATE_SECONDS });
}

async function liveState(db, state, at = now()) {
  if (typeof state !== "string" || !/^[0-9a-f]{32}$/.test(state)) return null;
  const row = await db.prepare("SELECT * FROM yahoo_states WHERE state = ?").bind(state).first();
  if (!row || at - row.created_at > STATE_SECONDS) return null;
  return row;
}

export async function handleYahooGo(request, env, url) {
  if (!yahooConfigured(env)) return phonePage("Not set up", `<h1 class="bad">Yahoo isn't set up yet</h1>`, 503);
  const state = url.pathname.slice("/yahoo/go/".length);
  const row = await liveState(env.DB, state);
  if (!row || row.done_at) {
    return phonePage("Expired", `<h1 class="bad">This code has expired</h1><p>Pick "Connect Yahoo" on the TV again for a new one.</p>`, 410);
  }
  const target = new URL(AUTH_URL);
  target.searchParams.set("client_id", env.YAHOO_CLIENT_ID);
  target.searchParams.set("redirect_uri", redirectUri(env, url.origin));
  target.searchParams.set("response_type", "code");
  target.searchParams.set("state", state);
  // Fantasy Sports read access, asked for explicitly so the token carries it.
  target.searchParams.set("scope", "fspt-r");
  return Response.redirect(target.toString(), 302);
}

async function tokenRequest(env, origin, params) {
  const body = new URLSearchParams({ redirect_uri: redirectUri(env, origin), ...params });
  const response = await fetch(TOKEN_URL, {
    method: "POST",
    headers: {
      Authorization: `Basic ${btoa(`${env.YAHOO_CLIENT_ID}:${env.YAHOO_CLIENT_SECRET}`)}`,
      "Content-Type": "application/x-www-form-urlencoded",
      Accept: "application/json",
    },
    body,
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok || !data.access_token) {
    const error = new Error(data.error_description || data.error || `Yahoo sign-in failed (${response.status})`);
    error.yahooError = data.error || null;
    throw error;
  }
  return data;
}

export async function handleYahooCallback(request, env, url) {
  const state = url.searchParams.get("state");
  const row = await liveState(env.DB, state);
  if (!row) return phonePage("Expired", `<h1 class="bad">This sign-in has expired</h1><p>Pick "Connect Yahoo" on the TV again.</p>`, 410);
  const failed = async (message) => {
    await env.DB.prepare("UPDATE yahoo_states SET error = ? WHERE state = ?").bind(message.slice(0, 200), state).run();
    return phonePage("Didn't connect", `<h1 class="bad">Yahoo didn't connect</h1><p>${escapeHtml(message)}</p><p class="muted">Pick "Connect Yahoo" on the TV to try again.</p>`, 400);
  };
  if (url.searchParams.get("error")) return failed(url.searchParams.get("error_description") || "Sign-in was cancelled.");
  const code = url.searchParams.get("code");
  if (!code) return failed("Yahoo didn't send a sign-in code.");
  let tokens;
  try {
    tokens = await tokenRequest(env, url.origin, { grant_type: "authorization_code", code });
  } catch (error) {
    return failed(error.message);
  }
  const at = now();
  await env.DB.batch([
    env.DB.prepare(
      `INSERT INTO yahoo_links (device_id, refresh_token, access_token, access_expires_at, connected_at)
       VALUES (?, ?, ?, ?, ?)
       ON CONFLICT(device_id) DO UPDATE SET refresh_token = excluded.refresh_token, access_token = excluded.access_token,
         access_expires_at = excluded.access_expires_at, connected_at = excluded.connected_at`
    ).bind(row.device_id, tokens.refresh_token, tokens.access_token, at + Number(tokens.expires_in || 3600) - 60, at),
    env.DB.prepare("UPDATE yahoo_states SET done_at = ? WHERE state = ?").bind(at, state),
  ]);
  return phonePage("Connected", `<h1 class="ok">Yahoo connected</h1><p>Your fantasy team shows up in the Sports Hub on your TV in a few seconds.</p><p class="muted">You can close this page.</p>`);
}

export async function handleYahooPoll(request, env, device) {
  const body = await readJson(request);
  const at = now();
  const row = typeof body.state === "string"
    ? await env.DB.prepare("SELECT * FROM yahoo_states WHERE state = ? AND device_id = ?").bind(body.state, device.id).first()
    : null;
  if (!row) return json({ status: "expired" });
  if (row.done_at) return json({ status: "connected" });
  if (row.error) return json({ status: "failed", error: row.error });
  if (at - row.created_at > STATE_SECONDS) return json({ status: "expired" });
  return json({ status: "waiting" });
}

export async function handleYahooDisconnect(request, env, device) {
  await env.DB.prepare("DELETE FROM yahoo_links WHERE device_id = ?").bind(device.id).run();
  return json({ ok: true });
}

// ---------- Reading the league ----------

class YahooSignedOut extends Error {}

async function accessToken(env, origin, link, force = false) {
  if (!force && link.access_token && now() < link.access_expires_at) return link.access_token;
  let tokens;
  try {
    tokens = await tokenRequest(env, origin, { grant_type: "refresh_token", refresh_token: link.refresh_token });
  } catch (error) {
    if (error.yahooError === "invalid_grant" || error.yahooError === "invalid_client") throw new YahooSignedOut(error.message);
    throw error;
  }
  const expires = now() + Number(tokens.expires_in || 3600) - 60;
  await env.DB.prepare(
    "UPDATE yahoo_links SET access_token = ?, access_expires_at = ?, refresh_token = COALESCE(?, refresh_token) WHERE device_id = ?"
  ).bind(tokens.access_token, expires, tokens.refresh_token || null, link.device_id).run();
  link.access_token = tokens.access_token;
  link.access_expires_at = expires;
  return tokens.access_token;
}

/**
 * Yahoo's JSON is XML turned inside out: lists are objects with "0", "1", ... and "count", and a
 * record is an array of one-key objects (sometimes nested). This flattens both, so a team reads
 * as { team_key, name, team_points: { total }, ... } and a list as an array.
 */
export function flatten(value) {
  if (Array.isArray(value)) {
    const out = {};
    for (const item of value) {
      const v = flatten(item);
      if (v && typeof v === "object" && !Array.isArray(v)) Object.assign(out, v);
    }
    return out;
  }
  if (value && typeof value === "object") {
    if ("count" in value && "0" in value) {
      const list = [];
      for (let i = 0; i < Number(value.count); i++) if (i in value) list.push(flatten(value[i]));
      return list;
    }
    const out = {};
    for (const [k, v] of Object.entries(value)) out[k] = flatten(v);
    return out;
  }
  return value;
}

/** A wrapper object Yahoo keys as "0" (scoreboard, matchup, roster, standings): its inside. */
const inner = (o) => (o && typeof o === "object" && !Array.isArray(o) && o["0"] ? { ...o, ...o["0"] } : o || {});
const asList = (v) => (Array.isArray(v) ? v : v ? [v] : []);
const num = (v) => (v == null || v === "" ? null : Number(v));

async function yahooGet(env, origin, link, path) {
  for (let attempt = 0; attempt < 2; attempt++) {
    const token = await accessToken(env, origin, link, attempt > 0);
    const response = await fetch(`${API}/${path}${path.includes("?") ? "&" : "?"}format=json`, {
      headers: { Authorization: `Bearer ${token}`, Accept: "application/json" },
    });
    if (response.status === 401 && attempt === 0) continue;
    if (!response.ok) {
      const text = await response.text().catch(() => "");
      const message = /<description>([^<]+)</.exec(text)?.[1] || /"description"\s*:\s*"([^"]+)"/.exec(text)?.[1];
      const base = path.split("?")[0];
      console.error(`Yahoo Fantasy ${response.status} on ${base}: ${message || "(no description)"}`);
      const error = new Error(`${message || `Yahoo Fantasy answered ${response.status}`} (${response.status} on ${base})`);
      error.status = response.status;
      error.path = base;
      throw error;
    }
    return flatten((await response.json()).fantasy_content || {});
  }
  throw new YahooSignedOut("Yahoo sign-in expired");
}

const logoOf = (team) => asList(team.team_logos).map((l) => l.team_logo?.url).find(Boolean) || null;
const teamSide = (t) => ({
  team_key: t.team_key,
  name: t.name,
  logo: logoOf(t),
  points: num(t.team_points?.total),
  projected: num(t.team_projected_points?.total),
  win_probability: num(t.win_probability),
});

export function summarize({ teams, league, roster, standings, teamKey }) {
  const mine = teams.find((t) => t.team_key === teamKey) || teams[0];
  const scoreboard = inner(league.scoreboard);
  const matchups = asList(scoreboard.matchups).map((m) => inner(m.matchup || m));
  const myMatchup = matchups.find((m) => asList(inner(m).teams).some((t) => (t.team || t).team_key === mine.team_key));
  let matchup = null;
  if (myMatchup) {
    const sides = asList(myMatchup.teams).map((t) => teamSide(t.team || t));
    const me = sides.find((s) => s.team_key === mine.team_key);
    matchup = {
      week: num(myMatchup.week ?? scoreboard.week),
      status: myMatchup.status || null,
      is_playoffs: myMatchup.is_playoffs === "1" || myMatchup.is_playoffs === 1,
      me,
      opponent: sides.find((s) => s !== me) || null,
    };
  }
  const rosterBlock = inner(roster.roster);
  const players = asList(rosterBlock.players).map((p) => p.player || p).map((p) => ({
    name: p.name?.full || p.name?.last || "?",
    slot: p.selected_position?.position || null,
    position: p.display_position || null,
    team: p.editorial_team_abbr || null,
    status: p.status || null,
    injury: p.injury_note || null,
    bye: num(p.bye_weeks?.week),
    points: num(p.player_points?.total),
    projected: num(p.player_projected_points?.total),
    headshot: p.headshot?.url || p.image_url || null,
  }));
  const standingsBlock = inner(standings.standings);
  const table = asList(standingsBlock.teams).map((t) => t.team || t).map((t) => ({
    team_key: t.team_key,
    name: t.name,
    logo: logoOf(t),
    rank: num(t.team_standings?.rank),
    wins: num(t.team_standings?.outcome_totals?.wins) ?? 0,
    losses: num(t.team_standings?.outcome_totals?.losses) ?? 0,
    ties: num(t.team_standings?.outcome_totals?.ties) ?? 0,
    points_for: num(t.team_standings?.points_for),
    mine: t.team_key === mine.team_key,
  })).sort((a, b) => (a.rank ?? 99) - (b.rank ?? 99));
  return {
    connected: true,
    teams: teams.map((t) => ({ team_key: t.team_key, name: t.name, league_name: t.league_name || null })),
    league: { name: league.name || null, week: num(league.current_week ?? scoreboard.week), season: num(league.season) },
    my_team: { team_key: mine.team_key, name: mine.name, logo: logoOf(mine) },
    matchup,
    roster: players,
    standings: table,
  };
}

export async function handleYahooSummary(request, env, url, device) {
  if (!yahooConfigured(env)) return json({ connected: false, reason: "Yahoo isn't set up on the server yet" });
  const link = await env.DB.prepare("SELECT * FROM yahoo_links WHERE device_id = ?").bind(device.id).first();
  if (!link) return json({ connected: false });
  try {
    const sport = /^[a-z]{2,4}$/.test(url.searchParams.get("sport") || "") ? url.searchParams.get("sport") : "nfl";
    const userTeams = await yahooGet(env, url.origin, link, `users;use_login=1/games;game_keys=${sport}/teams`);
    const games = asList(asList(userTeams.users)[0]?.user?.games).map((g) => g.game || g);
    const teams = games.flatMap((g) => asList(g.teams).map((t) => t.team || t)).filter((t) => t.team_key);
    if (!teams.length) return json({ connected: true, teams: [], reason: "No fantasy football team on this Yahoo account this season" });
    const wanted = teams.find((t) => t.team_key === url.searchParams.get("team")) || teams[0];
    const leagueKey = wanted.team_key.split(".t.")[0];
    const [scoreboard, standings] = await Promise.all([
      yahooGet(env, url.origin, link, `league/${leagueKey}/scoreboard`),
      yahooGet(env, url.origin, link, `league/${leagueKey}/standings`),
    ]);
    const league = scoreboard.league || {};
    const week = num(league.current_week ?? inner(league.scoreboard).week);
    const rosterPath = week
      ? `team/${wanted.team_key}/roster;week=${week}/players/stats;type=week;week=${week}`
      : `team/${wanted.team_key}/roster/players/stats`;
    const rosterResponse = await yahooGet(env, url.origin, link, rosterPath);
    for (const t of teams) if (t.team_key.startsWith(leagueKey)) t.league_name = league.name;
    return json(summarize({
      teams, league, roster: rosterResponse.team || {}, standings: standings.league || {}, teamKey: wanted.team_key,
    }));
  } catch (error) {
    if (error instanceof YahooSignedOut) {
      await env.DB.prepare("DELETE FROM yahoo_links WHERE device_id = ?").bind(device.id).run();
      return json({ connected: false, reason: "Yahoo sign-in expired. Connect again." });
    }
    console.error("Yahoo summary failed", error.message);
    return json({ error: error.message || "Yahoo Fantasy didn't answer" }, 502);
  }
}
