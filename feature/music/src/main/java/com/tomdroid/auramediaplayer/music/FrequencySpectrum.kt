package com.tomdroid.auramediaplayer.music

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class FrequencyRange { SUB, BASS, LOW_MID, MID, PRESENCE, AIR }

internal enum class FrequencyBand(val upperHz: Int, val range: FrequencyRange) {
    DEEP_SUB(47, FrequencyRange.SUB), UPPER_SUB(75, FrequencyRange.SUB),
    LOW_BASS(115, FrequencyRange.BASS), UPPER_BASS(180, FrequencyRange.BASS),
    WARMTH(270, FrequencyRange.LOW_MID), BODY(365, FrequencyRange.LOW_MID), LOW_MID(450, FrequencyRange.LOW_MID),
    MID_LOW(680, FrequencyRange.MID), MID_CENTER(1000, FrequencyRange.MID),
    MID_UPPER(1500, FrequencyRange.MID), MID_HIGH(2200, FrequencyRange.MID),
    PRESENCE_LOW(3100, FrequencyRange.PRESENCE), PRESENCE_MIDDLE(4400, FrequencyRange.PRESENCE),
    PRESENCE_HIGH(6500, FrequencyRange.PRESENCE), BRILLIANCE(9600, FrequencyRange.AIR), AIR(Int.MAX_VALUE, FrequencyRange.AIR),
}

/** Immutable values ordered from sub bass to air. */
internal class Bands private constructor(private val values: FloatArray) {
    operator fun get(index: Int): Float = values[index]
    operator fun get(band: FrequencyBand): Float = values[band.ordinal]

    fun power(range: FrequencyRange): Float {
        var result = 0f
        for (band in byRange.getValue(range)) {
            val level = values[band.ordinal]
            result += level * level
        }
        return result
    }

    companion object {
        private val byRange = FrequencyBand.entries.groupBy(FrequencyBand::range)
        val Quiet = Bands(FloatArray(FrequencyBand.entries.size))
        fun of(value: (Int) -> Float) = Bands(FloatArray(FrequencyBand.entries.size, value))
    }
}

internal data class ChannelSpectrum(val left: Bands, val right: Bands) {
    fun combined(index: Int): Float {
        val l = left[index]
        val r = right[index]
        return sqrt((l * l + r * r) * .5f)
    }

    fun combined(range: FrequencyRange): Float = sqrt((left.power(range) + right.power(range)) * .5f)

    fun pan(range: FrequencyRange): Float {
        val l = sqrt(left.power(range))
        val r = sqrt(right.power(range))
        return (r - l) / (l + r + .05f)
    }

    companion object { val Quiet = ChannelSpectrum(Bands.Quiet, Bands.Quiet) }
}

/** Decoder-thread analyzer. Transform channels separately before combining power to avoid phase cancellation. */
internal class FrequencySpectrum(private val rate: Int, private val channels: Int) {
    private val length = Integer.highestOneBit(rate / 18).coerceIn(256, 8192)
    private val mask = length - 1
    private val pcm = Array(channels) { FloatArray(length) }
    private val real = FloatArray(length)
    private val imaginary = FloatArray(length)
    private val window = FloatArray(length) { (.5 - .5 * cos(it * 2.0 * PI / (length - 1))).toFloat() }
    private val normalization = 2f / (length * window.sumOf { (it * it).toDouble() }).toFloat()
    private val reverse = IntArray(length) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(length)) }
    private val cosine = FloatArray(length / 2) { cos(-it * 2.0 * PI / length).toFloat() }
    private val sine = FloatArray(length / 2) { sin(-it * 2.0 * PI / length).toFloat() }
    private val bandForBin = IntArray(length / 2) { bin ->
        FrequencyBand.entries.indexOfFirst { bin.toFloat() * rate / length < it.upperHz }
    }
    private val leftPower = FloatArray(FrequencyBand.entries.size)
    private val rightPower = FloatArray(FrequencyBand.entries.size)
    private val channelPower = FloatArray(FrequencyBand.entries.size)
    private var cursor = 0
    val centerDelayMs = length * 500L / rate

    fun write(channel: Int, sample: Float) { pcm[channel][cursor] = sample }
    fun advance() { cursor = (cursor + 1) and mask }

    fun measure(): ChannelSpectrum {
        leftPower.fill(0f)
        rightPower.fill(0f)
        var leftCount = 0
        var rightCount = 0
        for (channel in 0 until channels) {
            transform(pcm[channel])
            channelPower.fill(0f)
            for (bin in 1 until length / 2) {
                val magnitude = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                channelPower[bandForBin[bin]] += magnitude
            }
            // Android's conventional interleaved PCM order starts with FL, FR, FC and LFE.
            // Analyze surrounds independently and add their power to the corresponding side.
            val left = channels == 1 || channel !in rightOnly
            val right = channels == 1 || channel !in leftOnly
            if (left) leftCount++
            if (right) rightCount++
            for (band in channelPower.indices) {
                if (left) leftPower[band] += channelPower[band]
                if (right) rightPower[band] += channelPower[band]
            }
        }
        fun envelope(power: FloatArray, count: Int) = Bands.of { band ->
            (sqrt(power[band] * normalization / count.coerceAtLeast(1)) * 2.8f).coerceIn(0f, 1f)
        }
        return ChannelSpectrum(envelope(leftPower, leftCount), envelope(rightPower, rightCount))
    }

    private fun transform(channel: FloatArray) {
        for (index in 0 until length) {
            real[reverse[index]] = channel[(cursor + index) and mask] * window[index]
            imaginary[reverse[index]] = 0f
        }
        var span = 2
        while (span <= length) {
            val half = span / 2
            val stride = length / span
            var start = 0
            while (start < length) {
                for (offset in 0 until half) {
                    val a = start + offset
                    val b = a + half
                    val phase = offset * stride
                    val x = real[b] * cosine[phase] - imaginary[b] * sine[phase]
                    val y = real[b] * sine[phase] + imaginary[b] * cosine[phase]
                    real[b] = real[a] - x
                    imaginary[b] = imaginary[a] - y
                    real[a] += x
                    imaginary[a] += y
                }
                start += span
            }
            span *= 2
        }
    }

    private companion object {
        val leftOnly = setOf(0, 4, 6)
        val rightOnly = setOf(1, 5, 7)
    }
}

/** Detect independent attacks from rising energy. Refractory windows keep one hit from making a string of notes. */
internal class BandAttacks {
    private val previous = FloatArray(FrequencyBand.entries.size)
    private val floor = FloatArray(FrequencyBand.entries.size)
    private val last = LongArray(FrequencyBand.entries.size) { -1000L }

    fun measure(spectrum: ChannelSpectrum, timeMs: Long): Bands = Bands.of { index ->
        val level = spectrum.combined(index)
        val rise = level - previous[index]
        val contrast = level - floor[index]
        previous[index] = level
        floor[index] += (level - floor[index]) * if (level > floor[index]) .11f else .20f
        if (level < .043f || rise < .012f || contrast < .030f || timeMs - last[index] < 115L) 0f
        else {
            last[index] = timeMs
            (.19f + 1.35f * contrast + .8f * rise).coerceIn(0f, 1f)
        }
    }
}
