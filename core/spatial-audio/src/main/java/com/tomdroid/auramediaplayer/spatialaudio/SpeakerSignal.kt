package com.tomdroid.auramediaplayer.spatialaudio

import com.tomdroid.auramediaplayer.playback.PcmBlock
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt

enum class SpeakerRoute(val label: String) {
    SCREEN_LEFT("Screen left"), SCREEN_RIGHT("Screen right"),
    CENTER("Center"), LFE("LFE"), SURROUND_LEFT("Surround left"), SURROUND_RIGHT("Surround right"),
    BACK_LEFT("Back left"), BACK_RIGHT("Back right"), MIX("Full mix"), LEFT("Left"), RIGHT("Right"), BASS("Bass"), MID("Mids"), TREBLE("Treble"), OFF("Silent")
}

class SpeakerCrossover(rate: Int) {
    private val bassRate = (1 - exp(-2 * PI * 220 / rate)).toFloat()
    private val midRate = (1 - exp(-2 * PI * 2400 / rate)).toFloat()
    private var low = 0f
    private var lowMid = 0f

    private fun channel(block: PcmBlock, frame: Int, index: Int): Float =
        if (index < block.channels) block.sample(frame, index).toFloat() else 0f

    private fun screenChannel(block: PcmBlock, frame: Int, front: Float, side: Int, rear: Int): Float {
        if (block.channels != 6 && block.channels != 8) return front
        val center = channel(block, frame, 2) * .707f
        val surround = channel(block, frame, side) * .5f
        val back = channel(block, frame, rear) * .5f
        // Retain center dialogue and surround content in the stereo screen mix.
        return (front + center + surround + back) / if (block.channels == 8) 2.707f else 2.207f
    }

    fun split(block: PcmBlock, routes: List<SpeakerRoute>, startFrame: Int = 0): List<ShortArray> {
        val outputs = routes.map { ShortArray(block.frames - startFrame) }
        fun count(route: SpeakerRoute) = routes.count { it == route }
        val stereo = maxOf(count(SpeakerRoute.LEFT), count(SpeakerRoute.RIGHT))
        val bands = maxOf(count(SpeakerRoute.BASS), count(SpeakerRoute.MID), count(SpeakerRoute.TREBLE))
        val screenStereo = maxOf(count(SpeakerRoute.SCREEN_LEFT), count(SpeakerRoute.SCREEN_RIGHT))
        val gain = .88f / maxOf(1, count(SpeakerRoute.MIX) + stereo + screenStereo + bands)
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
                    SpeakerRoute.SCREEN_LEFT -> screenChannel(block, frame, left, 4, 6)
                    SpeakerRoute.SCREEN_RIGHT -> screenChannel(block, frame, right, 5, 7)
                    SpeakerRoute.CENTER -> channel(block, frame, 2)
                    SpeakerRoute.LFE -> channel(block, frame, 3)
                    SpeakerRoute.SURROUND_LEFT -> channel(block, frame, if (block.channels == 8) 6 else 4)
                    SpeakerRoute.SURROUND_RIGHT -> channel(block, frame, if (block.channels == 8) 7 else 5)
                    SpeakerRoute.BACK_LEFT -> channel(block, frame, 4)
                    SpeakerRoute.BACK_RIGHT -> channel(block, frame, 5)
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



/** Cabinet dispersion attenuates treble off axis while leaving lower frequencies intact. */
internal class SpeakerTreble(rate: Int) {
    private val step = (1 - exp(-2 * PI * 2300 / rate)).toFloat()
    private val smoothing = (1 - exp(-1.0 / (.025 * rate))).toFloat()
    private var low = 0f
    private var gain = 1f

    fun apply(samples: ShortArray, targetGain: Float) {
        for (index in samples.indices) {
            val dry = samples[index].toFloat()
            low += step * (dry - low)
            gain += smoothing * (targetGain - gain)
            samples[index] = (low + (dry - low) * gain).roundToInt().toShort()
        }
    }
}
