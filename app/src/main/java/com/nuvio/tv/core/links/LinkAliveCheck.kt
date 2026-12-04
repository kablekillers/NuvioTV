package com.nuvio.tv.core.links

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Ported from Nuvio KE (core/player/LinkAliveCheck.kt, GPL-3.0).
 *
 * Fail-open HEAD check for a remembered stream link: only a positive "gone" answer invalidates
 * it; a network error, timeout, 405 or 429 keeps it, so a flaky check or a host rate limit never
 * blocks playback. Sends the link's own headers so a link that needs them is not misread as gone.
 * Blocking: call off the main thread.
 */
object LinkAliveCheck {
    /** Answers that positively say a remembered link is gone. */
    private val GONE_STATUSES = setOf(400, 401, 403, 404, 410)

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(3, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun isAlive(url: String, headers: Map<String, String> = emptyMap()): Boolean {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return true
        }
        return try {
            val builder = Request.Builder().url(url).head()
            headers.forEach { (name, value) ->
                // Range or Host from a stream's own headers would confuse a HEAD probe.
                if (!name.equals("Range", true) && !name.equals("Host", true) && value.isNotBlank()) {
                    runCatching { builder.header(name, value) }
                }
            }
            client.newCall(builder.build()).execute().use { it.code !in GONE_STATUSES }
        } catch (_: Exception) {
            true
        }
    }
}
