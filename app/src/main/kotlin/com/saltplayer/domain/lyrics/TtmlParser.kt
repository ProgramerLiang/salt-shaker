// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.domain.lyrics

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Parser for AMLL-style TTML lyrics.
 *
 * Structure seen in real files: `<p begin end ttm:agent="v1">` containing one `<span begin end>`
 * per syllable, plus `<amll:meta key=... value=...>` entries in the head. When several agents
 * exist, `v1` carries the original text and any further agent at the same timestamp is treated
 * as the translation of that line.
 */
object TtmlParser {

    fun parse(raw: String, source: Lyrics.Source = Lyrics.Source.Sidecar): Lyrics {
        val document = runCatching {
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                // Lyrics are local files; never resolve external entities.
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }.newDocumentBuilder().parse(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        }.getOrNull() ?: return Lyrics.Empty

        val meta = mutableMapOf<String, String>()
        val paragraphs = document.getElementsByTagNameNS("*", "p")
        val lines = mutableListOf<LyricLine>()

        for (index in 0 until paragraphs.length) {
            val element = paragraphs.item(index) as? Element ?: continue
            val beginMs = parseTime(element.getAttribute("begin")) ?: continue
            val endMs = parseTime(element.getAttribute("end")) ?: 0L
            val agent = element.getAttribute("ttm:agent").ifBlank {
                element.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "agent")
            }
            val (words, inlineTranslation) = readParagraph(element, beginMs, endMs)
            // A paragraph whose only span is a translation carries no sung text of its own; keep it
            // as a translation-only line so mergeTranslations() can attach it to the real line.
            val sungText = words.joinToString("") { it.text }
            val text = sungText.ifBlank {
                if (inlineTranslation != null) "" else element.textContent.orEmpty().trim()
            }
            if (text.isEmpty() && inlineTranslation == null) continue
            lines += LyricLine(
                timeMs = beginMs,
                text = text,
                translation = inlineTranslation,
                endMs = if (endMs > beginMs) endMs else beginMs + words.sumOf { it.endMs - it.timeMs },
                words = words,
                // remember the agent for the merge step below
            ).let { if (agent.isBlank() || agent == "v1") it else it.copy(text = "", translation = text) }
        }

        val metas = document.getElementsByTagNameNS("*", "meta")
        for (index in 0 until metas.length) {
            val element = metas.item(index) as? Element ?: continue
            val key = element.getAttribute("key")
            val value = element.getAttribute("value")
            if (key.isNotBlank() && value.isNotBlank()) meta[key] = value
        }

