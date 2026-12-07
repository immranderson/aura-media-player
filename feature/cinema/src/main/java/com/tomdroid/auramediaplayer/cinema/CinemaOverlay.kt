package com.tomdroid.auramediaplayer.cinema

import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import kotlin.math.abs

/** Owns the toolbar, painted playback button, edge handles, and their shared fade. */
internal class CinemaOverlay(
    private val session: Session,
    private val root: Entity,
    pinchOnly: Boolean,
    private val onInput: (InputEvent, Entity, GrabRegion?) -> Unit,
    private val resetGestures: () -> Unit,
    private val clearInputForExpandedPanel: () -> Unit,
    private val isGrabbing: () -> Boolean,
    private val playbackCaptured: () -> Boolean,
) {
    private val scene = session.scene
    private lateinit var geometry: CinemaSurface
    private var viewDistance = CINEMA_VIEW_DISTANCE
    private var curveAvailable = true
    private var videoVisible = true
    lateinit var handles: HandleLayout
        private set
    private val aimedHandles = mutableMapOf<InputEvent.Pointer, GrabRegion>()
    private var heldHandles = emptySet<GrabRegion>()
    private val paintedStates = mutableMapOf<GrabRegion, GripStyle>()
    private var controlsActiveAt = if (pinchOnly) -10000L else SystemClock.uptimeMillis()
    private var overControls = false
    private var toolbarTouchAt: Long? = null
    val touchingPlaybackControl get() = toolbarTouchAt != null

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
    var onOverlayDismiss: (() -> Unit)? = null
    private var overlayRequested: Boolean? = if (pinchOnly) false else null
    private var fadeStarted = 0L
    private var fadeFrom = controlsAlpha
    private var closeOverlayContent = false
    private val grips = mutableMapOf<GrabRegion, SurfaceEntity>()
    private var gripLayer: CinemaGripLayer? = null
    var gripsVisible = false
        private set
    private val handlesAvailable get() = !expandedControls && videoVisible
    private var controls: PanelEntity? = null
    internal var centerButton: SurfaceEntity? = null
        private set
    private var buttonDiameter = 0f
    var centerVisible = false
        private set
    var expandedControls = false
        private set
    private var panelPixels: IntSize2d? = null
    private var recoveredControlsPose: Pose? = null
    val controlsRecalled get() = recoveredControlsPose != null
    private var controlSize: FloatSize2d? = null
    private var viewerAnchor: Pose? = null
    private var lastViewer: Pose? = null
    private var toolbarPose = Pose.Identity

    fun observeViewer(head: Pose) {
        lastViewer = head
        if (controlsVisible && viewerAnchor == null) {
            viewerAnchor = head
            updateControlsPose()
        }
    }

    fun mountHandles() {
        val regions = GrabRegion.entries.filter { it.painted && (curveAvailable || !it.bends) }
        gripLayer = runCatching { CinemaGripLayer.create(session, root, regions, handles) }
            .onFailure { Log.w(TAG, "Using individual grip surfaces", it) }.getOrNull()
        gripLayer?.node?.setAlpha(controlsAlpha)
        for (region in regions) {
            runCatching {
                val grip = edgeGrip(session, root, region, inputOnly = gripLayer != null)
                grips[region] = grip
                grip.setAlpha(if (gripLayer != null) 1f else controlsAlpha)
                grip.addComponent(InteractableComponent.create(session) { onInput(it, grip, region) })
                grip.useCinemaCirclePointer(session)
            }.onFailure { Log.w(TAG, "Could not create $region handle", it) }
        }
        layoutGrips()
        updateGrips()
    }

    fun layout(surface: CinemaSurface, distance: Float, canCurve: Boolean) {
        geometry = surface
        viewDistance = distance
        curveAvailable = canCurve
        layoutGrips()
        layoutCenterButton()
    }

    fun showVideo(visible: Boolean) {
        videoVisible = visible
        updateGrips()
    }

    fun isHandleMounted(region: GrabRegion) = region in grips

    fun aimedHandle(pointer: InputEvent.Pointer) = aimedHandles[pointer]

    fun holdHandles(first: GrabRegion?, second: GrabRegion?) {
        val next = setOfNotNull(first, second)
        if (next == heldHandles) return
        val changed = heldHandles + next
        heldHandles = next
        changed.forEach(::styleHandle)
    }

    fun tapPlayback() { centerTap?.invoke() }

    fun dispose() {
        // The recalled panel may be parented to activity space rather than the screen.
        controls?.let(::detachControls)
        detachCenterButton()
        gripLayer?.node?.detachFromScene()
        gripLayer = null
        grips.values.forEach { it.detachFromScene() }
        grips.clear()
    }

    private var centerTap: (() -> Unit)? = null
    fun attachCenterButton(onTap: () -> Unit): Boolean = runCatching {
        val node = paintedOverlay(session, root, FloatSize2d(1f, 1f), IntSize2d(128, 128)) {}
        centerButton = node
        centerTap = onTap
        node.setAlpha(controlsAlpha * .78f)
        check(node.addComponent(InteractableComponent.create(session) { onInput(it, node, null) }))
        node.useCinemaCirclePointer(session)
        layoutCenterButton()
        updateControlsPose()
        updateGrips()
        true
    }.onFailure {
        detachCenterButton()
        Log.w(TAG, "Using toolbar playback button", it)
    }.getOrDefault(false)

    private var showsPause = false
    private val aimedAtPlay = mutableSetOf<InputEvent.Pointer>()
    fun aimsAtPlayback(pointer: InputEvent.Pointer) = pointer in aimedAtPlay

    fun highlightPlayback(pointer: InputEvent.Pointer, aimed: Boolean) {
        val wasActive = aimedAtPlay.isNotEmpty()
        if (aimed) aimedAtPlay.add(pointer) else aimedAtPlay.remove(pointer)
        if (wasActive != aimedAtPlay.isNotEmpty()) centerButton?.let { paintPlayback(it, showsPause, !wasActive) }
    }

    fun updateCenterButton(pause: Boolean, description: String) {
        val node = centerButton ?: return
        node.contentDescription = description
        showsPause = pause
        paintPlayback(node, pause, aimedAtPlay.isNotEmpty())
    }

    fun detachCenterButton() {
        centerButton?.detachFromScene()
        centerButton = null
        centerTap = null
        toolbarTouchAt = null
        centerVisible = false
    }

    internal fun centerDepth() = geometry.controlDepth + 0.024f

    private fun layoutCenterButton() {
        val panel = centerButton ?: return
        val z = centerDepth()
        buttonDiameter = minOf(geometry.chordHeight * .35f, geometry.chordWidth * .42f, .25f * viewDistance / CINEMA_VIEW_DISTANCE) * (1f - z / viewDistance)
        panel.setScale(buttonDiameter)
        panel.setPose(Pose(Vector3(0f, 0f, z)))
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

    val pointingAtToolbar get() = controls != null && controlsInteractive && (overControls || touchingPlaybackControl)

    fun hoverControls(active: Boolean) {
        if (!revealOnPinchOnly && active && !overControls) wakeControls()
        overControls = active
    }

    fun toggleOverlay(now: Long = SystemClock.uptimeMillis()) {
        if (controlsInteractive) hideControls(now) else showControls(now)
    }

    fun recallControls(head: Pose?) {
        resetGestures()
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
            if (active) { viewerAnchor = lastViewer; updateControlsPose() }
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
                gripLayer?.node?.setAlpha(alpha) ?: grips.values.forEach { it.setAlpha(alpha) }
            }
            if (progress == 1f) controlsAnimating = false
        }
        val visible = active || controlsAlpha > 0f
        if (controlsVisible != visible) {
            controlsVisible = visible
            controls?.setEnabled(visible)
            if (!visible) {
                viewerAnchor = null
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
        PanelEntity.create(session, view, pixels, "Playback controls", parent = scene.activitySpace).also {
            controls = it
            panelPixels = pixels
            it.setEnabled(controlsVisible)
            it.setAlpha(controlsAlpha)
            updateControlsPose()
            it.useCinemaCirclePointer(session)
        }


    fun sizeControls(pixels: IntSize2d, expanded: Boolean) {
        val panel = controls ?: return
        if (panelPixels == pixels && expandedControls == expanded) return
        if (panelPixels != pixels) panel.sizeInPixels = pixels
        panelPixels = pixels
        expandedControls = expanded
        if (expanded) {
            resetGestures()
            clearInputForExpandedPanel()
        }
        updateControlsPose()
        updateGrips()
    }

    fun detachControls(panel: PanelEntity) {
        if (controls !== panel) return
        controls = null
        controlSize = null
        overControls = false
        toolbarTouchAt = null
        panel.detachFromScene()
    }

    private fun layoutGrips() {
        handles = HandleLayout(geometry, viewDistance)
        gripLayer?.layout(handles)
        for ((region, grip) in grips) {
            grip.setPose(Pose(handles.center(region)))
            styleHandle(region)
        }
    }

    fun focusHandle(pointer: InputEvent.Pointer, region: GrabRegion?) {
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
        if (paintedStates.put(region, style) != style) {
            gripLayer?.style(region, style) ?: paintGrip(grip, region, style)
        }
        grip.setScale(handles.scale(region))
    }

    fun updateGrips() {
        val buttonVisible = centerButton != null && !expandedControls && videoVisible && (controlsVisible && !isGrabbing() || playbackCaptured())
        if (buttonVisible != centerVisible) {
            if (!buttonVisible && aimedAtPlay.isNotEmpty()) {
                aimedAtPlay.clear()
                centerButton?.let { paintPlayback(it, showsPause, false) }
            }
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
            gripLayer?.node?.setEnabled(visible)
            grips.forEach { (region, grip) -> grip.setEnabled(visible && (!region.bends || curveAvailable)) }
            gripsVisible = visible
        }
    }

    private fun updateControlsPose() {
        val panel = controls ?: return
        val native = panel.size
        if (native.width <= 0f || native.height <= 0f) return
        val factor = if (recoveredControlsPose != null) minOf(1.05f / native.width, .70f / native.height)
            else minOf(.72f / native.width, .50f / native.height)
        val size = FloatSize2d(native.width * factor, native.height * factor)
        controlSize = size
        panel.setScale(factor)
        val view = viewerAnchor ?: lastViewer
        toolbarPose = recoveredControlsPose ?: if (view != null) playbackDockPose(view, size.height, expandedControls)
            else scene.mainPanelEntity.getPose(Space.ACTIVITY)
        panel.setPose(toolbarPose)
    }

    fun hitsCenter(origin: Vector3, direction: Vector3): Boolean {
        if (direction.z >= -.0001f || origin.z <= centerDepth()) return false
        val point = origin + direction * ((centerDepth() - origin.z) / direction.z)
        val radius = buttonDiameter * PLAYBACK_RADIUS_FRACTION
        return point.x * point.x + point.y * point.y <= radius * radius
    }

    fun hitsControlPanel(screenPose: Pose, eye: Vector3, ray: Vector3): Boolean {
        val local = screenPose.inverse
        return centerVisible && controlsInteractive && hitsCenter(local.transformPoint(eye), local.transformVector(ray)) ||
            hitsToolbar(eye, ray)
    }

    fun hitsToolbar(eye: Vector3, ray: Vector3): Boolean {
        if (!controlsInteractive) return false
        val size = controlSize ?: return false
        val toolbarInverse = toolbarPose.inverse
        val barOrigin = toolbarInverse.transformPoint(eye)
        val barRay = toolbarInverse.transformVector(ray)
        if (barOrigin.z <= 0f || barRay.z >= -0.0001f) return false
        val barHit = barOrigin + barRay * (-barOrigin.z / barRay.z)
        return abs(barHit.x) <= size.width * 0.5f && abs(barHit.y) <= size.height * 0.5f
    }

    private companion object {
        const val TAG = "AuraScreen"
        const val CONTROL_FADE_MILLIS = 300f
    }
}
