package com.tomdroid.auramediaplayer

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tomdroid.auramediaplayer.cinema.CinemaPreferences
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackInjectionTest {
    @Test
    fun recreatingTheActivityRetainsThePlaybackSession() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var playback: LocalPlayback
            lateinit var settings: CinemaPreferences
            scenario.onActivity {
                playback = ViewModelProvider(it)[LocalPlayback::class.java]
                settings = it.cinemaPreferences
            }
            scenario.recreate()
            scenario.onActivity {
                assertSame(playback, ViewModelProvider(it)[LocalPlayback::class.java])
                assertSame(settings, it.cinemaPreferences)
            }
        }
    }
}
