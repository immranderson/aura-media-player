package com.tomdroid.auramediaplayer.cinema

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import kotlin.math.exp
import kotlin.math.abs

internal class PoseMedian(initial: Pose) {
    private var older = initial
    private var previous = initial

    fun sample(sample: Pose): Pose {
        fun middle(a: Float, b: Float, c: Float) = c.coerceIn(minOf(a, b), maxOf(a, b))
        val a = older.translation
        val b = previous.translation
        val c = sample.translation
        val ab = Quaternion.angle(older.rotation, previous.rotation)
        val bc = Quaternion.angle(previous.rotation, sample.rotation)
        val ac = Quaternion.angle(older.rotation, sample.rotation)
        val rotation = when {
            ac >= ab && ac >= bc -> previous.rotation
            bc >= ab -> older.rotation
            else -> sample.rotation
        }
        older = previous
        previous = sample
        return Pose(Vector3(middle(a.x, b.x, c.x), middle(a.y, b.y, c.y), middle(a.z, b.z, c.z)), rotation)
    }
}

internal class HeadFollow {
    private var samples: PoseMedian? = null
    private var target: Pose? = null
    private var offset: Pose? = null
    private var lastFrame: Long? = null
    private var intermediate: Pose? = null
    private var viewer: Pose? = null

    fun rebase() {
        offset = null
        viewer = null
        intermediate = null
        resetClock()
    }

    fun resetClock() {
        samples = null
        target = null
        lastFrame = null
    }

    // Reject single tracking spikes and sub-degree tremor before the head offset
    // magnifies them into large displacements on a distant screen.
    fun observe(head: Pose) {
        val median = samples ?: PoseMedian(head).also { samples = it }
        val sample = median.sample(head)
        val previous = target
        if (previous == null || Pose.distance(previous, sample) >= 0.012f ||
            Quaternion.angle(previous.rotation, sample.rotation) >= 0.85f) target = sample
    }

    fun step(nowMillis: Long, current: () -> Pose): Pose? {
        val goal = target ?: return null
        val previous = viewer ?: goal.also { viewer = it }
        val relative = offset ?: (previous.inverse compose current()).also { offset = it }
        val dt = lastFrame?.let { (nowMillis - it).coerceIn(0, 50) } ?: 0
        lastFrame = nowMillis
        if (dt == 0L || previous == goal) return null
        val stage = intermediate ?: previous
        // Critically damped response on the viewer pose, integrated on display frames.
        // Applying the saved offset afterwards keeps the screen on an arc during turns.
        val t = dt * 0.005f
        val decay = exp(-t)
        val advance = 1f - decay
        intermediate = Pose.lerp(stage, goal, advance)
        val drive = Pose.lerp(goal, stage, t * decay / advance)
        val next = if (Pose.distance(previous, goal) < 0.00025f &&
            Quaternion.angle(previous.rotation, goal.rotation) < 0.025f) goal
            else Pose.lerp(previous, drive, advance)
        viewer = next
        if (next == goal) intermediate = goal
        return next compose relative
    }
}

/** Constructed in perception space so the horizon uses gravity, even in a tilted activity space. */
internal fun centeredCinemaPose(head: Pose): Pose {
    val direction = head.forward
    val up = if (abs(direction dot Vector3.Up) > 0.995f) head.up else Vector3.Up
    return Pose(head.translation + direction * CINEMA_VIEW_DISTANCE, Quaternion.fromLookTowards(-direction, up))
}

internal class LaunchPlacement {
    private var candidate: Pose? = null
    private var since = 0L
    private var firstValid: Long? = null

    fun reset() {
        candidate = null
        firstValid = null
    }

    fun settled(target: Pose?, now: Long): Boolean {
        if (target == null) {
            reset()
            return false
        }
        val first = firstValid ?: now.also { firstValid = it }
        val previous = candidate
        if (previous == null || Pose.distance(previous, target) > 0.07f ||
            Quaternion.angle(previous.rotation, target.rotation) > 5f) {
            since = now
            candidate = target
        }
        return now - since >= 220L || now - first >= 850L
    }
}

/** Capture a level, viewer-relative panel once per reveal. Moving the movie or turning
 * the head during a scrub cannot displace a control under a held finger. */
internal fun playbackDockPose(head: Pose, panelHeight: Float, expanded: Boolean): Pose {
    val frame = Pose(head.translation, centeredCinemaPose(head).rotation)
    val y = if (expanded) -.08f else -.12f - panelHeight * .5f
    return frame compose Pose(Vector3(0f, y, -1.05f))
}
