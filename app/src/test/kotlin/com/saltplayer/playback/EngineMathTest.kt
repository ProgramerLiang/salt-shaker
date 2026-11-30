// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Corripo
package com.saltplayer.playback

import com.saltplayer.data.prefs.BackendPreference
import com.saltplayer.playback.gst.GstAudioEngine
import com.saltplayer.playback.mpv.MpvAudioEngine
import com.saltplayer.playback.sound.JavaSoundAudioEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineMathTest {

    @Test
    fun `zero dB is unity gain`() {
        assertEquals(1.0, EngineMath.dbToGain(0.0), 1e-9)
    }

    @Test
    fun `minus six dB halves the amplitude`() {
        assertTrue(kotlin.math.abs(EngineMath.dbToGain(-6.0206) - 0.5) < 1e-3)
    }

    @Test
    fun `replay gain is folded into the effective volume`() {
        assertEquals(0.5, EngineMath.combineVolume(0.5f, null), 1e-6)
        assertEquals(1.0, EngineMath.combineVolume(0.5f, 6.0206), 1e-3)
    }

    @Test
    fun `combined volume is clamped to a safe range`() {
        assertEquals(8.0, EngineMath.combineVolume(1f, 40.0), 1e-6)
        assertEquals(0.0, EngineMath.combineVolume(0f, -40.0), 1e-6)
    }
}

/**
 * Registry behaviour with an injected environment, so the assertions describe the code and not the
 * machine running it: a CI runner has neither GStreamer nor a sound card, a developer box has both.
 *
 * [EngineRegistryRealEnvironmentTest] covers the real prober separately.
 */
class EngineRegistryTest {

    /** Answers [EngineProber.verify] from a fixed script and records which backends were probed. */
    private class FakeProber(vararg unavailable: String) : EngineProber {
        private val rejected = unavailable.toSet()
        val probed = mutableListOf<String>()

        override fun verify(engine: AudioEngine) {
            probed += engine.id
            if (engine.id in rejected) {
                throw EngineUnavailableException("injected: '${engine.id}' is not installed on this machine")
            }
        }
    }

    /** Runs [EngineRegistry.create] against an injected environment and returns the chosen id. */
    private fun chosenId(
        prober: EngineProber,
        preference: BackendPreference,
        lastWorking: String? = null,
    ): String? = EngineRegistry(prober).create(preference, lastWorking)?.let { prepared ->
        val id = prepared.engine.id
        prepared.engine.close()
        id
    }

    @Test
    fun `every advertised backend is either available with capabilities or unavailable with a reason`() {
        // One backend rejected, two accepted: both branches of the reporting rule are exercised.
        val probes = EngineRegistry(FakeProber(MpvAudioEngine.ID)).probeAll()
        assertEquals(3, probes.size)
        assertEquals(
            listOf(GstAudioEngine.ID, MpvAudioEngine.ID, JavaSoundAudioEngine.ID),
            probes.map { it.id },
            "backends are advertised in the documented priority order",
        )
        for (probe in probes) {
            if (probe.available) {
                assertTrue(probe.capabilities.supportedFeatures().isNotEmpty())
            } else {
                assertTrue(probe.detail.isNotBlank(), "${probe.id} must explain why it is unavailable")
            }
        }
        assertTrue(probes.first { it.id == MpvAudioEngine.ID }.available.not(), "the injected rejection must be reported")
    }

    @Test
    fun `java sound is always offered as the documented fallback`() {
        // When the probe accepts it, it is reported available.
        val working = EngineRegistry(FakeProber()).probeAll()
        assertTrue(working.any { it.id == JavaSoundAudioEngine.ID && it.available })

        // On a machine where nothing works it is still advertised, last in priority order, with a
        // reason — the settings screen must never silently drop the documented fallback.
        val empty = EngineRegistry(FakeProber(GstAudioEngine.ID, MpvAudioEngine.ID, JavaSoundAudioEngine.ID)).probeAll()
        assertEquals(3, empty.size)
        assertEquals(JavaSoundAudioEngine.ID, empty.last().id)
        assertTrue(empty.last().detail.isNotBlank())
    }

