package com.nuvio.tv.core.report

import android.content.Context
import android.os.Build
import android.os.Process
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.backup.KableKillersBackupService
import com.nuvio.tv.core.profile.ProfileManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

/**
 * Diagnostic reports with a code (idea from Nuvio KE's Spec 116 report codes, GPL-3.0): the TV
 * gathers what support needs (device, app, last crash, recent log), scrubs anything that looks like
 * a secret, and sends it to the Kable Killers backup Worker. The customer reads out the code.
 */
object KkReportBuilder {
    private const val LOG_LINES = 600

    fun build(context: Context, profileId: Int): String = buildString {
        val utc = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        appendLine("Kable Killers TV report")
        appendLine("Made: ${utc.format(Date())}")
        appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
        val memory = Runtime.getRuntime()
        appendLine("Memory: ${memory.totalMemory() / 1_048_576} MB used of ${memory.maxMemory() / 1_048_576} MB")
        appendLine("Profile: $profileId")
        runCatching { com.nuvio.tv.core.vpn.KkVpn.state.value }.getOrNull()?.let { vpn ->
            appendLine("VPN: ${if (vpn.connected) "connected" else if (vpn.enabled) "on, not connected" else "off"}")
        }
        runCatching { com.nuvio.tv.livetv.data.ForkDns.label(com.nuvio.tv.livetv.data.ForkDns.choice) }.getOrNull()?.let {
            appendLine("DNS: $it")
        }
        com.nuvio.tv.core.contentfilter.ContentFilterManager.instance?.active?.value?.let {
            appendLine("Content filter: on${it.limit?.let { limit -> " (limit ${limit.label})" } ?: ""}")
        }
        appendLine()
        appendLine("=== Last crash / freeze ===")
        appendLine(runCatching { com.nuvio.tv.livetv.crash.CrashCatcher.lastReport(context) }.getOrNull() ?: "None saved.")
        appendLine()
        appendLine("=== Voice typing ===")
        appendLine(KkVoiceTrace.dump())
        appendLine()
        appendLine("=== Recent log ===")
        appendLine(recentLog())
    }.let(::scrub)

    private fun recentLog(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-v", "time", "-t", LOG_LINES.toString(), "--pid=${Process.myPid()}")
            .redirectErrorStream(true)
            .start()
        // logcat -d exits once it has printed the buffer. (No waitFor(timeout): that's API 26+,
        // and Fire OS 6 sticks are API 25.)
        val text = process.inputStream.bufferedReader().use { it.readText() }
        runCatching { process.destroy() }
        text.ifBlank { "Empty." }
    }.getOrElse { "Not readable (${it.javaClass.simpleName})." }

    private val patterns = listOf(
        // Query strings carry tokens, debrid keys and signed links: keep the address, drop the rest.
        Regex("""(https?://[^\s?#"']+)\?[^\s"']*""") to "$1?…",
        Regex("""(https?://)[^/\s:@"']+:[^/\s@"']+@""") to "$1…@",
        Regex("""(?i)\b(bearer|token|apikey|api_key|api-key|password|passwd|secret|authorization|key)(["']?\s*[:=]\s*["']?)[^\s"',;&]+""") to "$1$2…",
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "<email>",
        Regex("""\b[A-Za-z0-9_\-]{32,}\b""") to "<redacted>",
        Regex("""\beyJ[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]*""") to "<jwt>",
    )

    /** Removes what could be a secret: tokens, keys, signed link parameters, emails. */
    fun scrub(text: String): String = patterns.fold(text) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
}

@HiltViewModel
class KkReportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backup: KableKillersBackupService,
    private val profileManager: ProfileManager,
) : ViewModel() {
    sealed interface State {
        data object Idle : State
        data object Sending : State
        data class Sent(val code: String) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun send() {
        if (_state.value == State.Sending) return
        _state.value = State.Sending
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { KkReportBuilder.build(context, profileManager.activeProfileId.value) }
            _state.value = backup.sendReport(text, kind = "report").fold(
                onSuccess = { State.Sent(it) },
                onFailure = { State.Failed(it.message ?: "The report didn't go through.") }
            )
        }
    }

    fun reset() {
        _state.value = State.Idle
    }
}
