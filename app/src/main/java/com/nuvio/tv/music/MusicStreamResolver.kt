package com.nuvio.tv.music

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MimeTypes
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.sharedutils.prefs.GlobalPreferences
import com.liskovsoft.youtubeapi.service.internal.MediaServiceData
import com.nuvio.tv.youtube.AccountScope
import com.nuvio.tv.youtube.YouTubeAccountScopes
import com.nuvio.tv.youtube.YouTubeMpdServer
import java.util.concurrent.ConcurrentHashMap

/** A stream URL for one track, resolved through the YouTube engine this app already ships. */
data class ResolvedMusicStream(
    val videoId: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    /** The addon that served this stream, when it came from one; null for YouTube. */
    val sourceName: String? = null,
    val lookedUpAt: Long = SystemClock.elapsedRealtime()
) {
    /** YouTube's stream links stop working after a few hours. */
    val isFresh: Boolean get() = SystemClock.elapsedRealtime() - lookedUpAt < 20 * 60 * 1000L
}

/**
 * Resolves audio streams for the Music section.
 *
 * The section's catalogue and search results come from BitChord's InnerTube client (the files
 * under `com.music.bitchord`, ported under GPL-3.0). Playback stays on Nuvio's own YouTube
 * engine so the app keeps one sign-in, one set of client fallbacks and the same stream handling
 * as the YouTube section.
 */
object MusicStreamResolver {
    private const val TAG = "MusicStream"
    private const val MAX_CLIENT_SWITCHES = 5
    /** Addon URLs are signed by their server; assume a shorter life than YouTube's. */
    private const val ADDON_STREAM_TTL_MS = 4 * 60 * 1000L

    /**
     * Clients whose plain stream URLs usually answer 403. The engine steps through the others
     * when one of these comes back without playable formats.
     */
    private val BROKEN_CLIENTS = setOf(
        "WEB", "WEB_CREATOR", "WEB_REMIX", "WEB_EMBEDDED_PLAYER", "MWEB",
        "ANDROID_VR", "iOS", "TVHTML5_SIMPLY_EMBEDDED_PLAYER"
    )

    private val cache = ConcurrentHashMap<String, ResolvedMusicStream>()

    /**
     * One YouTube engine serves Music, the YouTube tab and trailers, and a lookup switches its
     * sign-in and client as it goes. Since 1.1.27 poster trailers look up YouTube right away and
     * keep going in the background, and one running alongside a song's lookup could leave the
     * song with nothing to play. Lookups now take turns; trailers never wait for (or hold up)
     * Music: they skip the engine while Music is busy or was used in the last few minutes.
     */
    private val engineLock = java.util.concurrent.locks.ReentrantLock(true)
    @Volatile private var lastMusicUseAt = 0L
    private const val TRAILER_QUIET_AFTER_MUSIC_MS = 5 * 60 * 1000L

    /** Waits up to 8 s for a lookup already running; never forever (one that hangs can't block Music). */
    private inline fun <T> withEngine(block: () -> T): T {
        val locked = runCatching { engineLock.tryLock(8, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)
        try { return block() } finally { if (locked) engineLock.unlock() }
    }

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        appContext = app
        // MediaServiceCore reads its prefs through this singleton, so it must exist first.
        GlobalPreferences.instance(app)
        runCatching { com.nuvio.tv.youtube.YouTubeContentRegion.apply(app) }
        runCatching {
            // VLC's adaptive HLS path crashes on YouTube manifests; same guard as the YouTube tab.
            MediaServiceData.instance().setFormatEnabled(MediaServiceData.FORMATS_EXTENDED_HLS, false)
        }
        YouTubeMpdServer.attach(app.cacheDir)
        initialized = true
    }

    /** A cached, still-valid stream for [videoId], if there is one. */
    fun cached(videoId: String): ResolvedMusicStream? =
        cache[videoId]?.takeIf { stream ->
            val ttl = if (MusicAddonRegistry.isAddonTrack(videoId)) {
                ADDON_STREAM_TTL_MS
            } else {
                20 * 60 * 1000L
            }
            SystemClock.elapsedRealtime() - stream.lookedUpAt < ttl
        }

