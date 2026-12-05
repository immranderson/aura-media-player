package com.tomdroid.auramediaplayer.music

import android.util.Log
import java.util.Locale

/** Opt-in instrumentation for the XR surface producer. The XR compositor runs on a separate clock. */
internal class ListeningFrameStats(private val scene: ListeningScene, private val controls: Boolean) {
    private val intervals = LongArray(240)
    private val costs = LongArray(intervals.size)
    private var previous = 0L
    private var count = 0

    fun posted(start: Long, posted: Long) {
        if (previous != 0L) {
            intervals[count] = posted - previous
            costs[count] = posted - start
            count++
        }
        previous = posted
        if (count == intervals.size) {
            val rate = 1e9 * count / intervals.sum()
            val missed = intervals.count { it > 25_000_000 }
            intervals.sort()
            costs.sort()
            val p95 = (count * .95).toInt() - 1
            Log.d(TAG, String.format(Locale.US,
                "%s controls=%s submitted=%.1f fps, p95 interval=%.1fms, p95 CPU+submit=%.1fms, long frames=%d/%d",
                scene.title, controls, rate, intervals[p95] / 1e6, costs[p95] / 1e6, missed, count))
            count = 0
        }
    }

    companion object {
        const val TAG = "MusicFrames"
    }
}
