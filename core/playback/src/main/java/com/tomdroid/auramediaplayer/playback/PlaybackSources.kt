package com.tomdroid.auramediaplayer.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

@UnstableApi
fun interface PlaybackSourceResolver {
    fun create(uri: Uri): DataSource?
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PlaybackSourcesModule {
    @Multibinds abstract fun resolvers(): Set<PlaybackSourceResolver>
}

@UnstableApi
internal class PlaybackSources(
    private val resolvers: Set<PlaybackSourceResolver>,
    private val fallback: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(active == null)
        val source = resolvers.firstNotNullOfOrNull { it.create(dataSpec.uri) } ?: fallback.createDataSource()
        active = source
        listeners.forEach(source::addTransferListener)
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(active).read(buffer, offset, length)
    override fun getUri(): Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()
    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}