    /** Blocking; call from an IO dispatcher. */
    fun resolve(videoId: String): ResolvedMusicStream {
        cached(videoId)?.let { return it }
        if (MusicAddonRegistry.isAddonTrack(videoId)) return resolveAddon(videoId)
        lastMusicUseAt = SystemClock.elapsedRealtime()
        val remember = { stream: ResolvedMusicStream ->
            if (cache.size >= 64) cache.clear()
            cache[videoId] = stream
            stream
        }
        val first = runCatching { withEngine { resolveWith(videoId, AccountScope.MUSIC) } }
        first.getOrNull()?.let { return remember(it) }
        val error = first.exceptionOrNull() ?: IllegalStateException("This track can't be played.")
        // YouTube has started refusing Music tracks to signed-out TVs (its "confirm you're not a
        // bot" check, by connection). Music has its own sign-in; when it has none but the YouTube
        // tab is signed in, that account is used for the track instead.
        val context = appContext
        val musicSignedIn = context?.let { hasAccounts(it, AccountScope.MUSIC) } ?: true
        if (!musicSignedIn && context != null && hasAccounts(context, AccountScope.ONETUBE)) {
            Log.i(TAG, "Music isn't signed in; trying $videoId with the YouTube tab's sign-in")
            runCatching { withEngine { resolveWith(videoId, AccountScope.ONETUBE) } }.getOrNull()?.let { return remember(it) }
        }
        if (!musicSignedIn && looksLikeSignInWall(error)) throw MusicSignInRequired()
        throw error
    }

    /** YouTube wants a signed-in account before it gives this TV Music tracks. */
    class MusicSignInRequired : IllegalStateException(SIGN_IN_MESSAGE)

    const val SIGN_IN_MESSAGE = "YouTube wants you to sign in before it plays music on this TV."

    private fun hasAccounts(context: Context, scope: AccountScope): Boolean = withEngine {
        runCatching { YouTubeAccountScopes.accounts(context, scope).isNotEmpty() }.getOrDefault(false)
    }

    /** Failures that come from YouTube's sign-in wall (not a removed, private or region-locked track). */
    private fun looksLikeSignInWall(error: Throwable): Boolean {
        val message = error.message.orEmpty().lowercase()
        if (listOf("removed", "private", "country", "copyright").any { it in message }) return false
        return "sign in" in message || "bot" in message || "didn't answer" in message ||
            "didn't return an audio stream" in message || "can't be played" in message || "age-restricted" in message
    }

    /**
     * A video for the YouTube tab, with the YouTube tab's own sign-in. Played in the app's own
     * player: YouTube's web player in a WebView asks TVs to "sign in to confirm you're not a bot"
     * and its sign-in button can't be used with a remote.
     */
    fun resolveVideo(context: Context, videoId: String): ResolvedMusicStream {
        init(context)
        return withEngine { resolveWith(videoId, AccountScope.ONETUBE) }
    }

    /**
     * A trailer through the engine, only when Music isn't using it: not while a song plays or is
     * being looked up, and not within a few minutes of Music last needing it. Null otherwise (the
     * trailer falls back to its other sources).
     */
    fun resolveTrailer(context: Context, videoId: String): ResolvedMusicStream? {
        init(context)
        if (MusicPlayer.state.value.isPlaying) return null
        if (SystemClock.elapsedRealtime() - lastMusicUseAt < TRAILER_QUIET_AFTER_MUSIC_MS && lastMusicUseAt != 0L) return null
        if (!engineLock.tryLock()) return null
        try {
            return resolveWith(videoId, AccountScope.ONETUBE)
        } finally {
            engineLock.unlock()
        }
    }

    private val headersByUrl = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    /** Headers a resolved address must be fetched with (the trailer player looks them up). */
    fun rememberHeaders(url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        if (headersByUrl.size > 64) headersByUrl.clear()
        headersByUrl[url] = headers
    }

    fun headersFor(url: String?): Map<String, String>? = url?.let { headersByUrl[it] }

