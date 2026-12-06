package com.tomdroid.auramediaplayer.cinema.depth

import android.util.Log
import java.util.Locale
import kotlin.math.ceil

/** Opt-in diagnostics. Record on the GL thread and report ten-second playback windows. */
internal class DepthPlaybackMetrics {
    private val enabled = Log.isLoggable(TAG, Log.DEBUG)
    private val frameGap = Timing()
    private val swapTime = Timing()
    private val inferenceTime = Timing()
    private val depthAge = Timing()
    private val cutRecovery = Timing()
    private val visibleRecovery = Timing()
    private var started = 0L
    private var lastSwap = 0L
    private var latestCut: Long? = null
    private var waitingForWarp: Long? = null
    private var cutCount = 0
    private var discarded = 0
    private var planarFrames = 0

    fun estimate(inference: Long, accepted: Boolean, time: Long) {
        if (!enabled || started == 0L) return
        inferenceTime.record(inference)
        if (!accepted) discarded++
        if (accepted) latestCut?.let { cut ->
            cutRecovery.record(time - cut)
            latestCut = null
        }
    }

    fun cut(time: Long) {
        if (!enabled || started == 0L) return
        cutCount++
        latestCut = time
        waitingForWarp = time
    }

    fun seek() {
        latestCut = null
        waitingForWarp = null
    }

    fun frame(start: Long, end: Long, capture: Long?, warped: Boolean) {
        if (!enabled) return
        if (started == 0L) started = end
        if (lastSwap != 0L) frameGap.record(end - lastSwap)
        lastSwap = end
        swapTime.record(end - start)
        if (!warped) planarFrames++
        if (capture != null) depthAge.record(start - capture)
        if (warped) waitingForWarp?.let { cut ->
            visibleRecovery.record(end - cut)
            waitingForWarp = null
        }
        if (end - started >= WINDOW_MS) {
            val seconds = (end - started) / 1000.0
            Log.d(TAG, "seconds=${decimal(seconds)} frames=${swapTime.count} " +
                "fps=${decimal(frameGap.count / seconds)} gap=${frameGap.summary()} " +
                "render=${swapTime.summary()} inference=${inferenceTime.summary()} " +
                "captureAge=${depthAge.summary()} planar=$planarFrames cuts=$cutCount " +
                "cutRecovery=${cutRecovery.summary()} visibleRecovery=${visibleRecovery.summary()} discarded=$discarded")
            started = end
            frameGap.clear()
            swapTime.clear()
            inferenceTime.clear()
            depthAge.clear()
            cutRecovery.clear()
            visibleRecovery.clear()
            cutCount = 0
            discarded = 0
            planarFrames = 0
        }
    }

    private fun decimal(value: Double): String = String.format(Locale.US, "%.1f", value)

    private class Timing {
        private val bins = IntArray(2_001)
        var count = 0
            private set
        private var max = 0L

        fun record(ms: Long) {
            bins[ms.coerceIn(0L, bins.lastIndex.toLong()).toInt()]++
            count++
            max = maxOf(max, ms)
        }

        fun summary() = if (count == 0) "0" else "$count:${percentile(.5)}/${percentile(.95)}/$max"

        fun clear() {
            bins.fill(0)
            count = 0
            max = 0L
        }

        private fun percentile(fraction: Double): Int {
            val target = ceil(count * fraction).toInt()
            var cumulative = 0
            for (i in bins.indices) {
                cumulative += bins[i]
                if (cumulative >= target) return i
            }
            return bins.lastIndex
        }
    }

    private companion object {
        const val TAG = "CinemaDepthPerf"
        const val WINDOW_MS = 10_000L
    }
}
