package com.nuvio.tv.core.report

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * The last steps of voice typing (remote mic keys, pauses, focus, what reached the search box),
 * kept apart from the main log so a burst of catalog logging can't push them out of a report.
 * Lengths only, never the words.
 */
object KkVoiceTrace {
    private const val MAX = 120
    private val lines = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(text: String) {
        android.util.Log.i("KkVoice", text)
        synchronized(lines) {
            lines.addLast("${time.format(Date())} $text")
            while (lines.size > MAX) lines.removeFirst()
        }
    }

    fun dump(): String = synchronized(lines) {
        if (lines.isEmpty()) "Nothing recorded yet." else lines.joinToString("\n")
    }
}
