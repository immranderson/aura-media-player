package com.tomdroid.auramediaplayer.music

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerCrossover
import com.tomdroid.auramediaplayer.playback.PcmBlock
import com.tomdroid.auramediaplayer.playback.publishPcm
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerSignalTest {
    private val rate = 48000

    @Test fun stereoRoutesKeepTheirOriginalChannelAndMonoCanPlayOnEither() {
        val stereo = PcmBlock(1, 0, rate, 2, shortArrayOf(8000, 0, 0, -6000))
        val routes = listOf(SpeakerRoute.LEFT, SpeakerRoute.RIGHT)
        val (left, right) = SpeakerCrossover(rate).split(stereo, routes)
        assertEquals(listOf(7040, 0), left.map { it.toInt() })
        assertEquals(listOf(0, -5280), right.map { it.toInt() })
        val mono = PcmBlock(1, 0, rate, 1, shortArrayOf(8000, -6000))
        val outputs = SpeakerCrossover(rate).split(mono, routes)
        assertTrue(outputs[0].contentEquals(outputs[1]))
    }

    @Test fun surroundKeepsDialogueAndLfeSeparateAndMapsEightChannelSides() {
        val routes = listOf(SpeakerRoute.CENTER, SpeakerRoute.LFE, SpeakerRoute.SURROUND_LEFT,
            SpeakerRoute.SURROUND_RIGHT, SpeakerRoute.BACK_LEFT, SpeakerRoute.BACK_RIGHT)
        val samples = shortArrayOf(0, 0, 1000, 2000, 3000, 4000, 5000, 6000)
        val output = SpeakerCrossover(rate).split(PcmBlock(1, 0, rate, 8, samples), routes)
        assertEquals(listOf(880, 1760, 4400, 5280, 2640, 3520), output.map { it[0].toInt() })
        val six = SpeakerCrossover(rate).split(PcmBlock(1, 0, rate, 6, samples.copyOf(6)), routes.take(4))
        assertEquals(listOf(880, 1760, 2640, 3520), six.map { it[0].toInt() })
    }

    @Test fun screenStereoKeepsLeftAndRightAndFoldsDialogueIntoBothSpeakers() {
        val routes = listOf(SpeakerRoute.SCREEN_LEFT, SpeakerRoute.SCREEN_RIGHT)
        val stereo = PcmBlock(1, 0, rate, 2, shortArrayOf(5000, 0, 0, -5000))
        val (left, right) = SpeakerCrossover(rate).split(stereo, routes)
        assertEquals(listOf(4400, 0), left.map { it.toInt() })
        assertEquals(listOf(0, -4400), right.map { it.toInt() })

        val dialogue = PcmBlock(1, 0, rate, 6, shortArrayOf(0, 0, 6000, 0, 0, 0))
        val (dialogueLeft, dialogueRight) = SpeakerCrossover(rate).split(dialogue, routes)
        assertTrue(dialogueLeft.single() > 1000)
        assertEquals(dialogueLeft.single(), dialogueRight.single())
    }

    @Test fun bandsSeparateTonesAndRecombineWithoutDroppingPartsOfTheSignal() {
        val crossover = listOf(SpeakerRoute.BASS, SpeakerRoute.MID, SpeakerRoute.TREBLE)
        for ((expected, frequency) in listOf(60, 850, 9500).withIndex()) {
            val wave = ShortArray(9600) { (9000 * sin(2 * PI * frequency * it / rate)).toInt().toShort() }
            val block = PcmBlock(1, 0, rate, 1, wave)
            val bands = SpeakerCrossover(rate).split(block, crossover)
            val energy = bands.map { band -> sqrt(band.drop(2000).map { it.toDouble() * it }.average()) }
            assertEquals(energy.max(), energy[expected], 0.0)
            val full = SpeakerCrossover(rate).split(block, listOf(SpeakerRoute.MIX)).single()
            assertTrue(wave.indices.all { i -> abs(bands.sumOf { it[i].toInt() } - full[i]) <= 2 })
        }
    }

    @Test fun pcmTapKeepsDecoderBufferAndEmitsTimestampedChunks() {
        val buffer = ByteBuffer.allocate(4800).order(ByteOrder.LITTLE_ENDIAN)
        repeat(2400) { buffer.putShort(100) }
        buffer.flip()
        val target = Channel<PcmBlock>(4)
        target.publishPcm(buffer, 7, 250L, rate, 2)
        assertEquals(0, buffer.position())
        val first = target.tryReceive().getOrThrow()
        val next = target.tryReceive().getOrThrow()
        assertEquals(7, first.epoch)
        assertEquals(250L, first.positionMs)
        assertEquals(960, first.frames)
        assertEquals(270L, next.positionMs)
        assertEquals(240, next.frames)
        assertEquals(100, next.sample(0, 1).toInt())
    }
}
