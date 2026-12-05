package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.spatial.pointAtReach
import com.tomdroid.auramediaplayer.spatial.smoothingFraction
import android.annotation.SuppressLint
import androidx.xr.runtime.math.Quaternion
import android.os.SystemClock
import android.util.Log
import android.view.View

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.arcore.Anchor
import androidx.xr.arcore.AnchorCreateSuccess
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.AnchorSpace
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.playback.StereoLayout
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal class SpatialScreen(
    private val session: Session,
    startPose: Pose,
    private val fitWidth: Float,
    initialAspectRatio: Float,
    description: String,
    pinchOnly: Boolean = false,
) : GestureScreen {
    private val scene = session.scene
    private var width by mutableFloatStateOf(fittedWidth(initialAspectRatio))
    private var height = width / initialAspectRatio
    override var scale by mutableFloatStateOf(1f)
        private set
    private var anchorSpace: AnchorSpace? = null
    private var closed = false
    private var movableAttached = false
    private var adjustingWithHands = true
    private var dragging = false
    private var recenterPending = true
    private var useNextTrackedView = false
    private val launchPlacement = LaunchPlacement()
    val readyForGestures get() = !recenterPending && !closed
    private var controlsActiveAt = if (pinchOnly) -10000L else SystemClock.uptimeMillis()
    private var overControls = false
    private val jointActivity = mapOf(PalmSide.LEFT to PointerActivity(), PalmSide.RIGHT to PointerActivity())
    private val pointerActivity = mutableMapOf<InputEvent.Pointer, PointerActivity>()
    private var toolbarTouchAt: Long? = null
    val touchingPlaybackControl get() = toolbarTouchAt?.let { SystemClock.uptimeMillis() - it < 1500L } == true

    fun onControlTouch(active: Boolean) {
        toolbarTouchAt = if (active && controlsInteractive) SystemClock.uptimeMillis() else null
        toolbarTouchAt?.let { controlsActiveAt = it }
    }
    var controlsVisible by mutableStateOf(!pinchOnly)
        private set
    var controlsInteractive by mutableStateOf(!pinchOnly)
        private set
    var controlsAnimating by mutableStateOf(false)
        private set
    internal var controlsAlpha = if (pinchOnly) 0f else 1f
        private set
    private val hovering = mutableMapOf<InputEvent.Pointer, Entity>()
    var onOverlayDismiss: (() -> Unit)? = null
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
    var awaitingCenter by mutableStateOf(false)
        private set
    var onCenterConfirmed: (() -> Unit)? = null
    private val centerArmed = mutableSetOf<PalmSide>()
    private var centerReticle: SurfaceEntity? = null
    private var centerSuppressUntil = 0L

    fun beginCenter() {
        if (awaitingCenter) return
        resetGestures()
        awaitingCenter = true
        centerArmed.clear()
        hideControls()
        centerReticle = runCatching {
            paintedOverlay(session, scene.activitySpace, FloatSize2d(.45f, .13f), IntSize2d(512, 148)) { canvas ->
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.WHITE
                    strokeWidth = 4f
                    style = android.graphics.Paint.Style.STROKE
                }
                canvas.drawCircle(256f, 74f, 15f, paint)
                canvas.drawLine(232f, 74f, 243f, 74f, paint)
                canvas.drawLine(269f, 74f, 280f, 74f, paint)
                paint.style = android.graphics.Paint.Style.FILL
                paint.textAlign = android.graphics.Paint.Align.CENTER
                paint.textSize = 24f
                canvas.drawText("Look ahead, then pinch to center", 256f, 131f, paint)
            }.also { node ->
                lastHead?.let { node.setPose(reticlePose(it), Space.ACTIVITY) }
                node.setEnabled(lastHead != null)
            }
        }.getOrNull()
    }

    private fun reticlePose(head: Pose) = centeredCinemaPose(head) compose Pose(Vector3(0f, 0f, .34f))

    fun cancelCenter() {
        awaitingCenter = false
        centerArmed.clear()
        centerReticle?.detachFromScene()
        centerReticle = null
    }
    private val nativeDownAt = mutableMapOf<PalmSide, Long>()
    private val jointReleaseAt = mutableMapOf<PalmSide, Long>()
    private var nativeFallbackPointer: InputEvent.Pointer? = null
    private var fallbackPointer: InputEvent.Pointer? = null
    private var nativePair = false
    private var overlayRequested: Boolean? = if (pinchOnly) false else null
    private var fadeStarted = 0L
    private var fadeFrom = controlsAlpha
    private var closeOverlayContent = false
    private var grabbing by mutableStateOf(false)
    private var placementAtGrab: CinemaPlacement? = null
    var onPlacementCommitted: ((CinemaPlacement) -> Unit)? = null

    fun placement(profile: TheaterProfile? = null) =
        CinemaPlacement(CinemaShape(scale, curve, verticalCurve), seat, profile)
    private var heldHandles = emptySet<GrabRegion>()
    private val paintedStates = mutableMapOf<GrabRegion, GripStyle>()
    private var lastHead: Pose? = null
    private var viewDistance = CINEMA_VIEW_DISTANCE
    var seat by mutableStateOf(CinemaSeat())
        private set
    val listenerDistance get() = seat.distance

    fun createAudioEmitter(name: String, pose: Pose): Entity = Entity.create(session, name, parent = root, pose = pose)

    fun selectSeat(value: CinemaSeat, reframe: Boolean = false) {
        if (pinning || (seat == value && !reframe)) return
        seat = value
        setFollow(false)
        recenter(useCurrentView = true)
    }

    private fun atSeat(center: Pose): Pose = center compose Pose(
        Vector3(-seat.lateral, 0f, CINEMA_VIEW_DISTANCE - seat.distance),
    )
    private var geometry = CinemaSurface(width, height, 0)
    private var handles = HandleLayout(geometry, viewDistance)
    private val aimedHandles = mutableMapOf<InputEvent.Pointer, GrabRegion>()
    private val screenFollow = HeadFollow()
    private val adjustment = ScreenAdjustment()
    private data class PlaybackPress(val pointer: InputEvent.Pointer, val hand: PalmSide, var trackedClosed: Boolean = false)
    private var playPress: PlaybackPress? = null
    private val playPointer get() = playPress?.pointer
    val hasNativeInteraction get() = body != null || presses.isNotEmpty() || playPointer != null

    fun resetGestures() {
        adjustment.reset(cancelPresses = false)
        cancelNativePinches()
    }

    fun updateJointAdjustment(left: Joints, right: Joints, toActivity: (Pose) -> Pose, head: Pose, now: Long) {
        if (!hasNativeInteraction && !expandedControls) {
            adjustment.update(left, right, toActivity, head, this, now, trackMovie = false)
        }
    }

    private fun updateNativeAdjustment(event: InputEvent, now: Long) {
        adjustment.update(emptyMap(), emptyMap(), { it }, lastHead ?: Pose(event.origin), this, now)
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
    internal val hasBodyPress get() = body != null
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
        if (awaitingCenter) {
            if (leftGap != null && leftGap >= .034f) centerArmed.add(PalmSide.LEFT)
            if (rightGap != null && rightGap >= .034f) centerArmed.add(PalmSide.RIGHT)
            if ((leftGap != null && leftGap <= .021f && PalmSide.LEFT in centerArmed) ||
                (rightGap != null && rightGap <= .021f && PalmSide.RIGHT in centerArmed)) {
                cancelCenter()
                centerSuppressUntil = now + 600L
                recenter(useCurrentView = true)
                onCenterConfirmed?.invoke()
            }
            return
        }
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
                        if (contact == JointContact.UP) centerTap?.invoke()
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
            if (contact != JointContact.DOWN || hasNativeInteraction ||
                nativeDownAt[side]?.let { now - it < 100L } == true) return
            val aim = openAim ?: tip
            val inverse = pose().inverse
            val origin = inverse.transformPoint(eye)
            val ray = inverse.transformVector(aim - eye)
            if (grabRegion(side, eye, aim) != GrabRegion.VIDEO &&
                !(centerVisible && controlsInteractive && hitsCenter(origin, ray))) return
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
            if (grabRegion(side, eye, aim) != GrabRegion.VIDEO) return
            val current = pose()
            val hit = localContact(eye, aim, GrabRegion.VIDEO) ?: return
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
        bodyZoom = BodyZoom(second, tracked, axis, SpreadZoom(span, scale, now), now)
        drag.moved = true
        recenterPending = false
        setGrabbing(true, GrabRegion.VIDEO, GrabRegion.VIDEO)
    }

    private fun resizeBodyZoom(zoom: BodyZoom, first: Vector3, second: Vector3, now: Long) {
        val next = zoom.resize.sample(planarSpan(second - first, zoom.depthAxis), now)
        if (abs(next - scale) > scale * .0015f) resize(next)
    }

    private fun releaseBody(drag: BodyDrag, now: Long, released: Boolean = true) {
        val primary = body ?: return
        val zoom = bodyZoom
        if (zoom == null) {
            finishBody(drag, released)
            return
        }
        val remaining = if (drag === primary) zoom.second else primary
        val plane = pose()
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
        setGrabbing(true, GrabRegion.VIDEO)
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
        if (pinned || pinning) return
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
            recenterPending = false
            setGrabbing(true, GrabRegion.VIDEO)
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
        placeAt(drag.submitted)
    }

    private fun finishBody(drag: BodyDrag, released: Boolean) {
        if (body !== drag) return
        body = null
        bodyZoom = null
        if (drag.fromJoints) {
            fallbackPointer = null
            nativeFallbackPointer = null
        }
        setGrabbing(false)
        if (released && !drag.moved) toggleOverlay()
    }

    private var leftAim: Vector3? = null
    private var rightAim: Vector3? = null
    private var leftGap: Float? = null
    private var rightGap: Float? = null
    private var decoderInputAttached = false
    private var pointerOverride: SpatialPointerComponent? = null
    private val cursors = mutableMapOf<InputEvent.Pointer, VideoCursor?>()
    private val nativePointerAt = mutableMapOf<InputEvent.Pointer, Long>()
    private var videoVisible = true
    private val moveListener = object : EntityMoveListener {
        override fun onMoveStart(
            entity: Entity, initialInputRay: Ray, initialPose: Pose, initialScale: Float, initialParent: Entity,
        ) {
            dragging = true
        }

        override fun onMoveEnd(
            entity: Entity, finalInputRay: Ray, finalPose: Pose, finalScale: Float, updatedParent: Entity?,
        ) {
            dragging = false
            screenFollow.rebase()
            if (curved && refreshViewDistance()) updateShape()
        }
    }
    private val movable = MovableComponent.createSystemMovable(session, scaleInZ = false)
    private val root = Entity.create(session, "Cinema screen", pose = startPose, parent = scene.activitySpace)
    private val entity = SurfaceEntity.create(session, parent = root)
    private val movieHitTargets = MovieHitTargets(session, root) { event, target ->
        if (event.action == InputEvent.Action.DOWN || event.action == InputEvent.Action.UP ||
            event.action == InputEvent.Action.CANCEL) {
            Log.d(TAG, "Native movie hit: ${event.action} ${event.source} ${event.pointerType}")
        }
        onVideoInput(event, target, fromMovieTarget = true)
    }
    internal fun movieInputNodes() = movieHitTargets.nodes()
    private var movieTargetsDirty = false
    private var flatMeshSize: FloatSize2d? = null
    private var captions: CaptionLayer? = null
    private var captionCues = emptyList<androidx.media3.common.text.Cue>()
    private val grips = mutableMapOf<GrabRegion, SurfaceEntity>()
    private var gripsVisible = false
    private val handlesAvailable get() = !expandedControls && videoVisible
    private var controls: PanelEntity? = null
    internal var centerButton: SurfaceEntity? = null
        private set
    private var buttonDiameter = 0f
    private var centerVisible = false
    var expandedControls = false
        private set
    private var panelPixels: IntSize2d? = null
    private var recoveredControlsPose: Pose? = null
    val controlsRecalled get() = recoveredControlsPose != null
    private var controlSize: FloatSize2d? = null
    val surface = entity.getSurface()
    private var generatedVideo: SurfaceEntity? = null
    private var generatedVisible = false

    @OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
    fun createGeneratedVideo(pixels: IntSize2d): SurfaceEntity {
        val node = SurfaceEntity.create(session, shape = entity.shape, parent = root,
            stereoMode = SurfaceEntity.StereoMode.SIDE_BY_SIDE)
        try {
            node.setEnabled(false)
            node.setScale(entity.getScale())
            node.setSurfacePixelDimensions(pixels)
        } catch (failure: RuntimeException) {
            node.detachFromScene()
            throw failure
        }
        generatedVideo?.setEnabled(false)
        generatedVideo = node
        generatedVisible = false
        entity.setEnabled(videoVisible)
        return node
    }

    fun revealGeneratedVideo(node: SurfaceEntity) {
        if (generatedVideo !== node || closed) return
        generatedVisible = true
        node.setEnabled(videoVisible)
        entity.setEnabled(false)
    }

    fun removeGeneratedVideo(node: SurfaceEntity) {
        if (generatedVideo === node) {
            generatedVideo = null
            generatedVisible = false
            if (!closed) entity.setEnabled(videoVisible)
        }
        node.detachFromScene()
    }
    override var curve by mutableIntStateOf(0)
        private set
    override var verticalCurve by mutableIntStateOf(0)
        private set
    private val curved get() = curve != 0 || verticalCurve != 0
    override var pinned by mutableStateOf(false)
        private set
    override var pinning by mutableStateOf(false)
        private set
    override var curveAvailable by mutableStateOf(true)
        private set
    private var moveAvailable = true
    var following by mutableStateOf(false)
        private set
    override val heightInMeters get() = height * scale
    override val widthInMeters get() = width * scale

    init {
        root.setEnabled(false)
        updateShape()
        for (region in GrabRegion.entries.filter { it.painted && (curveAvailable || !it.bends) }) {
            runCatching {
                val grip = edgeGrip(session, root, region)
                grips[region] = grip
                grip.setAlpha(controlsAlpha)
                grip.addComponent(InteractableComponent.create(session) { onVideoInput(it, grip, region) })
                grip.useCirclePointer()
            }.onFailure { Log.w(TAG, "Could not create $region handle", it) }
        }
        layoutGrips()
        updateGrips()
        entity.contentDescription = description
        pointerOverride = entity.useCirclePointer()
        movable.addMoveListener(moveListener)
        attachVideoInput()
        updateMovable()
    }

    fun show(visible: Boolean) {
        videoVisible = visible
        if (!visible) {
            clearCursor()
            hovering.clear()
            cancelNativePinches()
        }
        captions?.node?.setEnabled(visible && captionCues.isNotEmpty())
        entity.setEnabled(visible && !generatedVisible)
        generatedVideo?.setEnabled(visible && generatedVisible)
        movieHitTargets.setVisible(visible)
        updateGrips()
    }

    fun setCaptions(cues: List<androidx.media3.common.text.Cue>) {
        captionCues = cues
        if (cues.isEmpty()) {
            captions?.node?.setEnabled(false)
            return
        }
        val layer = captions ?: CaptionLayer(session, root).also { layer ->
            captions = layer
            layer.node.addComponent(InteractableComponent.create(session) { onVideoInput(it, layer.node) })
        }
        layoutCaptions()
        layer.drawIfChanged(cues)
        layer.node.setEnabled(videoVisible)
    }

    private fun layoutCaptions() {
        val layer = captions ?: return
        val depth = geometry.controlDepth + 0.007f
        val projection = 1f - depth / viewDistance
        layer.layout(geometry.chordWidth * projection, geometry.chordHeight * projection, depth, captionCues)
    }

    fun setStereo(layout: StereoLayout) {
        val mode = if (layout.sideBySide) SurfaceEntity.StereoMode.SIDE_BY_SIDE else SurfaceEntity.StereoMode.MONO
        if (entity.stereoMode != mode) entity.stereoMode = mode
    }

    private var centerTap: (() -> Unit)? = null
    fun attachCenterButton(onTap: () -> Unit): Boolean = runCatching {
        val node = paintedOverlay(session, root, FloatSize2d(1f, 1f), IntSize2d(128, 128)) {}
        centerButton = node
        centerTap = onTap
        node.setAlpha(controlsAlpha * .78f)
        check(node.addComponent(InteractableComponent.create(session) { onVideoInput(it, node) }))
        node.useCirclePointer()
        layoutCenterButton()
        updateGrips()
        true
    }.onFailure {
        detachCenterButton()
        Log.w(TAG, "Using toolbar playback button", it)
    }.getOrDefault(false)

    fun updateCenterButton(pause: Boolean, description: String) {
        val node = centerButton ?: return
        node.contentDescription = description
        paintPlayback(node, pause)
    }

    fun detachCenterButton() {
        centerButton?.detachFromScene()
        centerButton = null
        centerTap = null
        toolbarTouchAt = null
        centerVisible = false
    }

    private fun centerDepth() = geometry.controlDepth + 0.024f

    private fun layoutCenterButton() {
        val panel = centerButton ?: return
        val z = centerDepth()
        buttonDiameter = minOf(geometry.chordHeight * 0.25f, geometry.chordWidth * 0.34f, 0.18f) * (1f - z / viewDistance)
        panel.setScale(buttonDiameter)
        panel.setPose(Pose(Vector3(0f, 0f, z)))
    }

    fun clearCursor() {
        val now = SystemClock.uptimeMillis()
        cursors.values.forEach { it?.pointAt(null, now) }
    }

    @SuppressLint("RestrictedApi")
    internal fun onVideoInput(
        event: InputEvent, receiver: Entity = entity, handle: GrabRegion? = null, fromJoints: Boolean = false,
        fromMovieTarget: Boolean = false,
    ) {
        // SceneCore can deliver a queued event after either the cinema or its XR session closed.
        if (closed || root.isDisposed || receiver.isDisposed || root.parent == null || receiver.parent == null) return
        val now = if (fromJoints) event.timestamp else SystemClock.uptimeMillis()
        if (awaitingCenter || now < centerSuppressUntil) return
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
                    if (released) centerTap?.invoke()
                }
                if (fallbackPointer == fallback) {
                    fallbackPointer = null
                    nativeFallbackPointer = null
                }
            }
            return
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
                if (!revealOnPinchOnly && sample != null && pointerActivity.getOrPut(event.pointerType) { PointerActivity() }.moved(sample, now)) wakeControls()
            }
        }
        val screenPose = pose()
        val inversePose = screenPose.inverse
        val rayFromHit = reported?.minus(event.origin)?.takeIf { it.length > .0001f }
        val overlaySurface = fromMovieTarget || receiver === centerButton
        val eventRay = if (overlaySurface && rayFromHit != null) rayFromHit else event.direction - event.origin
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
            handle != null && event.action != InputEvent.Action.MOVE -> screenPose.transformPoint(handles.center(handle))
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
        val aimed = if (gripsVisible && controlsInteractive && !expandedControls) {
            val previous = aimedHandles[event.pointerType].takeUnless { event.action == InputEvent.Action.DOWN }
            handle ?: handles.hit(localOrigin, localRay, previous)?.takeIf { it in grips }
        } else null
        val onPlay = centerVisible && controlsInteractive && hitsCenter(localOrigin, localRay)
        if (playPointer == event.pointerType) {
            when (event.action) {
                InputEvent.Action.UP -> {
                    playPress = null
                    centerTap?.invoke()
                }
                InputEvent.Action.CANCEL -> playPress = null
            }
            return
        }
        if (event.action == InputEvent.Action.DOWN) {
            if (playPointer != null) return
            if (!hasNativeInteraction && onPlay && event.source != InputEvent.Source.HEAD &&
                (receiver === centerButton || aimed == null)) {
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
                !hitsToolbar(screenPose, event.origin, eventRay)) {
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
                InputEvent.Action.DOWN -> if (root.isEnabled() && localHit != null && videoVisible) {
                    val side = when (event.pointerType) {
                        InputEvent.Pointer.LEFT -> PalmSide.LEFT
                        InputEvent.Pointer.RIGHT -> PalmSide.RIGHT
                        else -> defaultPinchSide(leftGap, rightGap, leftAim, rightAim, lastHead?.translation, point)
                    }
                    if (!fromJoints && handInput) {
                        if (jointReleaseAt[side]?.let { now - it in 0..85 } == true) return
                        nativeDownAt[side] = now
                    }
                    val gaze = event.source == InputEvent.Source.GAZE_AND_GESTURE
                    val position = if (gaze) point else event.origin
                    val region = aimed ?: GrabRegion.VIDEO
                    if (region == GrabRegion.VIDEO && hitsToolbar(screenPose, event.origin, eventRay)) return
                    if (region == GrabRegion.VIDEO && presses.isEmpty()) {
                        // Capture once on DOWN. The SDK ray remains valid outside the mesh on MOVE.
                        adjustment.reset(cancelPresses = false)
                        body = BodyDrag(event.pointerType, side, screenPose, localHit,
                            event.source, Ray(event.origin, eventRay), now, fromJoints).also {
                            bindBodyWrist(it, leftGap, rightGap)
                        }
                        return
                    }
                    if (region == GrabRegion.VIDEO) return
                    presses.entries.removeAll { it.value.side == side }
                    if (presses.isEmpty()) adjustment.reset(cancelPresses = false)
                    val startRay = dragOnPlane(localOrigin, localRay, localHit)
                    val contact = NativePinch(region, gaze, position, displacement = startRay, localContact = localHit)
                    presses[event.pointerType] = Press(side, screenPose, localHit, contact)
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
        val focused = if (event.pointerType in presses) heldHandle else aimed.takeUnless { event.action == InputEvent.Action.UP }
        focusHandle(event.pointerType, focused)
        if (handle == null) pointCursor(event.pointerType, localHit.takeUnless { event.action == InputEvent.Action.UP }, now) else {
            pointCursor(event.pointerType, null, now)
        }
    }

    fun updateHandCursor(eye: Vector3, left: Vector3?, right: Vector3?, leftPinchGap: Float?, rightPinchGap: Float?) {
        val now = SystemClock.uptimeMillis()
        leftAim = left
        rightAim = right
        leftGap = leftPinchGap
        rightGap = rightPinchGap
        val leftMoved = jointActivity.getValue(PalmSide.LEFT).moved(left, now)
        val rightMoved = jointActivity.getValue(PalmSide.RIGHT).moved(right, now)
        if (leftMoved || rightMoved) wakeControls()
        val screenPose = pose()
        val inverse = screenPose.inverse
        val origin = inverse.transformPoint(eye)
        fun update(pointer: InputEvent.Pointer, hand: Vector3?, gap: Float?) {
            // A stationary native pointer may send no MOVE events. Keep its aim until exit.
            if (pointer in hovering || pointer in presses) return
            if (nativePointerAt[pointer]?.let { now - it < 140L } == true) return
            val hit = hand?.let {
                val ray = (it - eye).toNormalized()
                val direction = inverse.transformVector(ray)
                val grip = if (gripsVisible && controlsInteractive) handles.hit(origin, direction, aimedHandles[pointer]) else null
                // Closing the fingers shifts the index ray. A new corner must be aimed at before contact.
                if (grip?.corner != true || grip == aimedHandles[pointer] || gap == null || gap > 0.024f) {
                    focusHandle(pointer, grip)
                } else {
                    focusHandle(pointer, null)
                }
                if (grip != null || hitsControlPanel(screenPose, eye, ray)) null else geometry.hit(origin, direction)
            }
            if (hand == null) focusHandle(pointer, null)
            pointCursor(pointer, hit, now)
        }
        update(InputEvent.Pointer.LEFT, left, leftPinchGap)
        update(InputEvent.Pointer.RIGHT, right, rightPinchGap)
    }

    private fun pointCursor(pointer: InputEvent.Pointer, point: Vector3?, now: Long) {
        if (closed || !videoVisible) return
        if (point != null) {
            if (pointer !in cursors) {
                cursors[pointer] = runCatching { VideoCursor.create(session, root) }
                    .onFailure { Log.d(TAG, "Using the system video pointer", it) }.getOrNull()
                if (cursors[pointer] != null) {
                    runCatching { pointerOverride?.spatialPointerIcon = SpatialPointerIcon.NONE }
                }
            }
        }
        cursors[pointer]?.pointAt(point, now)
    }

    var revealOnPinchOnly = pinchOnly
        set(value) {
            if (field != value) {
                overlayRequested = if (expandedControls && controlsInteractive) true else if (value) false else null
                controlsActiveAt = if (value) -10000L else SystemClock.uptimeMillis()
            }
            field = value
        }

    fun wakeControls() {
        if (!revealOnPinchOnly) {
            controlsActiveAt = SystemClock.uptimeMillis()
            if (overlayRequested == null && !controlsInteractive) {
                updateControlsVisibility(false, controlsActiveAt)
            }
        }
    }

    fun hoverControls(active: Boolean) {
        if (!revealOnPinchOnly && active && !overControls) wakeControls()
        overControls = active
    }

    fun toggleOverlay(now: Long = SystemClock.uptimeMillis()) {
        if (controlsInteractive) hideControls(now) else showControls(now)
    }

    fun recallControls() {
        resetGestures()
        val head = lastHead
        recoveredControlsPose = if (head != null) centeredCinemaPose(head)
            else scene.mainPanelEntity.getPose(Space.ACTIVITY)
        root.setEnabled(true)
        updateControlsPose()
        showControls()
    }

    private fun showControls(now: Long = SystemClock.uptimeMillis()) {
        overlayRequested = true
        closeOverlayContent = false
        updateControlsVisibility(false, now)
    }

    fun hideControls() = hideControls(SystemClock.uptimeMillis())

    private fun hideControls(now: Long) {
        resetGestures()
        toolbarTouchAt = null
        overlayRequested = false
        closeOverlayContent = true
        updateControlsVisibility(false, now)
    }

    fun updateControlsVisibility(keepVisible: Boolean, now: Long = SystemClock.uptimeMillis()) {
        val active = overlayRequested ?: (keepVisible || touchingPlaybackControl || now - controlsActiveAt < 3000L)
        val targetAlpha = if (active) 1f else 0f
        if (controlsInteractive != active) {
            controlsInteractive = active
            fadeFrom = controlsAlpha
            fadeStarted = now
            controlsAnimating = fadeFrom != targetAlpha
            if (!active) {
                aimedHandles.clear()
                grips.keys.forEach(::styleHandle)
            }
        }
        if (controlsAnimating) {
            val progress = ((now - fadeStarted) / CONTROL_FADE_MILLIS).coerceIn(0f, 1f)
            val alpha = fadeFrom + (targetAlpha - fadeFrom) * progress
            if (controlsAlpha != alpha) {
                controlsAlpha = alpha
                controls?.setAlpha(alpha)
                centerButton?.setAlpha(alpha * .78f)
                grips.values.forEach { it.setAlpha(alpha) }
            }
            if (progress == 1f) controlsAnimating = false
        }
        val visible = active || controlsAlpha > 0f
        if (controlsVisible != visible) {
            controlsVisible = visible
            controls?.setEnabled(visible)
            if (!visible) {
                overControls = false
                if (recoveredControlsPose != null) {
                    recoveredControlsPose = null
                    updateControlsPose()
                }
            }
        }
        if (!visible && closeOverlayContent) {
            closeOverlayContent = false
            onOverlayDismiss?.invoke()
        }
        updateGrips()
    }

    fun attachControls(view: View, pixels: IntSize2d): PanelEntity =
        PanelEntity.create(session, view, pixels, "Playback controls", parent = root).also {
            controls = it
            panelPixels = pixels
            it.setEnabled(controlsVisible)
            it.setAlpha(controlsAlpha)
            updateControlsPose()
            it.useCirclePointer()
        }


    fun sizeControls(pixels: IntSize2d, expanded: Boolean) {
        val panel = controls ?: return
        if (panelPixels == pixels && expandedControls == expanded) return
        if (panelPixels != pixels) panel.sizeInPixels = pixels
        panelPixels = pixels
        expandedControls = expanded
        if (expanded) {
            resetGestures()
            clearCursor()
            hovering.clear()
        }
        updateControlsPose()
        updateGrips()
    }

    fun detachControls(panel: PanelEntity) {
        if (controls === panel) {
            controls = null
            controlSize = null
            overControls = false
            toolbarTouchAt = null
        }
        panel.detachFromScene()
    }

    private fun Entity.useCirclePointer(): SpatialPointerComponent? = runCatching {
        val pointer = SpatialPointerComponent.create(session)
        if (addComponent(pointer)) pointer.apply { spatialPointerIcon = SpatialPointerIcon.CIRCLE } else null
    }.onFailure { Log.d(TAG, "XR runtime uses the system cursor", it) }.getOrNull()

    private fun attachVideoInput() {
        if (!movieHitTargets.attached && !decoderInputAttached) {
            decoderInputAttached = runCatching {
                entity.addComponent(InteractableComponent.create(session) { onVideoInput(it) })
            }.onFailure { Log.w(TAG, "Could not attach decoder surface input", it) }.getOrDefault(false)
        }
    }

    private fun layoutGrips() {
        handles = HandleLayout(geometry, viewDistance)
        for ((region, grip) in grips) {
            grip.setPose(Pose(handles.center(region)))
            styleHandle(region)
        }
    }

    private fun focusHandle(pointer: InputEvent.Pointer, region: GrabRegion?) {
        val old = aimedHandles[pointer]
        if (old == region) return
        if (region == null) aimedHandles.remove(pointer) else aimedHandles[pointer] = region
        old?.let(::styleHandle)
        region?.let(::styleHandle)
    }

    private fun styleHandle(region: GrabRegion) {
        val grip = grips[region] ?: return
        val active = region in aimedHandles.values
        val style = when {
            region in heldHandles -> GripStyle.HELD
            active -> GripStyle.HOVER
            else -> GripStyle.IDLE
        }
        if (paintedStates.put(region, style) != style) paintGrip(grip, region, style)
        grip.setScale(handles.scale)

    }

    private fun updateGrips() {
        val buttonVisible = centerButton != null && !expandedControls && videoVisible && (controlsVisible && !grabbing || playPointer != null)
        if (buttonVisible != centerVisible) {
            centerVisible = buttonVisible
            centerButton?.setEnabled(buttonVisible)
        }
        // Aura displays the last painted SurfaceEntity buffer even at zero alpha.
        val visible = handlesAvailable && controlsVisible
        if (visible != gripsVisible) {
            if (!visible) {
                aimedHandles.clear()
                grips.keys.forEach(::styleHandle)
            }
            grips.forEach { (region, grip) -> grip.setEnabled(visible && (!region.bends || curveAvailable)) }
            gripsVisible = visible
        }
    }

    private fun updateControlsPose() {
        val panel = controls ?: return
        val native = panel.size
        if (native.width <= 0f || native.height <= 0f) return
        val recoveredPose = recoveredControlsPose
        val widthLimit = if (recoveredPose != null) .95f else geometry.width * .84f
        val heightLimit = if (expandedControls || recoveredPose != null) .65f else geometry.chordHeight * .34f
        val factor = minOf(widthLimit / native.width, heightLimit / native.height, .95f / native.width)
        val size = FloatSize2d(native.width * factor, native.height * factor)
        controlSize = size
        val parent = if (recoveredPose != null) scene.activitySpace else root
        if (panel.parent !== parent) panel.parent = parent
        panel.setScale(factor)
        panel.setPose(recoveredPose ?: controlPose(Pose.Identity, size))
    }

    private fun controlPose(screen: Pose, size: FloatSize2d): Pose {
        val pose = positionToolbar(Pose.Identity, geometry, size.height)
        return screen compose if (expandedControls) Pose(Vector3(0f, 0f, pose.translation.z)) else pose
    }

    fun setAspectRatio(aspectRatio: Float) {
        if (!aspectRatio.isFinite() || aspectRatio <= 0f) return
        val newWidth = fittedWidth(aspectRatio)
        val newHeight = newWidth / aspectRatio
        if (newHeight == height && newWidth == width) return
        width = newWidth
        height = newHeight
        updateShape()
    }

    fun setHandAdjustment(enabled: Boolean) {
        if (adjustingWithHands == enabled) return
        adjustingWithHands = enabled
        cancelNativePinches()
        updateMovable()
        attachVideoInput()
    }

    override fun bend(degrees: Int) {
        val bounded = degrees.coerceIn(-MAX_CURVE_DEGREES, MAX_CURVE_DEGREES)
        if (bounded == curve || !curveAvailable) return
        curve = bounded
        refreshViewDistance()
        updateShape()
    }

    override fun bendVertically(degrees: Int) {
        val bounded = degrees.coerceIn(-MAX_VERTICAL_CURVE, MAX_VERTICAL_CURVE)
        if (bounded == verticalCurve || !curveAvailable) return
        verticalCurve = bounded
        refreshViewDistance()
        updateShape()
    }

    override fun resize(targetScale: Float) {
        val newScale = targetScale.coerceAtLeast(MIN_SCREEN_SCALE)
        if (scale == newScale || !(width * newScale).isFinite() || !(height * newScale).isFinite()) return
        scale = newScale
        refreshViewDistance()
        updateShape()
    }

    override fun pose(): Pose = root.getPose(Space.ACTIVITY)

    override fun localContact(eye: Vector3, hand: Vector3, region: GrabRegion): Vector3? {
        if (region.painted) return handles.center(region)
        val local = pose().inverse
        return geometry.hit(local.transformPoint(eye), local.transformVector(hand - eye))
    }

    override fun oppositeEdge(region: GrabRegion): Vector3 {
        val corner = geometry.handlePoint(region)
        return Vector3(-corner.x, -corner.y, corner.z)
    }

    override fun placeAt(pose: Pose) {
        if (pinned || pinning) return
        root.setPose(pose, Space.ACTIVITY)
        if (following && !grabbing) screenFollow.rebase()
    }

    override fun setGrabbing(active: Boolean, first: GrabRegion?, second: GrabRegion?) {
        val next = if (active) setOfNotNull(first, second) else emptySet()
        if (next != heldHandles) {
            val changed = heldHandles + next
            heldHandles = next
            changed.forEach(::styleHandle)
        }
        if (active != grabbing) {
            wakeControls()
            grabbing = active
            updateGrips()
            screenFollow.rebase()
            if (active) {
                placementAtGrab = placement()
            } else {
                val final = placement()
                if (placementAtGrab != final) onPlacementCommitted?.invoke(final)
                placementAtGrab = null
            }
        }
        if (!active && movieTargetsDirty && !hasNativeInteraction && !closed) layoutMovieTargets()
    }

    override fun nativePinch(side: PalmSide): NativePinch? = presses.values.firstOrNull { it.side == side }?.contact

    override fun cancelNativePinches() {
        presses.clear()
        nativePair = false
        fallbackPointer = null
        nativeFallbackPointer = null
        body = null
        bodyZoom = null
        playPress = null
        setGrabbing(false)
    }

    override fun grabRegion(side: PalmSide, eye: Vector3, point: Vector3): GrabRegion? {
        val pointer = if (side == PalmSide.LEFT) InputEvent.Pointer.LEFT else InputEvent.Pointer.RIGHT
        val screenPose = pose()
        val local = screenPose.inverse
        val ray = (point - eye).toNormalized()
        val localOrigin = local.transformPoint(eye)
        val localRay = local.transformVector(ray)
        if ((centerVisible && controlsInteractive && hitsCenter(localOrigin, localRay)) ||
            hitsToolbar(screenPose, eye, ray)) return null
        if (gripsVisible && controlsInteractive) {
            val grip = handles.hit(localOrigin, localRay, aimedHandles[pointer])
            if (grip != null && grip in grips) return grip
        }
        return geometry.hit(localOrigin, localRay, margin = 0.012f)?.let { GrabRegion.VIDEO }
    }

    private fun hitsCenter(origin: Vector3, direction: Vector3): Boolean {
        if (direction.z >= -.0001f || origin.z <= centerDepth()) return false
        val point = origin + direction * ((centerDepth() - origin.z) / direction.z)
        val radius = buttonDiameter * PLAYBACK_RADIUS_FRACTION
        return point.x * point.x + point.y * point.y <= radius * radius
    }

    private fun hitsControlPanel(screenPose: Pose, eye: Vector3, ray: Vector3): Boolean {
        val local = screenPose.inverse
        return centerVisible && controlsInteractive && hitsCenter(local.transformPoint(eye), local.transformVector(ray)) ||
            hitsToolbar(screenPose, eye, ray)
    }

    private fun hitsToolbar(screenPose: Pose, eye: Vector3, ray: Vector3): Boolean {
        if (!controlsInteractive) return false
        val size = controlSize ?: return false
        val toolbar = recoveredControlsPose ?: controlPose(screenPose, size)
        val toolbarInverse = toolbar.inverse
        val barOrigin = toolbarInverse.transformPoint(eye)
        val barRay = toolbarInverse.transformVector(ray)
        if (barOrigin.z <= 0f || barRay.z >= -0.0001f) return false
        val barHit = barOrigin + barRay * (-barOrigin.z / barRay.z)
        return abs(barHit.x) <= size.width * 0.5f && abs(barHit.y) <= size.height * 0.5f
    }

    fun setFollow(enabled: Boolean) {
        if (enabled == following || pinning) return
        if (enabled) unpin()
        following = enabled
        screenFollow.rebase()
    }

    fun updateView(head: Pose?, launchTarget: Pose?, nowMillis: Long) {
        if (closed) return
        if (head != null) {
            lastHead = head
            centerReticle?.let {
                it.setPose(reticlePose(head), Space.ACTIVITY)
                it.setEnabled(true)
            }
        }
        if (head == null) {
            launchPlacement.reset()
            screenFollow.resetClock()
        } else if (recenterPending && !pinned && !pinning) {
            if (grabbing || dragging || hasNativeInteraction) return
            if (launchTarget == null || (!useNextTrackedView && !launchPlacement.settled(launchTarget, nowMillis))) return
            root.setPose(atSeat(launchTarget), Space.ACTIVITY)
            root.setEnabled(true)
            Log.d(TAG, "Centered level screen in the tracked view")
            recenterPending = false
            if (viewDistance != listenerDistance) {
                viewDistance = listenerDistance
                updateShape()
            }
        } else if (following && !grabbing && !dragging && !hasNativeInteraction) {
            screenFollow.observe(head)
        }
    }

    fun renderFollow(frameMillis: Long) {
        if (closed || !readyForGestures || !following || grabbing || dragging || hasNativeInteraction) return
        screenFollow.step(frameMillis, ::pose)?.let { root.setPose(it, Space.ACTIVITY) }
    }

    fun prepareForVideo() {
        root.setEnabled(false)
        recenter()
    }

    fun recenter(useCurrentView: Boolean = false) {
        if (pinning && useCurrentView) return
        useNextTrackedView = useCurrentView
        unpin()
        recenterPending = true
        launchPlacement.reset()
        cancelNativePinches()
        wakeControls()
        screenFollow.rebase()
    }

    fun useLaunchPanelIfUntracked() {
        if (!recenterPending || closed) return
        // Keep native controls reachable while the tracker starts. The settled tracked pose
        // still owns the final placement, even if it arrives after this fallback.
        val launch = lastHead?.let(::centeredCinemaPose) ?: scene.mainPanelEntity.getPose(Space.ACTIVITY).let { panel ->
            Pose(panel.translation, centeredCinemaPose(panel).rotation)
        }
        root.setPose(atSeat(launch), Space.ACTIVITY)
        root.setEnabled(true)
        Log.d(TAG, "Showing temporary launch panel while waiting for tracking")
    }

    @SuppressLint("MissingPermission")
    suspend fun pin(): Boolean {
        if (pinned || pinning || following) return pinned
        pinning = true
        updateMovable()
        var newAnchor: Anchor? = null
        val originalPose = root.getPose(Space.ACTIVITY)
        try {
            val pose = root.transformPoseTo(Pose.Identity, scene.perceptionSpace)
            val result = Anchor.create(session, pose) as? AnchorCreateSuccess ?: return false
            newAnchor = result.anchor
            val target = AnchorSpace.create(session, newAnchor)
            val tracked = withTimeoutOrNull(2500L) {
                while (target.state == AnchorSpace.State.UNANCHORED) delay(32L)
                target.state == AnchorSpace.State.ANCHORED
            } == true
            if (!tracked) return false
            val relativePose = root.transformPoseTo(Pose.Identity, target)
            root.parent = target
            root.setPose(relativePose)
            root.setScale(1f, Space.ACTIVITY)
            anchorSpace = target
            pinned = true
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not pin the screen", error)
            return false
        } finally {
            if (!pinned) {
                if (!closed && root.parent is AnchorSpace) {
                    root.parent = scene.activitySpace
                    root.setPose(originalPose)
                    root.setScale(1f, Space.ACTIVITY)
                }
                newAnchor?.detach()
            }
            pinning = false
            if (!closed) updateMovable()
        }
    }

    fun unpin() {
        val currentAnchor = anchorSpace ?: return
        val pose = root.getPose(Space.ACTIVITY)
        root.parent = scene.activitySpace
        root.setPose(pose)
        root.setScale(1f, Space.ACTIVITY)
        currentAnchor.anchor?.detach()
        anchorSpace = null
        pinned = false
        updateMovable()
    }

    fun dispose() {
        if (closed) return
        closed = true
        cancelCenter()
        movable.removeMoveListener(moveListener)
        captions?.node?.detachFromScene()
        grips.values.forEach { it.detachFromScene() }
        movieHitTargets.close()
        generatedVideo?.let { runCatching { it.setEnabled(false) } }
        entity.detachFromScene()
        root.detachFromScene()
        anchorSpace?.anchor?.detach()
        anchorSpace = null
    }

    private fun fittedWidth(aspectRatio: Float) = fitWidth * minOf(1f, aspectRatio / (16f / 9f))

    private fun flatShape() = SurfaceEntity.Shape.Quad(FloatSize2d(width * scale, height * scale))

    private fun refreshViewDistance(): Boolean {
        val head = lastHead ?: return false
        val local = pose().inverse.transformPoint(head.translation)
        if (local.z < 0.65f || abs(local.x) > local.z * 0.4f || abs(local.y) > local.z * 0.4f) return false
        if (abs(local.z - viewDistance) < 0.10f) return false
        viewDistance = local.z
        return true
    }

    private fun updateShape() {
        geometry = CinemaSurface(width * scale, height * scale, curve, viewDistance, verticalCurve)
        // Keep the XR canvas at unit scale. On the puck, switching a sized quad to a
        // custom mesh multiplies the metric mesh vertices by the previous quad extents.
        if (!curveAvailable) {
            entity.shape = flatShape()
        } else {
            try {
                if (!curved) {
                    // A flat corner drag only changes a transform. Keep the decoder surface and mesh.
                    val baseSize = FloatSize2d(width, height)
                    if (baseSize != flatMeshSize) {
                        entity.shape = meshShape(CinemaSurface(width, height, 0))
                        flatMeshSize = baseSize
                    }
                    entity.setScale(scale)
                } else {
                    if (flatMeshSize != null) entity.setScale(1f)
                    flatMeshSize = null
                    entity.shape = meshShape(geometry)
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Could not apply the curved surface", error)
                curve = 0
                verticalCurve = 0
                curveAvailable = false
                entity.setScale(1f)
                geometry = CinemaSurface(width * scale, height * scale, 0)
                entity.shape = flatShape()
            }
        }
        generatedVideo?.let { node ->
            if (node.shape != entity.shape) node.shape = entity.shape
            node.setScale(entity.getScale())
        }
        movieTargetsDirty = true
        if (!grabbing && !hasNativeInteraction) layoutMovieTargets()
        updateMovableBounds()
        layoutCaptions()
        layoutGrips()
        layoutCenterButton()
        updateControlsPose()
    }

    private fun layoutMovieTargets() {
        movieHitTargets.layout(geometry, curve, verticalCurve, videoVisible)
        movieTargetsDirty = false
    }

    @SuppressLint("RestrictedApi")
    private fun meshShape(surface: CinemaSurface): SurfaceEntity.Shape {
        val mesh = surface.mesh()
        return SurfaceEntity.Shape.CustomMesh(
            SurfaceEntity.Shape.TriangleMesh(
                FloatBuffer.wrap(mesh.positions),
                FloatBuffer.wrap(mesh.uv),
                IntBuffer.wrap(mesh.indices),
            ),
        )
    }

    private fun updateMovableBounds() {
        movable.size = FloatSize3d(
            geometry.chordWidth, geometry.chordHeight, geometry.depthSpan.coerceAtLeast(0.01f),
        )
    }

    private fun updateMovable() {
        if (pinned || pinning || movieHitTargets.attached || decoderInputAttached || adjustingWithHands) {
            if (movableAttached) root.removeComponent(movable)
            movableAttached = false
            if (dragging) {
                dragging = false
                screenFollow.rebase()
            }
        } else if (!movableAttached && moveAvailable) {
            movableAttached = root.addComponent(movable)
            moveAvailable = movableAttached
        }
    }

    private companion object {
        const val TAG = "AuraScreen"
        const val CONTROL_FADE_MILLIS = 300f
        const val BODY_MOVE_GAIN = 2.15f
    }
}

private fun InputEvent.Pointer.handSide(): PalmSide? = when (this) {
    InputEvent.Pointer.LEFT -> PalmSide.LEFT
    InputEvent.Pointer.RIGHT -> PalmSide.RIGHT
    else -> null
}

private fun Entity.detachFromScene() {
    try {
        removeAllComponents()
        parent = null
    } catch (closedSession: IllegalStateException) {
        // The Activity can destroy its XR session before Compose disposes the content.
        Log.d("AuraScreen", "XR entity already released during teardown", closedSession)
    }
}
