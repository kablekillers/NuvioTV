import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";
import { registerDevice } from "../src/store.js";
import { flatten, summarize } from "../src/yahoo.js";
import { createD1 } from "./d1-shim.mjs";

const setup = () => ({
  DB: createD1(), ALLOWED_ACCOUNTS: "kablekillers6@gmail.com",
  YAHOO_CLIENT_ID: "client-id-123", YAHOO_CLIENT_SECRET: "client-secret-456",
});

async function device(env, id) {
  const { key } = await registerDevice(env.DB, {
    deviceId: id, presentedKey: null, email: "kablekillers6@gmail.com",
    info: { name: "Living room", model: "onn 4K", platform: "tv", appVersion: "1.1.28" }, country: "US",
  });
  return { id, key };
}

const call = (env, d, method, path, body) => worker.fetch(new Request(`https://kk-backup.test${path}`, {
  method,
  headers: { "X-KK-Device-Id": d.id, Authorization: `Bearer ${d.key}`, "Content-Type": "application/json" },
  body: body ? JSON.stringify(body) : undefined,
}), env);

test("QR sign-in: start, phone goes to Yahoo, callback links only that TV", async (t) => {
  const env = setup();
  const tv = await device(env, "tv-device-0001");
  const other = await device(env, "tv-device-0002");
  const start = await (await call(env, tv, "POST", "/v1/yahoo/start")).json();
  assert.match(start.url, /^https:\/\/kk-backup\.test\/yahoo\/go\/[0-9a-f]{32}$/);

  const go = await worker.fetch(new Request(start.url), env);
  assert.equal(go.status, 302);
  const auth = new URL(go.headers.get("Location"));
  assert.equal(auth.host, "api.login.yahoo.com");
  assert.equal(auth.searchParams.get("redirect_uri"), "https://kk-backup.test/v1/yahoo/callback");
  assert.equal(auth.searchParams.get("state"), start.state);
  assert.equal(auth.searchParams.get("scope"), "fspt-r");

  assert.equal((await (await call(env, tv, "POST", "/v1/yahoo/poll", { state: start.state })).json()).status, "waiting");

  const realFetch = globalThis.fetch;
  t.after(() => { globalThis.fetch = realFetch; });
  globalThis.fetch = async (input, init) => {
    assert.equal(String(input), "https://api.login.yahoo.com/oauth2/get_token");
    assert.equal(init.headers.Authorization, `Basic ${btoa("client-id-123:client-secret-456")}`);
    assert.match(String(init.body), /grant_type=authorization_code/);
    return new Response(JSON.stringify({ access_token: "a1", refresh_token: "r1", expires_in: 3600 }), { status: 200 });
  };
  const cb = await worker.fetch(new Request(`https://kk-backup.test/v1/yahoo/callback?code=abc&state=${start.state}`), env);
  assert.equal(cb.status, 200);
  assert.match(await cb.text(), /Yahoo connected/);

  assert.equal((await (await call(env, tv, "POST", "/v1/yahoo/poll", { state: start.state })).json()).status, "connected");
  assert.equal((await (await call(env, other, "POST", "/v1/yahoo/poll", { state: start.state })).json()).status, "expired");
  assert.ok(await env.DB.prepare("SELECT 1 FROM yahoo_links WHERE device_id = ?").bind(tv.id).first());
  assert.equal(await env.DB.prepare("SELECT 1 FROM yahoo_links WHERE device_id = ?").bind(other.id).first(), null);

  const used = await worker.fetch(new Request(start.url), env);
  assert.equal(used.status, 410);
  const summary = await (await call(env, other, "GET", "/v1/yahoo/summary")).json();
  assert.equal(summary.connected, false);
});

test("unknown devices can't start, and a bad state is refused", async () => {
  const env = setup();
  const fake = { id: "tv-device-9999", key: "nope" };
  assert.equal((await call(env, fake, "POST", "/v1/yahoo/start")).status, 401);
  const cb = await worker.fetch(new Request("https://kk-backup.test/v1/yahoo/callback?code=x&state=deadbeef"), env);
  assert.equal(cb.status, 410);
});

