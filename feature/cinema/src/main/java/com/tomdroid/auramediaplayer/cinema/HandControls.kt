package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.spatial.smoothingFraction
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.HandJointType.INDEX_PROXIMAL
import androidx.xr.arcore.HandJointType.INDEX_TIP
import androidx.xr.arcore.HandJointType.LITTLE_PROXIMAL
import androidx.xr.arcore.HandJointType.MIDDLE_PROXIMAL
import androidx.xr.arcore.HandJointType.MIDDLE_TIP
import androidx.xr.arcore.HandJointType.PALM
import androidx.xr.arcore.HandJointType.RING_PROXIMAL
import androidx.xr.arcore.HandJointType.RING_TIP
import androidx.xr.arcore.HandJointType.THUMB_TIP
import androidx.xr.arcore.HandJointType.WRIST
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal class HandControls(session: Session, val jointsEnabled: Boolean) {
    private val left = if (jointsEnabled) Hand.left(session) else null
    private val right = if (jointsEnabled) Hand.right(session) else null
    private val dwell = PalmDwell()
    private var gestureScreen: SpatialScreen? = null

    fun update(
        now: Long,
        screen: SpatialScreen?,
        toActivity: (Pose) -> Pose,
        palmLookEnabled: Boolean,
        head: Pose?,
        headInActivity: Pose?,
        holdMillis: Long,
        toggleClearView: () -> Unit,
    ) {
        if (gestureScreen !== screen) {
            gestureScreen?.resetGestures()
            gestureScreen = screen
        }
        val leftJoints = left?.trackedJoints().orEmpty()
        val rightJoints = right?.trackedJoints().orEmpty()
        if (palmLookEnabled) {
            val hand = when {
                head == null -> null
                isLookingAtPalm(head, leftJoints, leftHand = true) -> PalmSide.LEFT
                isLookingAtPalm(head, rightJoints, leftHand = false) -> PalmSide.RIGHT
                else -> null
            }
            if (dwell.update(hand, now, holdMillis)) {
                screen?.resetGestures()
                toggleClearView()
                return
            }
        }

        if (screen == null || screen.touchingPlaybackControl) {
            screen?.clearCursor()
            screen?.resetGestures()
            return
        }
        screen.updatePalms(leftJoints[PALM]?.let(toActivity), rightJoints[PALM]?.let(toActivity))
        val eye = headInActivity?.translation ?: return
        val left = leftJoints[INDEX_TIP]?.let { toActivity(it).translation }
        val right = rightJoints[INDEX_TIP]?.let { toActivity(it).translation }
        val leftGap = leftJoints.pinchGap()
        val rightGap = rightJoints.pinchGap()
        screen.updateHandCursor(eye, left, right, leftGap, rightGap)
        screen.updateTrackedGestures(eye, left, right, leftGap, rightGap, now)
        if (screen.hasBodyPress) {
            screen.updateTrackedSpread(eye, leftJoints.pinchCenter()?.let(toActivity), rightJoints.pinchCenter()?.let(toActivity),
                leftGap, rightGap, now)
        }
        screen.updateJointAdjustment(leftJoints, rightJoints, toActivity, headInActivity, now)
    }

    fun resetGrab() = gestureScreen?.resetGestures()

    fun waitForLookAway() = dwell.waitForLookAway()
}

internal class PointerActivity {
    private var reference: Vector3? = null
    private var seenAt = 0L
    private var lost = false

    fun moved(point: Vector3?, now: Long): Boolean {
        if (point == null) {
            lost = true
            return false
        }
        val previous = reference
        val active = previous == null || (lost && now - seenAt > 450L) || (point - previous).length >= 0.025f
        lost = false
        seenAt = now
        if (active) reference = point
        return active
    }
}

internal enum class PalmSide { LEFT, RIGHT }

// Some system pinch events carry a gaze ray and no handedness. Finger closure is
// more informative than proximity to the gaze ray when both hands are visible.
internal fun defaultPinchSide(
    leftGap: Float?, rightGap: Float?, left: Vector3?, right: Vector3?, eye: Vector3?, hit: Vector3,
): PalmSide {
    if (leftGap != null && rightGap != null && abs(leftGap - rightGap) > 0.006f) {
        return if (leftGap < rightGap) PalmSide.LEFT else PalmSide.RIGHT
    }
    if (left == null) return PalmSide.RIGHT
    if (right == null || eye == null) return PalmSide.LEFT
    val direction = (hit - eye).toNormalized()
    return if (((left - eye).toNormalized() dot direction) >= ((right - eye).toNormalized() dot direction)) {
        PalmSide.LEFT
    } else PalmSide.RIGHT
}

