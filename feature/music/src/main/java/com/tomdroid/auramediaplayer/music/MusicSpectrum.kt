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
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.sin

internal data class Levels(val bass: Float, val mid: Float, val high: Float, val onset: Float) {
    companion object { val Quiet = Levels(0f, 0f, 0f, 0f) }
}

internal const val WAVEFORM_POINTS = 64

internal class AudioFrame(val levels: Levels, private val waveform: FloatArray) {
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

/** Two cascaded one-pole crossover stages per channel keep opposite-phase stereo audible to the meter. */
internal class SpectrumAnalyzer(private val rate: Int, private val channels: Int) {
    private val low = FloatArray(channels)
    private val bassFilter = FloatArray(channels)
    private val highLow = FloatArray(channels)
    private val highLow2 = FloatArray(channels)
    private val midFilter = FloatArray(channels)
    private val lowRate = (1 - exp(-2 * PI * 180 / rate)).toFloat()
    private val highRate = (1 - exp(-2 * PI * 2400 / rate)).toFloat()
    private val hop = (rate / 50).coerceAtLeast(1)
    private val waveform = FloatArray(WAVEFORM_POINTS)
    private var frames = 0
    private var bassEnergy = 0f
    private var midEnergy = 0f
    private var highEnergy = 0f
    private var previous = Levels.Quiet
    private var bassFloor = 0f
    var framesRead = 0L
        private set

    fun consume(buffer: ByteBuffer, emit: (Long, AudioFrame) -> Unit) {
        while (buffer.remaining() >= channels * 2) {
            var voice = 0f
            for (ch in 0 until channels) {
                val sample = buffer.short / 32768f
                if (ch == 0) voice = sample
                low[ch] += lowRate * (sample - low[ch])
                bassFilter[ch] += lowRate * (low[ch] - bassFilter[ch])
                // Cascade two high-pass stages by subtracting each stage's low-pass output.
                highLow[ch] += highRate * (sample - highLow[ch])
                val upper = sample - highLow[ch]
                highLow2[ch] += highRate * (upper - highLow2[ch])
                val treble = upper - highLow2[ch]
                midFilter[ch] += highRate * (highLow[ch] - low[ch] - midFilter[ch])
                val mid = midFilter[ch]
                bassEnergy += bassFilter[ch] * bassFilter[ch]
                midEnergy += mid * mid
                highEnergy += treble * treble
            }
            val index = frames * WAVEFORM_POINTS / hop
            if (abs(voice) > abs(waveform[index])) waveform[index] = voice
            framesRead++
            if (++frames == hop) {
                val count = (hop * channels).toFloat()
                fun envelope(energy: Float, old: Float): Float {
                    val level = (sqrt(energy / count) * 2.8f).coerceIn(0f, 1f)
                    return old + (level - old) * if (level > old) 0.75f else 0.17f
                }
                val bass = envelope(bassEnergy, previous.bass)
                val transient = ((bass - bassFloor) * 2.2f).coerceIn(0f, 1f)
                bassFloor += (bass - bassFloor) * 0.09f
                previous = Levels(bass, envelope(midEnergy, previous.mid), envelope(highEnergy, previous.high),
                    maxOf(transient, previous.onset * 0.83f))
                emit(framesRead * 1000L / rate, AudioFrame(previous, waveform.copyOf()))
                waveform.fill(0f)
                frames = 0
                bassEnergy = 0f
                midEnergy = 0f
                highEnergy = 0f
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
    private data class TimedFrame(val time: Long, val audio: AudioFrame)
    // Media3 invokes the processor on its playback thread. Publish immutable history
    // for the main-thread visualizer without sharing the processor's mutable arrays.
    private val history = MutableStateFlow<List<TimedFrame>>(emptyList())
    private var startMs = 0L
    private var nextBufferMs: Long? = null

    fun bufferStartsAt(positionMs: Long) {
        nextBufferMs = positionMs
    }

    override fun onConfigure(input: AudioFormat): AudioFormat =
        if (input.encoding == C.ENCODING_PCM_16BIT) input else AudioFormat.NOT_SET

    override fun onFlush(metadata: StreamMetadata) {
        startMs = metadata.positionOffsetUs / 1000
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
        analysis?.consume(inputBuffer) { offset, frame ->
            val next = history.value
            history.value = (if (next.size >= 256) next.drop(1) else next) +
                TimedFrame(startMs + offset, frame)
        }
        inputBuffer.position(start)
        replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
    }

    fun at(positionMs: Long): Levels = frameAt(positionMs).levels

    fun frameAt(positionMs: Long): AudioFrame =
        history.value.lastOrNull { positionMs - it.time in -10L..100L }?.audio ?: AudioFrame.Quiet
}
