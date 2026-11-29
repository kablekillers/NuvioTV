// Guards against Error 1102 (Worker exceeded CPU): the full Profile 1 copy must not be
// parsed just to find out where it came from, and big uploads must stay one round trip.
import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";
import { getCurrent, originOf } from "../src/store.js";
import { addConfigs } from "../src/vpn.js";
import { createD1 } from "./d1-shim.mjs";

const AUTH = { Authorization: `Basic ${btoa("owner:owner-password-1")}` };

test("origin is read from the start of the copy without the full setup", () => {
  const big = { schema: "kk-backup-v1", origin: "device", surfaces: { addons: "x".repeat(500000) } };
  assert.equal(originOf({ payload_head: JSON.stringify(big).slice(0, 200) }), "device");
  assert.equal(originOf({ payload: JSON.stringify({ ...big, origin: "nuvio" }) }), "nuvio");
  assert.equal(originOf({ payload: JSON.stringify({ origin: "device", schema: "old-order" }) }), "device");
  assert.equal(originOf({ payload_head: "not json" }), "nuvio");
  assert.equal(originOf(null), null);
});

test("getCurrent only loads the whole copy when asked", async () => {
  const db = createD1();
  const payload = JSON.stringify({ schema: "kk-backup-v1", origin: "device", surfaces: { pad: "y".repeat(5000) } });
  await db.prepare(`INSERT INTO snapshots (account_email, nuvio_user_id, sha256, payload, summary, created_at, source_device_id, suspicious)
    VALUES ('a@b.c', 'u', 'h', ?, '{}', 1, 'd', 0)`).bind(payload).run();
  await db.prepare(`INSERT INTO current_snapshot (account_email, snapshot_id, updated_at, last_checked_at, locked) VALUES ('a@b.c', 1, 1, 1, 0)`).run();
  const light = await getCurrent(db, "a@b.c");
  assert.equal(light.payload, undefined);
  assert.ok(light.payload_head.length <= 200);
  assert.equal(originOf(light), "device");
  const full = await getCurrent(db, "a@b.c", { withPayload: true });
  assert.equal(full.payload, payload);
});

test("a big batch of VPN configs goes in at once, duplicates skipped", async () => {
  const db = createD1();
  const conf = (n) => `[Interface]\nPrivateKey = k${n}=\n[Peer]\nPublicKey = p=\nEndpoint = atl-${n}.wg.ipvanish.com:51820`;
  const many = Array.from({ length: 60 }, (_, i) => conf(i));
  assert.equal(await addConfigs(db, many), 60);
  assert.equal(await addConfigs(db, [...many.slice(0, 5), conf(99)]), 1);
  assert.equal(await addConfigs(db, []), 0);
  const env = { DB: db, ADMIN_PASSWORD: "owner-password-1", ALLOWED_ACCOUNTS: "kablekillers6@gmail.com" };
  const html = await (await worker.fetch(new Request("https://kk-backup.test/admin", { headers: AUTH }), env)).text();
  assert.match(html, /<strong>61<\/strong> configs/);
});
