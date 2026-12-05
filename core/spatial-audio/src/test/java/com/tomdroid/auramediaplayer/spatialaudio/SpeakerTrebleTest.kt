package com.tomdroid.auramediaplayer.spatialaudio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTrebleTest {
    @Test fun offAxisCabinetPreservesBassAndReducesTreble() {
        val rate = 48_000
        fun energy(hz: Int, gain: Float): Double {
            val samples = ShortArray(rate / 5) { (12_000 * sin(2 * PI * hz * it / rate)).toInt().toShort() }
            SpeakerTreble(rate).apply(samples, gain)
            return sqrt(samples.drop(rate / 10).map { it.toDouble() * it }.average())
        }
        assertTrue(energy(100, .15f) > .95 * energy(100, 1f))
        assertTrue(energy(8000, .15f) < .40 * energy(8000, 1f))
        assertTrue(energy(8000, .55f) > energy(8000, .15f))
    }
}
