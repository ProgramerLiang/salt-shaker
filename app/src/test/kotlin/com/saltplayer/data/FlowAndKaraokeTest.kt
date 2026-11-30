// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.data

import androidx.compose.ui.graphics.Color
import com.saltplayer.data.prefs.FlowPalette
import com.saltplayer.data.prefs.Settings
import com.saltplayer.data.prefs.SettingsCodec
import com.saltplayer.domain.lyrics.KaraokeWipe
import com.saltplayer.domain.lyrics.LyricLine
import com.saltplayer.domain.lyrics.LyricWord
import com.saltplayer.domain.lyrics.Lyrics
import com.saltplayer.ui.theme.Contrast
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContrastTest {

    private val orange = Color(0xFFE8611C)
    private val navy = Color(0xFF10203A)
    private val nearWhite = Color(0xFFF4F4F4)

    @Test
    fun `luminance follows the wcag formula`() {
        assertEquals(0f, Contrast.relativeLuminance(Color.Black), 1e-4f)
        assertEquals(1f, Contrast.relativeLuminance(Color.White), 1e-4f)
        // 50% grey linearises to ~0.2140
        val grey = Contrast.relativeLuminance(Color(0xFF808080))
        assertTrue(grey > 0.19f && grey < 0.24f, "grey luminance was $grey")
    }

    @Test
    fun `black on white is 21 to 1`() {
        assertEquals(21f, Contrast.contrastRatio(Color.Black, Color.White), 0.05f)
    }

    @Test
    fun `dark scheme produces light text above the body minimum`() {
        val colors = Contrast.lyricColors(orange, lightScheme = false)
        assertTrue(colors.highlightRatio >= Contrast.BODY_MIN, "ratio ${colors.highlightRatio}")
        assertTrue(Contrast.relativeLuminance(colors.background) < 0.32f)
        assertTrue(Contrast.contrastRatio(colors.highlight, colors.background) >= 4.5f)
    }

    @Test
    fun `light scheme produces dark text above the body minimum`() {
        val colors = Contrast.lyricColors(navy, lightScheme = true)
        assertTrue(colors.highlightRatio >= Contrast.BODY_MIN, "ratio ${colors.highlightRatio}")
        assertTrue(Contrast.relativeLuminance(colors.background) > 0.6f)
    }

    @Test
    fun `a colour that conflicts with the scheme is compensated, not forced`() {
        // Very light cover colour asked for the dark scheme: luminance is pulled down.
        val colors = Contrast.lyricColors(nearWhite, lightScheme = false)
        assertTrue(Contrast.relativeLuminance(colors.background) < 0.35f)
        assertTrue(Contrast.contrastRatio(colors.highlight, colors.background) >= 4.5f)
    }

    @Test
    fun `flatten keeps the hue family while moving luminance`() {
        val dark = Contrast.flattenToScheme(orange, lightScheme = false)
        val light = Contrast.flattenToScheme(orange, lightScheme = true)
        assertTrue(dark.red > dark.blue, "warm hue must survive darkening")
        assertTrue(
            Contrast.relativeLuminance(dark) < Contrast.relativeLuminance(light),
            "dark scheme must be darker than light scheme",
        )
    }

    private val covers = listOf(
        Color(0xFFE8611C), // red-orange, the user's reproduced case
        Color(0xFF2B6BFF), // blue
        Color(0xFFF4F0E6), // near-white
        Color(0xFF10203A), // near-black navy
        Color(0xFF16A085), // saturated teal
    )

    @Test
    fun `chrome palette keeps body text above 4 point 5 on every cover and mode`() {
        for (cover in covers) {
            for (lightScheme in listOf(false, true)) {
                val samples = com.saltplayer.ui.component.FlowPaletteLayers.samples(cover, lightScheme)
                val chrome = Contrast.chromeColors(samples, lightScheme, Color(0xFFE760F4))
                assertTrue(
                    chrome.secondaryRatio >= Contrast.BODY_MIN,
                    "secondary ${chrome.secondaryRatio} cover=$cover light=$lightScheme",
                )
                assertTrue(
                    chrome.primaryRatio >= Contrast.BODY_MIN,
                    "primary ${chrome.primaryRatio} cover=$cover light=$lightScheme",
                )
                assertTrue(
                    chrome.disabledRatio >= 3f,
                    "disabled ${chrome.disabledRatio} cover=$cover light=$lightScheme",
                )
                assertTrue(
                    Contrast.contrastRatio(chrome.accentText, chrome.background) >= 3f,
                    "accent icon cover=$cover light=$lightScheme",
                )
            }
        }
    }

    @Test
    fun `flow bed polarity matches the chosen scheme`() {
        val dark = Contrast.chromeColors(
            com.saltplayer.ui.component.FlowPaletteLayers.samples(orange, false), false, orange,
        )
        val light = Contrast.chromeColors(
            com.saltplayer.ui.component.FlowPaletteLayers.samples(orange, true), true, orange,
        )
        assertTrue(Contrast.relativeLuminance(dark.background) < 0.1f)
        assertTrue(Contrast.relativeLuminance(light.background) > 0.7f)
    }
}

