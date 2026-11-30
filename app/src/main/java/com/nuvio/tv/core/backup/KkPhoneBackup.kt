package com.nuvio.tv.core.backup

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.nuvio.tv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Back up this TV to your phone" / "Restore from your phone" (idea from Nuvio KE's Spec 101 phone
 * backups, GPL-3.0). Saves this TV's own profiles and settings, including the profiles kept only on
 * this device, Continue Watching and filters, as one file the phone downloads over home Wi-Fi.
 * Sign-ins, device keys and the VPN never go in it, so a restore never copies another device's
 * identity. A restore is staged and applied on the next start, before anything opens those files.
 */
object KkPhoneBackup {
    private const val TAG = "KkPhoneBackup"
    private const val FORMAT = "kable-killers-tv-backup"
    private const val PENDING_DIR = "kk_restore_pending"

    /** Files that identify this device or its sign-ins, or only make sense on it right now. */
    private val SKIP = Regex(
        "(?i)(auth|session|token|credential|supabase|member_access|kk_backup|vpn|sentry|debug|onboarding|" +
            "startup_sync|start_guard|external_playback_pending|stream_link_cache|pending_mutations|lock_state|crash|" +
            "WebView|google|firebase|com\\.|androidx|_tmp|\\.tmp|\\.bak)"
    )

    private fun dirs(context: Context): Map<String, File> = mapOf(
        "datastore" to File(context.filesDir, "datastore"),
        "shared_prefs" to File(context.applicationInfo.dataDir, "shared_prefs"),
    )

    fun export(context: Context): String {
        val files = JSONArray()
        var count = 0
        for ((dir, folder) in dirs(context)) {
            folder.listFiles()?.filter { it.isFile && !SKIP.containsMatchIn(it.name) && it.length() in 1..(4L * 1024 * 1024) }
                ?.forEach { file ->
                    files.put(
                        JSONObject()
                            .put("dir", dir)
                            .put("name", file.name)
                            .put("data", Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
                    )
                    count++
                }
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", 1)
            .put("app", BuildConfig.APPLICATION_ID)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("created", System.currentTimeMillis())
            .put("count", count)
            .put("files", files)
            .toString()
    }

    /** Checks [text] and stages it for the next start; returns what to tell the phone. Throws on a bad file. */
    fun stageRestore(context: Context, text: String): String {
        val root = JSONObject(text)
        require(root.optString("format") == FORMAT) { "That isn't a Kable Killers TV backup." }
        val files = root.optJSONArray("files") ?: throw IllegalArgumentException("The backup is empty.")
        val pending = File(context.filesDir, PENDING_DIR)
        pending.deleteRecursively()
        var staged = 0
        val known = dirs(context).keys
        for (i in 0 until files.length()) {
            val entry = files.optJSONObject(i) ?: continue
            val dir = entry.optString("dir")
            val name = entry.optString("name")
            if (dir !in known || name.isBlank() || name.contains('/') || name.contains("..") || SKIP.containsMatchIn(name)) continue
            val bytes = Base64.decode(entry.optString("data"), Base64.NO_WRAP)
            val target = File(File(pending, dir).apply { mkdirs() }, name)
            target.writeBytes(bytes)
            staged++
        }
        require(staged > 0) { "Nothing in that backup could be used." }
        val made = root.optLong("created").takeIf { it > 0 }?.let {
            SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US).format(Date(it))
        }
        return "Got it ($staged files${made?.let { " from $it" } ?: ""}). The TV restarts to finish."
    }

    /** Applies a staged restore. Call at the very start of Application.onCreate, before anything opens these files. */
    fun applyPendingRestore(context: Context) {
        val pending = File(context.filesDir, PENDING_DIR)
        if (!pending.isDirectory) return
        runCatching {
            for ((dir, folder) in dirs(context)) {
                val staged = File(pending, dir).listFiles() ?: continue
                folder.mkdirs()
                for (file in staged) {
                    val target = File(folder, file.name)
                    file.copyTo(target, overwrite = true)
                }
            }
            Log.i(TAG, "Restore applied")
        }.onFailure { Log.e(TAG, "Restore failed", it) }
        pending.deleteRecursively()
    }

    /** Restarts the app so the staged restore is applied. */
    fun restartApp(context: Context) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            val launch = app.packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
                ?: app.packageManager.getLaunchIntentForPackage(app.packageName)
            launch?.component?.let { app.startActivity(Intent.makeRestartActivityTask(it)) }
            Runtime.getRuntime().exit(0)
        }, 1_500)
    }

    fun fileName(): String = "kable-killers-tv-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".json"
}

/** Serves the backup file to a phone on the same Wi-Fi while the dialog is open (random address). */
object KkBackupDownloadServer {
    class Handle(val url: String, private val socket: ServerSocket) {
        fun stop() { runCatching { socket.close() } }
    }

    fun start(fileName: String, body: () -> String): Handle? {
        val ip = localAddress() ?: return null
        val server = (8696..8705).firstNotNullOfOrNull { runCatching { ServerSocket(it) }.getOrNull() }
            ?: runCatching { ServerSocket(0) }.getOrNull() ?: return null
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        val token = (1..8).map { chars[random.nextInt(chars.length)] }.joinToString("")
        Thread {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: Exception) { break }
                Thread { serve(client, token, fileName, body) }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; name = "kk-backup-download"; start() }
        return Handle("http://$ip:${server.localPort}/$token", server)
    }

    private fun serve(client: Socket, token: String, fileName: String, body: () -> String) = client.use { socket ->
        runCatching {
            socket.soTimeout = 15_000
            val line = socket.getInputStream().bufferedReader().readLine() ?: return@runCatching
            val path = line.split(' ').getOrNull(1)?.trim('/') ?: ""
            val out = socket.getOutputStream()
            fun send(status: String, type: String, bytes: ByteArray, extra: String = "") {
                out.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n$extra" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                out.write(bytes)
                out.flush()
            }
            when (path) {
                token -> send("200 OK", "text/html; charset=utf-8", page(token, fileName).toByteArray())
                "$token/file" -> send(
                    "200 OK", "application/json", body().toByteArray(),
                    "Content-Disposition: attachment; filename=\"$fileName\"\r\n"
                )
                else -> send("404 Not Found", "text/plain", "Not found".toByteArray())
            }
        }
    }

    private fun page(token: String, fileName: String) = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Kable Killers TV backup</title>
<style>body{margin:0;background:#0b0b0d;color:#f2f0ea;font:17px/1.5 system-ui,sans-serif;padding:28px}
a{display:inline-block;margin-top:18px;padding:14px 22px;border-radius:12px;background:#d4af37;color:#000;font-weight:700;text-decoration:none}
p{color:#a19d93}</style></head><body><h2>Kable Killers TV backup</h2>
<p>Saves this TV's profiles and settings. Keep the file somewhere safe (Google Drive, Files). To put it back, choose
"Restore this TV from your phone" on the TV.</p><a href="/$token/file" download="$fileName">Download backup</a></body></html>"""

    private fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
