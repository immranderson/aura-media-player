package com.tomdroid.auramediaplayer.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

@OptIn(UnstableApi::class)
class LocalPlayerFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val resolvers: Set<@JvmSuppressWildcards PlaybackSourceResolver> = emptySet(),
) {
    internal fun video(output: DecodedAudio): Player {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildTextRenderers(context: Context, outputListener: androidx.media3.exoplayer.text.TextOutput,
                outputLooper: android.os.Looper, extensionRendererMode: Int, out: ArrayList<androidx.media3.exoplayer.Renderer>) {
                val first = out.size
                super.buildTextRenderers(context, outputListener, outputLooper, extensionRendererMode, out)
                for (index in first until out.size) out[index] = object : androidx.media3.exoplayer.ForwardingRenderer(out[index]) {
                    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
                        super.render(positionUs - output.subtitleDelayMs.value * 1000L, elapsedRealtimeUs)
                }
            }

            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
                return object : ForwardingAudioSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(false).build()) {
                    private var format: Format? = null
                    private var offsetUs = 0L
                    private var pending: ByteBuffer? = null

                    private val compressor = NightListening()
                    private var processed: ByteBuffer? = null
                    private var useProcessed = false

                    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW &&
                        super.supportsFormat(format)

                    override fun getFormatSupport(format: Format) = if (format.sampleMimeType == MimeTypes.AUDIO_RAW)
                        super.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED

                    override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED

                    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                        super.configure(inputFormat, specifiedBufferSize, outputChannels)
                        format = inputFormat
                        invalidate()
                    }

                    override fun setOutputStreamOffsetUs(offset: Long) {
                        offsetUs = offset
                        super.setOutputStreamOffsetUs(offset)
                    }

                    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                        if (pending !== buffer) {
                            useProcessed = false
                            format?.takeIf { it.pcmEncoding == C.ENCODING_PCM_16BIT && it.sampleRate > 0 && it.channelCount > 0 }?.let {
                                useProcessed = output.nightListening.value
                                if (useProcessed) {
                                    val target = processed?.takeIf { copy -> copy.capacity() >= buffer.remaining() }
                                        ?: ByteBuffer.allocateDirect(buffer.remaining()).order(java.nio.ByteOrder.nativeOrder())
                                    processed = target
                                    target.clear()
                                    compressor.process(buffer, target, it.channelCount, it.sampleRate)
                                    target.flip()
                                }
                                output.input.value?.publishPcm(if (useProcessed) checkNotNull(processed) else buffer, output.epoch.value,
                                    (presentationTimeUs - offsetUs) / 1000L, it.sampleRate, it.channelCount)
                            }
                        }
                        pending = buffer
                        val submitted = if (useProcessed) checkNotNull(processed) else buffer
                        val consumed = super.handleBuffer(submitted, presentationTimeUs, encodedAccessUnitCount)
                        if (useProcessed) buffer.position(buffer.limit() - submitted.remaining())
                        if (consumed) pending = null
                        return consumed
                    }

                    override fun flush() {
                        super.flush()
                        invalidate()
                    }

                    override fun reset() {
                        super.reset()
                        format = null
                        invalidate()
                    }

                    private fun invalidate() {
                        compressor.reset()
                        pending = null
                        output.epoch.value++
                    }
                }
            }
        }
        return create(renderers, C.AUDIO_CONTENT_TYPE_MOVIE)
    }

    fun music(processor: AudioProcessor, onBufferStart: (Long) -> Unit): Player {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
                val sink = DefaultAudioSink.Builder(context).setEnableFloatOutput(false)
                    .setAudioProcessors(arrayOf(processor)).build()
                // The visualizer needs decoded PCM even on an HDMI route that supports passthrough.
                return object : ForwardingAudioSink(sink) {
                    private var offsetUs = 0L
                    private var pending: ByteBuffer? = null
                    override fun supportsFormat(format: Format) =
                        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)
                    override fun getFormatSupport(format: Format) = if (format.sampleMimeType == MimeTypes.AUDIO_RAW)
                        super.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED
                    override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED
                    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
                        offsetUs = outputStreamOffsetUs
                        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
                    }
                    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                        if (pending !== buffer) onBufferStart((presentationTimeUs - offsetUs) / 1000)
                        pending = buffer
                        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                        if (consumed) pending = null
                        return consumed
                    }
                }
            }
        }
        return create(renderers, C.AUDIO_CONTENT_TYPE_MUSIC)
    }

    private val dataSources = DefaultDataSource.Factory(context)

    @UnstableApi
    fun createAnalysisSource(): DataSource = PlaybackSources(resolvers, dataSources)

    private fun create(renderers: DefaultRenderersFactory, contentType: Int): Player {
        renderers.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        val source = ProgressiveMediaSource.Factory(DataSource.Factory(::createAnalysisSource))
        return ExoPlayer.Builder(context, renderers).setMediaSourceFactory(source).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(contentType).build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
        }
    }
}