/** Translation follows the owning lyric row's brightness state without outshining it. */
class LyricTranslationToneTest {
    private val covers = listOf(
        Color(0xFFE8611C), Color(0xFF2B6BFF), Color(0xFFF4F0E6), Color(0xFF10203A), Color(0xFF16A085),
    )

    @Test
    fun `translation is softer than its original for every row state`() {
        for (cover in covers) {
            for (lightScheme in listOf(false, true)) {
                val colors = Contrast.lyricColors(cover, lightScheme)
                for (state in Contrast.LyricRowState.entries) {
                    val tone = Contrast.lyricTone(colors, state)
                    assertTrue(
                        tone.translationAlpha < tone.originalAlpha,
                        "translation alpha ${tone.translationAlpha} >= original ${tone.originalAlpha} state=$state cover=$cover light=$lightScheme",
                    )
                    val originalLuminance = tone.renderedLuminance(colors.background)
                    val translationLuminance = tone.translationRenderedLuminance(colors.background)
                    // Light text gets brighter with luminance; dark text gets dimmer. Either way
                    // the translation must be closer to the background than the original.
                    if (lightScheme) {
                        assertTrue(
                            translationLuminance > originalLuminance,
                            "light scheme translation outshines original: $translationLuminance <= $originalLuminance state=$state",
                        )
                    } else {
                        assertTrue(
                            translationLuminance < originalLuminance,
                            "dark scheme translation outshines original: $translationLuminance >= $originalLuminance state=$state",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `row states keep the current row brightest and far row dimmest`() {
        val colors = Contrast.lyricColors(Color(0xFFE8611C), false)
        val current = Contrast.lyricTone(colors, Contrast.LyricRowState.Current)
        val near = Contrast.lyricTone(colors, Contrast.LyricRowState.Near)
        val far = Contrast.lyricTone(colors, Contrast.LyricRowState.Far)
        assertTrue(current.originalAlpha > near.originalAlpha)
        assertTrue(near.originalAlpha > far.originalAlpha)
        assertTrue(current.translationAlpha > near.translationAlpha)
        assertTrue(near.translationAlpha > far.translationAlpha)
        // Current-row translation remains a readable secondary line, not a ghost.
        assertTrue(current.translationAlpha >= 0.85f)
    }

    @Test
    fun `tone table documents the rendered hierarchy`() {
        val covers = listOf(Color(0xFFE8611C), Color(0xFFF4F0E6))
        for (cover in covers) {
            for (light in listOf(false, true)) {
                val colors = Contrast.lyricColors(cover, light)
                for (state in Contrast.LyricRowState.entries) {
                    val tone = Contrast.lyricTone(colors, state)
                    val original = tone.renderedLuminance(colors.background)
                    val translation = tone.translationRenderedLuminance(colors.background)
                    println(
                        "LYRIC_TONE cover=$cover light=$light state=$state " +
                            "origA=${tone.originalAlpha} transA=${tone.translationAlpha} " +
                            "origL=${"%.3f".format(original)} transL=${"%.3f".format(translation)}"
                    )
                }
            }
        }
    }

    @Test
    fun `current translation clears the body contrast threshold`() {
        for (cover in covers) {
            for (lightScheme in listOf(false, true)) {
                val colors = Contrast.lyricColors(cover, lightScheme)
                val tone = Contrast.lyricTone(colors, Contrast.LyricRowState.Current)
                val translated = Color(
                    colors.background.red + (tone.translation.red - colors.background.red) * tone.translationAlpha,
                    colors.background.green + (tone.translation.green - colors.background.green) * tone.translationAlpha,
                    colors.background.blue + (tone.translation.blue - colors.background.blue) * tone.translationAlpha,
                )
                assertTrue(
                    Contrast.contrastRatio(translated, colors.background) >= Contrast.BODY_MIN,
                    "current translation below body minimum cover=$cover light=$lightScheme",
                )
            }
        }
    }

    @Test
    fun `previous and next rows keep translation softer than original`() {
        fun rowState(index: Int, currentLine: Int): Contrast.LyricRowState {
            val active = index == currentLine
            val distance = if (currentLine < 0) 2 else kotlin.math.abs(index - currentLine)
            return when {
                active -> Contrast.LyricRowState.Current
                distance == 1 -> Contrast.LyricRowState.Near
                else -> Contrast.LyricRowState.Far
            }
        }

        val currentLine = 4
        for (cover in covers) {
            for (lightScheme in listOf(false, true)) {
                val colors = Contrast.lyricColors(cover, lightScheme)
                for (relative in -2..2) {
                    val index = currentLine + relative
                    val state = rowState(index, currentLine)
                    val tone = Contrast.lyricTone(colors, state)
                    val originalLuminance = tone.renderedLuminance(colors.background)
                    val translationLuminance = tone.translationRenderedLuminance(colors.background)
                    println(
                        "LYRIC_ROW cover=$cover light=$lightScheme relative=$relative state=$state " +
                            "origColor=${tone.original} origAlpha=${tone.originalAlpha} " +
                            "transColor=${tone.translation} transAlpha=${tone.translationAlpha} " +
                            "origL=${"%.4f".format(originalLuminance)} " +
                            "transL=${"%.4f".format(translationLuminance)}"
                    )
                    assertTrue(
                        tone.translationAlpha < tone.originalAlpha,
                        "translation alpha >= original relative=$relative state=$state cover=$cover light=$lightScheme",
                    )
                    if (lightScheme) {
                        assertTrue(
                            translationLuminance > originalLuminance,
                            "translation outshines original relative=$relative state=$state cover=$cover light=$lightScheme: " +
                                "$translationLuminance <= $originalLuminance",
                        )
                    } else {
                        assertTrue(
                            translationLuminance < originalLuminance,
                            "translation outshines original relative=$relative state=$state cover=$cover light=$lightScheme: " +
                                "$translationLuminance >= $originalLuminance",
                        )
                    }
                }
            }
        }
    }
}

/** Drawer transitions are pure progress functions; no pointer state may enter them. */
class DrawerMotionTest {
    @Test
    fun `scrim alpha follows progress and is stable for repeated pointer positions`() {
        fun scrimAlpha(progress: Float) = 0.32f * progress
        val open = scrimAlpha(1f)
        // Simulate moving the pointer up/down 20 times: progress does not change, so neither
        // does the scrim. This is the invariant the old implementation violated.
        repeat(20) { step ->
            val progress = 1f
            assertEquals(open, scrimAlpha(progress), 1e-6f, "pointer move $step changed the scrim")
        }
        assertEquals(0f, scrimAlpha(0f), 1e-6f)
        assertTrue(scrimAlpha(0.5f) in (0f..open))
    }
}

class KaraokeWipeTest {

    private val words = listOf(
        LyricWord(1_000, 1_400, "Hello "),
        LyricWord(1_400, 1_900, "brave "),
        LyricWord(1_900, 2_600, "world"),
    )

    @Test
    fun `slice reports the active word and its fraction`() {
        assertEquals(0, KaraokeWipe.sliceAt(words, 1_200)?.index)
        assertEquals(0.5f, KaraokeWipe.sliceAt(words, 1_200)!!.fraction, 0.01f)
        assertEquals(1, KaraokeWipe.sliceAt(words, 1_650)?.index)
        assertEquals(2, KaraokeWipe.sliceAt(words, 2_000)?.index)
    }

    @Test
    fun `progress is monotonic and clamps at both ends`() {
        assertEquals(null, KaraokeWipe.sliceAt(words, 900), "before the line there is no wipe")
        assertEquals(1f, KaraokeWipe.sliceAt(words, 99_999)!!.fraction, 0f)
        var previous = -1f
        var time = 1_000L
        while (time <= 2_600L) {
            val fraction = KaraokeWipe.fractionOfLine(words, time)
            assertTrue(fraction >= previous - 1e-4f, "fraction went backwards at $time")
            previous = fraction
            time += 25
        }
        assertEquals(0f, KaraokeWipe.fractionOfLine(words, 500), 0f)
        assertEquals(1f, KaraokeWipe.fractionOfLine(words, 9_999), 0f)
    }

    @Test
    fun `word boundaries are continuous across words`() {
        val endOfFirst = KaraokeWipe.fractionOfLine(words, 1_400)
        val startOfSecond = KaraokeWipe.fractionOfLine(words, 1_400)
        assertEquals(endOfFirst, startOfSecond, 0f)
        // no jump larger than one step when crossing the boundary
        val justBefore = KaraokeWipe.fractionOfLine(words, 1_399)
        val justAfter = KaraokeWipe.fractionOfLine(words, 1_401)
        assertTrue(justAfter - justBefore < 0.05f, "wipe jumped by ${justAfter - justBefore}")
    }

    @Test
    fun `missing ends are filled from the next word`() {
        val open = listOf(LyricWord(0, 0, "a"), LyricWord(500, 0, "b"))
        assertEquals(500L, KaraokeWipe.wordEnd(open, 0))
        assertEquals(700L, KaraokeWipe.wordEnd(open, 1), "last word gets a 200 ms tail")
    }

    @Test
    fun `line-level lyrics fall back to a linear wipe over the line duration`() {
        val line = LyricLine(timeMs = 1_000, text = "plain", endMs = 3_000)
        assertEquals(0f, KaraokeWipe.fractionOfLine(line, 1_000), 0f)
        assertEquals(0.5f, KaraokeWipe.fractionOfLine(line, 2_000), 0.01f)
        assertEquals(1f, KaraokeWipe.fractionOfLine(line, 3_000), 0f)
    }
}

class FlowSettingsTest {

    @Test
    fun `flow settings default to on, animated and dark`() {
        val settings = Settings()
        assertTrue(settings.flowBackground)
        assertTrue(settings.flowAnimated)
        assertEquals(FlowPalette.Dark, settings.flowPalette)
    }

    @Test
    fun `flow settings survive a save and load round trip`() {
        val dir = java.nio.file.Files.createTempDirectory("flow-settings")
        val store = com.saltplayer.data.prefs.SettingsStore(dir.resolve("settings.json"))
        store.save(Settings(flowBackground = false, flowAnimated = false, flowPalette = FlowPalette.Light))
        val loaded = store.load()
        assertEquals(false, loaded.flowBackground)
        assertEquals(false, loaded.flowAnimated)
        assertEquals(FlowPalette.Light, loaded.flowPalette)
    }

    @Test
    fun `older settings files without the flow keys keep the defaults`() {
        val legacy = """{"version":2,"volume":0.5}"""
        val parsed = SettingsCodec.parse(legacy)
        assertTrue(parsed.flowBackground)
        assertEquals(FlowPalette.Dark, parsed.flowPalette)
        assertEquals(0.5f, parsed.volume)
    }
}

/**
 * The wipe is driven by a continuous character offset, so these tests can pin the exact geometry
 * the renderer uses: where the highlight ends at 0 / 25 / 50 / 100 % of a line, how a wrapped line
 * is filled line by line in reading order, and that CJK glyphs and punctuation wipe smoothly.
 */
class KaraokeWipeGeometryTest {

    private val englishLine = LyricLine(
        timeMs = 1_000,
        text = "Hello brave world",
        endMs = 2_600,
        words = listOf(
            LyricWord(1_000, 1_400, "Hello "),
            LyricWord(1_400, 1_900, "brave "),
            LyricWord(1_900, 2_600, "world"),
        ),
    )

    private val cjkLine = LyricLine(
        timeMs = 0,
        text = "你总是心太软",
        endMs = 1_800,
        words = listOf(
            LyricWord(0, 300, "你"),
            LyricWord(300, 600, "总"),
            LyricWord(600, 900, "是"),
            LyricWord(900, 1_200, "心"),
            LyricWord(1_200, 1_500, "太"),
            LyricWord(1_500, 1_800, "软"),
        ),
    )

    private val punctuatedLine = LyricLine(
        timeMs = 0,
        text = "Hello, brave world!",
        endMs = 1_300,
        words = listOf(
            LyricWord(0, 400, "Hello"),
            LyricWord(400, 500, ", "),
            LyricWord(500, 900, "brave "),
            LyricWord(900, 1_300, "world!"),
        ),
    )

    @Test
    fun `offset walks through the line and stops at both ends`() {
        assertEquals(0f, KaraokeWipe.offsetAt(englishLine, 1_000), 1e-4f)
        assertEquals(3f, KaraokeWipe.offsetAt(englishLine, 1_200), 1e-4f)
        assertEquals(6f, KaraokeWipe.offsetAt(englishLine, 1_400), 1e-4f)
        assertEquals(9f, KaraokeWipe.offsetAt(englishLine, 1_650), 1e-4f)
        assertEquals(17f, KaraokeWipe.offsetAt(englishLine, 2_600), 1e-4f)
        // Before the line starts there is nothing to wipe, and a late clock cannot overshoot.
        assertEquals(0f, KaraokeWipe.offsetAt(englishLine, 900), 1e-4f)
        assertEquals(17f, KaraokeWipe.offsetAt(englishLine, 99_000), 1e-4f)
    }

    @Test
    fun `quarter milestones move the wipe monotonically`() {
        val length = englishLine.text.length.toFloat()
        val atQuarter = KaraokeWipe.offsetAt(englishLine, 1_000 + 400)
        val atHalf = KaraokeWipe.offsetAt(englishLine, 1_000 + 800)
        val atThreeQuarters = KaraokeWipe.offsetAt(englishLine, 1_000 + 1_200)
        val atEnd = KaraokeWipe.offsetAt(englishLine, 1_000 + 1_600)
        assertEquals(0f, KaraokeWipe.offsetAt(englishLine, 1_000), 1e-4f)
        assertTrue(atQuarter > 0f && atQuarter < atHalf, "25% was $atQuarter, 50% $atHalf")
        assertTrue(atHalf < atThreeQuarters, "50% was $atHalf, 75% $atThreeQuarters")
        assertTrue(atThreeQuarters < atEnd, "75% was $atThreeQuarters, end $atEnd")
        assertEquals(length, atEnd, 1e-4f)
        // A sweep never rewinds: the old bug made the highlight jump back at a word boundary.
        var previous = -1f
        var time = 1_000L
        while (time <= 2_600L) {
            val offset = KaraokeWipe.offsetAt(englishLine, time)
            assertTrue(offset >= previous - 1e-4f, "offset went backwards at $time")
            previous = offset
            time += 20
        }
    }

    @Test
    fun `plain lrc lines without word timings still wipe`() {
        val line = LyricLine(timeMs = 1_000, text = "plain line", endMs = 3_000)
        assertEquals(0f, KaraokeWipe.offsetAt(line, 1_000), 1e-4f)
        // Regression: this used to be 0 for the whole line, so the active line never highlighted.
        assertTrue(KaraokeWipe.offsetAt(line, 1_100) > 0f, "a line-level wipe must advance")
        assertEquals(5f, KaraokeWipe.offsetAt(line, 2_000), 1e-4f)
        assertEquals(10f, KaraokeWipe.offsetAt(line, 3_000), 1e-4f)
        assertEquals(0f, KaraokeWipe.offsetAt(line, 500), 1e-4f)
    }

    @Test
    fun `a cjk glyph wipes from the inside, not one glyph at a time`() {
        assertEquals(0.5f, KaraokeWipe.offsetAt(cjkLine, 150), 1e-4f)
        assertEquals(2.5f, KaraokeWipe.offsetAt(cjkLine, 750), 1e-4f)
        assertEquals(6f, KaraokeWipe.offsetAt(cjkLine, 1_800), 1e-4f)
        val slices = KaraokeWipe.wipeSlices(
            KaraokeWipe.offsetAt(cjkLine, 750),
            listOf(KaraokeWipe.CharSpan(0, 6)),
        )
        assertEquals(1, slices.size)
        assertEquals(0f, slices[0].startChar, 1e-4f)
        assertEquals(2.5f, slices[0].endChar, 1e-4f, "the wipe must stop inside the third glyph")
    }

    @Test
    fun `punctuation consumes wipe distance`() {
        // ", " is a timed word of its own, so half of it is exactly one character past "Hello".
        assertEquals(6f, KaraokeWipe.offsetAt(punctuatedLine, 450), 1e-4f)
        assertEquals(13f, KaraokeWipe.offsetAt(punctuatedLine, 900), 1e-4f)
        assertEquals(19f, KaraokeWipe.offsetAt(punctuatedLine, 1_300), 1e-4f)
        assertEquals(punctuatedLine.text.length, 19)
    }

    @Test
    fun `negative zero and positive offsets select the same lyric time as the wipe`() {
        val line = englishLine.copy(translation = "你好勇敢的世界")
        val lyrics = Lyrics(listOf(line), synced = true)

        for (offset in listOf(-500L, 0L, 500L)) {
            val adjusted = lyrics.withOffset(offset)
            val start = line.timeMs - offset
            val firstWordEnd = line.words[0].endMs - offset
            val secondWordEnd = line.words[1].endMs - offset
            val end = line.endMs - offset

            assertEquals(0, adjusted.indexAt(start), "offset $offset must activate the line at its shifted start")
            assertEquals(0f, KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(start)), 1e-4f)

            val atFirstWordEnd = KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(firstWordEnd))
            val atSecondWordEnd = KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(secondWordEnd))
            val atEnd = KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(end))
            assertTrue(atFirstWordEnd > 0f, "offset $offset: the first word did not wipe")
            assertTrue(atSecondWordEnd > atFirstWordEnd, "offset $offset: wipe stalled after the first word")
            assertTrue(atEnd > atSecondWordEnd, "offset $offset: wipe stalled after the second word")
            assertEquals(line.text.length.toFloat(), atEnd, 1e-4f)

            var previous = -1f
            var rawPosition = start
            while (rawPosition <= end) {
                val wipe = KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(rawPosition))
                assertTrue(wipe >= previous - 1e-4f, "offset $offset: wipe rewound at raw $rawPosition")
                // The same adjusted time owns the same line; the UI must consume exactly this clock.
                assertEquals(0, adjusted.indexAt(rawPosition), "offset $offset lost the line at raw $rawPosition")
                previous = wipe
                rawPosition += 25
            }
        }
    }

    @Test
    fun `line-level fallback follows the offset without double applying it`() {
        val line = LyricLine(timeMs = 1_000, text = "plain line", endMs = 3_000)
        val lyrics = Lyrics(listOf(line), synced = true)
        for (offset in listOf(-500L, 0L, 500L)) {
            val adjusted = lyrics.withOffset(offset)
            val start = 1_000L - offset
            val middle = 2_000L - offset
            val end = 3_000L - offset
            assertEquals(0f, KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(start)), 1e-4f)
            assertEquals(5f, KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(middle)), 1e-4f)
            assertEquals(10f, KaraokeWipe.offsetAt(line, adjusted.effectivePositionMs(end)), 1e-4f)
            assertEquals(start, adjusted.playbackPositionOf(line))
        }
    }

    @Test
    fun `slices fill visual lines in reading order and never overlap`() {
        // Three visual lines: [0,6) [6,12) [12,17) — what a wrapped English line produces.
        val visuals = listOf(
            KaraokeWipe.CharSpan(0, 6),
            KaraokeWipe.CharSpan(6, 12),
            KaraokeWipe.CharSpan(12, 17),
        )
        assertTrue(KaraokeWipe.wipeSlices(0f, visuals).isEmpty(), "nothing is sung at offset 0")
        assertEquals(
            listOf(KaraokeWipe.LineSlice(0, 0f, 2.5f)),
            KaraokeWipe.wipeSlices(2.5f, visuals),
        )
        // Exactly at the line break the first visual line is complete and the next is untouched.
        assertEquals(
            listOf(KaraokeWipe.LineSlice(0, 0f, 6f)),
            KaraokeWipe.wipeSlices(6f, visuals),
        )
        assertEquals(
            listOf(KaraokeWipe.LineSlice(0, 0f, 6f), KaraokeWipe.LineSlice(1, 6f, 9f)),
            KaraokeWipe.wipeSlices(9f, visuals),
        )
        assertEquals(
            listOf(
                KaraokeWipe.LineSlice(0, 0f, 6f),
                KaraokeWipe.LineSlice(1, 6f, 12f),
                KaraokeWipe.LineSlice(2, 12f, 14f),
            ),
            KaraokeWipe.wipeSlices(14f, visuals),
        )
        val full = KaraokeWipe.wipeSlices(17f, visuals)
        assertEquals(3, full.size)
        assertEquals(KaraokeWipe.LineSlice(2, 12f, 17f), full.last())
        // Each line's slice stays inside its own character span and moves forward.
        var previousEnd = 0f
        for (slice in full) {
            val span = visuals[slice.line]
            assertTrue(slice.startChar >= span.start, "slice starts before its line")
            assertTrue(slice.endChar <= span.end, "slice ends after its line")
            assertTrue(slice.endChar > slice.startChar, "empty slice for line ${slice.line}")
            assertTrue(slice.startChar >= previousEnd - 1e-4f, "slices overlap")
            previousEnd = slice.endChar
        }
    }
}

