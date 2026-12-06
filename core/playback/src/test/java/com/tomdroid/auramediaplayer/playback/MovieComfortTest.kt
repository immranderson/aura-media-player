package com.tomdroid.auramediaplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class MovieComfortTest {
    @Test fun ordersEpisodesWithinTheSameSeriesBySeasonAndNumber() {
        fun video(title: String) = RecentVideo(title, title)
        val current = video("Pilot.S01E9.mkv")
        val ten = video("Pilot - S01E10 - Finale.mp4")
        val two = video("Pilot.S02E01.mkv")
        assertEquals(listOf(ten, two), followingEpisodes(current, listOf(two, video("Other.S01E10.mkv"),
            current, ten, video("Pilot.S01E07.mkv"), ten)))
        assertTrue(followingEpisodes(video("A movie.mkv"), listOf(ten)).isEmpty())
    }

    @Test fun nightModeSoftensLoudPeaksAndRaisesQuietStereoWithoutMovingInput() {
        val processor = NightListening()
        fun block(left: Short, right: Short): Pair<Int, Int> {
            val input = ByteBuffer.allocateDirect(960).order(ByteOrder.nativeOrder())
            repeat(240) { input.putShort(left).putShort(right) }
            input.flip()
            val out = ByteBuffer.allocateDirect(960).order(ByteOrder.nativeOrder())
            processor.process(input, out, 2, 48000)
            assertEquals(0, input.position())
            return out.getShort(956).toInt() to out.getShort(958).toInt()
        }
        val loud = block(-32000, 16000)
        assertTrue(abs(loud.first) <= 26000)
        assertTrue(abs(loud.first + 2 * loud.second) <= 1)
        repeat(120) { block(2000, -1000) }
        val quiet = block(2000, -1000)
        assertTrue(quiet.first > 3200)
        assertTrue(abs(quiet.first + quiet.second * 2) <= 1)
    }
}
