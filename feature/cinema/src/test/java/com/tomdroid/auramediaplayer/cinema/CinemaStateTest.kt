package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Event
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Intent
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaStateTest {
    private val movie = CinemaMovie("movie", 1)
    private val initial = CinemaState(CinemaPresetState(emptyList()), movie = movie)

    @Test
    fun dismissalReturnsEveryExpandedPanelToToolbar() {
        for (panel in listOf(CinemaPanel.Options, CinemaPanel.Preferences, CinemaPanel.Recents, CinemaPanel.Tracks(1))) {
            val opened = reduceCinema(initial, Intent.ShowPanel(panel))
            assertEquals(panel, opened.panel)
            assertEquals(CinemaPanel.Toolbar, reduceCinema(opened, Event.OverlayDismissed).panel)
        }
    }

    @Test
    fun reopeningRejectsLateRuntimeEventsFromAnEarlierOpening() {
        val reopened = movie.copy(opening = 2)
        val original = reduceCinema(initial, Intent.BeginCenter)
        assertTrue(original.awaitingCenter)
        val configuration = CinemaConfiguration(audio = CinemaAudioMode.SCREEN, generatedDepth = true)
        val restored = reduceCinema(original, Event.Restored(reopened, configuration))
        assertFalse(restored.awaitingCenter)
        val placement = CinemaPlacement(CinemaShape(3f, 75, -12), CinemaSeat())
        assertEquals(restored, reduceCinema(restored, Event.PlacementCommitted(movie, placement)))
        assertEquals(restored, reduceCinema(restored, Event.AudioChanged(movie, CinemaAudioMode.SCREEN, SpeakerStatus.UNAVAILABLE)))
        assertEquals(placement, reduceCinema(restored, Event.PlacementCommitted(reopened, placement)).configuration.placement)
    }

    @Test
    fun applyingATheaterUpdatesPlacementAndSoundTogether() {
        val profile = TheaterProfile.IMAX
        val layout = CinemaPlacement(profile.shape(1.15f), profile.seat, profile)
        val following = reduceCinema(initial, CinemaSetting.Follow(true))
        val applied = reduceCinema(following, Event.LayoutApplied(movie, layout, CinemaAudioMode.SURROUND))

        assertEquals(layout, applied.configuration.placement)
        assertEquals(CinemaAudioMode.SURROUND, applied.configuration.audio)
        assertFalse(applied.interaction.follow)
        val changed = layout.copy(shape = layout.shape.copy(horizontal = 22), profile = null)
        val edited = reduceCinema(applied, Event.PlacementCommitted(movie, changed))
        assertEquals(changed.copy(profile = profile), edited.configuration.placement)
    }

    @Test
    fun depthComparisonPreservesConversionAndResetsForNewMovies() {
        val enabled = reduceCinema(initial, Intent.SetDepth(movie, true))
        val comparison = reduceCinema(enabled, Intent.ToggleDepthComparison(movie))
        assertTrue(comparison.configuration.generatedDepth)
        assertTrue(comparison.compareIn2d)
        assertEquals(enabled, reduceCinema(comparison, Intent.ToggleDepthComparison(movie)))
        assertFalse(reduceCinema(comparison, Intent.SetDepth(movie, false)).compareIn2d)
        assertFalse(reduceCinema(comparison, Event.Restored(movie.copy(opening = 2), enabled.configuration)).compareIn2d)
    }

    @Test
    fun toolbarStartsAt35PercentAndSwitchesBetweenLive3dAndFlat() {
        assertEquals(.35f, initial.configuration.depthStrength, 0f)
        val enabled = reduceCinema(initial, Intent.ToggleToolbarDepth(movie))
        assertTrue(enabled.configuration.generatedDepth)
        val flat = reduceCinema(enabled, Intent.ToggleToolbarDepth(movie))
        assertTrue(flat.compareIn2d)
        assertEquals(enabled, reduceCinema(flat, Intent.ToggleToolbarDepth(movie)))
        val retried = reduceCinema(flat, Intent.ToggleToolbarDepth(movie, retryFailed = true))
        assertFalse(retried.compareIn2d)
        assertEquals(1, retried.depthRetry)
    }

    @Test
    fun clearViewOnlyResumesPlaybackWhenItWasPlaying() {
        for (playing in listOf(true, false)) {
            val toggle = Intent.ToggleClearView(movie, resumePlayback = playing)
            val hidden = reduceCinema(initial, toggle)
            assertEquals(CinemaClearView.Hidden(playing), hidden.clearView)
            assertEquals(CinemaPlaybackEffect(movie, play = false), clearViewEffect(initial, hidden))

            val revealed = reduceCinema(hidden, Intent.ToggleClearView(movie, resumePlayback = false))
            assertEquals(initial, revealed)
            assertEquals(CinemaPlaybackEffect(movie, play = true).takeIf { playing }, clearViewEffect(hidden, revealed))
            assertNull(clearViewEffect(initial, reduceCinema(initial, toggle.copy(movie = movie.copy(opening = 2)))))
        }
    }

    @Test
    fun centerConfirmationClearsOnlyThePendingOperation() {
        val centered = reduceCinema(reduceCinema(initial, Intent.BeginCenter), Event.CenterConfirmed)
        assertEquals(initial, centered)
    }
}