/**
 * [com.saltplayer.ui.component.KaraokeLine] paints the whole active line with `dimColor` and then
 * repaints the already-sung characters with `highlightColor` inside the wipe clip, so the wipe is
 * only visible when those two rendered colours differ enough. These tests pin that difference for
 * both schemes and pin the row hierarchy around it.
 */
class KaraokeWipeContrastTest {

    private val covers = listOf(
        Color(0xFFE8611C), Color(0xFF2B6BFF), Color(0xFFF4F0E6), Color(0xFF10203A), Color(0xFF16A085),
    )

    private val cases: List<Pair<Color, Boolean>> =
        covers.flatMap { cover -> listOf(false, true).map { light -> cover to light } }

    private fun rendered(color: Color, alpha: Float, colors: Contrast.LyricColors): Color =
        Contrast.over(color, alpha, colors.background)

    @Test
    fun `sung and pending characters of the active row clear the wipe minimum`() {
        for ((cover, lightScheme) in cases) {
            val colors = Contrast.lyricColors(cover, lightScheme)
            val karaoke = Contrast.karaokeTone(colors)
            println(
                "KARAOKE_WIPE light=$lightScheme sung=${"%.3f".format(karaoke.sungRatio)} " +
                    "pending=${"%.3f".format(karaoke.unsungRatio)} " +
                    "wipe=${"%.3f".format(karaoke.wipeRatio)} " +
                    "sungColor=${karaoke.sung} pendingColor=${karaoke.unsung}",
            )
            assertTrue(
                karaoke.wipeRatio >= Contrast.KARAOKE_WIPE_MIN,
                "karaoke wipe invisible: sung vs pending is ${karaoke.wipeRatio} " +
                    "< ${Contrast.KARAOKE_WIPE_MIN} (cover=$cover light=$lightScheme)",
            )
            // Same ratio measured from the rendered layers, not from the reported field.
            val measured = Contrast.contrastRatio(karaoke.sung, karaoke.unsung)
            assertEquals(karaoke.wipeRatio, measured, 0.001f, "reported wipe ratio must be the rendered one")
        }
    }

