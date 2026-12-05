package com.tomdroid.auramediaplayer.playback

import androidx.media3.common.Player
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.scopes.ViewModelScoped

@Module
@InstallIn(ViewModelComponent::class)
internal object PlaybackModule {
    @Provides
    @ViewModelScoped
    fun providePlayer(factory: LocalPlayerFactory, decodedAudio: DecodedAudio): Player = factory.video(decodedAudio)
}
