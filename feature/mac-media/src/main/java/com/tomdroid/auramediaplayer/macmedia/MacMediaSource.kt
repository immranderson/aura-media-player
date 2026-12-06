package com.tomdroid.auramediaplayer.macmedia

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.tomdroid.auramediaplayer.playback.PlaybackSourceResolver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.HttpsURLConnection

@OptIn(UnstableApi::class)
internal class MacMediaSource(private val repository: MacMediaRepository) : BaseDataSource(true) {
    private var request: HttpsURLConnection? = null
    private var input: InputStream? = null
    private var sourceUri: Uri? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val connection = repository.stream(dataSpec.uri)
        request = connection
        sourceUri = dataSpec.uri
        val ranged = dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()
        if (ranged) {
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else
                Math.addExact(dataSpec.position, dataSpec.length - 1).toString()
            connection.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
        }
        val status = connection.responseCode
        if (status == 416) {
            if (connection.getHeaderField("Content-Range") == "bytes */${dataSpec.position}") {
                remaining = 0
                opened = true
                transferStarted(dataSpec)
                return 0
            }
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        if (status != if (ranged) 206 else 200) throw IOException("Mac returned HTTP $status")
        if (ranged && !connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes ${dataSpec.position}-")) {
            throw IOException("Mac returned the wrong range")
        }
        input = connection.inputStream
        remaining = connection.contentLengthLong
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = checkNotNull(input).read(buffer, offset,
            if (remaining < 0) length else minOf(remaining, length.toLong()).toInt())
        if (count < 0) {
            if (remaining > 0) throw EOFException("Mac closed the stream early")
            return C.RESULT_END_OF_INPUT
        }
        if (remaining >= 0) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = sourceUri

    override fun close() {
        sourceUri = null
        try {
            input?.close()
        } finally {
            input = null
            request?.disconnect()
            request = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object MacMediaSourceModule {
    @OptIn(UnstableApi::class)
    @Provides @IntoSet
    fun resolver(repository: MacMediaRepository, offline: OfflineMacMedia): PlaybackSourceResolver =
        PlaybackSourceResolver { uri ->
            if (uri.scheme != "aura-mac") null else offline.local(uri)?.let { file ->
                androidx.media3.datasource.ResolvingDataSource(androidx.media3.datasource.FileDataSource()) { spec ->
                    spec.withUri(Uri.fromFile(file))
                }
            } ?: MacMediaSource(repository)
        }
}
