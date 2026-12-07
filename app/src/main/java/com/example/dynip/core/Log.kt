package com.example.dynip.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object L {
    private val listeners = mutableListOf<(String) -> Unit>()
    private val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun onLine(listener: (String) -> Unit) {
        synchronized(this) { listeners.add(listener) }
    }

    fun d(msg: String) = emit("d", msg)
    fun e(msg: String) = emit("e", msg)

    private fun emit(level: String, msg: String) {
        val line = "[${sdf.format(Date())}] [$level] $msg"
        android.util.Log.d("DynIP", line)
        val snapshot = synchronized(this) { listeners.toList() }
        snapshot.forEach { try { it(line) } catch (_: Exception) {} }
    }
}
