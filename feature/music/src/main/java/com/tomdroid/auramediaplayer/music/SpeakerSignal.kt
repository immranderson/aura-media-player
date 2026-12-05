package com.tomdroid.auramediaplayer.music

import java.nio.ByteBuffer
import kotlinx.coroutines.channels.Channel
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt

internal enum class SpeakerRoute(val label: String) {
    MIX("Full mix"), LEFT("Left"), RIGHT("Right"), BASS("Bass"), MID("Mids"), TREBLE("Treble"), OFF("Silent")
}

internal class PcmBlock(
    val epoch: Int, val positionMs: Long, val rate: Int, val channels: Int, private val samples: ShortArray,
) {
    val frames = samples.size / channels
    fun sample(frame: Int, channel: Int) = samples[frame * channels + channel]
}

internal class SpeakerCrossover(rate: Int) {
    private val bassRate = (1 - exp(-2 * PI * 220 / rate)).toFloat()
    private val midRate = (1 - exp(-2 * PI * 2400 / rate)).toFloat()
    private var low = 0f
    private var lowMid = 0f

    fun split(block: PcmBlock, routes: List<SpeakerRoute>, startFrame: Int = 0): List<ShortArray> {
        val outputs = routes.map { ShortArray(block.frames - startFrame) }
        fun count(route: SpeakerRoute) = routes.count { it == route }
        val stereo = maxOf(count(SpeakerRoute.LEFT), count(SpeakerRoute.RIGHT))
        val bands = maxOf(count(SpeakerRoute.BASS), count(SpeakerRoute.MID), count(SpeakerRoute.TREBLE))
        val gain = .88f / maxOf(1, count(SpeakerRoute.MIX) + stereo + bands)
        for (frame in startFrame until block.frames) {
            val left = block.sample(frame, 0).toFloat()
            val right = block.sample(frame, minOf(1, block.channels - 1)).toFloat()
            var sum = left
            for (channel in 1 until block.channels) sum += block.sample(frame, channel)
            val mono = sum / block.channels
            low += bassRate * (mono - low)
            lowMid += midRate * (mono - lowMid)
            for ((index, route) in routes.withIndex()) {
                val signal = when (route) {
                    SpeakerRoute.MIX -> mono
                    SpeakerRoute.LEFT -> left
                    SpeakerRoute.RIGHT -> right
                    SpeakerRoute.BASS -> low
                    SpeakerRoute.MID -> lowMid - low
                    SpeakerRoute.TREBLE -> mono - lowMid
                    SpeakerRoute.OFF -> 0f
                }
                outputs[index][frame - startFrame] = (signal * gain).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return outputs
    }
}

internal fun Channel<PcmBlock>.publishPcm(
    buffer: ByteBuffer, epoch: Int, position: Long, rate: Int, channels: Int,
) {
    val samples = buffer.asShortBuffer()
    val maxSamples = (rate / 50).coerceAtLeast(1) * channels
    var frameOffset = 0L
    while (samples.remaining() >= channels) {
        val length = minOf(maxSamples, samples.remaining() / channels * channels)
        val copy = ShortArray(length)
        samples.get(copy)
        if (trySend(PcmBlock(epoch, position + frameOffset * 1000 / rate, rate, channels, copy)).isClosed) return
        frameOffset += length / channels
    }
}
