package com.tomdroid.auramediaplayer.cinema.depth

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.tomdroid.auramediaplayer.cinema.DepthModel
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class PreviewDepth(val timeMs: Long, val reference: MovieMotion.Frame, val depth: ByteArray)

internal fun Uri.isLocalMovie() = scheme == "file" || (scheme == "content" &&
    authority in setOf("media", "com.android.providers.media.documents", "com.android.externalstorage.documents",
        "com.android.providers.downloads.documents"))

/** Probe independently decodable frames only. Never seek the active video decoder. */
internal class LocalCutPreview(
    private val context: Context, private val uri: Uri, private val choice: DepthModel, private val aspect: Float,
) : AutoCloseable {
    private val extractor = MediaExtractor()
    private var reader: MediaMetadataRetriever? = null
    private var estimator: MovieDepthEstimator? = null
    private var previousUs = -1L

    suspend fun next(position: Long): PreviewDepth? = withContext(Dispatchers.IO) {
        val frames = reader ?: MediaMetadataRetriever().also { retriever ->
            reader = retriever
            retriever.setDataSource(context, uri)
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack((0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            })
        }
        extractor.seekTo((position + 120) * 1000, MediaExtractor.SEEK_TO_NEXT_SYNC)
        val pts = extractor.sampleTime
        if (pts == previousUs || pts / 1000 - position !in 120..1100) return@withContext null
        previousUs = pts
        val model = estimator ?: MovieDepthEstimator.open(context, choice).also { estimator = it }
        val (w, h) = model.input
        val bitmap = frames.getScaledFrameAtTime(pts, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            ?: return@withContext null
        try {
            val fit = model.input.fit(aspect)
            val thumb = pixels(bitmap, MovieMotion.WIDTH, MovieMotion.HEIGHT, DepthInput.Fit(1f, 1f))
            val reference = MovieMotion().update(thumb)
            currentCoroutineContext().ensureActive()
            model.estimate(pixels(bitmap, w, h, fit), shot = (pts / 1000).toInt(), fit = fit)?.let {
                PreviewDepth(pts / 1000, reference, it)
            }
        } finally { bitmap.recycle() }
    }

    private fun pixels(bitmap: Bitmap, width: Int, height: Int, fit: DepthInput.Fit): ByteBuffer {
        val rgb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(rgb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val bytes = ByteBuffer.allocateDirect(width * height * 4)
        for (y in 0 until height) {
            val v = ((.5f - (y + .5f) / height) / fit.y + .5f)
            val row = (v * bitmap.height).toInt().coerceIn(0, bitmap.height - 1) * bitmap.width
            for (x in 0 until width) {
                val u = (((x + .5f) / width - .5f) / fit.x + .5f)
                val color = rgb[row + (u * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)]
                bytes.put((color shr 16).toByte()).put((color shr 8).toByte()).put(color.toByte()).put(255.toByte())
            }
        }
        bytes.flip()
        return bytes
    }

    override fun close() {
        try { estimator?.close() } finally { try { reader?.release() } finally { extractor.release() } }
    }
}