    @Test
    fun `gstreamer is probed first and reports its capabilities`() {
        val prober = FakeProber()
        val gst = EngineRegistry(prober).probeAll().first { it.id == GstAudioEngine.ID }
        assertEquals(GstAudioEngine.ID, prober.probed.first(), "GStreamer is the top priority backend")
        assertTrue(gst.available, "an accepted probe must be reported as available: ${gst.detail}")
        assertTrue(gst.capabilities.gapless)
        assertEquals(GstAudioEngine().capabilities, gst.capabilities, "capabilities come from the engine, not the registry")
    }

    @Test
    fun `create honours the pinned preference and reports the chosen backend`() {
        val prober = FakeProber()
        val prepared = EngineRegistry(prober).create(BackendPreference.JavaSound)
        assertNotNull(prepared, "the pinned backend is usable here, so create must return it")
        assertEquals(JavaSoundAudioEngine.ID, prepared.engine.id)
        assertEquals(listOf(JavaSoundAudioEngine.ID), prober.probed, "a pinned preference probes only that backend")
        prepared.engine.close()
    }

    @Test
    fun `create walks the priority order and honours the last working backend`() {
        // GStreamer rejected → the next backend in priority order is used.
        assertEquals(MpvAudioEngine.ID, chosenId(FakeProber(GstAudioEngine.ID), BackendPreference.Auto))
        // Both native backends rejected → the Java Sound fallback is used.
        assertEquals(
            JavaSoundAudioEngine.ID,
            chosenId(FakeProber(GstAudioEngine.ID, MpvAudioEngine.ID), BackendPreference.Auto),
        )
        // A remembered working backend is tried before the built-in priority order.
        assertEquals(
            JavaSoundAudioEngine.ID,
            chosenId(FakeProber(), BackendPreference.Auto, lastWorking = JavaSoundAudioEngine.ID),
        )
        // Nothing works at all → null, never an unprepared engine.
        assertNull(
            chosenId(
                FakeProber(GstAudioEngine.ID, MpvAudioEngine.ID, JavaSoundAudioEngine.ID),
                BackendPreference.Auto,
            ),
        )
    }
}

/**
 * The default prober must still probe the real machine.
 *
 * Every assertion here holds in any environment because it compares the registry's report with a
 * direct probe of the same backend — a registry that hardcodes availability fails everywhere,
 * while a runner without GStreamer or a sound card passes with the honest "unavailable" verdict
 * (and, on a developer machine with GStreamer, the same test asserts the real gapless backend).
 */
class EngineRegistryRealEnvironmentTest {

    /** Probes one backend exactly like [EngineProber.Real] does; returns the failure, if any. */
    private fun probeDirectly(engine: AudioEngine): String? {
        val failure = try {
            engine.prepare()
            null
        } catch (error: Throwable) {
            error.message ?: error::class.java.simpleName
        } finally {
            runCatching { engine.close() }
        }
        return failure
    }

    @Test
    fun `the default prober reports this machine's real audio environment`() {
        val probes = EngineRegistry().probeAll()
        assertEquals(
            listOf(GstAudioEngine.ID, MpvAudioEngine.ID, JavaSoundAudioEngine.ID),
            probes.map { it.id },
            "backends are advertised in the documented priority order",
        )

        val direct = mapOf(
            GstAudioEngine.ID to probeDirectly(GstAudioEngine()),
            MpvAudioEngine.ID to probeDirectly(MpvAudioEngine()),
            JavaSoundAudioEngine.ID to probeDirectly(JavaSoundAudioEngine()),
        )

        for (probe in probes) {
            val failure = direct.getValue(probe.id)
            assertEquals(
                failure == null,
                probe.available,
                "${probe.id}: registry said available=${probe.available} ('${probe.detail}') " +
                    "but a direct probe said ${failure ?: "usable"}",
            )
            if (failure != null) {
                assertTrue(probe.detail.isNotBlank(), "${probe.id} must report the probe failure as its reason")
                if (probe.id != JavaSoundAudioEngine.ID) {
                    assertNotNull(probe.installHint, "${probe.id} must tell the user how to install it")
                }
            }
        }

        val gst = probes.first { it.id == GstAudioEngine.ID }
        assertEquals(GstAudioEngine().use { it.capabilities }, gst.capabilities)
        if (gst.available) {
            assertTrue(gst.capabilities.gapless, "the backend reported as available must keep its gapless promise")
            assertTrue(gst.detail.isNotBlank(), "an available backend must describe itself: '${gst.detail}'")
        }
        assertEquals(JavaSoundAudioEngine().use { it.capabilities }, probes.first { it.id == JavaSoundAudioEngine.ID }.capabilities)
    }
}