internal class PalmDwell {
    private var hand: PalmSide? = null
    private var since = 0L
    private var awaySince: Long? = null
    private var latched = false

    fun waitForLookAway() {
        latched = true
        awaySince = null
        hand = null
    }

    fun update(lookingAt: PalmSide?, nowMillis: Long, holdMillis: Long): Boolean {
        if (latched) {
            if (lookingAt == null) {
                val start = awaySince ?: nowMillis
                awaySince = start
                if (nowMillis - start >= 300L) latched = false
            } else {
                awaySince = null
            }
            return false
        }
        if (lookingAt != hand) {
            hand = lookingAt
            since = nowMillis
        }
        if (hand == null || nowMillis - since < holdMillis) return false
        waitForLookAway()
        return true
    }
}

internal typealias Joints = Map<HandJointType, Pose>

private fun Joints.pinchCenter(): Pose? {
    val index = this[INDEX_TIP]?.translation ?: return null
    val thumb = this[THUMB_TIP]?.translation ?: return null
    return Pose((index + thumb) * .5f)
}

private fun Joints.pinchGap(): Float? {
    val thumb = get(THUMB_TIP) ?: return null
    val index = get(INDEX_TIP) ?: return null
    return (thumb.translation - index.translation).length
}

private fun Hand.trackedJoints(): Joints {
    val current = state.value
    return if (current.trackingState == TrackingState.TRACKING) current.handJoints else emptyMap()
}

internal fun isLookingAtPalm(head: Pose, joints: Joints, leftHand: Boolean): Boolean {
    val wrist = joints[WRIST]?.translation ?: return false
    val palm = joints[PALM]?.translation ?: return false
    val index = joints[INDEX_PROXIMAL]?.translation ?: return false
    val little = joints[LITTLE_PROXIMAL]?.translation ?: return false
    val towardPalm = palm - head.translation
    if (towardPalm.length !in 0.22f..0.95f) return false
    val direction = towardPalm.toNormalized()
    if ((head.forward dot direction) < 0.97f) return false

    val normal = (palm - wrist).cross(index - little).toNormalized() * if (leftHand) 1f else -1f
    if ((normal dot -direction) < 0.65f) return false

    val thumb = joints[THUMB_TIP]?.translation ?: return false
    val indexTip = joints[INDEX_TIP]?.translation ?: return false
    return (thumb - indexTip).length > 0.04f &&
        joints.fingerExtended(wrist, INDEX_PROXIMAL, INDEX_TIP) &&
        joints.fingerExtended(wrist, MIDDLE_PROXIMAL, MIDDLE_TIP) &&
        joints.fingerExtended(wrist, RING_PROXIMAL, RING_TIP)
}

private fun Joints.fingerExtended(wrist: Vector3, knuckle: HandJointType, tip: HandJointType): Boolean {
    val base = get(knuckle)?.translation ?: return false
    val end = get(tip)?.translation ?: return false
    return (end - wrist).length - (base - wrist).length > 0.028f
}

internal enum class GrabRegion(val x: Float = 0f, val y: Float = 0f) {
    TOP(-0.25f, 0.5f), TOP_RIGHT(0.25f, 0.5f),
    BOTTOM(-0.25f, -0.5f), BOTTOM_RIGHT(0.25f, -0.5f),
    LEFT(-0.5f, 0.25f), LEFT_LOWER(-0.5f, -0.25f),
    RIGHT(0.5f, 0.25f), RIGHT_LOWER(0.5f, -0.25f),
    CURVE(0.5f, 0f), CURVE_LEFT(-0.5f, 0f), CURVE_TOP(0f, 0.5f), CURVE_BOTTOM(0f, -0.5f),
    UPPER_LEFT(-0.5f, 0.5f), UPPER_RIGHT(0.5f, 0.5f),
    LOWER_LEFT(-0.5f, -0.5f), LOWER_RIGHT(0.5f, -0.5f),
    VIDEO;

    val painted get() = this != VIDEO
    val corner get() = abs(x) == 0.5f && abs(y) == 0.5f
    val verticalCurve get() = this == CURVE_TOP || this == CURVE_BOTTOM
    val bends get() = this == CURVE || this == CURVE_LEFT || verticalCurve
    val horizontalBar get() = abs(x) == 0.25f

}

internal fun afterDeadZone(delta: Float, threshold: Float): Float =
    delta.sign * (abs(delta) - threshold).coerceAtLeast(0f)

internal class NativePinch(
    val region: GrabRegion,
    val preferJoints: Boolean,
    var position: Vector3?,
    var displacement: Vector3? = null,
    val localContact: Vector3? = null,
)

