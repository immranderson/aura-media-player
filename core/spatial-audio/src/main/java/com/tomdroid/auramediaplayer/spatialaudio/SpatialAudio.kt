package com.tomdroid.auramediaplayer.spatialaudio

import com.tomdroid.auramediaplayer.playback.PcmBlock
import kotlinx.coroutines.flow.MutableStateFlow

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PointSourceParams
import androidx.xr.scenecore.SpatialAudioTrack
import androidx.xr.scenecore.SpatialAudioTrackBuilder
import androidx.xr.scenecore.SpatializerConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.sin
import kotlin.math.PI

data class TerrariumSpeaker(
    val entity: Entity,
    val route: SpeakerRoute,
    val gain: Float = 1f,
    val trebleGain: Float? = null,
)

enum class SpeakerStatus { OFF, READY, PLAYING, UNAVAILABLE }

data class SpeakerClock(val position: Long, val playing: Boolean, val revision: Int)

private fun pointTrack(session: Session, entity: Entity, rate: Int): AudioTrack {
    val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(minimum > 0) { "Unsupported mono output rate $rate" }
    val builder = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(maxOf(minimum, rate * 2 / 25))
    SpatialAudioTrackBuilder.setPointSourceParams(session, builder, PointSourceParams(), entity)
    val track = builder.build()
    try {
        check(track.state == AudioTrack.STATE_INITIALIZED)
        check(SpatialAudioTrack.getSpatialSourceType(session, track) == SpatializerConstants.SourceType.POINT_SOURCE) {
            "Audio route rejected point-source playback"
        }
        return track
    } catch (error: Exception) {
        track.release()
        throw error
    }
}

/**
 * The Media3 sink remains the transport clock. Mono point sources consume copies of its decoded
 * audio, a short distance ahead of the audible position. Only one output path is audible at a time.
 */
