// Built-in VPN config pool. The owner uploads IPVanish WireGuard configs on /admin;
// each device signed in to a covered login gets its own config the first time it
// asks, and keeps it. One config = one key = one device, so connections never fight.

import { sha256Hex, now } from "./util.js";

const MAX_CONFIG_LENGTH = 4096;

/** Splits pasted text or uploaded files into separate WireGuard configs. Returns { configs, rejected }. */
export function parseConfigs(text) {
  const normalized = String(text ?? "").replace(/\r\n?/g, "\n");
  const parts = normalized.split(/(?=^\s*\[Interface\]\s*$)/im).map((p) => p.trim()).filter(Boolean);
  const configs = [];
  let rejected = 0;
  for (const part of parts) {
    if (isValidConfig(part)) configs.push(part);
    else rejected++;
  }
  return { configs, rejected };
}

export function isValidConfig(text) {
  if (typeof text !== "string" || text.length > MAX_CONFIG_LENGTH) return false;
  return /^\s*\[Interface\]\s*$/im.test(text)
    && /^\s*PrivateKey\s*=\s*\S+/im.test(text)
    && /^\s*\[Peer\]\s*$/im.test(text)
    && /^\s*PublicKey\s*=\s*\S+/im.test(text)
    && /^\s*Endpoint\s*=\s*\S+/im.test(text);
}

export function endpointHost(text) {
  const match = /^\s*Endpoint\s*=\s*(\S+)/im.exec(text ?? "");
  if (!match) return null;
  const value = match[1];
  const colon = value.lastIndexOf(":");
  return (colon > 0 ? value.slice(0, colon) : value).replace(/^\[|\]$/g, "") || null;
}

/** Adds configs to the pool, skipping ones already there. Returns how many were added. */
export async function addConfigs(db, configs, at = now()) {
  if (!configs.length) return 0;
  const hashes = await Promise.all(configs.map((config) => sha256Hex(config)));
  const insert = db.prepare(`INSERT OR IGNORE INTO vpn_configs (sha256, config, label, created_at) VALUES (?, ?, ?, ?)`);
  // One round trip for the whole upload instead of one per config.
  const results = await db.batch(configs.map((config, i) => insert.bind(hashes[i], config, endpointHost(config), at)));
  return results.reduce((added, result) => added + (result.meta?.changes ? 1 : 0), 0);
}

// A device that hasn't checked in for this long is treated as gone (wiped, reinstalled or retired:
// it comes back under a new device ID), so its config goes back in the pool.
export const STALE_DEVICE_SECONDS = 30 * 24 * 60 * 60;
// When the pool is empty, a new device may take the config of one that hasn't checked in this long.
export const RECLAIM_WHEN_EMPTY_SECONDS = 7 * 24 * 60 * 60;

const assignFree = (db, deviceId, at) => db.prepare(
  `UPDATE vpn_configs SET device_id = ?, assigned_at = ?
   WHERE id = (SELECT id FROM vpn_configs WHERE device_id IS NULL ORDER BY id LIMIT 1) AND device_id IS NULL`
).bind(deviceId, at).run();

/** Frees every config held by a device that hasn't checked in since `before` (or no longer exists). */
export async function releaseStaleConfigs(db, before) {
  const result = await db.prepare(
    `UPDATE vpn_configs SET device_id = NULL, assigned_at = NULL, delivered_at = NULL
     WHERE device_id IS NOT NULL
       AND device_id NOT IN (SELECT id FROM devices WHERE last_seen_at >= ? AND revoked_at IS NULL)`
  ).bind(before).run();
  return result.meta?.changes ?? 0;
}

/** The device's config, giving it the next free one if it has none. Null when the pool is empty. */
export async function claimConfig(db, deviceId, at = now()) {
  let row = await db.prepare(`SELECT * FROM vpn_configs WHERE device_id = ?`).bind(deviceId).first();
  if (!row) {
    await releaseStaleConfigs(db, at - STALE_DEVICE_SECONDS);
    await assignFree(db, deviceId, at);
    row = await db.prepare(`SELECT * FROM vpn_configs WHERE device_id = ?`).bind(deviceId).first();
  }
  if (!row) {
    // Pool empty: take back the config of the device that has been gone longest (7+ days).
    const freed = await db.prepare(
      `UPDATE vpn_configs SET device_id = NULL, assigned_at = NULL, delivered_at = NULL
       WHERE id = (SELECT v.id FROM vpn_configs v LEFT JOIN devices d ON d.id = v.device_id
                   WHERE v.device_id IS NOT NULL AND v.device_id <> ? AND COALESCE(d.last_seen_at, 0) < ?
                   ORDER BY COALESCE(d.last_seen_at, 0), v.id LIMIT 1)`
    ).bind(deviceId, at - RECLAIM_WHEN_EMPTY_SECONDS).run();
    if (freed.meta?.changes) {
      await assignFree(db, deviceId, at);
      row = await db.prepare(`SELECT * FROM vpn_configs WHERE device_id = ?`).bind(deviceId).first();
    }
  }
  if (!row) return null;
  await db.prepare(`UPDATE vpn_configs SET delivered_at = ? WHERE id = ?`).bind(at, row.id).run();
  return row;
}

export async function listConfigs(db, at = now()) {
  await releaseStaleConfigs(db, at - STALE_DEVICE_SECONDS);
  const { results } = await db.prepare(
    `SELECT v.id, v.label, v.created_at, v.device_id, v.assigned_at, v.delivered_at,
            d.name AS device_name, d.model AS device_model, d.account_email, d.platform, d.last_seen_at
     FROM vpn_configs v LEFT JOIN devices d ON d.id = v.device_id
     ORDER BY (v.device_id IS NULL), v.assigned_at DESC, v.id`
  ).all();
  return results ?? [];
}

/** Frees a config so another device can get it. The old device drops it on its next check. */
export async function releaseConfig(db, id) {
  await db.prepare(`UPDATE vpn_configs SET device_id = NULL, assigned_at = NULL, delivered_at = NULL WHERE id = ?`)
    .bind(id).run();
}

export async function releaseDeviceConfig(db, deviceId) {
  await db.prepare(`UPDATE vpn_configs SET device_id = NULL, assigned_at = NULL, delivered_at = NULL WHERE device_id = ?`)
    .bind(deviceId).run();
}

export async function deleteConfig(db, id) {
  await db.prepare(`DELETE FROM vpn_configs WHERE id = ?`).bind(id).run();
}