        val merged = mergeTranslations(lines)
        return Lyrics(
            lines = merged,
            synced = merged.isNotEmpty(),
            title = meta["musicName"],
            artist = meta["artists"],
            album = meta["album"],
            by = meta["ncmMusicId"]?.let { "amll #$it" },
            source = source,
            format = "TTML",
        )
    }

    /**
     * Reads the `<span>` children of one paragraph as sung words plus, separately, the inline
     * translation spans.
     *
     * AMLL-style files put the translation inside the sung paragraph as
     * `<span ttm:role="x-translation">…</span>`, often without a `begin` attribute. Reading those
     * spans as words (the old behaviour) glued the translation into the sung text: the line then
     * wrapped into "English + 译文" without a break, and because the text was also wiped as if it
     * were sung, the row looked like overlapping, unreadable lyrics.
     */
    private fun readParagraph(paragraph: Element, lineStart: Long, lineEnd: Long): Pair<List<LyricWord>, String?> {
        val spans = paragraph.getElementsByTagNameNS("*", "span")
        val raw = mutableListOf<LyricWord>()
        val translations = mutableListOf<String>()
        for (index in 0 until spans.length) {
            val span = spans.item(index) as? Element ?: continue
            // Whitespace-only spans are real: they carry the space between two words.
            val text = span.textContent.orEmpty()
            if (text.isEmpty()) continue
            if (isTranslationSpan(span)) {
                val translation = text.trim()
                if (translation.isNotEmpty()) translations += translation
                continue
            }
            val start = parseTime(span.getAttribute("begin")) ?: lineStart
            val end = parseTime(span.getAttribute("end"))
            raw += LyricWord(start, end ?: start, text)
        }
        restoreMissingSpaces(raw)
        val translation = translations.filter { it.isNotEmpty() }.joinToString(" ").ifBlank { null }
        if (raw.isEmpty()) return emptyList<LyricWord>() to translation
        // Fill missing ends from the next word, then from the line end.
        val words = raw.mapIndexed { index, word ->
            val next = raw.getOrNull(index + 1)?.timeMs
            val resolvedEnd = when {
                word.endMs > word.timeMs -> word.endMs
                next != null && next > word.timeMs -> next
                lineEnd > word.timeMs -> lineEnd
                else -> word.timeMs + 120
            }
            word.copy(endMs = resolvedEnd)
        }
        return words to translation
    }

    /**
     * Restores the word separator some AMLL files omit.
     *
     * Those files end a phrase span without the trailing space (`>love</span>` followed by
     * `>we </span>`), so a naive concatenation renders `lovewe`. When the next span starts with an
     * ASCII word character and the previous one does not already end with whitespace or a binding
     * character (`(`, `'`, `-`, …), one space is appended to the earlier word. CJK text, commas and
     * apostrophes are untouched, so `你总是` and `don't` stay glued exactly as written.
     */
    private fun restoreMissingSpaces(words: MutableList<LyricWord>) {
        for (index in 1 until words.size) {
            val previous = words[index - 1]
            val next = words[index]
            if (previous.text.isEmpty() || next.text.isEmpty()) continue
            val left = previous.text.last()
            val right = next.text.first()
            if (!right.isAsciiWordChar()) continue
            if (left.isWhitespace() || left in BINDING_CHARS) continue
            words[index - 1] = previous.copy(text = previous.text + " ")
        }
    }

    private fun Char.isAsciiWordChar(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    /** Characters that attach to the following word and must not gain a space. */
    private const val BINDING_CHARS = "([{'\"-/“‘（【"

    /** True for spans that carry a translation or background vocal instead of sung text. */
    private fun isTranslationSpan(span: Element): Boolean {
        val role = span.getAttributeNS(TTM_NS, "role").ifBlank { span.getAttribute("ttm:role") }
        return role in TRANSLATION_ROLES
    }

    private const val TTM_NS = "http://www.w3.org/ns/ttml#metadata"

    private val TRANSLATION_ROLES = setOf("x-translation", "x-bg", "translation")

    /**
     * Lines whose text was left empty hold the translation of the closest earlier line that
     * starts at (about) the same time.
     */
    private fun mergeTranslations(lines: List<LyricLine>): List<LyricLine> {
        val originals = lines.filter { it.text.isNotEmpty() }.toMutableList()
        val translations = lines.filter { it.text.isEmpty() && it.translation != null }
        for (translation in translations) {
            val target = originals.indexOfFirst { kotlin.math.abs(it.timeMs - translation.timeMs) <= 60 }
            if (target >= 0) {
                originals[target] = originals[target].copy(translation = translation.translation)
            }
        }
        return originals.sortedBy { it.timeMs }
    }

    /** Accepts `hh:mm:ss.mmm`, `mm:ss.mmm`, `12.5s`, `900ms`, `12.5` (seconds) and raw millis. */
    fun parseTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val text = value.trim()
        if (text.endsWith("ms")) return text.dropLast(2).toDoubleOrNull()?.toLong()
        if (text.endsWith("s")) return text.dropLast(1).toDoubleOrNull()?.let { (it * 1000).toLong() }
        if (text.contains(":")) {
            val parts = text.split(":")
            val seconds = parts.last().toDoubleOrNull() ?: return null
            var total = (seconds * 1000).toLong()
            val minutes = parts.getOrNull(parts.size - 2)?.toLongOrNull() ?: 0L
            total += minutes * 60_000
            if (parts.size >= 3) {
                total += (parts[0].toLongOrNull() ?: 0L) * 3_600_000
            }
            return total
        }
        return text.toDoubleOrNull()?.let { (it * 1000).toLong() }
    }
}
