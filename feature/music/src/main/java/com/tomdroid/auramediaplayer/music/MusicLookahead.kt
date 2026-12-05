package com.tomdroid.auramediaplayer.music

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.tomdroid.auramediaplayer.playback.LocalPlayerFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Reads an independent, bounded preview. Playback keeps ownership of the speakers and the clock. */
@OptIn(UnstableApi::class)
internal class MusicLookahead @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playerFactory: LocalPlayerFactory,
) {
    fun chunks(uri: Uri, startMs: Long) = flow {
        val extractor = MediaExtractor()
        val source = if (uri.scheme != "content" && uri.scheme != "file") {
            SeekableSource(uri, playerFactory.createAnalysisSource())
        } else null
        var decoder: MediaCodec? = null
        try {
            if (source == null) extractor.setDataSource(context, uri, null) else extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return@flow
            val format = extractor.getTrackFormat(track)
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(track)
            extractor.seekTo((startMs - 300).coerceAtLeast(0) * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val frames = PreviewFrames(startMs)
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                frames.configure(format)
                val pcm = ByteBuffer.allocateDirect(262144)
                while (extractor.sampleTime >= 0) {
                    currentCoroutineContext().ensureActive()
                    pcm.clear()
                    val size = extractor.readSampleData(pcm, 0)
                    if (size < 0) break
                    pcm.limit(size)
                    frames.consume(pcm, extractor.sampleTime)
                    if (frames.isReady) emit(frames.take())
                    if (!extractor.advance()) break
                }
            } else {
                val codec = MediaCodec.createDecoderByType(mime).also { decoder = it }
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var queuedEnd = false
                var outputEnded = false
                while (!outputEnded) {
                    currentCoroutineContext().ensureActive()
                    if (!queuedEnd) {
                        val inputIndex = codec.dequeueInputBuffer(5_000)
                        if (inputIndex >= 0) {
                            val buffer = checkNotNull(codec.getInputBuffer(inputIndex))
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            queuedEnd = size < 0
                            if (queuedEnd) {
                                codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            } else {
                                codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 5_000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) frames.configure(codec.outputFormat)
                    if (index >= 0) {
                        try {
                            if (info.size > 0) {
                                val pcm = checkNotNull(codec.getOutputBuffer(index))
                                pcm.position(info.offset)
                                pcm.limit(info.offset + info.size)
                                frames.consume(pcm, info.presentationTimeUs)
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                        if (frames.isReady) emit(frames.take())
                    }
                }
            }
            val tail = frames.take()
            if (tail.isNotEmpty()) emit(tail)
        } finally {
            try {
                decoder?.release()
            } finally {
                try {
                    extractor.release()
                } finally {
                    source?.close()
                }
            }
        }
    }.buffer(0).flowOn(Dispatchers.IO)

    private class PreviewFrames(private val startMs: Long) {
        private var analyzer: SpectrumAnalyzer? = null
        private var rate = 0
        private var lastTime = startMs - 1
        private var pending = mutableListOf<TimedAudioFrame>()
        val isReady get() = pending.size >= 15

        fun configure(format: MediaFormat) {
            check(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            check(rate > 0 && channels in 1..8)
            analyzer = SpectrumAnalyzer(rate, channels)
        }

        fun consume(pcm: ByteBuffer, timeUs: Long) {
            val analysis = checkNotNull(analyzer)
            val baseMs = timeUs / 1000 - analysis.framesRead * 1000 / rate
            analysis.consume(pcm.order(ByteOrder.LITTLE_ENDIAN)) { time, frame ->
                val position = baseMs + time - analysis.centerDelayMs
                if (position > lastTime) {
                    pending += TimedAudioFrame(position, frame)
                    lastTime = position
                }
            }
        }

        fun take(): List<TimedAudioFrame> = pending.toList().also { pending.clear() }
    }

    private class SeekableSource(private val uri: Uri, private val upstream: DataSource) : MediaDataSource() {
        private var cursor = -1L
        private var length = C.LENGTH_UNSET.toLong()

        private fun open(position: Long) {
            close()
            val size = upstream.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            cursor = position
            if (position == 0L) length = size
        }

        override fun getSize(): Long {
            if (length < 0 && cursor < 0) open(0)
            return length
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (length >= 0 && position >= length) return -1
            if (cursor != position) open(position)
            val count = upstream.read(buffer, offset, size)
            if (count > 0) cursor += count
            return count
        }

        override fun close() {
            cursor = -1
            upstream.close()
        }
    }
}
