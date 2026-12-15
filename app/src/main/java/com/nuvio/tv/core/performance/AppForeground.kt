package com.nuvio.tv.core.performance

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * Whether any of the app's screens is showing, and what it is showing.
 *
 * Android 14 freezes apps that sit in the background and closes them ("excessive binder traffic
 * during cached", "excessive CPU usage") if they keep working there. Repeating jobs that only
 * matter while someone is looking (alerts, message board, sync checks) wait on [awaitVisible]
 * so they go quiet in the background and pick up again when the app comes back.
 *
 * It also leaves a short note with Android about the screen in use and whether music is
 * playing ([ActivityManager.setProcessStateSummary]). Android hands that note back after it
 * closes the app, so crash reports say where the app was even when nothing could be saved.
 */
object AppForeground : Application.ActivityLifecycleCallbacks {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private var started = 0
    @Volatile private var installed = false
    @Volatile private var appContext: Context? = null

    @Volatile var screen: String = "starting"
        private set
    @Volatile var musicPlaying: Boolean = false
        private set
    private var lastSummary: String? = null

    fun install(app: Application) {
        if (installed) return
        installed = true
        appContext = app
        app.registerActivityLifecycleCallbacks(this)
        writeSummary()
    }

    /** Suspends until a screen of the app is showing (returns at once if one is). */
    suspend fun awaitVisible() {
        if (!_visible.value) _visible.first { it }
    }

    /** The screen in use (a navigation route; ids and arguments are dropped). */
    fun setScreen(route: String?) {
        val name = route.orEmpty().substringBefore('?').substringBefore('/').substringBefore('{')
            .ifBlank { "home" }.take(40)
        if (name == screen) return
        screen = name
        writeSummary()
    }

    fun setMusicPlaying(playing: Boolean) {
        if (playing == musicPlaying) return
        musicPlaying = playing
        writeSummary()
    }

    /** The note as Android gives it back: screen=…;music=0/1;shown=0/1. */
    fun parseSummary(bytes: ByteArray?): Map<String, String> =
        bytes?.toString(Charsets.UTF_8).orEmpty().split(';').mapNotNull {
            val k = it.substringBefore('=', "")
            if (k.isBlank()) null else k to it.substringAfter('=')
        }.toMap()

    private fun writeSummary() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val ctx = appContext ?: return
        val text = "screen=$screen;music=${if (musicPlaying) 1 else 0};shown=${if (_visible.value) 1 else 0}"
        synchronized(this) {
            if (text == lastSummary) return
            lastSummary = text
        }
        // Android keeps at most 128 bytes.
        runCatching {
            ctx.getSystemService(ActivityManager::class.java)
                ?.setProcessStateSummary(text.toByteArray(Charsets.UTF_8).let { it.copyOf(minOf(it.size, 128)) })
        }
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        if (!_visible.value) { _visible.value = true; writeSummary() }
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0 && _visible.value) { _visible.value = false; writeSummary() }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

/** TV boxes with about 2 GB of memory or less (onn 4K, Fire TV Stick 4K / 4K Max and older). */
object DeviceClass {
    @Volatile private var cached: Boolean? = null

    fun isLowMemory(context: Context): Boolean {
        cached?.let { return it }
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val total = runCatching { ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }.totalMem }.getOrDefault(0L)
        val low = (am?.isLowRamDevice == true) || (total in 1L..(2_600L * 1024 * 1024))
        cached = low
        return low
    }
}
