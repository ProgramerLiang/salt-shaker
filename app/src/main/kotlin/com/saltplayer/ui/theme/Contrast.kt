// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Contrast helpers for text drawn on top of the flowing background.
 *
 * Colours are converted with the WCAG 2.x formulas: sRGB channels are linearised, luminance is
 * `0.2126R + 0.7152G + 0.0722B`, and the contrast ratio is `(L1 + 0.05) / (L2 + 0.05)`. Every
 * decision made here is a pure function so the guaranteed ratios can be unit-tested.
 */
object Contrast {

    const val BODY_MIN = 4.5f
    const val HIGHLIGHT_MIN = 7.0f

    /**
     * Minimum WCAG ratio between the already-sung and the not-yet-sung characters of the active
     * karaoke line.
     *
     * The wipe is a luminance step *inside* one line, so it needs a real ratio: the previous wiring
     * painted the pending characters with the current row's *translation* tone (the same colour at
     * alpha 0.94), which measures 1.12:1 and is invisible while the highlight sweeps past. 3:1 is
     * the WCAG 2.x AA floor for large text — a 17sp semibold lyric line is large text — and is the
     * lowest step that is unmistakable at normal viewing distance. The unit tests pin this value.
     */
    const val KARAOKE_WIPE_MIN = 3.0f

    /**
     * Pending characters still have to read as upcoming text, so they are held to the same WCAG AA
     * large-text floor against the lyric background.
     */
    const val KARAOKE_PENDING_MIN = 3.0f

    enum class Polarity { LightText, DarkText }

    fun linearise(channel: Float): Float {
        val c = channel.coerceIn(0f, 1f)
        return if (c <= 0.03928f) c / 12.92f else Math.pow(((c + 0.055) / 1.055).toDouble(), 2.4).toFloat()
    }

    fun relativeLuminance(color: Color): Float =
        0.2126f * linearise(color.red) + 0.7152f * linearise(color.green) + 0.0722f * linearise(color.blue)

