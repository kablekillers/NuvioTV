import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";
import { registerDevice } from "../src/store.js";
import { emailReport, reportEmail } from "../src/email.js";
import { createD1 } from "./d1-shim.mjs";

const report = {
  code: "KK-7F3QX2", kind: "crash", account_email: "kablekillers6@gmail.com", device_name: "Pixel\n8",
  model: "Pixel 8", platform: "android", app_version: "0.9.7", created_at: 1764540000,
  text: "java.lang.IllegalStateException <script>alert(1)</script>",
};

test("the email is plain text to the owner, from the Resend test sender by default", () => {
  const email = reportEmail(report, {}, "https://kk-backup.test");
  assert.deepEqual(email.to, ["kablekillers6@gmail.com"]);
  assert.equal(email.from, "Kable Killers Reports <onboarding@resend.dev>");
  assert.equal(email.html, undefined);
  assert.match(email.subject, /crash report KK-7F3QX2/);
  assert.doesNotMatch(email.subject, /\n/);
  assert.match(email.text, /IllegalStateException/);
  assert.match(email.text, /https:\/\/kk-backup\.test\/admin\/report\?code=KK-7F3QX2/);
});

test("no key: nothing is sent", async () => {
  let calls = 0;
  const result = await emailReport(report, {}, "", async () => { calls++; });
  assert.deepEqual(result, { skipped: true });
  assert.equal(calls, 0);
});

test("retries a 500 with the same idempotency key, never a 4xx", async () => {
  const keys = [];
  let n = 0;
  const flaky = async (_url, init) => {
    keys.push(init.headers["Idempotency-Key"]);
    return n++ === 0 ? new Response("", { status: 500 }) : Response.json({ id: "email-1" });
  };
  assert.deepEqual(await emailReport(report, { RESEND_API_KEY: "re_test" }, "", flaky), { sent: true, id: "email-1" });
  assert.deepEqual(keys, ["kk-report-KK-7F3QX2", "kk-report-KK-7F3QX2"]);

  let refused = 0;
  const bad = async () => { refused++; return new Response("", { status: 422 }); };
  assert.deepEqual(await emailReport(report, { RESEND_API_KEY: "re_test" }, "", bad), { error: 422 });
  assert.equal(refused, 1);
});

test("a report sent from a phone is emailed, and the phone still gets its code", async () => {
  const env = { DB: createD1(), ALLOWED_ACCOUNTS: "kablekillers6@gmail.com", RESEND_API_KEY: "re_test" };
  const { key } = await registerDevice(env.DB, {
    deviceId: "phone-0001", presentedKey: null, email: "kablekillers6@gmail.com",
    info: { name: "Pixel", model: "Pixel 8", platform: "android", appVersion: "0.9.7" }, country: "US",
  });
  const sent = [];
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => { sent.push({ url, body: JSON.parse(init.body) }); return Response.json({ id: "e1" }); };
  try {
    const response = await worker.fetch(new Request("https://kk-backup.test/v1/report", {
      method: "POST",
      headers: { "X-KK-Device-Id": "phone-0001", Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
      body: JSON.stringify({ kind: "report", text: "Stream froze on ESPN", app_version: "0.9.7" }),
    }), env);
    assert.equal(response.status, 200);
    const { code } = await response.json();
    assert.equal(sent.length, 1);
    assert.equal(sent[0].url, "https://api.resend.com/emails");
    assert.match(sent[0].body.subject, new RegExp(`problem report ${code}`));
    assert.match(sent[0].body.text, /Stream froze on ESPN/);
  } finally {
    globalThis.fetch = realFetch;
  }
});
