package com.tomdroid.auramediaplayer.music

import com.tomdroid.auramediaplayer.playback.PcmBlock
import com.tomdroid.auramediaplayer.playback.publishPcm
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.Channel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.sin

internal data class Levels(val bass: Float, val mid: Float, val high: Float, val onset: Float) {
    companion object { val Quiet = Levels(0f, 0f, 0f, 0f) }
}

internal const val WAVEFORM_POINTS = 64

internal class AudioFrame(
    val levels: Levels,
    private val waveform: FloatArray,
    val spectrum: ChannelSpectrum = ChannelSpectrum.Quiet,
    val attacks: Bands = Bands.Quiet,
    val amplitude: WaveAmplitude = WaveAmplitude.Silent,
) {
    fun copyWaveform() = waveform.copyOf()

    // Magnitudes preserve the contour of the signal without jumping when a new PCM window has a different phase.
    fun contour(): WaveContour {
        fun magnitude(harmonic: Int): Float {
            var cosine = 0f
            var sine = 0f
            for (i in waveform.indices) {
                cosine += waveform[i] * cosines[harmonic][i]
                sine += waveform[i] * sines[harmonic][i]
            }
            return (sqrt(cosine * cosine + sine * sine) * (2f / WAVEFORM_POINTS)).coerceAtMost(1f)
        }
        return WaveContour(magnitude(0), magnitude(1), magnitude(2))
    }

    companion object {
        val Quiet = AudioFrame(Levels.Quiet, FloatArray(WAVEFORM_POINTS))
        private val cosines = Array(3) { harmonic ->
            FloatArray(WAVEFORM_POINTS) { slot -> cos(2 * PI * (harmonic + 1) * slot / WAVEFORM_POINTS).toFloat() }
        }
        private val sines = Array(3) { harmonic ->
            FloatArray(WAVEFORM_POINTS) { slot -> sin(2 * PI * (harmonic + 1) * slot / WAVEFORM_POINTS).toFloat() }
        }
    }
}

internal class SpectrumAnalyzer(private val rate: Int, private val channels: Int) {
    private val frequencies = FrequencySpectrum(rate, channels)
    private val attacks = BandAttacks()
    private val hop = (rate / 50).coerceAtLeast(1)
    private val waveform = FloatArray(WAVEFORM_POINTS)
    private var frames = 0
    private var previous = Levels.Quiet
    private var bassFloor = 0f
    private var positivePeak = 0f
    private var negativePeak = 0f
    private var sumSquares = 0f
    val centerDelayMs get() = frequencies.centerDelayMs
    var framesRead = 0L
        private set

    fun consume(buffer: ByteBuffer, emit: (Long, AudioFrame) -> Unit) {
        while (buffer.remaining() >= channels * 2) {
            var voice = 0f
            for (ch in 0 until channels) {
                val sample = buffer.short / 32768f
                if (ch == 0) voice = sample
                frequencies.write(ch, sample)
                positivePeak = maxOf(positivePeak, sample)
                negativePeak = maxOf(negativePeak, -sample)
                sumSquares += sample * sample
            }
            frequencies.advance()
            val index = frames * WAVEFORM_POINTS / hop
            if (abs(voice) > abs(waveform[index])) waveform[index] = voice
            framesRead++
            if (++frames == hop) {
                val spectrum = frequencies.measure()
                fun envelope(first: FrequencyRange, second: FrequencyRange, old: Float): Float {
                    val a = spectrum.combined(first)
                    val b = spectrum.combined(second)
                    val level = sqrt(a * a + b * b).coerceAtMost(1f)
                    return old + (level - old) * if (level > old) 0.75f else 0.17f
                }
                val bass = envelope(FrequencyRange.SUB, FrequencyRange.BASS, previous.bass)
                val transient = ((bass - bassFloor) * 2.2f).coerceIn(0f, 1f)
                bassFloor += (bass - bassFloor) * 0.09f
                previous = Levels(bass, envelope(FrequencyRange.LOW_MID, FrequencyRange.MID, previous.mid),
                    envelope(FrequencyRange.PRESENCE, FrequencyRange.AIR, previous.high),
                    maxOf(transient, previous.onset * 0.83f))
                val offset = framesRead * 1000L / rate
                val amplitude = WaveAmplitude(maxOf(positivePeak, negativePeak), sqrt(sumSquares / (hop * channels)), positivePeak, negativePeak)
                emit(offset, AudioFrame(previous, waveform.copyOf(), spectrum, attacks.measure(spectrum, offset), amplitude))
                positivePeak = 0f
                negativePeak = 0f
                sumSquares = 0f
                waveform.fill(0f)
                frames = 0
            }
        }
    }
}

/** The decoder runs ahead of the speakers. Render the envelope for the player's audible position. */
@OptIn(UnstableApi::class)
internal class MusicSpectrum : BaseAudioProcessor() {
    private var analyzer: SpectrumAnalyzer? = null
    val spatialInput = MutableStateFlow<Channel<PcmBlock>?>(null)
    val decoderEpoch = MutableStateFlow(0)
    // Media3 invokes the processor on its playback thread. Publish immutable history
    // for the main-thread visualizer without sharing the processor's mutable arrays.
    private val history = MutableStateFlow<List<TimedAudioFrame>>(emptyList())
    private var startMs = 0L
    private var nextBufferMs: Long? = null

    fun bufferStartsAt(positionMs: Long) {
        nextBufferMs = positionMs
    }

    override fun onConfigure(input: AudioFormat): AudioFormat =
        if (input.encoding == C.ENCODING_PCM_16BIT) input else AudioFormat.NOT_SET

    override fun onFlush(metadata: StreamMetadata) {
        startMs = metadata.positionOffsetUs / 1000
        nextBufferMs = null
        history.value = emptyList()
        decoderEpoch.value++
        analyzer = if (inputAudioFormat.sampleRate > 0 && inputAudioFormat.channelCount > 0)
            SpectrumAnalyzer(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val start = inputBuffer.position()
        val analysis = analyzer
        nextBufferMs?.let { position ->
            if (analysis != null) startMs = position - analysis.framesRead * 1000L / inputAudioFormat.sampleRate
            nextBufferMs = null
        }
        if (analysis != null) {
            val rate = inputAudioFormat.sampleRate
            val timestamp = startMs + analysis.framesRead * 1000L / rate
            spatialInput.value?.publishPcm(inputBuffer, decoderEpoch.value, timestamp, rate, inputAudioFormat.channelCount)
        }
        if (analysis != null) {
            val decoded = mutableListOf<TimedAudioFrame>()
            analysis.consume(inputBuffer) { offset, frame ->
                decoded += TimedAudioFrame((startMs + offset - analysis.centerDelayMs).coerceAtLeast(0L), frame)
            }
            if (decoded.isNotEmpty()) history.value = (history.value + decoded).takeLast(256)
        }
        inputBuffer.position(start)
        replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
    }

    fun at(positionMs: Long): Levels = frameAt(positionMs).levels

    fun frameAt(positionMs: Long): AudioFrame = visualHistory().audioAt(positionMs)

    fun visualHistory(): List<TimedAudioFrame> = history.value
}
