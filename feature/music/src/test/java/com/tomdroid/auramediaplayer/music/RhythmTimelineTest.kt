package com.tomdroid.auramediaplayer.music

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RhythmTimelineTest {
    @Test fun sharedSpectrumSeparatesSixteenBandsAndStereoSides() {
        val frequencies = listOf(27, 70, 94, 145, 230, 320, 410, 570, 820, 1230, 1840, 2600, 3730, 5350, 8000, 12500)
        frequencies.forEachIndexed { detectedBand, hz ->
            val analyzer = SpectrumAnalyzer(48000, 2)
            val samples = ByteBuffer.allocate(9600 * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(9600) { frame ->
                samples.putShort((15000 * sin(2 * PI * hz * frame / 48000)).toInt().toShort())
                samples.putShort(0)
            }
            samples.flip()
            var reading = ChannelSpectrum.Quiet
            var attacks = 0
            analyzer.consume(samples) { _, frame ->
                reading = frame.spectrum
                if (frame.attacks[detectedBand] > 0f) attacks++
            }
            assertTrue("signal in band $detectedBand", reading.left[detectedBand] > .66f)
            for (band in frequencies.indices) {
                assertEquals(0f, reading.right[band], .0001f)
                if (band != detectedBand) {
                    val maximumLeak = if (hz < 180 && kotlin.math.abs(band - detectedBand) == 1) .60f else .21f
                    assertTrue("separate $hz Hz from band $band", reading.left[band] < maximumLeak)
                }
            }
            assertEquals("one attack on the sustained $hz Hz tone", 1, attacks)
        }
    }

    @Test fun cuesUseAudioTimeAndEachSceneMapsTheSameAttacksToItsOwnLanes() {
        fun hit(ms: Long, band: FrequencyBand) = TimedAudioFrame(ms,
            AudioFrame(Levels.Quiet, FloatArray(WAVEFORM_POINTS), attacks = Bands.of { if (it == band.ordinal) .8f else 0f }))
        val frames = listOf(hit(800, FrequencyBand.DEEP_SUB), hit(1000, FrequencyBand.WARMTH),
            hit(1220, FrequencyBand.AIR), hit(3330, FrequencyBand.PRESENCE_HIGH),
            hit(3610, FrequencyBand.MID_CENTER))
        val circuit = rhythmFrame(frames, 1000, RhythmStyle.CIRCUIT)
        assertEquals(listOf(-200L, 0L, 220L, 2330L), circuit.cues.map { it.offsetMs })
        assertEquals(listOf(0, 2, 5, 4), circuit.cues.map { it.lane })
        assertEquals(listOf(0, 1, 2, 2), rhythmFrame(frames, 1000, RhythmStyle.COMET).cues.map { it.lane })
        assertEquals(listOf(0, 1, 3, 2), rhythmFrame(frames, 1000, RhythmStyle.STEPS).cues.map { it.lane })
        assertEquals(.8f, circuit.impact, .0001f)
        val stepApproach = rhythmFrame(frames, 3100, RhythmStyle.STEPS)
        assertTrue(stepApproach.cues.any { it.offsetMs == 230L && it.lane == 2 })
        assertEquals(0f, stepApproach.impact, .0001f)
        assertEquals(.8f, rhythmFrame(frames, 3330, RhythmStyle.STEPS).impact, .0001f)
        assertEquals(0f, rhythmFrame(frames, 5000, RhythmStyle.CIRCUIT).impact, .0001f)
        val onWay = rhythmFrame(frames, 1150, RhythmStyle.CIRCUIT).pilot
        assertTrue(onWay > RhythmStyle.CIRCUIT.center(2) && onWay < RhythmStyle.CIRCUIT.center(5))
    }

    @Test fun loudStereoPeakHasHeightAndTravelsTowardThePlayhead() {
        val analyzer = SpectrumAnalyzer(48000, 2)
        val pcm = ByteBuffer.allocate(960 * 3 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(960 * 3) { index ->
            pcm.putShort(0)
            val peak = if (index in 960 until 1920) 29000 else 500
            pcm.putShort((peak * sin(2 * PI * 600 * index / 48000)).toInt().toShort())
        }
        pcm.flip()
        val frames = mutableListOf<TimedAudioFrame>()
        analyzer.consume(pcm) { offset, frame -> frames.add(TimedAudioFrame(1300 + offset, frame)) }
        assertTrue(frames[1].audio.amplitude.peak > .85f)
        assertTrue(frames[1].audio.amplitude.rms > .4f)
        assertTrue(frames[0].audio.amplitude.peak < .02f)
        val early = AudioWave.from(frames, 400)
        val near = AudioWave.from(frames, 1300)
        assertTrue(early.height(.94f) > .6f)
        assertTrue(near.height(.04f) > .6f)
        assertTrue(early.height(.04f) < .08f)
    }

    @Test fun theTunnelSamplesSignedPeaksOnTheSameGridAsThePlayheadMoves() {
        val audio = AudioFrame(Levels.Quiet, FloatArray(WAVEFORM_POINTS),
            amplitude = WaveAmplitude(.82f, .40f, positive = .82f, negative = .18f))
        val frames = listOf(TimedAudioFrame(780L, audio))
        val still = AudioWave.from(frames, 430L)
        val moved = AudioWave.from(frames, 445L)
        val before = IntArray(AudioWave.SAMPLE_COUNT)
        val after = IntArray(AudioWave.SAMPLE_COUNT)
        still.copyTexturePixels(before)
        moved.copyTexturePixels(after)
        assertTrue(before.contentEquals(after))
        assertTrue(moved.textureOrigin() > still.textureOrigin())
        val brightest = before.maxBy { it and 0xff }
        assertTrue((brightest shr 16 and 0xff) > (brightest shr 8 and 0xff) * 1.5f)
    }

    @Test fun flightDoesNotAdvanceDuringPauseOrJumpWhenResuming() {
        val clock = VisualClock()
        assertEquals(0L, clock.advance(100, true))
        assertEquals(33L, clock.advance(133, true))
        assertEquals(33L, clock.advance(150, false))
        assertEquals(33L, clock.advance(2000, true))
        assertEquals(66L, clock.advance(2033, true))
    }
}
