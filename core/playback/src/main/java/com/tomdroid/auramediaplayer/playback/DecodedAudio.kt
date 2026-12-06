package com.tomdroid.auramediaplayer.playback

import java.nio.ByteBuffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject
import dagger.hilt.android.scopes.ViewModelScoped

@ViewModelScoped
class DecodedAudio @Inject constructor() {
    val nightListening = MutableStateFlow(false)
    val subtitleDelayMs = MutableStateFlow(0)
    val input = MutableStateFlow<Channel<PcmBlock>?>(null)
    val epoch = MutableStateFlow(0)
}

class PcmBlock(
    val epoch: Int, val positionMs: Long, val rate: Int, val channels: Int, private val samples: ShortArray,
) {
    val frames = samples.size / channels
    fun sample(frame: Int, channel: Int) = samples[frame * channels + channel]
}

fun Channel<PcmBlock>.publishPcm(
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
