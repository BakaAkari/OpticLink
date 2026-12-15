package io.github.bakaakari.lumixlink

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** Ring buffer of protocol lines for the in-app diagnostics viewer. */
class WireLog(private val capacity: Int = 600) {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    fun add(msg: String) {
        Log.i(Prefs.TAG, msg)
        synchronized(lines) {
            lines.addLast("${fmt.format(Date())}  $msg")
            while (lines.size > capacity) lines.removeFirst()
        }
        _version.value = _version.value + 1
    }

    fun snapshot(last: Int = capacity): List<String> = synchronized(lines) { lines.toList().takeLast(last) }

    fun clear() {
        synchronized(lines) { lines.clear() }
        _version.value = _version.value + 1
    }
}
