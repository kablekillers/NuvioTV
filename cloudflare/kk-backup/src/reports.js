// Diagnostic reports (idea from Nuvio KE's report codes, Spec 116): a signed-in TV or phone sends
// a scrubbed report and gets a short code ("KK-7F3QX2") the customer reads out to the owner. The
// owner opens it on /admin. Reports expire after 30 days; a device may send 10 a day.

import { cleanText, now } from "./util.js";

const ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"; // no 0/O, 1/I/L
const MAX_TEXT = 200 * 1024;
const KEEP_SECONDS = 30 * 24 * 60 * 60;
const PER_DEVICE_PER_DAY = 10;

export function newCode() {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  return "KK-" + [...bytes].map((b) => ALPHABET[b % ALPHABET.length]).join("");
}

export const isReportCode = (value) => typeof value === "string" && /^KK-[2-9A-HJKMNP-Z]{6}$/.test(value);

export async function saveReport(db, device, body) {
  const text = typeof body.text === "string" ? body.text.slice(0, MAX_TEXT) : "";
  if (!text.trim()) return { error: "Empty report", status: 400 };
  const at = now();
  await db.prepare("DELETE FROM reports WHERE created_at < ?").bind(at - KEEP_SECONDS).run();
  const recent = await db.prepare("SELECT COUNT(*) AS n FROM reports WHERE device_id = ? AND created_at > ?")
    .bind(device.id, at - 86400).first();
  if ((recent?.n ?? 0) >= PER_DEVICE_PER_DAY) return { error: "Too many reports today. Try again tomorrow.", status: 429 };
  for (let attempt = 0; attempt < 5; attempt++) {
    const code = newCode();
    const result = await db.prepare(
      `INSERT OR IGNORE INTO reports (code, device_id, account_email, device_name, model, platform, app_version, kind, created_at, text)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      code, device.id, device.account_email, device.name ?? null, device.model ?? null, device.platform ?? null,
      cleanText(body.app_version, 40) ?? device.app_version ?? null, cleanText(body.kind, 30) ?? "report", at, text,
    ).run();
    if (result.meta?.changes) return { code };
  }
  return { error: "Could not save the report", status: 500 };
}

export async function listReports(db, limit = 50) {
  const { results } = await db.prepare(
    `SELECT code, device_id, account_email, device_name, model, platform, app_version, kind, created_at, length(text) AS size
     FROM reports ORDER BY created_at DESC LIMIT ?`
  ).bind(limit).all();
  return results ?? [];
}

export async function getReport(db, code) {
  if (!isReportCode(code)) return null;
  return db.prepare("SELECT * FROM reports WHERE code = ?").bind(code).first();
}

export async function deleteReport(db, code) {
  if (!isReportCode(code)) return;
  await db.prepare("DELETE FROM reports WHERE code = ?").bind(code).run();
}
