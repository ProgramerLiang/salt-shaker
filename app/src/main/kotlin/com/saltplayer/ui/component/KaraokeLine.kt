// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.saltplayer.domain.lyrics.KaraokeWipe
import com.saltplayer.domain.lyrics.LyricLine
import kotlin.math.floor

/**
 * Karaoke lyric line with a continuous left-to-right wipe.
 *
 * One `TextLayoutResult` is measured against the *real* available width, so the drawn text wraps
 * exactly like the layout says it does: the row height comes from that layout (no fixed single-line
 * height), and the wipe is clipped per visual line and per character, which keeps the highlight
 * inside a letter and lets it cross into the second visual line of a wrapped line in reading order.
 *
 * The previous implementation measured the text unconstrained (one long line), then drew the
 * highlight layer with a different width than the dim layer: the two layers wrapped differently,
 * the highlight slid over the wrong words, and lines without per-word timings never wove at all.
 */
@Composable
fun KaraokeLine(
    line: LyricLine,
    positionMs: Long,
    style: TextStyle,
    dimColor: Color,
    highlightColor: Color,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val availableWidth = constraints.maxWidth
        val maxWidth = if (availableWidth == Constraints.Infinity || availableWidth <= 0) 1080 else availableWidth
        val layout = remember(measurer, line.text, style, maxWidth) {
            measurer.measure(
                text = AnnotatedString(line.text),
                style = style,
                overflow = TextOverflow.Clip,
                softWrap = true,
                maxLines = Int.MAX_VALUE,
                constraints = Constraints(maxWidth = maxWidth),
            )
        }
        val visualLines = remember(layout) {
            (0 until layout.lineCount).map { index ->
                KaraokeWipe.CharSpan(
                    start = layout.getLineStart(index),
                    end = layout.getLineEnd(index, visibleEnd = false),
                )
            }
        }
        val offset = KaraokeWipe.offsetAt(line, positionMs)
        val slices = KaraokeWipe.wipeSlices(offset, visualLines)
        val density = LocalDensity.current
        val heightDp = with(density) { layout.size.height.toDp() }
        Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
            drawText(layout, color = dimColor)
            if (slices.isNotEmpty()) {
                val clip = Path()
                for (slice in slices) {
                    if (slice.line >= layout.lineCount) continue
                    val left = xAt(layout, slice.line, slice.startChar)
                    val right = xAt(layout, slice.line, slice.endChar)
                    if (right - left <= 0.01f) continue
                    clip.addRect(
                        Rect(
                            left = left,
                            top = layout.getLineTop(slice.line),
                            right = right,
                            bottom = layout.getLineBottom(slice.line),
                        ),
                    )
                }
                if (!clip.isEmpty) {
                    clipPath(clip) { drawText(layout, color = highlightColor) }
                }
            }
        }
    }
}

/**
 * Horizontal position (px, paragraph coordinates) of a fractional character index inside one
 * visual line. Interpolating between the left edges of two neighbouring characters is what makes
 * the edge travel *through* a glyph instead of jumping word by word.
 */
private fun xAt(layout: TextLayoutResult, lineIndex: Int, charOffset: Float): Float {
    val lineStart = layout.getLineStart(lineIndex)
    val lineEnd = layout.getLineEnd(lineIndex, visibleEnd = false)
    if (lineEnd <= lineStart) return layout.getLineLeft(lineIndex)
    val clamped = charOffset.coerceIn(lineStart.toFloat(), lineEnd.toFloat())
    val low = floor(clamped).toInt().coerceIn(lineStart, lineEnd)
    val fraction = (clamped - low).coerceIn(0f, 1f)
    val lowX = leftOf(layout, lineIndex, low)
    if (fraction <= 0f) return lowX
    val highX = leftOf(layout, lineIndex, (low + 1).coerceAtMost(lineEnd))
    return lowX + (highX - lowX) * fraction
}

private fun leftOf(layout: TextLayoutResult, lineIndex: Int, offset: Int): Float {
    val lineStart = layout.getLineStart(lineIndex)
    val lineEnd = layout.getLineEnd(lineIndex, visibleEnd = false)
    if (offset >= lineEnd) return layout.getLineRight(lineIndex)
    val safe = offset.coerceIn(lineStart, lineEnd - 1)
    return layout.getBoundingBox(safe).left
}
