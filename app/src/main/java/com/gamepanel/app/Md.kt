package com.gamepanel.app

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan

/** Pengubah Markdown ringan menjadi teks berformat (tanpa tanda ** ## ` yang tersisa). */
object Md {

    private val CODE_BG = Color.argb(70, 255, 255, 255)
    private val MUTED = Color.argb(150, 255, 255, 255)

    private val INLINE = Regex(
        "\\*\\*\\*(.+?)\\*\\*\\*" +                                              // 1 tebal+miring
            "|\\*\\*(.+?)\\*\\*" +                                               // 2 tebal
            "|__(.+?)__" +                                                       // 3 tebal
            "|~~(.+?)~~" +                                                       // 4 coret
            "|`([^`]+)`" +                                                       // 5 kode
            "|\\[([^\\]]+)\\]\\(([^)\\s]+)\\)" +                                 // 6,7 tautan
            "|\\*(?!\\s)(.+?)(?<!\\s)\\*" +                                      // 8 miring
            "|(?<![A-Za-z0-9_])_(?!\\s)(.+?)(?<!\\s)_(?![A-Za-z0-9_])"           // 9 miring
    )
    private val HEADING = Regex("^(#{1,6})\\s+(.*?)\\s*#*$")
    private val BULLET = Regex("^(\\s*)[-*+•]\\s+(.*)$")
    private val NUMBER = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")
    private val HRULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")

    fun render(src: String, density: Float): SpannableStringBuilder {
        val out = SpannableStringBuilder()
        val text = src.replace("\r\n", "\n").replace(Regex("(?i)<br\\s*/?>"), "\n").trim()
        val lines = text.split("\n")
        var inCode = false
        for ((i, line) in lines.withIndex()) {
            val t = line.trim()
            if (t.startsWith("```")) { inCode = !inCode; continue }
            if (inCode) {
                val s = out.length
                out.append(line)
                out.setSpan(TypefaceSpan("monospace"), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(BackgroundColorSpan(CODE_BG), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.append('\n')
                continue
            }
            if (t.isEmpty()) {
                if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append('\n')
                continue
            }
            val start = out.length
            var lead = -1
            val h = HEADING.find(t)
            val b = BULLET.find(line)
            val n = NUMBER.find(line)
            when {
                h != null -> {
                    inline(out, h.groupValues[2])
                    val size = when (h.groupValues[1].length) { 1 -> 1.2f; 2 -> 1.12f; else -> 1.05f }
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(size), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                HRULE.matches(t) -> {
                    out.append("────────────")
                    out.setSpan(ForegroundColorSpan(MUTED), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                b != null -> {
                    val level = (b.groupValues[1].replace("\t", "  ").length / 2).coerceAtMost(3)
                    out.append(if (level == 0) "•  " else "◦  ")
                    inline(out, b.groupValues[2])
                    lead = level
                }
                n != null -> {
                    val level = (n.groupValues[1].replace("\t", "  ").length / 2).coerceAtMost(3)
                    out.append(n.groupValues[2]).append(".  ")
                    inline(out, n.groupValues[3])
                    lead = level
                }
                t.startsWith(">") -> {
                    inline(out, t.trimStart('>').trim())
                    out.setSpan(StyleSpan(Typeface.ITALIC), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.append('\n')
                    out.setSpan(QuoteSpan(MUTED), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    continue
                }
                t.startsWith("|") && t.count { it == '|' } >= 2 -> {
                    if (isSeparator(t)) continue
                    val header = i + 1 < lines.size && isSeparator(lines[i + 1].trim())
                    val cells = t.trim('|').split("|").map { it.trim() }
                    for ((k, c) in cells.withIndex()) {
                        if (k > 0) out.append("  │  ")
                        inline(out, c)
                    }
                    if (header) out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> inline(out, t)
            }
            out.append('\n')
            if (lead >= 0) {
                val first = (lead * 16 * density).toInt()
                val rest = first + (14 * density).toInt()
                out.setSpan(LeadingMarginSpan.Standard(first, rest), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        while (out.isNotEmpty() && out.last() == '\n') out.delete(out.length - 1, out.length)
        return out
    }

    private fun isSeparator(t: String) = t.contains('-') && t.all { it == '|' || it == '-' || it == ':' || it == ' ' }

    private fun span(out: SpannableStringBuilder, what: Any, start: Int) {
        if (out.length > start) out.setSpan(what, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun inline(out: SpannableStringBuilder, s: String) {
        var pos = 0
        for (m in INLINE.findAll(s)) {
            out.append(s, pos, m.range.first)
            val g = m.groups
            val st = out.length
            when {
                g[1] != null -> { inline(out, g[1]!!.value); span(out, StyleSpan(Typeface.BOLD_ITALIC), st) }
                g[2] != null -> { inline(out, g[2]!!.value); span(out, StyleSpan(Typeface.BOLD), st) }
                g[3] != null -> { inline(out, g[3]!!.value); span(out, StyleSpan(Typeface.BOLD), st) }
                g[4] != null -> { inline(out, g[4]!!.value); span(out, StrikethroughSpan(), st) }
                g[5] != null -> {
                    out.append(g[5]!!.value)
                    span(out, TypefaceSpan("monospace"), st)
                    span(out, BackgroundColorSpan(CODE_BG), st)
                }
                g[6] != null -> {
                    inline(out, g[6]!!.value)
                    span(out, UnderlineSpan(), st)
                    val host = g[7]!!.value.substringAfter("://").substringBefore('/').removePrefix("www.")
                    if (host.isNotEmpty() && host != g[6]!!.value) {
                        val s2 = out.length
                        out.append(" ($host)")
                        span(out, ForegroundColorSpan(MUTED), s2)
                    }
                }
                g[8] != null -> { inline(out, g[8]!!.value); span(out, StyleSpan(Typeface.ITALIC), st) }
                g[9] != null -> { inline(out, g[9]!!.value); span(out, StyleSpan(Typeface.ITALIC), st) }
            }
            pos = m.range.last + 1
        }
        out.append(s, pos, s.length)
    }
}