internal interface GestureScreen {
    val pinned: Boolean
    val pinning: Boolean
    val scale: Float
    val curve: Int
    val verticalCurve: Int
    val curveAvailable: Boolean
    val widthInMeters: Float
    val heightInMeters: Float
    fun nativePinch(side: PalmSide): NativePinch?
    fun cancelNativePinches()
    fun pose(): Pose
    fun grabRegion(side: PalmSide, eye: Vector3, point: Vector3): GrabRegion?
    fun localContact(eye: Vector3, hand: Vector3, region: GrabRegion): Vector3?
    fun oppositeEdge(region: GrabRegion): Vector3 =
        CinemaSurface(widthInMeters, heightInMeters, curve, verticalDegrees = verticalCurve).pointAt(-region.x, -region.y)
    fun setGrabbing(active: Boolean, first: GrabRegion? = null, second: GrabRegion? = null)
    fun placeAt(pose: Pose)
    fun resize(targetScale: Float)
    fun bend(degrees: Int)
    fun bendVertically(degrees: Int)
}

internal class ScreenAdjustment {
    private class PinchTracker {
        private var armed = false
        private var lastJointSample: Long? = null
        private var contactSince: Long? = null
        private var confirmed = false
        private var nativeHeld = false
        private var sourceWasJoint = false
        private var lastPosition: Vector3? = null
        private var continuous = Vector3.Zero
        private var previousPalm: Quaternion? = null
        private var orientation = Quaternion.Identity
        var region: GrabRegion? = null
            private set

        fun update(joints: Joints, transform: (Pose) -> Pose, now: Long, native: NativePinch?, hit: (Pose) -> GrabRegion?): Pose? {
            val thumb = joints[THUMB_TIP]?.translation
            val index = joints[INDEX_TIP]
            if (native != null) {
                val joint = if ((native.preferJoints || native.position == null) && thumb != null && index != null) {
                    transform(Pose((thumb + index.translation) * 0.5f)).translation
                } else null
                val useJoint = joint != null
                val palm = joints[PALM]?.let(transform)?.rotation
                val position = joint ?: native.position ?: return null
                if (!nativeHeld) {
                    if (!confirmed || region == null) region = native.region
                    continuous = position
                    orientation = palm ?: Quaternion.Identity
                } else {
                    // Joint and pointer samples have different origins. On a source change,
                    // keep the last position and accumulate from the new origin on its next sample.
                    if (useJoint == sourceWasJoint) lastPosition?.let { continuous += position - it }
                    previousPalm?.let { previous -> if (palm != null) orientation = palm * previous.inverse * orientation }
                }
                previousPalm = palm
                lastPosition = position
                sourceWasJoint = useJoint
                nativeHeld = true
                return Pose(continuous, orientation)
            }
            if (nativeHeld) reset()
            if (thumb == null || index == null) {
                // A closing index finger can obscure the thumb for a few frames.
                // Keep the evidence of an open hand, then confirm contact on fresh samples.
                contactSince = null
                if (lastJointSample?.let { now - it <= 110L } != true) reset()
                return null
            }
            lastJointSample = now
            fun handPose() = transform(Pose((thumb + index.translation) * 0.5f, joints[PALM]?.rotation ?: Quaternion.Identity))
            val gap = (thumb - index.translation).length
            // Scale the fallback thresholds to knuckle width when a full hand is tracked.
            val knuckle = joints[INDEX_PROXIMAL]?.translation
            val little = joints[LITTLE_PROXIMAL]?.translation
            val close = if (knuckle != null && little != null) {
                ((knuckle - little).length * 0.36f).coerceIn(0.017f, 0.024f)
            } else 0.020f
            if (!gap.isFinite() || gap >= close * 1.5f) {
                reset()
                armed = gap.isFinite()
                lastJointSample = now
                return null
            }
            if (!armed) return null
            val hand = handPose()
            if (!confirmed) {
                if (gap > close) {
                    contactSince = null
                    return null
                }
                val start = contactSince ?: now.also {
                    contactSince = it
                    region = hit(hand)
                }
                if (now - start < 32L) return null
                confirmed = true
            }
            return hand.takeIf { region != null }
        }

        fun lostSample(joints: Joints, native: NativePinch?): Boolean {
            if (native?.position != null || (nativeHeld && native == null)) return false
            return joints[INDEX_TIP] == null || joints[THUMB_TIP] == null
        }

        fun reset() {
            armed = false
            lastJointSample = null
            nativeHeld = false
            previousPalm = null
            lastPosition = null
            confirmed = false
            contactSince = null
            region = null
        }
    }

