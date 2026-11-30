// Emails each new "Report a problem" / crash report to the owner through Resend.
// Needs the RESEND_API_KEY secret (a sending-only key). Without it, reports are still saved and
// shown on /admin — they just aren't emailed. Report text comes from customers' devices, so it is
// sent as plain text only (never HTML).

const RESEND_URL = "https://api.resend.com/emails";
const DEFAULT_TO = "kablekillers6@gmail.com";
const DEFAULT_FROM = "Kable Killers Reports <onboarding@resend.dev>";
const MAX_EMAIL_TEXT = 60 * 1024;

const oneLine = (value, max = 80) => String(value ?? "").replace(/[\r\n\t]+/g, " ").trim().slice(0, max);

export function reportEmail(report, env, origin) {
  const kind = report.kind === "crash" ? "Crash report" : "Problem report";
  const who = [report.device_name, report.model, report.platform].map((v) => oneLine(v, 40)).filter(Boolean).join(" · ");
  const text = String(report.text ?? "");
  const body = [
    `${kind} ${report.code}`,
    "",
    `Login: ${oneLine(report.account_email) || "unknown"}`,
    `Device: ${who || "unknown"}`,
    `App version: ${oneLine(report.app_version, 40) || "unknown"}`,
    `Sent: ${new Date(report.created_at * 1000).toUTCString()}`,
    origin ? `Open on the owner page: ${origin}/admin/report?code=${report.code}` : null,
    "",
    "----- Report -----",
    text.length > MAX_EMAIL_TEXT ? text.slice(0, MAX_EMAIL_TEXT) + "\n\n[cut short — full report on the owner page]" : text,
  ].filter((line) => line !== null).join("\n");
  return {
    from: env.REPORT_FROM || DEFAULT_FROM,
    to: [env.REPORT_EMAIL || DEFAULT_TO],
    subject: oneLine(`Kable Killers Mobile ${kind.toLowerCase()} ${report.code}${who ? ` — ${who}` : ""}`, 150),
    text: body,
    tags: [{ name: "kind", value: report.kind === "crash" ? "crash" : "report" }],
  };
}

// Sends one report email. Retries only network errors, 429 and 5xx; the report code is the
// idempotency key, so a retry can never send the same report twice.
export async function emailReport(report, env, origin, fetchImpl = fetch) {
  if (!env.RESEND_API_KEY) return { skipped: true };
  const payload = JSON.stringify(reportEmail(report, env, origin));
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      const response = await fetchImpl(RESEND_URL, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${env.RESEND_API_KEY}`,
          "Content-Type": "application/json",
          "Idempotency-Key": `kk-report-${report.code}`,
        },
        body: payload,
      });
      if (response.ok) return { sent: true, id: (await response.json().catch(() => ({}))).id };
      if (response.status !== 429 && response.status < 500) {
        console.error(`Report email ${report.code} refused: HTTP ${response.status}`);
        return { error: response.status };
      }
    } catch (error) {
      if (attempt === 2) console.error(`Report email ${report.code} failed: ${error.message}`);
    }
    await new Promise((resolve) => setTimeout(resolve, 500 * (attempt + 1)));
  }
  return { error: "retries exhausted" };
}
