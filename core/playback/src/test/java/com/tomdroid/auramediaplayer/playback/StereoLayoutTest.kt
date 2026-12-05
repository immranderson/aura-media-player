package com.tomdroid.auramediaplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class StereoLayoutTest {
    @Test
    fun filenamesAndTrackSignalsIdentifyStereoWithoutTreatingWideFilmsAs3D() {
        assertEquals(StereoLayout.HALF_SBS, detectStereo("Edge.of.Tomorrow.3D.Half-SBS.mkv", false, 1.78f))
        assertEquals(StereoLayout.FULL_SBS, detectStereo("film.FSBS.mp4", false, 2.55f))
        assertEquals(StereoLayout.HALF_SBS, detectStereo("film.HSBS.mkv", false, 1.33f))
        assertEquals(StereoLayout.FULL_SBS, detectStereo("film.mkv", true, 3.55f))
        assertEquals(StereoLayout.HALF_SBS, detectStereo("film.mkv", true, 1.78f))
        assertEquals(StereoLayout.MONO, detectStereo("film.3D.mkv", false, 3.55f))
        assertEquals(StereoLayout.MONO, detectStereo("substantial.mp4", false, 2.39f))
    }

    @Test
    fun eachEyeGetsItsDisplayAspectForSquareAndAnamorphicPixels() {
        val ratio = 16f / 9f
        assertEquals(ratio, StereoLayout.FULL_SBS.eyeAspect(2 * ratio, 1f), 0.0001f)
        assertEquals(ratio, StereoLayout.HALF_SBS.eyeAspect(ratio, 1f), 0.0001f)
        assertEquals(ratio, StereoLayout.HALF_SBS.eyeAspect(2 * ratio, 2f), 0.0001f)
        assertEquals(ratio, StereoLayout.FULL_SBS.eyeAspect(ratio, 0.5f), 0.0001f)
    }
}