suspend fun runSpatialAudio(
    session: Session,
    pcmInput: MutableStateFlow<Channel<PcmBlock>?>,
    decoderEpochFlow: StateFlow<Int>,
    clockSnapshot: () -> SpeakerClock,
    usePointSources: (Boolean) -> Unit,
    speakers: StateFlow<List<TerrariumSpeaker>>,
    status: (SpeakerStatus) -> Unit,
    acceptedChannelCounts: Set<Int>? = null,
    routeForChannels: (SpeakerRoute, Int) -> Boolean = { route, channels ->
        channels != 6 || (route != SpeakerRoute.BACK_LEFT && route != SpeakerRoute.BACK_RIGHT)
    },
) {
    val input = Channel<PcmBlock>(capacity = 96, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    pcmInput.value = input
    usePointSources(false)
    status(SpeakerStatus.READY)
    try {
        withContext(Dispatchers.IO) {
            val tracks = linkedMapOf<Entity, AudioTrack>()
            val trebleFilters = mutableMapOf<Entity, SpeakerTreble>()
            var rate = 0
            var decoderEpoch = -1
            var revision = -1
            var pending: PcmBlock? = null
            var filter = SpeakerCrossover(48000)
            var usingPointSources = false
            suspend fun setOutput(active: Boolean) {
                if (active == usingPointSources) return
                usingPointSources = active
                withContext(Dispatchers.Main.immediate) {
                    usePointSources(active)
                    status(if (active) SpeakerStatus.PLAYING else SpeakerStatus.READY)
                    if (active) Log.d("TerrariumAudio", "Point-source playback active")
                }
            }
            fun dropTracks() {
                tracks.values.forEach { it.release() }
                tracks.clear()
                trebleFilters.clear()
            }
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val requested = speakers.value.filter { it.route != SpeakerRoute.OFF }
                    val clock = withContext(Dispatchers.Main.immediate) {
                        clockSnapshot()
                    }
                    val epoch = decoderEpochFlow.value
                    if (epoch != decoderEpoch || clock.revision != revision) {
                        tracks.values.forEach { it.pause(); it.flush() }
                        filter = SpeakerCrossover(if (rate > 0) rate else 48000)
                        trebleFilters.clear()
                        if (pending?.epoch != epoch || clock.revision != revision) pending = null
                        decoderEpoch = epoch
                        revision = clock.revision
                        setOutput(false)
                    }
                    if (requested.isEmpty()) {
                        dropTracks()
                        pending = null
                        while (input.tryReceive().isSuccess) Unit
                        setOutput(false)
                        delay(20)
                        continue
                    }
                    if (!clock.playing) {
                        tracks.values.forEach { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) it.pause() }
                        delay(12)
                        continue
                    }
                    val block = pending ?: withTimeoutOrNull(120) { input.receive() }
                    if (block == null) {
                        setOutput(false)
                        continue
                    }
                    pending = block
                    val end = block.positionMs + block.frames * 1000L / block.rate
                    if (block.epoch != epoch || end < clock.position - 60L) {
                        pending = null
                        continue
                    }
                    if (block.positionMs > clock.position + 35L) {
                        delay(6)
                        continue
                    }
                    if (acceptedChannelCounts != null && block.channels !in acceptedChannelCounts) {
                        dropTracks()
                        setOutput(false)
                        withContext(Dispatchers.Main.immediate) { status(SpeakerStatus.UNAVAILABLE) }
                        pending = null
                        continue
                    }
                    if (block.rate != rate) {
                        dropTracks()
                        rate = block.rate
                        filter = SpeakerCrossover(rate)
                    }
                    val destinations = requested.filter { routeForChannels(it.route, block.channels) }
                    if (destinations.isEmpty()) {
                        dropTracks()
                        setOutput(false)
                        pending = null
                        continue
                    }
                    val entities = destinations.map { it.entity }.toSet()
                    for (entity in tracks.keys - entities) {
                        tracks.remove(entity)?.release()
                        trebleFilters.remove(entity)
                    }
                    for (entity in entities) {
                        if (entity !in tracks) {
                            withContext(Dispatchers.Main.immediate) {
                                tracks[entity] = pointTrack(session, entity, rate)
                            }
                        }
                    }
                    destinations.forEach { tracks.getValue(it.entity).setVolume(it.gain.coerceIn(0f, 1f)) }
                    val skip = ((clock.position - block.positionMs - 12).coerceAtLeast(0L) * rate / 1000L)
                        .coerceAtMost(block.frames.toLong()).toInt()
                    if (skip < block.frames) {
                        val output = filter.split(block, destinations.map { it.route }, skip)
                        for ((index, destination) in destinations.withIndex()) {
                            destination.trebleGain?.let { gain ->
                                trebleFilters.getOrPut(destination.entity) { SpeakerTreble(rate) }
                                    .apply(output[index], gain.coerceIn(0f, 1f))
                            }
                        }
                        tracks.values.forEach { if (it.playState != AudioTrack.PLAYSTATE_PLAYING) it.play() }
                        val written = IntArray(output.size)
                        val endWrite = android.os.SystemClock.uptimeMillis() + 80
                        do {
                            var complete = true
                            for ((index, destination) in destinations.withIndex()) {
                                val samples = output[index]
                                if (written[index] == samples.size) continue
                                val track = tracks.getValue(destination.entity)
                                val count = track.write(samples, written[index], samples.size - written[index], AudioTrack.WRITE_NON_BLOCKING)
                                check(count >= 0) { "Point source write failed ($count)" }
                                written[index] += count
                                complete = complete && written[index] == samples.size
                            }
                            if (complete) break
                            check(android.os.SystemClock.uptimeMillis() < endWrite) { "Point sources stopped accepting audio" }
                            delay(3)
                        } while (decoderEpochFlow.value == epoch)
                        if (written.all { it > 0 }) setOutput(true)
                    }
                    pending = null
                }
            } finally {
                dropTracks()
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w("TerrariumAudio", "Using the normal output after spatial audio failed", error)
        status(SpeakerStatus.UNAVAILABLE)
    } finally {
        if (pcmInput.value === input) {
            pcmInput.value = null
            usePointSources(false)
        }
        input.cancel()
    }
}

suspend fun playSpeakerTest(session: Session, entity: Entity, bass: Boolean) {
    val rate = 48000
    val track = pointTrack(session, entity, rate)
    try {
        withContext(Dispatchers.IO) {
            val frames = rate / 4
            val frequency = if (bass) 100.0 else 570.0
            val samples = ShortArray(frames) { index ->
                val envelope = minOf(1f, index / 960f, (frames - index) / 2400f)
                (3500.0 * envelope * sin(2.0 * PI * frequency * index / rate)).toInt().toShort()
            }
            track.play()
            check(track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING) == samples.size)
            delay(130)
        }
    } finally {
        track.release()
    }
}