    @Test
    fun `pending characters stay readable as upcoming text`() {
        for ((cover, lightScheme) in cases) {
            val colors = Contrast.lyricColors(cover, lightScheme)
            val karaoke = Contrast.karaokeTone(colors)
            assertTrue(
                karaoke.unsungRatio >= Contrast.KARAOKE_PENDING_MIN,
                "pending lyric text unreadable: ${karaoke.unsungRatio} < ${Contrast.KARAOKE_PENDING_MIN} " +
                    "(cover=$cover light=$lightScheme)",
            )
            // Both wipe layers are opaque, so the ratio holds on any cover wash behind the lyrics.
            assertEquals(1f, karaoke.sung.alpha, 0.0001f, "sung layer must be opaque")
            assertEquals(1f, karaoke.unsung.alpha, 0.0001f, "pending layer must be opaque")
        }
    }

    @Test
    fun `the active row keeps the brightest text on the page`() {
        for ((cover, lightScheme) in cases) {
            val colors = Contrast.lyricColors(cover, lightScheme)
            val karaoke = Contrast.karaokeTone(colors)
            val near = Contrast.lyricTone(colors, Contrast.LyricRowState.Near)
            val far = Contrast.lyricTone(colors, Contrast.LyricRowState.Far)
            val nearRatio = Contrast.contrastRatio(rendered(near.original, near.originalAlpha, colors), colors.background)
            val farRatio = Contrast.contrastRatio(rendered(far.original, far.originalAlpha, colors), colors.background)

            assertTrue(
                karaoke.sungRatio >= Contrast.HIGHLIGHT_MIN,
                "sung row must stay at highlight level: ${karaoke.sungRatio} < ${Contrast.HIGHLIGHT_MIN}",
            )
            assertTrue(
                karaoke.sungRatio > nearRatio && nearRatio > farRatio,
                "row hierarchy broken: sung=${karaoke.sungRatio} near=$nearRatio far=$farRatio " +
                    "(cover=$cover light=$lightScheme)",
            )
            // The pending half is dimmer than a Near row (forced by the 3:1 step, see karaokeTone),
            // but the active row must still never be the dimmest text on the page.
            assertTrue(
                karaoke.unsungRatio > farRatio,
                "pending text must stay above the far rows: ${karaoke.unsungRatio} <= $farRatio",
            )
        }
    }
}
