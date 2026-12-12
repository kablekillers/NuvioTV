import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";
import { registerDevice } from "../src/store.js";
import { isReportCode } from "../src/reports.js";
import { createD1 } from "./d1-shim.mjs";

const AUTH = { Authorization: `Basic ${btoa("owner:owner-password-1")}` };
const setup = () => ({ DB: createD1(), ADMIN_PASSWORD: "owner-password-1", ALLOWED_ACCOUNTS: "kablekillers6@gmail.com" });

async function device(env, id) {
  const { key } = await registerDevice(env.DB, {
    deviceId: id, presentedKey: null, email: "kablekillers6@gmail.com",
    info: { name: "Living room", model: "onn 4K", platform: "tv", appVersion: "1.1.16" }, country: "US",
  });
  return { id, key };
}

const send = (env, d, body) => worker.fetch(new Request("https://kk-backup.test/v1/report", {
  method: "POST",
  headers: { "X-KK-Device-Id": d.id, Authorization: `Bearer ${d.key}`, "Content-Type": "application/json" },
  body: JSON.stringify(body),
}), env);

test("a signed-in device gets a code and the owner can open the report", async () => {
  const env = setup();
  const tv = await device(env, "tv-device-0001");
  const response = await send(env, tv, { text: "crash: java.lang.IllegalStateException", kind: "crash", app_version: "1.1.16" });
  assert.equal(response.status, 200);
  const { code } = await response.json();
  assert.ok(isReportCode(code), code);

  const list = await (await worker.fetch(new Request("https://kk-backup.test/admin", { headers: AUTH }), env)).text();
  assert.match(list, new RegExp(code));
  const page = await (await worker.fetch(new Request(`https://kk-backup.test/admin/report?code=${code}`, { headers: AUTH }), env)).text();
  assert.match(page, /IllegalStateException/);
});

test("unknown devices and empty reports are refused, and a device is capped per day", async () => {
  const env = setup();
  const stranger = { id: "not-registered-1", key: "nope" };
  assert.equal((await send(env, stranger, { text: "hi" })).status, 401);
  const tv = await device(env, "tv-device-0002");
  assert.equal((await send(env, tv, { text: "  " })).status, 400);
  for (let i = 0; i < 10; i++) assert.equal((await send(env, tv, { text: `report ${i}` })).status, 200);
  assert.equal((await send(env, tv, { text: "one more" })).status, 429);
});

test("report pages need the owner password", async () => {
  const env = setup();
  const response = await worker.fetch(new Request("https://kk-backup.test/admin/report?code=KK-ABCDEF"), env);
  assert.equal(response.status, 401);
});
