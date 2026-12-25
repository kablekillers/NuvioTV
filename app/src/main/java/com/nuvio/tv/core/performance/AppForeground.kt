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

    // What the app did while it was out of sight, so a "binder traffic during cached" report says
    // what was still going on: when it left the screen, launcher pictures read, launcher row
    // updates, Continue Watching jobs, and whether Music was opened in this run.
    @Volatile private var hiddenAtSec: Long = 0L
    private val hiddenPics = java.util.concurrent.atomic.AtomicInteger(0)
    private val hiddenRows = java.util.concurrent.atomic.AtomicInteger(0)
    private val hiddenJobs = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var musicOpened = false
    @Volatile private var lastHiddenWriteMs = 0L

    /** Background work happened ("pic", "row" or "job"). Written down at most every 20 s. */
    fun noteHiddenWork(kind: String) {
        if (_visible.value) return
        when (kind) {
            "pic" -> hiddenPics.incrementAndGet()
            "row" -> hiddenRows.incrementAndGet()
            "job" -> hiddenJobs.incrementAndGet()
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastHiddenWriteMs < 20_000L) return
        lastHiddenWriteMs = now
        writeSummary()
    }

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
        if (name.startsWith("music")) musicOpened = true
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
        val text = buildString {
            append("screen=").append(screen.take(24))
            append(";music=").append(if (musicPlaying) 1 else 0)
            append(";shown=").append(if (_visible.value) 1 else 0)
            if (hiddenAtSec > 0 && !_visible.value) {
                append(";hid=").append(hiddenAtSec)
                append(";pic=").append(hiddenPics.get())
                append(";row=").append(hiddenRows.get())
                append(";job=").append(hiddenJobs.get())
            }
            if (musicOpened) append(";mopen=1")
        }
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
        if (started == 0 && _visible.value) {
            _visible.value = false
            hiddenAtSec = System.currentTimeMillis() / 1000
            hiddenPics.set(0); hiddenRows.set(0); hiddenJobs.set(0)
            lastHiddenWriteMs = android.os.SystemClock.elapsedRealtime()
            writeSummary()
        }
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
