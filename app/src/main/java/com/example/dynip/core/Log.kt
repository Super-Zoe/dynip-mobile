package com.example.dynip.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 运行日志：分级 + 全量缓冲。
 * - i（关键结果）、n（操作细节）与 e（错误）正常显示；
 * - d（冗余细节）平时隐藏，只有本轮运行出现错误时才连同全部内容一起展示，便于排障。
 * 每次开关运行开始会重置缓冲与错误标记，界面由 onRender 整体重绘。
 */
object L {
    private data class Entry(val level: String, val line: String)

    private val entries = mutableListOf<Entry>()
    private val renderers = mutableListOf<(String) -> Unit>()
    private val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var hasError = false
    private const val MAX_LINES = 400

    /** 关键结果：始终显示 */
    fun i(msg: String) = emit("i", msg)
    /** 操作细节（每云做了什么）：正常显示，出错时也显示；渲染只需过滤 d */
    fun n(msg: String) = emit("n", msg)
    /** 冗余细节：仅出错时显示 */
    fun d(msg: String) = emit("d", msg)
    /** 错误：始终显示，并触发全部细节展开 */
    fun e(msg: String) = emit("e", msg)

    /** 一次运行开始 / 用户清空日志：清缓冲、重置错误标记 */
    fun startRun() {
        synchronized(this) { entries.clear(); hasError = false }
        notifyRender()
    }

    fun clear() = startRun()

    /** 订阅界面渲染；注册后立即收到当前文本 */
    fun onRender(listener: (String) -> Unit) {
        synchronized(this) { renderers.add(listener) }
        listener(renderedText())
    }

    private fun emit(level: String, msg: String) {
        val line = "[${sdf.format(Date())}] [$level] $msg"
        synchronized(this) {
            entries.add(Entry(level, line))
            if (level == "e") hasError = true
            while (entries.size > MAX_LINES) entries.removeAt(0)
        }
        android.util.Log.d("DynIP", line)
        notifyRender()
    }

    private fun renderedText(): String = synchronized(this) {
        val shown = if (hasError) entries else entries.filter { it.level != "d" }
        shown.joinToString("\n") { it.line }
    }

    private fun notifyRender() {
        val text = renderedText()
        val snapshot = synchronized(this) { renderers.toList() }
        snapshot.forEach { try { it(text) } catch (_: Exception) {} }
    }
}