    private fun resolveWith(videoId: String, scope: AccountScope): ResolvedMusicStream {
        val context = appContext ?: error("MusicStreamResolver.init() has not been called")
        // Music and the YouTube tab each have their own YouTube sign-in. Make the engine hold the
        // right profiles before asking for the stream.
        val manager = YouTubeAccountScopes.engine(context, scope)

        runCatching { manager.resetPlaybackClient() }
        // A client can answer with nothing at all ("fromNullable result is null"); that's a reason
        // to try the next client too, not to give up on the track.
        fun fetch(): MediaItemFormatInfo? = runCatching {
            manager.mediaItemService.getFormatInfoObserve(videoId).blockingFirst()
        }.onFailure { Log.w(TAG, "format info failed for $videoId: ${it.message}") }.getOrNull()
        var found = fetch()
        var attempts = 0
        while ((found == null || !playable(found)) && attempts++ < MAX_CLIENT_SWITCHES + 2) {
            Log.i(TAG, "client ${found?.clientInfo?.clientName} gave no playable formats for $videoId; switching")
            runCatching { manager.switchNextClientNow() }
            found = fetch() ?: found
        }
        val info = found ?: error("The music service didn't answer for this track. Try again in a moment.")
        if (info.isUnplayable) {
            error(friendlyReason(info.playabilityReason))
        }

        val localDashUrl = dashUrl(videoId, info)
        val hlsUrl = if (localDashUrl == null) info.hlsManifestUrl else null
        val url = localDashUrl
            ?: hlsUrl
            ?: info.dashManifestUrl
            ?: info.urlFormats?.firstOrNull()?.url
            ?: error("The music service didn't return an audio stream for this track.")
        val mimeType = when {
            localDashUrl != null || url == info.dashManifestUrl -> "application/dash+xml"
            hlsUrl != null || url.contains(".m3u8", ignoreCase = true) -> "application/x-mpegURL"
            url.contains(".m4a", ignoreCase = true) || url.contains(".mp4", ignoreCase = true) ->
                "audio/mp4"
            url.contains(".webm", ignoreCase = true) -> "audio/webm"
            else -> null
        }

        val headers = info.clientInfo?.userAgent?.takeIf { it.isNotBlank() }
            ?.let { mapOf("User-Agent" to it) }
            .orEmpty()

        Log.i(
            TAG,
            "resolved $videoId client=${info.clientInfo?.clientName} " +
                "dash=${info.containsDashFormats()} hls=${info.containsHlsUrl()}"
        )
        return ResolvedMusicStream(videoId, url, headers, mimeType)
    }

    /** Drops every cached stream; used when playback keeps failing. */
    fun clearCache() = cache.clear()

    /**
     * Asks the addon that produced this row for its stream. The addon owns the URL and we cache
     * it exactly like a YouTube resolution, so repeated plays of the same row are free.
     */
    private fun resolveAddon(videoId: String): ResolvedMusicStream {
        val stream = MusicAddonRegistry.resolveStream(videoId).getOrThrow()
        val resolved = ResolvedMusicStream(
            videoId = videoId,
            url = stream.url,
            mimeType = stream.resolvedMimeType(),
            sourceName = stream.sourceName
        )
        if (cache.size >= 64) cache.clear()
        cache[videoId] = resolved
        return resolved
    }

    private fun playable(info: MediaItemFormatInfo): Boolean {
        if (info.isUnplayable) return false
        if (!info.isLive && info.clientInfo?.clientName in BROKEN_CLIENTS) return false
        if (info.isLive) {
            return info.containsHlsUrl() || !info.dashManifestUrl.isNullOrBlank() || info.containsUrlFormats()
        }
        return info.containsDashFormats()
    }

    /**
     * Nuvio's local DASH manifest: it is generated by the engine, held by [YouTubeMpdServer] and
     * served over loopback, which is the only way to hand ExoPlayer a manifest too large for a
     * route.
     */
    private fun dashUrl(videoId: String, info: MediaItemFormatInfo): String? {
        if (!info.containsDashFormats()) return null
        val mpd = runCatching { info.createMpdStream()?.use { it.readBytes() } }.getOrNull()
        if (mpd == null || mpd.isEmpty()) return null
        // A dynamic manifest needs an availability time the DASH engine doesn't get; leave live
        // audio to HLS.
        if (mpd.toString(Charsets.UTF_8).contains("type=\"dynamic\"")) return null
        return runCatching { YouTubeMpdServer.publish(videoId, mpd, info.visitorCookie) }.getOrNull()
    }

    private fun friendlyReason(reason: String?): String {
        val r = reason.orEmpty().lowercase()
        return when {
            "age" in r || "confirm your age" in r || "inappropriate" in r ->
                "This track is age-restricted and can't be played here."
            "country" in r || "region" in r || "location" in r ->
                "This track isn't available in your country."
            "private" in r -> "This track is private."
            "copyright" in r -> "This track was removed over a copyright claim."
            "removed" in r || "terminated" in r || "no longer available" in r || "unavailable" in r ->
                "This track has been removed or isn't available."
            "sign in" in r -> "Sign in to play this track."
            reason.isNullOrBlank() -> "This track can't be played."
            else -> reason
        }
    }
}
