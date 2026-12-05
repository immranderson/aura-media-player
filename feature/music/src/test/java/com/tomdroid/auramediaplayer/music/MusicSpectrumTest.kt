package com.tomdroid.auramediaplayer.music

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSpectrumTest {
    private fun signal(frequency: Int, oppositePhase: Boolean = false): List<Levels> {
        val rate = 48000
        val analyzer = SpectrumAnalyzer(rate, 2)
        val results = mutableListOf<Levels>()
        for (chunk in 0 until 50) {
            val buffer = ByteBuffer.allocate(960 * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(960) { i ->
                val value = (10000 * sin(2 * PI * frequency * (chunk * 960 + i) / rate)).toInt()
                buffer.putShort(value.toShort())
                buffer.putShort((if (oppositePhase) -value else value).toShort())
            }
            buffer.flip()
            analyzer.consume(buffer) { ms, frame ->
                assertEquals((results.size + 1) * 20L, ms)
                val samples = frame.copyWaveform()
                if (frequency == 0) assertTrue(samples.all { it == 0f })
                else assertTrue(samples.any { it > .15f } && samples.any { it < -.15f })
                results += frame.levels
            }
        }
        return results
    }

    @Test fun differentOctavesDriveDifferentPartsOfTheScene() {
        val bass = signal(55).last()
        val mids = signal(850).last()
        val treble = signal(10000).last()
        assertTrue(bass.bass > 3 * maxOf(bass.mid, bass.high))
        assertTrue(mids.mid > 3 * maxOf(mids.bass, mids.high))
        assertTrue(treble.high > 3 * maxOf(treble.bass, treble.mid))
    }

    @Test fun transientsSettleAndStereoPhaseDoesNotCancelTheMeter() {
        val tone = signal(55, oppositePhase = true)
        assertTrue(tone.first().onset > .4f)
        assertTrue(tone.last().onset < .1f)
        assertEquals(signal(55).last(), tone.last())
        assertTrue(signal(0).all { it == Levels.Quiet })
    }

    @Test fun contoursStayStableAcrossPhaseChangesAndMotionEasesIntoSilence() {
        fun tone(phase: Double) = AudioFrame(Levels(.8f, .3f, .1f, .9f), FloatArray(WAVEFORM_POINTS) {
            (.5 * sin(2 * PI * it / WAVEFORM_POINTS + phase)).toFloat()
        })
        val frame = tone(0.0)
        assertEquals(.5f, frame.contour().fundamental, .001f)
        assertEquals(frame.contour().fundamental, tone(PI / 2).contour().fundamental, .001f)
        assertEquals(0f, frame.contour().second, .001f)

        val motion = VisualMotion()
        val attack = motion.sample(frame, 33).levels.onset
        assertTrue(attack in .4f..0.85f)
        val peak = motion.sample(frame, 66).levels.onset
        assertTrue(peak > attack)
        val release = motion.sample(AudioFrame.Quiet, 99).levels.onset
        assertTrue(release in .5f..peak)
        for (time in 132L..1800L step 33L) motion.sample(AudioFrame.Quiet, time)
        assertTrue(!motion.hasEnergy)
    }

    @Test fun reorderingKeepsIndividualOccurrencesOfTheSameFile() {
        val first = Song("1", "content://test/song", "Song")
        val duplicate = first.copy(id = "2")
        val list = Playlist("mix", "Mix", listOf(first, duplicate))
        assertEquals(listOf(duplicate, first), list.move(0, 1).songs)
        assertEquals(listOf(first, duplicate), list.songs)
        assertEquals(list, list.move(0, -1))
    }
}
