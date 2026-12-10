package com.example.dynip.core

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

/**
 * 运行日志：分级 + 精简展示 + 关键字段着色。
 *
 * 级别语义：
 * - i：关键状态（启动/结束、写入模式、最终结果）——始终显示，蓝色加粗
 * - n：核心步骤结果（某云写入/删除成功）——始终显示，重要字段蓝色加粗
 * - w：警告（回退、需人工核对）——始终显示，橙色加粗
 * - e：错误——始终显示，红色加粗
 * - d：冗余过程（来源逐个、分页/候选、payload、跳过项）——平时隐藏，
 *      仅当本轮出现 w/e 时展开，便于排障
 *
 * 正常运行且无异常时，界面只保留启动、核心步骤与结束摘要，保持简洁；
 * 警告和错误不受精简策略影响，始终清晰可见。
 */
object L {
    private data class Entry(val level: String, val msg: String, val time: String)

    private val entries = mutableListOf<Entry>()
    private val renderers = mutableListOf<(CharSequence) -> Unit>()
    private val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    /** 出现警告或错误时展开冗余细节，便于定位问题 */
    private var hasProblem = false
    private const val MAX_LINES = 400

    // 颜色：时间弱、关键状态蓝、正文常规、重要字段亮蓝、警告橙、错误红、细节灰
    private val C_TIME = Color.parseColor("#9AA0A6")
    private val C_KEY = Color.parseColor("#1557B0")
    private val C_BODY = Color.parseColor("#3C4043")
    private val C_FIELD = Color.parseColor("#1A73E8")
    private val C_WARN = Color.parseColor("#B06000")
    private val C_ERROR = Color.parseColor("#C5221F")
    private val C_DIM = Color.parseColor("#80868B")

    /**
     * 重要字段：IPv4(/前缀)、IPv6、协议/协议族、关键状态词、掩码长度。
     * 仅对 i/n 行着色；w/e 行整体用警告/错误色，避免被字段色冲淡。
     */
    private val FIELD_PATTERN: Pattern = Pattern.compile(
        """(?i)(\b(?:25[0-5]|2[0-4]\d|1?\d?\d)(?:\.(?:25[0-5]|2[0-4]\d|1?\d?\d)){3}(?:/\d{1,2})?\b|(?:[0-9a-f]{1,4}:){2,}[0-9a-f:/]{0,39}|\bIPv[46]\b|\bTCP\b|\bUDP\b|已放行|已撤销|已写入|已新增|已删除|已追加|已还原|已切换|已关闭|已开启|全部成功|部分成功|成功|失败|回退|警告|异常|错误|跳过|/\d{1,3})"""
    )

    /** 关键状态：始终显示 */
    fun i(msg: String) = emit("i", msg)
    /** 核心步骤结果：始终显示 */
    fun n(msg: String) = emit("n", msg)
    /** 警告：始终显示，并触发细节展开 */
    fun w(msg: String) = emit("w", msg)
    /** 冗余细节：仅出现 w/e 时显示 */
    fun d(msg: String) = emit("d", msg)
    /** 错误：始终显示，并触发细节展开 */
    fun e(msg: String) = emit("e", msg)

    /** 一次运行开始 / 用户清空日志：清缓冲、重置问题标记 */
    fun startRun() {
        synchronized(this) { entries.clear(); hasProblem = false }
        notifyRender()
    }

    fun clear() = startRun()

    /** 订阅界面渲染；注册后立即收到当前文本 */
    fun onRender(listener: (CharSequence) -> Unit) {
        synchronized(this) { renderers.add(listener) }
        listener(renderedText())
    }

    private fun emit(level: String, msg: String) {
        val time = sdf.format(Date())
        synchronized(this) {
            entries.add(Entry(level, msg, time))
            if (level == "w" || level == "e") hasProblem = true
            while (entries.size > MAX_LINES) entries.removeAt(0)
        }
        when (level) {
            "e" -> android.util.Log.e("DynIP", msg)
            "w" -> android.util.Log.w("DynIP", msg)
            "d" -> android.util.Log.d("DynIP", msg)
            else -> android.util.Log.i("DynIP", msg)
        }
        notifyRender()
    }

    /** 正常时过滤 d，只留关键状态、核心步骤与结果；出现 w/e 时全量展开 */
    private fun renderedText(): CharSequence = synchronized(this) {
        val showDetail = hasProblem
        val shown = entries.filter { showDetail || it.level != "d" }
        val out = SpannableStringBuilder()
        shown.forEachIndexed { idx, entry ->
            if (idx > 0) out.append('\n')
            appendStyledLine(out, entry)
        }
        out
    }

    private fun appendStyledLine(out: SpannableStringBuilder, entry: Entry) {
        // 时间戳：弱灰色
        val timeStart = out.length
        out.append("[${entry.time}] ")
        out.setSpan(ForegroundColorSpan(C_TIME), timeStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        // 级别标签：加粗并按级别着色
        val tagStart = out.length
        out.append("[${entry.level}] ")
        out.setSpan(StyleSpan(Typeface.BOLD), tagStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(ForegroundColorSpan(levelColor(entry.level)), tagStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        // 正文：i/n 常规色 + 字段高亮；w/e 整体警告/错误色；d 弱灰
        val msgStart = out.length
        out.append(entry.msg)
        when (entry.level) {
            "i" -> {
                out.setSpan(ForegroundColorSpan(C_KEY), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                highlightFields(out, entry.msg, msgStart)
            }
            "n" -> {
                out.setSpan(ForegroundColorSpan(C_BODY), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                highlightFields(out, entry.msg, msgStart)
            }
            "w" -> {
                out.setSpan(ForegroundColorSpan(C_WARN), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            "e" -> {
                out.setSpan(ForegroundColorSpan(C_ERROR), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            else -> out.setSpan(ForegroundColorSpan(C_DIM), msgStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun levelColor(level: String): Int = when (level) {
        "i" -> C_KEY
        "w" -> C_WARN
        "e" -> C_ERROR
        "d" -> C_DIM
        else -> C_BODY
    }

    private fun highlightFields(out: SpannableStringBuilder, msg: String, offset: Int) {
        val matcher = FIELD_PATTERN.matcher(msg)
        while (matcher.find()) {
            val start = offset + matcher.start()
            val end = offset + matcher.end()
            out.setSpan(ForegroundColorSpan(C_FIELD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun notifyRender() {
        val text = renderedText()
        val snapshot = synchronized(this) { renderers.toList() }
        snapshot.forEach { try { it(text) } catch (_: Exception) {} }
    }
}