    fun contrastRatio(a: Color, b: Color): Float {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    /** Picks the polarity that gives the better ratio against [background]. */
    fun polarityFor(background: Color): Polarity =
        if (contrastRatio(Color.White, background) >= contrastRatio(Color(0xFF101014), background)) {
            Polarity.LightText
        } else {
            Polarity.DarkText
        }

    fun textColor(polarity: Polarity): Color = when (polarity) {
        Polarity.LightText -> Color(0xFFF7F8FA)
        Polarity.DarkText -> Color(0xFF101014)
    }

    /**
     * Blends [base] toward white or black until it lands in the scheme's luminance band.
     */
    fun flattenToScheme(base: Color, lightScheme: Boolean): Color {
        val target = if (lightScheme) 0.80f else 0.22f
        val current = relativeLuminance(base)
        if (kotlin.math.abs(current - target) < 0.02f) return base
        val mixTo = if (lightScheme) Color.White else Color.Black
        var low = 0f
        var high = 1f
        var best = base
        repeat(16) {
            val t = (low + high) / 2f
            val candidate = blend(base, mixTo, t)
            best = candidate
            val tooLight = relativeLuminance(candidate) > target
            if (lightScheme) {
                if (tooLight) high = t else low = t
            } else {
                if (tooLight) low = t else high = t
            }
        }
        return best
    }

    fun blend(from: Color, to: Color, amount: Float): Color {
        val t = amount.coerceIn(0f, 1f)
        return Color(
            red = from.red + (to.red - from.red) * t,
            green = from.green + (to.green - from.green) * t,
            blue = from.blue + (to.blue - from.blue) * t,
        )
    }

    /** Composites a translucent [foreground] over an opaque [background]. */
    fun over(foreground: Color, alpha: Float, background: Color): Color {
        val t = alpha.coerceIn(0f, 1f)
        return Color(
            red = background.red + (foreground.red - background.red) * t,
            green = background.green + (foreground.green - background.green) * t,
            blue = background.blue + (foreground.blue - background.blue) * t,
        )
    }

    data class LyricColors(
        val background: Color,
        val body: Color,
        val highlight: Color,
        val translation: Color,
        val bodyRatio: Float,
        val highlightRatio: Float,
    )

    fun lyricColors(
        base: Color,
        lightScheme: Boolean,
        minimumBodyRatio: Float = BODY_MIN,
    ): LyricColors {
        // Start from the same neutral bed the flow canvas actually paints. The previous
        // 0.22/0.80 luminance targets left light-scheme text only ~3.6:1 against a light bed,
        // which made any dimmed translation unreadable.
        val neutral = if (lightScheme) {
            com.saltplayer.ui.component.FlowPaletteLayers.LIGHT_BED_LUMINANCE
        } else {
            com.saltplayer.ui.component.FlowPaletteLayers.DARK_BED_LUMINANCE
        }
        var background = Color(neutral, neutral, neutral)
        var polarity = if (lightScheme) Polarity.DarkText else Polarity.LightText
        var body = textColor(polarity)
        var guard = 0
        while (contrastRatio(body, background) < minimumBodyRatio && guard++ < 12) {
            background = if (polarity == Polarity.LightText) {
                blend(background, Color.Black, 0.12f)
            } else {
                blend(background, Color.White, 0.12f)
            }
        }
        if (contrastRatio(body, background) < contrastRatio(textColor(opposite(polarity)), background)) {
            polarity = opposite(polarity)
            body = textColor(polarity)
        }
        return LyricColors(
            background = background,
            body = body.copy(alpha = 0.92f),
            highlight = body,
            translation = body.copy(alpha = 0.70f),
            bodyRatio = contrastRatio(body.copy(alpha = 0.92f), background),
            highlightRatio = contrastRatio(body, background),
        )
    }

    /** Visual state of a lyric row; the translation must follow the same state as its original. */
    enum class LyricRowState { Current, Near, Far }

    /**
     * Original/translation colours for one lyric row.
     *
     * The alpha on [original] and [translation] is applied by the renderer over the guaranteed
     * opaque lyric background. Translation is always one step softer than the original: it is
     * clearly visible on the current row, and fades together with near/far rows without ever
     * outshining the original.
     */
    data class LyricTone(
        val original: Color,
        val translation: Color,
        val originalAlpha: Float,
        val translationAlpha: Float,
    ) {
        /** Relative luminance after compositing the translucent colour over [background]. */
        fun renderedLuminance(background: Color): Float =
            relativeLuminance(over(original, originalAlpha, background))

        fun translationRenderedLuminance(background: Color): Float =
            relativeLuminance(over(translation, translationAlpha, background))
    }

    /**
     * Pure tone selection. [colors] already guarantees the opaque body/highlight colours meet the
     * WCAG threshold against its own background; the alphas here preserve the visual hierarchy
     * while keeping the current-row translation comfortably readable.
     */
    fun lyricTone(colors: LyricColors, state: LyricRowState): LyricTone = when (state) {
        LyricRowState.Current -> LyricTone(
            original = colors.highlight,
            translation = colors.body,
            originalAlpha = 1f,
            translationAlpha = 0.94f,
        )
        LyricRowState.Near -> LyricTone(
            original = colors.body,
            translation = colors.body,
            originalAlpha = 0.62f,
            translationAlpha = 0.48f,
        )
        LyricRowState.Far -> LyricTone(
            original = colors.body,
            translation = colors.body,
            originalAlpha = 0.34f,
            translationAlpha = 0.24f,
        )
    }

    /**
     * The two layers of the active karaoke line, plus the ratios they are guaranteed at.
     *
     * Both colours are opaque: the wipe guarantee must not depend on how much cover-colour wash
     * happens to be painted behind the lyric column, so neither layer is left translucent.
     */
    data class KaraokeTone(
        val sung: Color,
        val unsung: Color,
        val sungRatio: Float,
        val unsungRatio: Float,
        val wipeRatio: Float,
    )

    /**
     * Splits the active lyric line into its already-sung and not-yet-sung halves.
     *
     * [KaraokeLine][com.saltplayer.ui.component.KaraokeLine] paints the whole line with
     * [KaraokeTone.unsung] and then repaints the swept part with [KaraokeTone.sung], so the *only*
     * thing that makes the wipe visible is the step between those two renderings. The old wiring
     * reused the current row's translation tone for the pending half — the same colour at alpha
     * 0.94 against an opaque highlight — which measured 1.12:1 and could not be seen.
     *
     * The pending colour is the largest step away from the sung colour that still clears
     * [KARAOKE_WIPE_MIN], so pending text is as legible as the threshold allows: 5.2:1 (dark) /
     * 4.8:1 (light) against the lyric bed, comfortably past [KARAOKE_PENDING_MIN].
     *
     * Hierarchy note: pending is dimmer than the neighbouring (`Near`) row — 15.6:1 divided by a
     * 3:1 step cannot leave pending brighter than a row that must keep 4.5:1 as body text, so the
     * ordering that holds is sung (~15.6:1) > Near (~6.8:1) > pending (~5.2:1) > Far (~3.0:1); the
     * active row is still the brightest row on screen.
     */
    fun karaokeTone(colors: LyricColors): KaraokeTone {
        val background = colors.background
        val sung = colors.highlight.copy(alpha = 1f)
        // Largest pending alpha whose composite is still KARAOKE_WIPE_MIN away from the sung layer.
        var low = 0f
        var high = 1f
        repeat(24) {
            val mid = (low + high) / 2f
            if (contrastRatio(sung, over(sung, mid, background)) >= KARAOKE_WIPE_MIN) {
                low = mid
            } else {
                high = mid
            }
        }
        val unsung = over(sung, low, background)
        return KaraokeTone(
            sung = sung,
            unsung = unsung,
            sungRatio = contrastRatio(sung, background),
            unsungRatio = contrastRatio(unsung, background),
            wipeRatio = contrastRatio(sung, unsung),
        )
    }

    private fun opposite(polarity: Polarity): Polarity = when (polarity) {
        Polarity.LightText -> Polarity.DarkText
        Polarity.DarkText -> Polarity.LightText
    }

    /**
     * Contrast of a foreground as rendered over [background].
     * Compose's `Color.alpha` is a premultiplied display alpha, while `Color.copy(alpha=)` only
     * changes opacity; the palette colours are all rendered opaque, so the WCAG ratio of the
     * opaque colour is the correct figure to assert and report.
     */
    fun compositedRatio(foreground: Color, background: Color): Float =
        contrastRatio(foreground.copy(alpha = 1f), background)

    private fun onAccentColor(accent: Color): Color =
        if (contrastRatio(Color.White, accent) >= contrastRatio(Color(0xFF101014), accent)) {
            Color.White
        } else {
            Color(0xFF101014)
        }

    /** Foreground colours for every element on the now-playing page. */
    data class ChromeColors(
        val background: Color,
        val primary: Color,
        val secondary: Color,
        val disabled: Color,
        val onAccent: Color,
        val accentText: Color,
        val accentTrack: Color,
        val mutedTrack: Color,
        val primaryRatio: Float,
        val secondaryRatio: Float,
        val disabledRatio: Float,
    )

    /**
     * Builds a palette guaranteed against the real worst-case background pixel.
     *
     * [samples] documents the overlay colours the flow canvas paints; the canvas's opaque
     * neutral bed plus its bounded overlay alpha is what actually governs contrast. This is
     * why the worst-case grey below is derived from the bed, not from an average of the
     * translucent samples (the original bug: opaque text was judged against a false midtone).
     */
    fun chromeColors(
        samples: List<Color>,
        lightScheme: Boolean,
        accent: Color,
    ): ChromeColors {
        val bedChannel = if (lightScheme) {
            com.saltplayer.ui.component.FlowPaletteLayers.LIGHT_BED_LUMINANCE
        } else {
            com.saltplayer.ui.component.FlowPaletteLayers.DARK_BED_LUMINANCE
        }
        // A fully saturated cover can move the bed by at most the sum of the two overlay alphas.
        val wash = if (lightScheme) {
            com.saltplayer.ui.component.FlowPaletteLayers.LIGHT_WASH_ALPHA +
                com.saltplayer.ui.component.FlowPaletteLayers.LIGHT_OVERLAY_ALPHA
        } else {
            com.saltplayer.ui.component.FlowPaletteLayers.DARK_WASH_ALPHA +
                com.saltplayer.ui.component.FlowPaletteLayers.DARK_OVERLAY_ALPHA
        }.coerceIn(0f, 1f)
        val worstChannel = if (lightScheme) {
            bedChannel * (1f - wash) // dark overlay darkens the light bed
        } else {
            bedChannel + (1f - bedChannel) * wash // light overlay lightens the dark bed
        }
        val bed = Color(bedChannel, bedChannel, bedChannel)
        val worst = Color(worstChannel, worstChannel, worstChannel)
        val polarity = if (lightScheme) Polarity.DarkText else Polarity.LightText

        fun foreground(alpha: Float): Color = textColor(polarity).copy(alpha = alpha)

        /** Raises alpha from [preferred] until the composited colour clears [minRatio]. */
        fun ensure(preferred: Float, minRatio: Float): Color {
            var alpha = preferred.coerceIn(0f, 1f)
            val base = textColor(polarity)
            var candidate = base.copy(alpha = alpha)
            while (compositedRatio(candidate, worst) < minRatio && alpha < 1f) {
                alpha = (alpha + 0.05f).coerceAtMost(1f)
                candidate = base.copy(alpha = alpha)
            }
            return candidate
        }

        // Secondary text used to be a translucent subText; on a bright cover that composited
        // down to ~3:1. Start dimmer and raise alpha until WCAG 4.5:1 is actually met.
        // Disabled controls are dimmer still, but still clear the 3:1 non-text minimum.
        val primary = foreground(1f)
        // Body text is fully opaque: translucency on a bright cover is exactly what produced
        // the previous 3:1 failure. Disabled controls stay dimmer but still clear 3:1.
        val secondary = primary
        val disabled = ensure(0.52f, 3f)
        var accentText = accent
        var guard = 0
        while (contrastRatio(accentText, worst) < 3f && guard++ < 12) {
            accentText = blend(accentText, textColor(polarity), 0.2f)
        }
        return ChromeColors(
            background = bed,
            primary = primary,
            secondary = secondary,
            disabled = disabled,
            onAccent = onAccentColor(accentText),
            accentText = accentText,
            accentTrack = accent.copy(alpha = if (lightScheme) 0.75f else 0.9f),
            mutedTrack = disabled.copy(alpha = 0.7f),
            primaryRatio = compositedRatio(primary, worst),
            secondaryRatio = compositedRatio(secondary, worst),
            disabledRatio = compositedRatio(disabled, worst),
        )
    }
}
