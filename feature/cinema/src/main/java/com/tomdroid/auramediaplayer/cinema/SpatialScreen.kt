package com.tomdroid.auramediaplayer.cinema

import android.os.SystemClock
import android.util.Log
import android.view.View

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.playback.StereoLayout
import kotlin.math.abs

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
    private var closed = false
    private var movableAttached = false
    private var adjustingWithHands = true
    private var dragging = false
    private var recenterPending = true
    private var useNextTrackedView = false
    private val launchPlacement = LaunchPlacement()
    val readyForGestures get() = !recenterPending && !closed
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
    private var grabbing by mutableStateOf(false)
    private var placementAtGrab: CinemaPlacement? = null
    var onPlacementCommitted: ((CinemaPlacement) -> Unit)? = null

    fun placement(profile: TheaterProfile? = null) =
        CinemaPlacement(CinemaShape(scale, curve, verticalCurve), seat, profile)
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
    private val screenFollow = HeadFollow()
    val hasNativeInteraction get() = gestures.hasNativeInteraction
    internal val hasBodyPress get() = gestures.hasBodyPress

    fun resetGestures() = gestures.resetGestures()
    fun updateJointAdjustment(left: Joints, right: Joints, toActivity: (Pose) -> Pose, head: Pose, now: Long) =
        gestures.updateJointAdjustment(left, right, toActivity, head, now)

    fun updatePalms(left: Pose?, right: Pose?) = gestures.updatePalms(left, right)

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
        gestures.updateTrackedGestures(eye, left, right, leftGap, rightGap, now)
    }

    fun updateTrackedSpread(eye: Vector3, left: Pose?, right: Pose?, leftGap: Float?, rightGap: Float?, now: Long) =
        gestures.updateTrackedSpread(eye, left, right, leftGap, rightGap, now)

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
    private val roomAnchor = CinemaRoomAnchor(session, root, ::updateMovable)
    private val picture: CinemaVideoSurface = CinemaVideoSurface(session, root, description) { event, target ->
        onVideoInput(event, target)
    }
    private val movieHitTargets = MovieHitTargets(session, root) { event, target ->
        if (event.action == InputEvent.Action.DOWN || event.action == InputEvent.Action.UP ||
            event.action == InputEvent.Action.CANCEL) {
            Log.d(TAG, "Native movie hit: ${event.action} ${event.source} ${event.pointerType}")
        }
        onVideoInput(event, target, fromMovieTarget = true)
    }
    internal fun movieInputNodes() = movieHitTargets.nodes()
    private var movieTargetsDirty = false
    private val overlay: CinemaOverlay = CinemaOverlay(
        session, root, pinchOnly,
        onInput = { event, receiver, region -> onVideoInput(event, receiver, region) },
        resetGestures = ::resetGestures,
        clearInputForExpandedPanel = ::clearOverlayInput,
        isGrabbing = { grabbing },
        playbackCaptured = ::playbackCaptured,
    )
    private val gestures: CinemaGestures = CinemaGestures(
        session = session,
        root = root,
        screen = this,
        overlay = overlay,
        geometrySource = { geometry },
        headPose = { lastHead },
        isMovieVisible = { videoVisible },
        isClosed = { closed },
        acceptsInput = { now -> !closed && !awaitingCenter && now >= centerSuppressUntil },
        decoder = { picture.entity },
        stopPendingCenter = { recenterPending = false },
    )

    private fun playbackCaptured() = gestures.playbackCaptured

    private fun clearOverlayInput() {
        gestures.clearCursor()
        gestures.clearHover()
    }

    val surface get() = picture.surface

    fun createGeneratedVideo(pixels: IntSize2d) = picture.createGeneratedVideo(pixels)
    fun revealGeneratedVideo(node: SurfaceEntity) = picture.revealGeneratedVideo(node)
    fun removeGeneratedVideo(node: SurfaceEntity) = picture.removeGeneratedVideo(node)

    override var curve by mutableIntStateOf(0)
        private set
    override var verticalCurve by mutableIntStateOf(0)
        private set
    private val curved get() = curve != 0 || verticalCurve != 0
    override val pinned get() = roomAnchor.pinned
    override val pinning get() = roomAnchor.pinning
    override val curveAvailable get() = picture.curveAvailable
    private var moveAvailable = true
    var following by mutableStateOf(false)
        private set
    override val heightInMeters get() = height * scale
    override val widthInMeters get() = width * scale

    init {
        root.setEnabled(false)
        updateShape()
        overlay.mountHandles()
        picture.entity.useCinemaCirclePointer(session)
        movable.addMoveListener(moveListener)
        attachVideoInput()
        updateMovable()
    }

    fun show(visible: Boolean) {
        videoVisible = visible
        if (!visible) {
            clearOverlayInput()
            cancelNativePinches()
        }
        picture.show(visible)
        movieHitTargets.setVisible(visible)
        overlay.showVideo(visible)
    }

    fun setCaptions(style: com.tomdroid.auramediaplayer.playback.CaptionStyle, cues: List<androidx.media3.common.text.Cue>) = picture.setCaptions(style, cues, geometry, viewDistance)
    fun setStereo(layout: StereoLayout) = picture.setStereo(layout)

    internal val centerButton get() = overlay.centerButton
    internal fun highlightedHandle(pointer: InputEvent.Pointer) = overlay.aimedHandle(pointer)
    fun attachCenterButton(onTap: () -> Unit) = overlay.attachCenterButton(onTap)
    fun updateCenterButton(pause: Boolean, description: String) = overlay.updateCenterButton(pause, description)
    fun detachCenterButton() = overlay.detachCenterButton()

    fun clearCursor() = gestures.clearCursor()

    internal fun onVideoInput(
        event: InputEvent, receiver: Entity = picture.entity, handle: GrabRegion? = null,
        fromJoints: Boolean = false, fromMovieTarget: Boolean = false,
    ) {
        gestures.onVideoInput(event, receiver, handle, fromJoints, fromMovieTarget)
    }

    fun updateHandCursor(eye: Vector3, left: Vector3?, right: Vector3?, leftPinchGap: Float?, rightPinchGap: Float?) =
        gestures.updateHandCursor(eye, left, right, leftPinchGap, rightPinchGap)

    val controlsVisible get() = overlay.controlsVisible
    val controlsInteractive get() = overlay.controlsInteractive
    val controlsAnimating get() = overlay.controlsAnimating
    internal val controlsAlpha get() = overlay.controlsAlpha
    val controlsRecalled get() = overlay.controlsRecalled
    val expandedControls get() = overlay.expandedControls
    val touchingPlaybackControl get() = overlay.touchingPlaybackControl
    var onOverlayDismiss: (() -> Unit)?
        get() = overlay.onOverlayDismiss
        set(value) { overlay.onOverlayDismiss = value }
    var revealOnPinchOnly: Boolean
        get() = overlay.revealOnPinchOnly
        set(value) { overlay.revealOnPinchOnly = value }

    fun onControlTouch(active: Boolean) = overlay.onControlTouch(active)
    fun wakeControls() = overlay.wakeControls()
    fun hoverControls(active: Boolean) {
        overlay.hoverControls(active)
        if (active) gestures.clearHover()
    }
    fun toggleOverlay(now: Long = SystemClock.uptimeMillis()) = overlay.toggleOverlay(now)
    fun recallControls() = overlay.recallControls(lastHead)
    fun hideControls() = overlay.hideControls()
    fun updateControlsVisibility(keepVisible: Boolean, now: Long = SystemClock.uptimeMillis()) =
        overlay.updateControlsVisibility(keepVisible, now)
    fun attachControls(view: View, pixels: IntSize2d) = overlay.attachControls(view, pixels)
    fun sizeControls(pixels: IntSize2d, expanded: Boolean) = overlay.sizeControls(pixels, expanded)
    fun detachControls(panel: PanelEntity) = overlay.detachControls(panel)

    private fun attachVideoInput() {
        if (!movieHitTargets.attached) picture.attachDecoderInputFallback()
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

    internal val roomSession get() = session
    fun placeRoom(origin: Pose) {
        recenterPending = false
        cancelNativePinches()
        placeAt(origin)
        root.setEnabled(true)
    }
    fun roomCenter(): Pose = lastHead?.let(::centeredCinemaPose) ?: scene.mainPanelEntity.getPose(Space.ACTIVITY)
    override fun pose(): Pose = root.getPose(Space.ACTIVITY)

    override fun localContact(eye: Vector3, hand: Vector3, region: GrabRegion): Vector3? {
        if (region.painted) return overlay.handles.center(region)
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
        overlay.holdHandles(first.takeIf { active }, second.takeIf { active })
        if (active != grabbing) {
            wakeControls()
            grabbing = active
            overlay.updateGrips()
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

    override fun nativePinch(side: PalmSide): NativePinch? = gestures.nativePinch(side)
    override fun cancelNativePinches() = gestures.cancelNativePinches()
    override fun grabRegion(side: PalmSide, eye: Vector3, point: Vector3): GrabRegion? =
        gestures.grabRegion(side, eye, point)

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
            overlay.observeViewer(head)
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

    suspend fun pin(): Boolean = roomAnchor.pin(following)
    fun unpin() = roomAnchor.unpin()

    fun dispose() {
        if (closed) return
        closed = true
        cancelCenter()
        movable.removeMoveListener(moveListener)
        overlay.dispose()
        movieHitTargets.close()
        picture.dispose()
        root.detachFromScene()
        roomAnchor.dispose()
    }

    private fun fittedWidth(aspectRatio: Float) = fitWidth * minOf(1f, aspectRatio / (16f / 9f))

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
        picture.applyShape(width, height, scale, geometry, curved)
        if (!curveAvailable && curved) {
            curve = 0
            verticalCurve = 0
            geometry = CinemaSurface(width * scale, height * scale, 0)
        }
        movieTargetsDirty = true
        if (!grabbing && !hasNativeInteraction) layoutMovieTargets()
        updateMovableBounds()
        picture.layoutCaptions(geometry, viewDistance)
        overlay.layout(geometry, viewDistance, curveAvailable)
    }

    private fun layoutMovieTargets() {
        movieHitTargets.layout(geometry, curve, verticalCurve, videoVisible)
        movieTargetsDirty = false
    }

    private fun updateMovableBounds() {
        movable.size = FloatSize3d(
            geometry.chordWidth, geometry.chordHeight, geometry.depthSpan.coerceAtLeast(0.01f),
        )
    }

    private fun updateMovable() {
        if (pinned || pinning || movieHitTargets.attached || picture.decoderInputAttached || adjustingWithHands) {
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
    }
}