test("Yahoo's nested JSON is flattened and summarized", () => {
  const team = (key, name, points, projected, extra = {}) => ({
    team: [[{ team_key: key }, { team_id: key.slice(-1) }, { name }, [], { team_logos: [{ team_logo: { size: "large", url: `https://logo/${name}` } }] }],
      { team_points: { coverage_type: "week", week: "14", total: points } },
      { team_projected_points: { total: projected } }, extra],
  });
  const scoreboard = flatten({
    league: [{ league_key: "449.l.1", name: "Office League", current_week: "14", season: "2026" },
      { scoreboard: { 0: { matchups: { count: 1, 0: { matchup: { week: "14", status: "midevent", 0: { teams: {
        count: 2, 0: team("449.l.1.t.3", "Mine", "88.5", "120.1"), 1: team("449.l.1.t.7", "Them", "91.2", "110.0"),
      } } } } } }, week: "14" } }],
  });
  const roster = flatten({
    team: [[{ team_key: "449.l.1.t.3" }, { name: "Mine" }], { roster: { coverage_type: "week", week: "14", 0: { players: {
      count: 1, 0: { player: [[{ player_key: "449.p.1" }, { name: { full: "Josh Allen" } }, { editorial_team_abbr: "Buf" },
        { display_position: "QB" }, { status: "Q" }, { bye_weeks: { week: "7" } }],
      { selected_position: [{ coverage_type: "week" }, { position: "QB" }] }, { player_points: { total: "24.3" } }] },
    } } } }],
  });
  const standings = flatten({
    league: [{ league_key: "449.l.1" }, { standings: [{ teams: { count: 2,
      0: { team: [[{ team_key: "449.l.1.t.7" }, { name: "Them" }], { team_standings: { rank: "1", outcome_totals: { wins: "10", losses: "3", ties: 0 }, points_for: "1500" } }] },
      1: { team: [[{ team_key: "449.l.1.t.3" }, { name: "Mine" }], { team_standings: { rank: "4", outcome_totals: { wins: "7", losses: "6", ties: 0 }, points_for: "1400" } }] },
    } }] }],
  });
  const s = summarize({
    teams: [{ team_key: "449.l.1.t.3", name: "Mine" }],
    league: scoreboard.league, roster: roster.team, standings: standings.league, teamKey: "449.l.1.t.3",
  });
  assert.equal(s.league.name, "Office League");
  assert.equal(s.league.week, 14);
  assert.equal(s.matchup.me.points, 88.5);
  assert.equal(s.matchup.opponent.name, "Them");
  assert.equal(s.matchup.opponent.logo, "https://logo/Them");
  assert.deepEqual(s.roster[0], {
    name: "Josh Allen", slot: "QB", position: "QB", team: "Buf", status: "Q", injury: null, bye: 7,
    points: 24.3, projected: null, headshot: null,
  });
  assert.deepEqual(s.standings.map((r) => [r.rank, r.name, r.mine]), [[1, "Them", false], [4, "Mine", true]]);
});

test("a failing Yahoo path is named in the 502", async (t) => {
  const env = setup();
  const tv = await device(env, "tv-device-0003");
  await env.DB.prepare("INSERT INTO yahoo_links (device_id, refresh_token, access_token, access_expires_at, connected_at) VALUES (?, 'r', 'a', ?, 1)")
    .bind(tv.id, Math.floor(Date.now() / 1000) + 3000).run();
  const realFetch = globalThis.fetch;
  const realError = console.error;
  t.after(() => { globalThis.fetch = realFetch; console.error = realError; });
  console.error = () => {};
  globalThis.fetch = async () => new Response(
    '<?xml version="1.0"?><error><description>This application is not authorized to perform this action</description></error>',
    { status: 403 });
  const response = await call(env, tv, "GET", "/v1/yahoo/summary");
  assert.equal(response.status, 502);
  const body = await response.json();
  assert.match(body.error, /not authorized/);
  assert.match(body.error, /403 on users;use_login=1\/games;game_keys=nfl\/teams/);
});
