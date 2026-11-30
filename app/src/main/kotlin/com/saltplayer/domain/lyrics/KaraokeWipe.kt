// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.domain.lyrics

/**
 * Time → horizontal-progress mapping for the karaoke wipe.
 *
 * The renderer measures each word's pixel span and asks this object *which* word is being sung and
 * *how far into it* the playhead is. Keeping the maths here (and not in the composable) makes the
 * wipe monotonic, boundary-correct and testable without a text layout.
 */
object KaraokeWipe {

    /** Which word is active and the 0..1 progress inside it. */
    data class Slice(val index: Int, val fraction: Float)

    /**
     * Progress inside the active word. Returns `null` when [positionMs] is before the line starts;
     * afterwards the fraction is clamped so a late or early clock can never rewind the wipe.
     */
    fun sliceAt(words: List<LyricWord>, positionMs: Long): Slice? {
        if (words.isEmpty()) return null
        val first = words.first()
        if (positionMs < first.timeMs) return null
        for (index in words.indices) {
            val word = words[index]
            val end = wordEnd(words, index)
            if (positionMs < end) {
                val span = (end - word.timeMs).coerceAtLeast(1L)
                val fraction = ((positionMs - word.timeMs).toFloat() / span).coerceIn(0f, 1f)
                return Slice(index, fraction)
            }
        }
        return Slice(words.lastIndex, 1f)
    }

    /**
     * Word end time: the explicit end, or the next word's start so a source file that only carries
     * start times still produces continuous progress.
     */
    fun wordEnd(words: List<LyricWord>, index: Int): Long {
        val word = words[index]
        if (word.endMs > word.timeMs) return word.endMs
        val next = words.getOrNull(index + 1)?.timeMs
        return next ?: (word.timeMs + 200)
    }
    /**
     * Character span of one *visual* line after word wrap, in screen reading order.
     * Built by the renderer from the real `TextLayoutResult`, never guessed.
     */
    data class CharSpan(val start: Int, val end: Int)

    /** How much of one visual line is already sung: characters [startChar, endChar). */
    data class LineSlice(val line: Int, val startChar: Float, val endChar: Float)

    /**
     * Playhead position inside [line] measured in **characters** (0 .. `line.text.length`).
     *
     * This is the value the renderer wipes by. Deriving it from words when the file has
     * per-syllable timings, and from the line duration otherwise, is what makes the wipe show up
     * for plain `.lrc` files too — the previous code returned `0f` for every line without word
     * timings, so the active line was simply drawn in the dim colour and looked inert.
     */
    fun offsetAt(line: LyricLine, positionMs: Long): Float {
        val length = line.text.length
        if (length == 0) return 0f
        val fallback = (fractionOfLine(line, positionMs) * length).coerceIn(0f, length.toFloat())
        if (!line.hasWords) return fallback
        val timedChars = line.words.sumOf { it.text.length }
        if (timedChars == 0) return fallback
        val slice = sliceAt(line.words, positionMs) ?: return 0f
        val index = slice.index.coerceIn(0, line.words.lastIndex)
        var before = 0
        for (i in 0 until index) before += line.words[i].text.length
        val raw = before + slice.fraction * line.words[index].text.length
        // Word texts can omit whitespace the joined line text keeps; keep the progress
        // proportional instead of letting the wipe stop short of the line end.
        val scaled = if (timedChars == length) raw else raw * length / timedChars
        return scaled.coerceIn(0f, length.toFloat())
    }

    /**
     * Splits a continuous [offset] into the per-visual-line highlight ranges: lines above the
     * playhead are highlighted end to end, the active line up to [offset], later lines not at all.
     * Reading order is preserved, so a wrapped English line wipes left to right line by line.
     */
    fun wipeSlices(offset: Float, lines: List<CharSpan>): List<LineSlice> {
        if (offset <= 0f || lines.isEmpty()) return emptyList()
        val result = ArrayList<LineSlice>(lines.size)
        for (index in lines.indices) {
            val span = lines[index]
            if (span.end <= span.start) continue
            when {
                offset >= span.end -> result += LineSlice(index, span.start.toFloat(), span.end.toFloat())
                offset > span.start -> {
                    result += LineSlice(index, span.start.toFloat(), offset)
                    break
                }
                else -> break
            }
        }
        return result
    }

    /**
     * Progress across the whole line, weighted by character count *and* by the time each word
     * occupies. Used for the line-level fallback (plain LRC) and for asserting monotonicity.
     */
    fun fractionOfLine(words: List<LyricWord>, positionMs: Long): Float {
        if (words.isEmpty()) return 0f
        if (positionMs <= words.first().timeMs) return 0f
        var travelled = 0f
        var total = 0f
        for (index in words.indices) {
            val word = words[index]
            val end = wordEnd(words, index)
            val span = (end - word.timeMs).coerceAtLeast(1L).toFloat()
            total += span
            travelled += when {
                positionMs >= end -> span
                positionMs <= word.timeMs -> 0f
                else -> (positionMs - word.timeMs).toFloat()
            }
        }
        return if (total <= 0f) 0f else (travelled / total).coerceIn(0f, 1f)
    }

    /** Line-level fallback: linear wipe over the line's own duration. */
    fun fractionOfLine(line: LyricLine, positionMs: Long): Float {
        if (line.hasWords) return fractionOfLine(line.words, positionMs)
        val start = line.timeMs
        val end = if (line.endMs > start) line.endMs else start + 1
        return ((positionMs - start).toFloat() / (end - start)).coerceIn(0f, 1f)
    }
}
