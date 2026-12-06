package com.tomdroid.auramediaplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** A linked gain envelope preserves channel balance, including for spatial output.
 * A 5 ms peak window catches transients before output without delaying the transport.
 */
internal class NightListening {
    private var gain = 1f
    fun reset() { gain = 1f }
    fun process(input: ByteBuffer, target: ByteBuffer, channels: Int, rate: Int) {
        val samples = input.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val blockFrames = (rate / 200).coerceAtLeast(1)
        while (samples.remaining() >= channels) {
            val frames = minOf(samples.remaining() / channels, blockFrames)
            val end = samples.position() + frames * channels
            var peak = 1
            for (index in samples.position() until end) peak = maxOf(peak, abs(samples.get(index).toInt()))
            val ceiling = 26000f / peak
            val wanted = minOf(1.8f, ceiling)
            val start = minOf(gain, ceiling)
            val release = 1f - exp(-frames / (.22f * rate))
            gain = if (wanted <= start) wanted else start + (wanted - start) * release
            for (frame in 1..frames) {
                val linked = start + (gain - start) * frame / frames
                repeat(channels) { target.putShort((linked * samples.get()).roundToInt().toShort()) }
            }
        }
    }
}