    private data class Grab(val side: PalmSide, val hand: Pose, val screen: Pose, val gain: Float, val region: GrabRegion,
        val scale: Float, val curve: Int, val diagonal: Vector3, val rayStart: Vector3?,
        val fixedEdge: Vector3, val pivot: Vector3) {
        var filteredCurve = curve.toFloat()
        var rendered = screen
        val samples = PoseMedian(hand)
    }
    private data class PairGrab(val depthAxis: Vector3, val resize: SpreadZoom)

    private val leftTracker = PinchTracker()
    private val rightTracker = PinchTracker()
    private var target: GestureScreen? = null
    private var single: Grab? = null
    private var pair: PairGrab? = null
    private var lastFrame: Long? = null
    private var missingSince: Long? = null

    fun reset(cancelPresses: Boolean = true) {
        if (cancelPresses) target?.cancelNativePinches()
        finishGrab()
        leftTracker.reset()
        rightTracker.reset()
        target = null
    }

    private fun finishGrab() {
        target?.setGrabbing(false)
        single = null
        pair = null
        lastFrame = null
        missingSince = null
    }

    fun update(
        left: Joints,
        right: Joints,
        perception: (Pose) -> Pose,
        head: Pose,
        screen: GestureScreen,
        now: Long,
        trackMovie: Boolean = true,
    ) {
        if (screen !== target) {
            reset()
            target = screen
        }
        val leftNative = screen.nativePinch(PalmSide.LEFT)
        val rightNative = screen.nativePinch(PalmSide.RIGHT)
        val leftMissing = (pair != null || single?.side == PalmSide.LEFT) && leftTracker.lostSample(left, leftNative)
        val rightMissing = (pair != null || single?.side == PalmSide.RIGHT) && rightTracker.lostSample(right, rightNative)
        if (leftMissing || rightMissing) {
            val since = missingSince ?: now.also { missingSince = it }
            lastFrame = now
            if (now - since >= 75L) {
                reset()
            }
            return
        }
        missingSince = null
        val lhs = leftTracker.update(left, perception, now, leftNative) {
            screen.grabRegion(PalmSide.LEFT, head.translation, it.translation)
                ?.takeIf { region -> trackMovie || region != GrabRegion.VIDEO }
        }
        val rhs = rightTracker.update(right, perception, now, rightNative) {
            screen.grabRegion(PalmSide.RIGHT, head.translation, it.translation)
                ?.takeIf { region -> trackMovie || region != GrabRegion.VIDEO }
        }
        if (lhs == null && rhs == null) {
            finishGrab()
            return
        }
        val elapsed = lastFrame?.let { now - it } ?: 0L
        val fraction = smoothingFraction(elapsed, 48f)
        lastFrame = now

        if (lhs != null && rhs != null &&
            ((leftTracker.region?.corner == true && rightTracker.region?.corner == true &&
                leftTracker.region != rightTracker.region) ||
                (leftTracker.region == GrabRegion.VIDEO && rightTracker.region == GrabRegion.VIDEO))) {
            val separation = rhs.translation - lhs.translation
            val midpoint = (lhs.translation + rhs.translation) * 0.5f
            val current = pair ?: run {
                val towardsHead = head.translation - midpoint
                val axis = if (towardsHead.length > .02f) towardsHead.toNormalized()
                    else screen.pose().transformVector(Vector3.Forward)
                val distance = planarSpan(separation, axis)
                if (distance < 0.035f) return
                single = null
                screen.setGrabbing(true, leftTracker.region, rightTracker.region)
                PairGrab(axis, SpreadZoom(distance, screen.scale, now)).also { pair = it }
            }
            val span = planarSpan(separation, current.depthAxis)
            val next = current.resize.sample(span, now)
            if (abs(next - screen.scale) > screen.scale * .0015f) screen.resize(next)
            return
        }
        val side = when {
            single?.side == PalmSide.RIGHT && rhs != null -> PalmSide.RIGHT
            lhs != null -> PalmSide.LEFT
            else -> PalmSide.RIGHT
        }
        val hand = (if (side == PalmSide.LEFT) lhs else rhs) ?: return
        val region = (if (side == PalmSide.LEFT) leftTracker.region else rightTracker.region) ?: return
        if (pair != null || single?.side != side || single?.region != region ||
            (screen.nativePinch(side) != null && single?.rayStart == null)) {
            pair = null
            single = null
        }
        val current = single ?: run {
            if (screen.pinning || (screen.pinned && !region.corner && !region.bends)) {
                screen.setGrabbing(false)
                return
            }
            val start = screen.pose()
            val reach = (hand.translation - head.translation).length.coerceAtLeast(0.20f)
            val distance = (start.translation - head.translation).length
            screen.setGrabbing(true, region)
            val opposite = screen.oppositeEdge(region)
            val diagonal = Vector3(-opposite.x, -opposite.y, 0f)
            val native = screen.nativePinch(side)
            val pivot = native?.localContact ?: screen.localContact(head.translation, hand.translation, region) ?: Vector3.Zero
            val rayStart = native?.let { it.displacement ?: Vector3.Zero }
            Grab(side, hand, start, (distance / reach).coerceIn(1f, 5f),
                region, screen.scale, if (region.verticalCurve) screen.verticalCurve else screen.curve, diagonal, rayStart, start.transformPoint(opposite), pivot).also { single = it }
        }
        val stableHand = current.samples.sample(hand)
        val translation = stableHand.translation - current.hand.translation
        if (current.region.corner) {
            val drag = edgeDrag(current, screen, translation)
            val radial = drag dot current.diagonal.toNormalized()
            val span = current.diagonal.length * if (screen.pinned) 1f else 2f
            val ratio = 1f + afterDeadZone(radial, 0.008f) / span.coerceAtLeast(0.02f)
            val desired = scaledScreen(current.scale, ratio)
            val next = screen.scale + (desired - screen.scale) * fraction
            if (abs(next - screen.scale) > 0.001f) {
                screen.resize(next)
                if (!screen.pinned) {
                    val center = current.fixedEdge - current.screen.transformVector(screen.oppositeEdge(region))
                    screen.placeAt(Pose(center, current.screen.rotation))
                }
            }
            return
        }
        if (region.bends) {
            val rise = edgeDrag(current, screen, translation).y
            val limit = if (region.verticalCurve) MAX_VERTICAL_CURVE else MAX_CURVE_DEGREES
            val desired = (current.curve - afterDeadZone(rise, 0.006f) * 560f)
                .coerceIn(-limit.toFloat(), limit.toFloat())
            current.filteredCurve += (desired - current.filteredCurve) * fraction
            if (region.verticalCurve) screen.bendVertically(current.filteredCurve.roundToInt())
            else screen.bend(current.filteredCurve.roundToInt())
            return
        }
        val length = translation.length
        val handShift = if (length <= 0.006f) Vector3.Zero else
            translation * (afterDeadZone(length, 0.006f) / length * current.gain.coerceAtMost(2.5f))
        val ray = screen.nativePinch(side)?.displacement
        val shift = if (ray != null && current.rayStart != null) {
            val planar = ray - current.rayStart
            val depth = current.screen.inverse.transformVector(handShift).z
            current.screen.transformVector(Vector3(planar.x, planar.y, depth))
        } else handShift
        val rotation = stableHand.rotation * current.hand.rotation.inverse
        val angle = Quaternion.angle(Quaternion.Identity, rotation)
        val combined = if (angle > 6f) {
            Quaternion.slerp(Quaternion.Identity, rotation, afterDeadZone(angle, 6f) / angle) * current.screen.rotation
        } else current.screen.rotation
        // Turning the movie keeps the spot held by the fingers under the pointer.
        val rotationOffset = current.screen.transformVector(current.pivot) - Pose(rotation = combined).transformVector(current.pivot)
        val desired = Pose(current.screen.translation + shift + rotationOffset, combined)
        // Use our last submitted pose. The XR compositor may still report an earlier frame.
        val rendered = current.rendered
        val displacement = desired.translation - rendered.translation
        val distance = displacement.length
        val turn = Quaternion.angle(rendered.rotation, desired.rotation)
        // Damp fine placement and catch up faster during a deliberate reach.
        val response = smoothingFraction(elapsed, 68f - 36f * (distance / 0.08f).coerceIn(0f, 1f))
        val nextPosition = if (distance > 0.007f) {
            rendered.translation + displacement * (response * (distance - 0.007f) / distance)
        } else rendered.translation
        val nextRotation = if (turn > 1.2f) {
            Quaternion.slerp(rendered.rotation, desired.rotation, fraction * (turn - 1.2f) / turn)
        } else rendered.rotation
        if (nextPosition != rendered.translation || nextRotation != rendered.rotation) {
            current.rendered = Pose(nextPosition, nextRotation)
            screen.placeAt(current.rendered)
        }
    }

    private fun edgeDrag(grab: Grab, screen: GestureScreen, translation: Vector3): Vector3 {
        val ray = screen.nativePinch(grab.side)?.displacement
        if (ray != null && grab.rayStart != null) return ray - grab.rayStart
        return grab.screen.inverse.transformVector(translation) * grab.gain
    }

}
