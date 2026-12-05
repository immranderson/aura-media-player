package com.tomdroid.auramediaplayer.music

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

internal data class TerrariumSpeaker(val entity: Entity, val route: SpeakerRoute)

internal enum class SpeakerStatus { OFF, READY, PLAYING, UNAVAILABLE }

private data class SpeakerClock(val position: Long, val playing: Boolean, val revision: Int)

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
internal suspend fun runTerrariumAudio(
    session: Session,
    music: MusicViewModel,
    speakers: StateFlow<List<TerrariumSpeaker>>,
    status: (SpeakerStatus) -> Unit,
) {
    val input = Channel<PcmBlock>(capacity = 96, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    music.spectrum.spatialInput.value = input
    music.usePointSources(false)
    status(SpeakerStatus.READY)
    try {
        withContext(Dispatchers.IO) {
            val tracks = linkedMapOf<Entity, AudioTrack>()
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
                    music.usePointSources(active)
                    status(if (active) SpeakerStatus.PLAYING else SpeakerStatus.READY)
                    if (active) Log.d("TerrariumAudio", "Point-source playback active")
                }
            }
            fun dropTracks() {
                tracks.values.forEach { it.release() }
                tracks.clear()
            }
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val destinations = speakers.value.filter { it.route != SpeakerRoute.OFF }
                    val clock = withContext(Dispatchers.Main.immediate) {
                        val state = music.state.value
                        SpeakerClock(music.position, state.playing, state.seekRevision)
                    }
                    val epoch = music.spectrum.decoderEpoch.value
                    if (epoch != decoderEpoch || clock.revision != revision) {
                        tracks.values.forEach { it.pause(); it.flush() }
                        filter = SpeakerCrossover(if (rate > 0) rate else 48000)
                        if (pending?.epoch != epoch || clock.revision != revision) pending = null
                        decoderEpoch = epoch
                        revision = clock.revision
                        setOutput(false)
                    }
                    if (destinations.isEmpty()) {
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
                    val block = pending ?: withTimeoutOrNull(15) { input.receive() } ?: continue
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
                    if (block.rate != rate) {
                        dropTracks()
                        rate = block.rate
                        filter = SpeakerCrossover(rate)
                    }
                    val entities = destinations.map { it.entity }.toSet()
                    for (entity in tracks.keys - entities) tracks.remove(entity)?.release()
                    for (entity in entities) {
                        if (entity !in tracks) {
                            withContext(Dispatchers.Main.immediate) {
                                tracks[entity] = pointTrack(session, entity, rate)
                            }
                        }
                    }
                    val skip = ((clock.position - block.positionMs - 12).coerceAtLeast(0L) * rate / 1000L)
                        .coerceAtMost(block.frames.toLong()).toInt()
                    if (skip < block.frames) {
                        val output = filter.split(block, destinations.map { it.route }, skip)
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
                        } while (music.spectrum.decoderEpoch.value == epoch)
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
        if (music.spectrum.spatialInput.value === input) {
            music.spectrum.spatialInput.value = null
            music.usePointSources(false)
        }
        input.cancel()
    }
}
