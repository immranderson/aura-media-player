package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.Space
import com.tomdroid.auramediaplayer.spatial.pointAtReach
import com.tomdroid.auramediaplayer.spatial.smoothingFraction
import kotlin.math.abs

/** Serializes native and tracked input against one capture state on the scene thread. */
internal class CinemaGestures(
    private val session: Session,
    private val root: Entity,
    private val screen: GestureScreen,
    private val overlay: CinemaOverlay,
    private val geometrySource: () -> CinemaSurface,
    private val headPose: () -> Pose?,
    private val isMovieVisible: () -> Boolean,
    private val isClosed: () -> Boolean,
    private val acceptsInput: (Long) -> Boolean,
    private val decoder: () -> Entity,
    private val stopPendingCenter: () -> Unit,
) {
    private val geometry get() = geometrySource()
    private val lastHead get() = headPose()
    private val videoVisible get() = isMovieVisible()

    private val jointActivity = mapOf(PalmSide.LEFT to PointerActivity(), PalmSide.RIGHT to PointerActivity())
    private val pointerActivity = mutableMapOf<InputEvent.Pointer, PointerActivity>()
    private val hovering = mutableMapOf<InputEvent.Pointer, Entity>()
    private enum class JointContact { DOWN, HELD, UP, CANCEL }
    private class JointPinch {
        var openAim: Vector3? = null
        var downAt: Long? = null
            private set
        private var lastOpen = -1000L
        private var lastClosed = -1000L
        fun sample(gap: Float?, aim: Vector3?, now: Long): JointContact? {
            if (aim == null || gap == null || !gap.isFinite()) {
                if (downAt != null && now - lastClosed > 105L) {
                    downAt = null
                    lastOpen = -1000L
                    return JointContact.CANCEL
                }
                return null
            }
            if (gap >= .034f) {
                lastOpen = now
                openAim = aim
                if (downAt == null) return null
                downAt = null
                return JointContact.UP
            }
            if (downAt != null) {
                if (gap > .026f) return null
                lastClosed = now
                return JointContact.HELD
            }
            if (gap > .021f || now - lastOpen > 220L) return null
            downAt = now
            lastClosed = now
            return JointContact.DOWN
        }
    }
    private val jointPinches = PalmSide.entries.associateWith { JointPinch() }
    private val nativeDownAt = mutableMapOf<PalmSide, Long>()
    private val jointReleaseAt = mutableMapOf<PalmSide, Long>()
    private var nativeFallbackPointer: InputEvent.Pointer? = null
    private var fallbackPointer: InputEvent.Pointer? = null
    private var nativePair = false
    private var leftAim: Vector3? = null
    private var rightAim: Vector3? = null
    private var leftGap: Float? = null
    private var rightGap: Float? = null
    private val jointAims = mutableSetOf<InputEvent.Pointer>()
    private val cursors = mutableMapOf<InputEvent.Pointer, VideoCursor?>()
    private val nativePointerAt = mutableMapOf<InputEvent.Pointer, Long>()
    private val adjustment = ScreenAdjustment()
    private data class PlaybackPress(val pointer: InputEvent.Pointer, val hand: PalmSide, var trackedClosed: Boolean = false)
    private var playPress: PlaybackPress? = null
    private val playPointer get() = playPress?.pointer
    val playbackCaptured get() = playPointer != null
    val hasNativeInteraction get() = body != null || presses.isNotEmpty() || playPointer != null

    fun resetGestures() {
        adjustment.reset(cancelPresses = false)
        cancelNativePinches()
    }

    fun updateJointAdjustment(left: Joints, right: Joints, toActivity: (Pose) -> Pose, head: Pose, now: Long) {
        if (!hasNativeInteraction && !overlay.expandedControls) {
            adjustment.update(left, right, toActivity, head, screen, now, trackMovie = false)
        }
    }

    private fun updateNativeAdjustment(event: InputEvent, now: Long) {
        adjustment.update(emptyMap(), emptyMap(), { it }, lastHead ?: Pose(event.origin), screen, now)
    }
    private class Press(val side: PalmSide, val plane: Pose, val start: Vector3, val contact: NativePinch)
    private val presses = mutableMapOf<InputEvent.Pointer, Press>()
    private class BodyDrag(
        val pointer: InputEvent.Pointer, var side: PalmSide, val plane: Pose, val hit: Vector3,
        val source: InputEvent.Source, val startRay: Ray, val startedAt: Long, val fromJoints: Boolean,
        var submitted: Pose = plane, var moved: Boolean = false, var time: Long = startedAt,
        var startMotion: Vector3? = null,
        var startWithPalm: Boolean? = null,
        var usePalm: Boolean? = null,
    ) {
        val nativeHand = source == InputEvent.Source.HANDS
        val handInput = nativeHand || source == InputEvent.Source.GAZE_AND_GESTURE
        var sideConfirmed = pointer.handSide() != null
        val reach = (plane.transformPoint(hit) - startRay.origin).length
        var ray = startRay
        var wrist: BodyWrist? = null
        var checkedSecondDown: Long? = null

        fun aimPoint(sample: Ray) = pointAtReach(sample.origin, sample.direction, reach)
        fun zoomPoint() = if (nativeHand) ray.origin else aimPoint(ray)
    }
    private class BodyWrist(val initial: Pose) {
        private val samples = PoseMedian(initial)
        var stable = initial
            private set

        fun sample(palm: Pose) { stable = samples.sample(palm) }
    }
    private class BodyZoom(
        val second: BodyDrag, val tracked: Boolean, val depthAxis: Vector3, val resize: SpreadZoom,
        var lastContact: Long,
    )
    private var body: BodyDrag? = null
    private var bodyZoom: BodyZoom? = null
    val hasBodyPress get() = body != null
    private val palms = mutableMapOf<PalmSide, Pose?>()
    fun updatePalms(left: Pose?, right: Pose?) {
        palms[PalmSide.LEFT] = left
        palms[PalmSide.RIGHT] = right
    }

    private fun bindBodyWrist(drag: BodyDrag, leftGap: Float?, rightGap: Float?) {
        if (!drag.handInput || drag.wrist != null) return
        val side = if (drag.sideConfirmed) drag.side else when {
            // DEFAULT is often delivered before the joint stream sees the pinch.
            leftGap != null && leftGap <= .026f && (rightGap == null || rightGap >= .034f) -> PalmSide.LEFT
            rightGap != null && rightGap <= .026f && (leftGap == null || leftGap >= .034f) -> PalmSide.RIGHT
            else -> return
        }
        val gap = if (side == PalmSide.LEFT) leftGap else rightGap
        if (gap == null || gap > .026f) return
        drag.side = side
        drag.sideConfirmed = true
        palms[side]?.let { drag.wrist = BodyWrist(it) }
    }

    /** Route joint-only pinches through the same capture and release logic as native pointer events. */
    fun updateTrackedGestures(
        eye: Vector3, left: Vector3?, right: Vector3?, leftGap: Float?, rightGap: Float?, now: Long,
    ) {
        body?.let { bindBodyWrist(it, leftGap, rightGap) }
        fun update(side: PalmSide, tip: Vector3?, gap: Float?) {
            val tracker = jointPinches.getValue(side)
            val openAim = tracker.openAim
            val contact = tracker.sample(gap, tip, now)
            val pointer = if (side == PalmSide.LEFT) InputEvent.Pointer.LEFT else InputEvent.Pointer.RIGHT
            val drag = body?.takeIf { it.handInput && it.side == side }
                ?: bodyZoom?.second?.takeIf { it.side == side }
            val play = playPress?.takeIf { it.hand == side }
            if (contact == JointContact.DOWN || contact == JointContact.HELD) play?.trackedClosed = true

            if (contact == JointContact.UP || contact == JointContact.CANCEL) {
                if (fallbackPointer == pointer || play?.trackedClosed == true) {
                    jointReleaseAt[side] = now
                    if (drag != null) releaseBody(drag, now, contact == JointContact.UP)
                    else if (play != null) {
                        playPress = null
                        if (contact == JointContact.UP) overlay.tapPlayback()
                    }
                    if (fallbackPointer == pointer) {
                        fallbackPointer = null
                        nativeFallbackPointer = null
                    }
                }
                return
            }
            if (tip == null) return
            if (drag != null) {
                if (gap != null && gap <= .026f) {
                    val palm = palms[side]
                    val wrist = drag.wrist
                    if (wrist != null && palm != null) wrist.sample(palm)
                    if (drag.fromJoints) {
                        drag.ray = Ray(eye, tip - eye)
                    }
                    // Never count the same native ray twice toward starting a drag.
                    if (body === drag && (drag.fromJoints || wrist != null && palm != null)) {
                        moveBody(drag, now, freshRay = drag.fromJoints)
                    }
                }
                return
            }
            if (contact != JointContact.DOWN || hasNativeInteraction || nativeAimActive ||
                nativeDownAt[side]?.let { now - it < 100L } == true) return
            val aim = openAim ?: tip
            val inverse = screen.pose().inverse
            val origin = inverse.transformPoint(eye)
            val ray = inverse.transformVector(aim - eye)
            if (grabRegion(side, eye, aim) != GrabRegion.VIDEO &&
                !(overlay.centerVisible && overlay.controlsInteractive && (overlay.aimsAtPlayback(pointer) || overlay.hitsCenter(origin, ray)))) return
            val press = InputEvent(InputEvent.Source.GAZE_AND_GESTURE, pointer, now, eye, aim, InputEvent.Action.DOWN)
            onVideoInput(press, fromJoints = true)
            if (body?.pointer == pointer || playPointer == pointer) {
                fallbackPointer = pointer
                body?.let { bindBodyWrist(it, leftGap, rightGap) }
            }
        }
        update(PalmSide.LEFT, left, leftGap)
        update(PalmSide.RIGHT, right, rightGap)
    }

    /** Some XR streams keep a single native pointer and expose the second pinch through joints. */
    fun updateTrackedSpread(eye: Vector3, left: Pose?, right: Pose?, leftGap: Float?, rightGap: Float?, now: Long) {
        val drag = body ?: return
        if (!drag.handInput) return
        val existing = bodyZoom
        if (existing != null && !existing.tracked) return
        if (left == null || right == null || leftGap == null || rightGap == null ||
            leftGap > .032f || rightGap > .032f) {
            if (existing == null) return
            val timedOut = now - existing.lastContact >= 120L
            val released = when {
                leftGap != null && leftGap >= .034f -> PalmSide.LEFT
                rightGap != null && rightGap >= .034f -> PalmSide.RIGHT
                timedOut && left != null && leftGap != null && leftGap <= .032f -> PalmSide.RIGHT
                timedOut && right != null && rightGap != null && rightGap <= .032f -> PalmSide.LEFT
                // A native owner can still hold the screen while its joints are occluded.
                timedOut && !drag.fromJoints -> existing.second.side
                else -> null
            }
            if (released != null) releaseBody(if (drag.side == released) drag else existing.second, now)
            else if (timedOut) finishBody(drag, released = false)
            return
        }
        if (existing == null) {
            if (!drag.sideConfirmed || leftGap > .026f || rightGap > .026f) return
            val side = if (drag.side == PalmSide.LEFT) PalmSide.RIGHT else PalmSide.LEFT
            val pinch = jointPinches.getValue(side)
            val down = pinch.downAt ?: return
            if (now - down > 140L || down < drag.startedAt - 45L || drag.checkedSecondDown == down) return
            drag.checkedSecondDown = down
            val aim = pinch.openAim ?: return
            // This is a fresh second pinch joining an already captured movie. Resolve its
            // contact without assigning hover or creating another pointer.
            if (trackedRegion(side, eye, aim) != GrabRegion.VIDEO) return
            val current = screen.pose()
            val hit = screen.localContact(eye, aim, GrabRegion.VIDEO) ?: return
            val tip = if (side == PalmSide.LEFT) left.translation else right.translation
            val pointer = if (side == PalmSide.LEFT) InputEvent.Pointer.LEFT else InputEvent.Pointer.RIGHT
            val second = BodyDrag(pointer, side, current, hit, InputEvent.Source.GAZE_AND_GESTURE,
                Ray(eye, tip - eye), now, fromJoints = true)
            startBodyZoom(drag, second, left.translation, right.translation, eye, now, tracked = true)
            return
        }
        existing.lastContact = now
        resizeBodyZoom(existing, left.translation, right.translation, now)
    }

    private fun startBodyZoom(
        drag: BodyDrag, second: BodyDrag, firstPoint: Vector3, secondPoint: Vector3, eye: Vector3?, now: Long, tracked: Boolean,
    ) {
        val distance = eye?.minus((firstPoint + secondPoint) * .5f)
        val axis = if (distance != null && distance.length > .02f) distance.toNormalized() else drag.plane.forward
        val span = planarSpan(secondPoint - firstPoint, axis)
        if (span < .065f) return
        bodyZoom = BodyZoom(second, tracked, axis, SpreadZoom(span, screen.scale, now), now)
        drag.moved = true
        stopPendingCenter()
        screen.setGrabbing(true, GrabRegion.VIDEO, GrabRegion.VIDEO)
    }

    private fun resizeBodyZoom(zoom: BodyZoom, first: Vector3, second: Vector3, now: Long) {
        val next = zoom.resize.sample(planarSpan(second - first, zoom.depthAxis), now)
        if (abs(next - screen.scale) > screen.scale * .0015f) screen.resize(next)
    }

    private fun releaseBody(drag: BodyDrag, now: Long, released: Boolean = true) {
        val primary = body ?: return
        val zoom = bodyZoom
        if (zoom == null) {
            finishBody(drag, released)
            return
        }
        val remaining = if (drag === primary) zoom.second else primary
        val plane = screen.pose()
        val inverse = plane.inverse
        val hit = geometry.hit(inverse.transformPoint(remaining.ray.origin),
            inverse.transformVector(remaining.ray.direction)) ?: Vector3.Zero
        bodyZoom = null
        val keepNativeFallback = remaining.pointer == fallbackPointer
        fallbackPointer = remaining.pointer.takeIf { remaining.fromJoints }
        if (!keepNativeFallback) nativeFallbackPointer = null
        body = BodyDrag(remaining.pointer, remaining.side, plane, hit, remaining.source, remaining.ray,
            now, remaining.fromJoints, moved = true).also {
            it.sideConfirmed = remaining.sideConfirmed
            bindBodyWrist(it, leftGap, rightGap)
        }
        screen.setGrabbing(true, GrabRegion.VIDEO)
    }

    private fun moveBody(drag: BodyDrag, now: Long, freshRay: Boolean) {
        if (bodyZoom != null) return
        val wrist = drag.wrist
        val palmOffset = wrist?.let { (it.stable.translation - it.initial.translation) * BODY_MOVE_GAIN }
        val pointerOffset = if (drag.nativeHand) (drag.ray.origin - drag.startRay.origin) * BODY_MOVE_GAIN
            else drag.aimPoint(drag.ray) - drag.aimPoint(drag.startRay)
        val usePalm = drag.usePalm ?: (palmOffset != null &&
            (!freshRay || palmOffset.length >= .026f || pointerOffset.length < .044f))
        val offset = if (usePalm && palmOffset != null) palmOffset else pointerOffset
        val turn = wrist?.let { it.stable.rotation * it.initial.rotation.inverse } ?: Quaternion.Identity
        if (screen.pinned || screen.pinning) return
        if (!drag.moved) {
            if (now - drag.startedAt < 130L) return
            val threshold = if (usePalm || drag.nativeHand) .026f else .044f
            val wristTurn = Quaternion.angle(Quaternion.Identity, turn) >= 14f
            // A single off-target ray sample during a pinch still belongs to the tap.
            if (!wristTurn) {
                if (!usePalm && !freshRay) return
                if (offset.length < threshold) {
                    if (drag.startWithPalm == usePalm) drag.startMotion = null
                    return
                }
                val previous = drag.startMotion.takeIf { drag.startWithPalm == usePalm }
                drag.startMotion = offset
                drag.startWithPalm = usePalm
                if (previous == null || (previous dot offset) <= 0f) return
            }
            drag.moved = true
            drag.usePalm = usePalm
            stopPendingCenter()
            screen.setGrabbing(true, GrabRegion.VIDEO)
        }
        if (drag.usePalm == null && offset.length >= .006f) drag.usePalm = usePalm
        val angle = Quaternion.angle(Quaternion.Identity, turn)
        val stableTurn = if (angle > 6f) Quaternion.slerp(Quaternion.Identity, turn, (angle - 6f) / angle)
            else Quaternion.Identity
        val rotation = stableTurn * drag.plane.rotation
        val pivot = drag.plane.transformPoint(drag.hit) + offset
        val desired = Pose(pivot - Pose(rotation = rotation).transformVector(drag.hit), rotation)
        val fraction = smoothingFraction((now - drag.time).coerceAtLeast(8L), 22f)
        drag.time = now
        drag.submitted = Pose(drag.submitted.translation + (desired.translation - drag.submitted.translation) * fraction,
            Quaternion.slerp(drag.submitted.rotation, rotation, fraction))
        screen.placeAt(drag.submitted)
    }

    private fun finishBody(drag: BodyDrag, released: Boolean) {
        if (body !== drag) return
        body = null
        bodyZoom = null
        if (drag.fromJoints) {
            fallbackPointer = null
            nativeFallbackPointer = null
        }
        screen.setGrabbing(false)
        if (released && !drag.moved) overlay.toggleOverlay()
    }

    private val nativeAimActive get() = overlay.pointingAtToolbar || hovering.isNotEmpty() ||
        presses.isNotEmpty() || body?.fromJoints == false || playPress != null && fallbackPointer == null

    private fun clearFallbackAim() {
        for (pointer in jointAims) {
            overlay.focusHandle(pointer, null)
            overlay.highlightPlayback(pointer, false)
            cursors[pointer]?.pointAt(null)
        }
        jointAims.clear()
    }

    fun clearCursor() {
        cursors.values.forEach { it?.pointAt(null) }
    }

    @SuppressLint("RestrictedApi")
    fun onVideoInput(
        event: InputEvent, receiver: Entity = decoder(), handle: GrabRegion? = null, fromJoints: Boolean = false,
        fromMovieTarget: Boolean = false,
    ) {
        // SceneCore can deliver a queued event after either the cinema or its XR session closed.
        val now = if (fromJoints) event.timestamp else SystemClock.uptimeMillis()
        if (!acceptsInput(now) || root.isDisposed || receiver.isDisposed ||
            root.parent == null || receiver.parent == null) return
        val handInput = event.source == InputEvent.Source.HANDS || event.source == InputEvent.Source.GAZE_AND_GESTURE
        if (!fromJoints && fallbackPointer != null && handInput &&
            (event.pointerType == fallbackPointer || event.pointerType == InputEvent.Pointer.DEFAULT)) {
            val fallback = fallbackPointer
            if (event.action == InputEvent.Action.DOWN) {
                nativeFallbackPointer = event.pointerType
            }
            val released = event.action == InputEvent.Action.UP
            if ((released || event.action == InputEvent.Action.CANCEL) && nativeFallbackPointer == event.pointerType) {
                body?.let { releaseBody(it, now, released) }
                if (playPress != null) {
                    playPress = null
                    if (released) overlay.tapPlayback()
                }
                if (fallbackPointer == fallback) {
                    fallbackPointer = null
                    nativeFallbackPointer = null
                }
            }
            return
        }
        // SceneCore may send the same ray to several intersected entities. Only the
        // foremost receiver under the system pointer owns hover.
        if (event.source == InputEvent.Source.HEAD) return
        val hoverEvent = event.action == InputEvent.Action.HOVER_ENTER || event.action == InputEvent.Action.HOVER_MOVE
        if (hoverEvent && event.hitInfoList.firstOrNull()?.let { it.inputEntity !== receiver } == true) return
        if (!fromJoints && (hoverEvent || event.action == InputEvent.Action.DOWN)) {
            clearFallbackAim()
        }
        when (event.action) {
            InputEvent.Action.HOVER_ENTER, InputEvent.Action.HOVER_MOVE -> hovering[event.pointerType] = receiver
            InputEvent.Action.HOVER_EXIT -> {
                // A late exit from the movie must not clear the new handle's hover.
                if (hovering[event.pointerType] !== receiver) return
                hovering.remove(event.pointerType)
            }
            InputEvent.Action.CANCEL -> hovering.remove(event.pointerType)
        }
        if (event.action == InputEvent.Action.HOVER_EXIT || event.action == InputEvent.Action.CANCEL)
            overlay.highlightPlayback(event.pointerType, false)
        nativePointerAt[event.pointerType] = now
        val reported = when (event.action) {
            InputEvent.Action.HOVER_EXIT, InputEvent.Action.CANCEL -> null
            else -> event.hitInfoList.firstOrNull { it.inputEntity === receiver }?.hitPosition
        }
        when (event.action) {
            InputEvent.Action.HOVER_ENTER, InputEvent.Action.HOVER_MOVE -> {
                val sample = when (event.source) {
                    InputEvent.Source.HANDS -> event.origin
                    InputEvent.Source.MOUSE, InputEvent.Source.CONTROLLER -> reported
                    else -> null
                }
                if (!overlay.revealOnPinchOnly && sample != null && pointerActivity.getOrPut(event.pointerType) { PointerActivity() }.moved(sample, now)) overlay.wakeControls()
            }
        }
        val screenPose = screen.pose()
        val inversePose = screenPose.inverse
        val rayFromHit = reported?.minus(event.origin)?.takeIf { it.length > .0001f }
        val overlaySurface = fromMovieTarget || receiver === overlay.centerButton
        val eventRay = rayFromHit ?: (event.direction - event.origin)
        val point = if (overlaySurface) {
            if (event.action == InputEvent.Action.HOVER_EXIT || event.action == InputEvent.Action.CANCEL) null
            else {
                val hit = geometry.hit(inversePose.transformPoint(event.origin),
                    inversePose.transformVector(eventRay), margin = .008f)?.let(screenPose::transformPoint)
                hit ?: if (fromMovieTarget && event.action == InputEvent.Action.DOWN) {
                    // SceneCore has already hit the tile. Keep edge pinches even when the
                    // precise movie intersection falls just outside a curved edge.
                    reported ?: receiver.getPose(Space.ACTIVITY).translation
                } else null
            }
        } else reported ?: when {
            event.action == InputEvent.Action.HOVER_EXIT || event.action == InputEvent.Action.CANCEL -> null
            handle != null && event.action != InputEvent.Action.MOVE -> screenPose.transformPoint(overlay.handles.center(handle))
            event.action == InputEvent.Action.DOWN || event.action == InputEvent.Action.HOVER_ENTER ||
                event.action == InputEvent.Action.HOVER_MOVE -> {
                val origin = inversePose.transformPoint(event.origin)
                val direction = inversePose.transformVector(eventRay)
                // A native DOWN on the movie owns a drag even when XR omits its hit position.
                val local = geometry.hit(origin, direction)
                    ?: if (event.action == InputEvent.Action.DOWN) dragOnPlane(origin, direction, Vector3.Zero) else null
                local?.let(screenPose::transformPoint)
            }
            else -> null
        }
        val localHit = point?.let { screenPose.inverse.transformPoint(it) }
        val localOrigin = inversePose.transformPoint(event.origin)
        val localRay = inversePose.transformVector(eventRay)
        val aimed = if (overlay.gripsVisible && overlay.controlsInteractive && !overlay.expandedControls) {
            val previous = overlay.aimedHandle(event.pointerType)
            when (event.action) {
                InputEvent.Action.HOVER_EXIT, InputEvent.Action.CANCEL -> null
                InputEvent.Action.DOWN -> previous ?: handle ?: overlay.handles.hit(localOrigin, localRay)
                else -> overlay.handles.hit(localOrigin, localRay)
            }?.takeIf(overlay::isHandleMounted)
        } else null
        val onToolbar = overlay.hitsToolbar(event.origin, eventRay)
        val onPlay = overlay.centerVisible && overlay.controlsInteractive &&
            (event.action == InputEvent.Action.DOWN && overlay.aimsAtPlayback(event.pointerType) ||
                aimed == null && !onToolbar && overlay.hitsCenter(localOrigin, localRay))
        if (event.action == InputEvent.Action.HOVER_ENTER || event.action == InputEvent.Action.HOVER_MOVE)
            overlay.highlightPlayback(event.pointerType, onPlay)
        if (event.action == InputEvent.Action.DOWN && overlay.touchingPlaybackControl) return
        if (playPointer == event.pointerType) {
            when (event.action) {
                InputEvent.Action.UP -> {
                    playPress = null
                    overlay.highlightPlayback(event.pointerType, false)
                    overlay.tapPlayback()
                }
                InputEvent.Action.CANCEL -> playPress = null
            }
            return
        }
        if (event.action == InputEvent.Action.DOWN) {
            if (playPointer != null) return
            if (!hasNativeInteraction && onPlay && event.source != InputEvent.Source.HEAD &&
                (overlay.aimsAtPlayback(event.pointerType) || aimed == null)) {
                val side = when (event.pointerType) {
                    InputEvent.Pointer.LEFT -> PalmSide.LEFT
                    InputEvent.Pointer.RIGHT -> PalmSide.RIGHT
                    else -> defaultPinchSide(leftGap, rightGap, leftAim, rightAim, lastHead?.translation, point ?: screenPose.translation)
                }
                if (!fromJoints && jointReleaseAt[side]?.let { now - it in 0..85 } == true) return
                playPress = PlaybackPress(event.pointerType, side)
                return
            }
            if (event.pointerType in presses) return
        }
        val drag = body
        if (drag != null) {
            val zoom = bodyZoom
            val side = event.pointerType.handSide()
            if (zoom == null && event.action == InputEvent.Action.DOWN && handInput &&
                drag.pointer.handSide() != null && side != null && side != drag.side &&
                !drag.fromJoints && event.source == drag.source && localHit != null && aimed == null && !onPlay &&
                !overlay.hitsToolbar(event.origin, eventRay)) {
                val second = BodyDrag(event.pointerType, side, screenPose, localHit,
                    event.source, Ray(event.origin, eventRay), now, fromJoints = false)
                startBodyZoom(drag, second, drag.zoomPoint(), second.zoomPoint(), lastHead?.translation, now, tracked = false)
                return
            }
            val owner = if (event.pointerType == drag.pointer) drag
                else zoom?.second?.takeIf { it.pointer == event.pointerType }
            if (owner != null) when (event.action) {
                InputEvent.Action.MOVE -> {
                    val gap = if (owner.side == PalmSide.LEFT) leftGap else rightGap
                    if (zoom != null || owner.wrist == null || gap == null || gap <= .026f) {
                        owner.ray = Ray(event.origin, eventRay)
                        if (zoom == null) moveBody(owner, now, freshRay = true)
                        else if (!zoom.tracked) resizeBodyZoom(zoom, drag.zoomPoint(), zoom.second.zoomPoint(), now)
                    }
                }
                InputEvent.Action.UP, InputEvent.Action.CANCEL -> releaseBody(owner, now, event.action == InputEvent.Action.UP)
            }
            return
        }
        if (event.source != InputEvent.Source.HEAD) {
            when (event.action) {
                InputEvent.Action.DOWN -> if (root.isEnabled() && (localHit != null || aimed != null) && videoVisible) {
                    val contactPoint = aimed?.let(overlay.handles::center) ?: checkNotNull(localHit)
                    val worldPoint = screenPose.transformPoint(contactPoint)
                    val side = when (event.pointerType) {
                        InputEvent.Pointer.LEFT -> PalmSide.LEFT
                        InputEvent.Pointer.RIGHT -> PalmSide.RIGHT
                        else -> defaultPinchSide(leftGap, rightGap, leftAim, rightAim, lastHead?.translation, worldPoint)
                    }
                    if (!fromJoints && handInput) {
                        if (jointReleaseAt[side]?.let { now - it in 0..85 } == true) return
                        nativeDownAt[side] = now
                    }
                    val gaze = event.source == InputEvent.Source.GAZE_AND_GESTURE
                    val position = if (gaze) worldPoint else event.origin
                    val region = aimed ?: GrabRegion.VIDEO
                    if (region == GrabRegion.VIDEO && overlay.hitsToolbar(event.origin, eventRay)) return
                    if (region == GrabRegion.VIDEO && presses.isEmpty()) {
                        // Capture once on DOWN. The SDK ray remains valid outside the mesh on MOVE.
                        adjustment.reset(cancelPresses = false)
                        body = BodyDrag(event.pointerType, side, screenPose, contactPoint,
                            event.source, Ray(event.origin, eventRay), now, fromJoints).also {
                            bindBodyWrist(it, leftGap, rightGap)
                        }
                        return
                    }
                    if (region == GrabRegion.VIDEO) return
                    presses.entries.removeAll { it.value.side == side }
                    if (presses.isEmpty()) adjustment.reset(cancelPresses = false)
                    val startRay = dragOnPlane(localOrigin, localRay, contactPoint)
                    val contact = NativePinch(region, gaze, position, displacement = startRay, localContact = contactPoint)
                    presses[event.pointerType] = Press(side, screenPose, contactPoint, contact)
                    nativePair = presses.size == 2 && presses.values.all { it.contact.region.corner }
                    updateNativeAdjustment(event, now)
                }
                InputEvent.Action.MOVE -> presses[event.pointerType]?.let { press ->
                    val inverse = press.plane.inverse
                    val origin = inverse.transformPoint(event.origin)
                    val direction = inverse.transformVector(eventRay)
                    val displacement = dragOnPlane(origin, direction, press.start)
                    if (displacement != null) press.contact.displacement = displacement
                    if (!press.contact.preferJoints) press.contact.position = event.origin
                    else if (displacement != null) press.contact.position = press.plane.transformPoint(press.start + displacement)
                    updateNativeAdjustment(event, now)
                }
                InputEvent.Action.UP, InputEvent.Action.CANCEL -> {
                    if (presses.remove(event.pointerType) != null) {
                        if (nativePair) {
                            nativePair = false
                            presses.clear()
                            adjustment.reset(cancelPresses = false)
                        } else updateNativeAdjustment(event, now)
                    }
                }
            }

        }
        val heldHandle = presses[event.pointerType]?.contact?.region?.takeUnless { it == GrabRegion.VIDEO }
        val focused = if (event.pointerType in presses) heldHandle else aimed.takeUnless { event.action == InputEvent.Action.UP || onPlay || onToolbar }
        overlay.focusHandle(event.pointerType, focused)

    }

    fun updateHandCursor(eye: Vector3, left: Vector3?, right: Vector3?, leftPinchGap: Float?, rightPinchGap: Float?) {
        val now = SystemClock.uptimeMillis()
        leftAim = left
        rightAim = right
        leftGap = leftPinchGap
        rightGap = rightPinchGap
        val leftMoved = jointActivity.getValue(PalmSide.LEFT).moved(left, now)
        val rightMoved = jointActivity.getValue(PalmSide.RIGHT).moved(right, now)
        if (leftMoved || rightMoved) overlay.wakeControls()
        val screenPose = screen.pose()
        val inverse = screenPose.inverse
        val origin = inverse.transformPoint(eye)
        fun update(pointer: InputEvent.Pointer, hand: Vector3?, gap: Float?) {
            // A stationary native pointer may send no MOVE events. Keep its aim until exit.
            if (nativeAimActive || pointer in presses) return
            if (nativePointerAt[pointer]?.let { now - it < 140L } == true) return
            if (hand != null) jointAims.add(pointer) else jointAims.remove(pointer)
            val hit = hand?.let {
                val ray = (it - eye).toNormalized()
                val direction = inverse.transformVector(ray)
                val previousGrip = overlay.aimedHandle(pointer)
                val closing = gap != null && gap <= 0.024f
                val keepPlay = closing && overlay.aimsAtPlayback(pointer) && overlay.centerVisible
                val grip = if (overlay.gripsVisible && overlay.controlsInteractive && !keepPlay) {
                    if (closing && previousGrip != null) previousGrip else overlay.handles.hit(origin, direction)
                } else null
                // Closing the fingers shifts the index ray. A new corner must be aimed at before contact.
                if (grip?.corner != true || grip == overlay.aimedHandle(pointer) || gap == null || gap > 0.024f) {
                    val panel = !(closing && (previousGrip != null || keepPlay)) && overlay.hitsToolbar(eye, ray)
                    val play = !panel && grip == null && overlay.controlsInteractive && overlay.centerVisible &&
                        (keepPlay || overlay.hitsCenter(origin, direction))
                    overlay.highlightPlayback(pointer, play)
                    overlay.focusHandle(pointer, grip.takeUnless { panel })
                } else {
                    overlay.focusHandle(pointer, null)
                }
                when {
                    overlay.hitsToolbar(eye, ray) -> null
                    keepPlay || overlay.aimsAtPlayback(pointer) -> origin + direction * ((overlay.centerDepth() - origin.z) / direction.z)
                    grip != null -> origin + direction * ((overlay.handles.center(grip).z - origin.z) / direction.z)
                    else -> geometry.hit(origin, direction)
                }
            }
            if (hand == null) {
                overlay.focusHandle(pointer, null)
                overlay.highlightPlayback(pointer, false)
            }
            pointCursor(pointer, hit)
        }
        update(InputEvent.Pointer.LEFT, left, leftPinchGap)
        update(InputEvent.Pointer.RIGHT, right, rightPinchGap)
    }

    private fun pointCursor(pointer: InputEvent.Pointer, point: Vector3?) {
        if (isClosed() || !videoVisible) return
        if (point != null) {
            if (pointer !in cursors) {
                cursors[pointer] = runCatching { VideoCursor.create(session, root) }
                    .onFailure { Log.d(TAG, "Using the system video pointer", it) }.getOrNull()

            }
        }
        cursors[pointer]?.pointAt(point)
    }

    fun nativePinch(side: PalmSide): NativePinch? = presses.values.firstOrNull { it.side == side }?.contact

    fun cancelNativePinches() {
        presses.clear()
        nativePair = false
        fallbackPointer = null
        nativeFallbackPointer = null
        body = null
        bodyZoom = null
        playPress = null
        screen.setGrabbing(false)
    }

    fun grabRegion(side: PalmSide, eye: Vector3, point: Vector3): GrabRegion? {
        val pointer = if (side == PalmSide.LEFT) InputEvent.Pointer.LEFT else InputEvent.Pointer.RIGHT
        if (nativeAimActive) return overlay.aimedHandle(pointer)
        return trackedRegion(side, eye, point)
    }

    private fun trackedRegion(side: PalmSide, eye: Vector3, point: Vector3): GrabRegion? {
        val pointer = if (side == PalmSide.LEFT) InputEvent.Pointer.LEFT else InputEvent.Pointer.RIGHT
        val screenPose = screen.pose()
        val local = screenPose.inverse
        val ray = (point - eye).toNormalized()
        val localOrigin = local.transformPoint(eye)
        val localRay = local.transformVector(ray)
        if (overlay.gripsVisible && overlay.controlsInteractive) overlay.aimedHandle(pointer)?.let { return it }
        if ((overlay.centerVisible && overlay.controlsInteractive && (overlay.aimsAtPlayback(pointer) || overlay.hitsCenter(localOrigin, localRay))) ||
            overlay.hitsToolbar(eye, ray)) return null
        if (overlay.gripsVisible && overlay.controlsInteractive) {
            val grip = overlay.handles.hit(localOrigin, localRay, overlay.aimedHandle(pointer))
            if (grip != null && overlay.isHandleMounted(grip)) return grip
        }
        return geometry.hit(localOrigin, localRay, margin = 0.012f)?.let { GrabRegion.VIDEO }
    }

    fun clearHover() {
        clearFallbackAim()
        for (pointer in hovering.keys) {
            overlay.highlightPlayback(pointer, false)
            overlay.focusHandle(pointer, null)
        }
        hovering.clear()
    }

    private companion object {
        const val TAG = "AuraScreen"
        const val BODY_MOVE_GAIN = 2.15f
    }
}

private fun InputEvent.Pointer.handSide(): PalmSide? = when (this) {
    InputEvent.Pointer.LEFT -> PalmSide.LEFT
    InputEvent.Pointer.RIGHT -> PalmSide.RIGHT
    else -> null
}
