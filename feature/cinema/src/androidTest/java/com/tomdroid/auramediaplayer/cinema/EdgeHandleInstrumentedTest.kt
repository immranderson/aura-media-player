package com.tomdroid.auramediaplayer.cinema

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.xr.arcore.HandJointType
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Matrix4
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EdgeHandleInstrumentedTest {
    @Test
    fun leftResizeAndRightCurveUseTheVisibleTargetsDuringPlayback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageManager.hasSystemFeature("android.software.xr.api.spatial"))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var activity: ComponentActivity
            scenario.onActivity { activity = it }
            runBlocking {
                withContext(Dispatchers.Main) {
                    val owner = object : LifecycleOwner {
                        override val lifecycle = LifecycleRegistry(this)
                    }
                    owner.lifecycle.currentState = Lifecycle.State.RESUMED
                    val session = (Session.create(context = activity, lifecycleOwner = owner) as SessionCreateSuccess).session
                    session.scene.requestFullSpace()
                    withTimeout(8000) {
                        while (SpatialCapability.SPATIAL_3D_CONTENT !in session.scene.spatialCapabilities) delay(40)
                    }
                    val movie = Pose(Vector3(0f, 0f, -1.5f))
                    val screen = SpatialScreen(session, movie, 1.15f, 16f / 9f, "Test movie")
                    val adjustment = ScreenAdjustment()
                    try {
                        screen.updateView(Pose.Identity, movie, 0)
                        screen.updateView(Pose.Identity, movie, 300)
                        screen.resize(2f)
                        screen.updateControlsVisibility(false)
                        var time = 300L
                        fun drag(region: GrabRegion, side: PalmSide, motion: Vector3) {
                            val layout = HandleLayout(CinemaSurface(screen.widthInMeters, screen.heightInMeters, screen.curve, verticalDegrees = screen.verticalCurve), 1.5f)
                            val start = screen.pose().transformPoint(layout.center(region)) * 0.30f
                            fun sample(point: Vector3, gap: Float) {
                                val half = Vector3(gap * 0.5f, 0f, 0f)
                                val joints = mapOf(HandJointType.THUMB_TIP to Pose(point - half),
                                    HandJointType.INDEX_TIP to Pose(point + half), HandJointType.PALM to Pose(point))
                                val left = if (side == PalmSide.LEFT) joints else emptyMap()
                                val right = if (side == PalmSide.RIGHT) joints else emptyMap()
                                screen.updateHandCursor(Vector3.Zero, point.takeIf { side == PalmSide.LEFT },
                                    point.takeIf { side == PalmSide.RIGHT }, gap.takeIf { side == PalmSide.LEFT }, gap.takeIf { side == PalmSide.RIGHT })
                                time += 16L
                                adjustment.update(left, right, { it }, Pose.Identity, screen, time)
                            }
                            sample(start, 0.05f)
                            repeat(5) { sample(start, 0.01f) }
                            repeat(18) { sample(start + motion, 0.01f) }
                            sample(start + motion, 0.05f)
                        }
                        drag(GrabRegion.UPPER_LEFT, PalmSide.LEFT, Vector3(-0.12f, 0.06f, 0f))
                        assertTrue("Left corner should resize the oversized movie", screen.scale > 2.15f)
                        drag(GrabRegion.CURVE, PalmSide.RIGHT, Vector3(0f, -0.14f, 0f))
                        assertTrue("Dragging the right handle down should bend toward the viewer", screen.curve > 35)

                        val horizontal = screen.curve
                        drag(GrabRegion.CURVE_TOP, PalmSide.LEFT, Vector3(0f, 0.10f, 0f))
                        assertTrue("Dragging the top handle up should bend away", screen.verticalCurve < -25 && screen.curve == horizontal)
                        val vertical = screen.verticalCurve
                        for (degrees in listOf(-360, -180, 180, 360, 0)) {
                            screen.bend(degrees)
                            assertTrue("XR mesh should accept $degrees degrees", screen.curve == degrees)
                        }
                        val centerHead = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, -25f))
                        val centered = centeredCinemaPose(centerHead)
                        screen.recenter(useCurrentView = true)
                        screen.updateView(centerHead, centered, time)
                        assertTrue("Center should place the dome along the new view", Pose.distance(centered, screen.pose()) < 0.01f)
                        assertEquals("Center should preserve the vertical curve", vertical, screen.verticalCurve)
                        // Exercise the same native callback used by the surface with no joint tracker.
                        screen.revealOnPinchOnly = true
                        val fadeTime = android.os.SystemClock.uptimeMillis()
                        screen.updateControlsVisibility(false, fadeTime)
                        screen.updateControlsVisibility(false, fadeTime + 300L)
                        screen.toggleOverlay(fadeTime + 300L)
                        assertTrue("Fade-in enables the controls immediately", screen.controlsVisible && screen.controlsInteractive)
                        assertEquals(0f, screen.controlsAlpha, .001f)
                        screen.updateControlsVisibility(false, fadeTime + 450L)
                        assertEquals(.5f, screen.controlsAlpha, .001f)
                        screen.updateControlsVisibility(false, fadeTime + 600L)
                        assertEquals(1f, screen.controlsAlpha, .001f)
                        screen.toggleOverlay(fadeTime + 600L)
                        assertTrue("Fade-out stops accepting menu input immediately", screen.controlsVisible && !screen.controlsInteractive)
                        screen.updateControlsVisibility(false, fadeTime + 750L)
                        assertEquals(.5f, screen.controlsAlpha, .001f)
                        screen.updateControlsVisibility(false, fadeTime + 900L)
                        assertTrue("The overlay is fully gone after 300 ms", !screen.controlsVisible)
                        fun movieInput(pointer: InputEvent.Pointer, action: InputEvent.Action, aim: Vector3,
                            reportedAim: Vector3 = aim, source: InputEvent.Source = InputEvent.Source.GAZE_AND_GESTURE) {
                            val hitTarget = screen.movieInputNodes().single()
                            assertTrue("The movie has its own enabled native hit target", hitTarget.isEnabled())
                            val hit = InputEvent.HitInfo(hitTarget, reportedAim, Matrix4.Identity)
                            screen.onVideoInput(InputEvent(source,
                                pointer, android.os.SystemClock.uptimeMillis(),
                                Vector3.Zero, aim, action, listOf(hit)), hitTarget, fromMovieTarget = true)
                        }
                        fun nativeMovieTap(aim: Vector3) {
                            for (action in listOf(InputEvent.Action.DOWN, InputEvent.Action.UP)) {
                                movieInput(InputEvent.Pointer.DEFAULT, action, aim)
                            }
                        }
                        fun input(source: InputEvent.Source, side: InputEvent.Pointer, action: InputEvent.Action, aim: Vector3, origin: Vector3 = Vector3.Zero) {
                            screen.onVideoInput(InputEvent(source, side, android.os.SystemClock.uptimeMillis(),
                                origin, aim, action))
                        }
                        val start = screen.pose().translation
                        screen.wakeControls()
                        screen.hoverControls(true)
                        input(InputEvent.Source.HEAD, InputEvent.Pointer.DEFAULT, InputEvent.Action.HOVER_MOVE, start)
                        screen.updateControlsVisibility(false)
                        assertTrue("Head motion and a generic wake must not reveal pinch-only controls", !screen.controlsVisible)
                        screen.bend(0)
                        screen.bendVertically(0)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.DOWN, screen.pose().translation)
                        screen.updateControlsVisibility(false)
                        assertTrue("Pinch down waits for tap or hold", !screen.controlsVisible)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.UP, screen.pose().translation)
                        screen.updateControlsVisibility(false)
                        assertTrue("A short surface pinch reveals controls on release", screen.controlsVisible)
                        for (x in listOf(-.78f, .78f)) {
                            val aim = screen.pose().transformPoint(Vector3(x, .28f, 0f))
                            screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                            nativeMovieTap(aim)
                            screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                            assertTrue("The native movie hit target dismisses from either side", !screen.controlsVisible)
                            nativeMovieTap(aim)
                            assertTrue("The native movie hit target reopens controls", screen.controlsVisible)
                        }
                        screen.bend(160)
                        screen.bendVertically(75)
                        assertTrue("Curved movies retain a native hit target across the dome", screen.movieInputNodes().size > 1)
                        screen.bend(0)
                        screen.bendVertically(0)
                        assertTrue("Flattening the movie enables a single target", screen.movieInputNodes().size == 1)
                        val pixels = androidx.xr.runtime.math.IntSize2d(640, 340)
                        val panel = screen.attachControls(android.view.View(activity), pixels)
                        screen.sizeControls(pixels, expanded = true)
                        var settingsDismissed = false
                        screen.onOverlayDismiss = { settingsDismissed = true }
                        val aim = screen.pose().transformPoint(Vector3(.72f, .18f, 0f))
                        screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.DOWN, aim)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.UP, aim)
                        assertTrue("The expanded settings stay in place while fading", screen.controlsVisible && !settingsDismissed)
                        assertTrue("A pinch on the exposed movie starts hiding expanded settings", !screen.controlsInteractive)
                        screen.sizeControls(pixels, expanded = false)
                        screen.detachControls(panel)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.DOWN, aim)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.UP, aim)
                        assertTrue("Another pinch restores controls during the fade", screen.controlsVisible && screen.controlsInteractive)
                        var playTaps = 0
                        assertTrue(screen.attachCenterButton { playTaps++ })
                        val beforeTap = screen.pose()
                        // Send to the underlying movie, as some runtimes route overlapping surfaces there.
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.DOWN, beforeTap.translation)
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.MOVE,
                            beforeTap.translation + Vector3(.08f, .015f, 0f))
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.UP,
                            beforeTap.translation + Vector3(.09f, .015f, 0f))
                        assertTrue("Play/Pause owns the whole pinch and clicks once", playTaps == 1)
                        assertTrue("Pressing Play/Pause must never move the movie", Pose.distance(screen.pose(), beforeTap) < .001f)
                        val button = checkNotNull(screen.centerButton)
                        val fullToolbar = screen.attachControls(android.view.View(activity), androidx.xr.runtime.math.IntSize2d(620, 272))
                        val dock = fullToolbar.getPose(androidx.xr.scenecore.Space.ACTIVITY)
                        val dockScale = fullToolbar.getScale(androidx.xr.scenecore.Space.ACTIVITY)
                        val original = screen.pose()
                        screen.placeAt(Pose(original.translation + Vector3(0f, 0f, -4f), original.rotation))
                        screen.bend(40)
                        assertTrue("Moving a movie four metres away leaves the toolbar nearby",
                            Pose.distance(dock, fullToolbar.getPose(androidx.xr.scenecore.Space.ACTIVITY)) < .001f)
                        assertEquals(dockScale, fullToolbar.getScale(androidx.xr.scenecore.Space.ACTIVITY), .001f)
                        screen.placeAt(original)
                        screen.bend(95)
                        screen.bendVertically(35)
                        val bodyAim = screen.pose().transformPoint(Vector3(.24f, .12f, 0f))
                        val wrongGrip = GrabRegion.UPPER_RIGHT
                        val jointTip = screen.pose().transformPoint(checkNotNull(screen.localContact(Vector3.Zero, Vector3.Zero, wrongGrip))) * .3f
                        delay(160)
                        screen.updateHandCursor(Vector3.Zero, jointTip, null, .05f, null)
                        assertEquals("The joint-only fallback initially highlights the corner", wrongGrip,
                            screen.highlightedHandle(InputEvent.Pointer.LEFT))
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.HOVER_MOVE, bodyAim)
                        screen.updateHandCursor(Vector3.Zero, jointTip, null, .05f, null)
                        assertTrue("A joint ray cannot light a corner behind the default system pointer",
                            screen.highlightedHandle(InputEvent.Pointer.LEFT) == null && screen.highlightedHandle(InputEvent.Pointer.DEFAULT) == null)
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.HOVER_EXIT, bodyAim)
                        for ((pointer, side) in listOf(InputEvent.Pointer.LEFT to PalmSide.LEFT, InputEvent.Pointer.RIGHT to PalmSide.RIGHT)) {
                            val base = screen.pose()
                            val playAim = button.getPose(androidx.xr.scenecore.Space.ACTIVITY).translation
                            val closeRay = base.transformPoint(Vector3(.22f, .10f, 0f))
                            input(InputEvent.Source.HANDS, pointer, InputEvent.Action.HOVER_MOVE, playAim)
                            val count = playTaps
                            input(InputEvent.Source.HANDS, pointer, InputEvent.Action.DOWN, closeRay)
                            input(InputEvent.Source.HANDS, pointer, InputEvent.Action.UP, closeRay)
                            assertEquals("Highlighted play owns $side on a curved movie", count + 1, playTaps)
                            input(InputEvent.Source.HANDS, pointer, InputEvent.Action.HOVER_EXIT, playAim)
                            val grip = if (side == PalmSide.LEFT) GrabRegion.UPPER_LEFT else GrabRegion.UPPER_RIGHT
                            val cornerAim = base.transformPoint(checkNotNull(screen.localContact(Vector3.Zero, Vector3.Zero, grip)))
                            input(InputEvent.Source.GAZE_AND_GESTURE, pointer, InputEvent.Action.HOVER_MOVE, cornerAim)
                            val initialScale = screen.scale
                            val drift = cornerAim + base.transformVector(Vector3(0f, -.09f, 0f))
                            input(InputEvent.Source.GAZE_AND_GESTURE, pointer, InputEvent.Action.DOWN, drift)
                            assertEquals("Highlighted corner owns $side", grip, screen.nativePinch(side)?.region)
                            val outward = base.transformVector(Vector3(if (side == PalmSide.LEFT) -.30f else .30f, .16f, 0f))
                            repeat(16) {
                                delay(12)
                                input(InputEvent.Source.GAZE_AND_GESTURE, pointer, InputEvent.Action.MOVE, drift + outward)
                            }
                            input(InputEvent.Source.GAZE_AND_GESTURE, pointer, InputEvent.Action.UP, drift + outward)
                            assertTrue("Corner drag increases scale for $side", screen.scale > initialScale)
                            input(InputEvent.Source.GAZE_AND_GESTURE, pointer, InputEvent.Action.HOVER_EXIT, drift)
                            screen.resize(initialScale)
                            screen.placeAt(base)
                        }
                        screen.bend(0)
                        screen.bendVertically(0)
                        screen.detachControls(fullToolbar)
                        playTaps = 1
                        val transparent = button.getPose(androidx.xr.scenecore.Space.ACTIVITY)
                            .transformPoint(Vector3(.44f, .44f, 0f) * button.getScale(androidx.xr.scenecore.Space.ACTIVITY))
                        val buttonMiss = InputEvent.HitInfo(button, transparent, Matrix4.Identity)
                        for (action in listOf(InputEvent.Action.DOWN, InputEvent.Action.UP)) {
                            screen.onVideoInput(InputEvent(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT,
                                android.os.SystemClock.uptimeMillis(), Vector3.Zero, transparent, action, listOf(buttonMiss)), button)
                        }
                        assertTrue("A hit in the transparent square belongs to the movie", playTaps == 1 && !screen.controlsInteractive)
                        screen.detachCenterButton()
                        screen.toggleOverlay()

                        val corner = GrabRegion.UPPER_RIGHT
                        val cornerStart = screen.pose()
                        val localCorner = screen.localContact(Vector3.Zero, Vector3.Zero, corner)!!
                        val cornerAim = cornerStart.transformPoint(localCorner)
                        val opposite = cornerStart.transformPoint(screen.oppositeEdge(corner))
                        val beforeResize = screen.scale
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.DOWN, cornerAim)
                        assertTrue("A visible corner captures on pinch without a preceding hover",
                            PalmSide.entries.any { screen.nativePinch(it)?.region == corner })
                        repeat(14) {
                            delay(12)
                            input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.MOVE,
                                cornerAim + cornerStart.transformVector(Vector3(.32f, .20f, 0f)))
                        }
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT, InputEvent.Action.UP, cornerAim)
                        assertTrue("Native corner drag should resize without joint samples", screen.scale > beforeResize * 1.08f)
                        assertTrue("Resize keeps the opposite corner anchored",
                            (screen.pose().transformPoint(screen.oppositeEdge(corner)) - opposite).length < .01f)

                        settingsDismissed = false
                        val blank = screen.pose().transformPoint(Vector3(.40f, .14f, 0f))
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.DOWN, blank)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.UP, blank + Vector3(.06f, 0f, 0f))
                        assertTrue("Release-ray drift still starts dismissing the controls", !screen.controlsInteractive)
                        screen.updateControlsVisibility(true, android.os.SystemClock.uptimeMillis() + 300L)
                        assertTrue("Release-ray drift on a short surface pinch still dismisses the controls", settingsDismissed)
                        assertTrue("Manual dismissal outlasts status and menu visibility requests", !screen.controlsVisible)
                        screen.toggleOverlay()
                        for (side in listOf(InputEvent.Pointer.LEFT, InputEvent.Pointer.RIGHT)) {
                            val initial = screen.pose().translation
                            val hand = initial * .29f
                            val shift = Vector3(.07f, .04f, -.06f)
                            input(InputEvent.Source.HANDS, side, InputEvent.Action.DOWN, initial, hand)
                            assertTrue("Native press should capture the movie", screen.hasBodyPress)
                            // A duplicate unhanded pointer on the movie must not promote this grab to zoom.
                            val originalScale = screen.scale
                            input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT,
                                InputEvent.Action.DOWN, initial + Vector3(.24f, 0f, 0f))
                            delay(150)
                            repeat(15) { input(InputEvent.Source.HANDS, side, InputEvent.Action.MOVE,
                                hand + shift + Vector3(.8f, 0f, -.003f), hand + shift) }
                            input(InputEvent.Source.HANDS, side, InputEvent.Action.UP, initial, hand)
                            assertTrue("A sideward ray cannot steer direct hand placement away from its three-dimensional shift",
                                (screen.pose().translation - initial - shift * 2.15f).length < .015f)
                            assertEquals("An extra DEFAULT pointer must not start a zoom", originalScale, screen.scale, .001f)
                            assertTrue(!screen.hasBodyPress)
                            screen.updateControlsVisibility(false)
                            assertTrue("The overlay stays visible while positioning", screen.controlsVisible)
                        }
                        val beforeHitDrag = screen.pose()
                        val hitAim = beforeHitDrag.transformPoint(Vector3(.3f, .12f, 0f))
                        val movedHit = hitAim + Vector3(.17f, .08f, 0f)
                        movieInput(InputEvent.Pointer.DEFAULT, InputEvent.Action.DOWN, hitAim)
                        delay(145)
                        repeat(15) {
                            movieInput(InputEvent.Pointer.DEFAULT, InputEvent.Action.MOVE, hitAim, movedHit)
                        }
                        val afterHitDrag = screen.pose()
                        movieInput(InputEvent.Pointer.DEFAULT, InputEvent.Action.UP, hitAim, hitAim - Vector3(.2f, 0f, 0f))
                        assertTrue("A native movie drag uses the resolved hit ray throughout the hold",
                            (afterHitDrag.translation - beforeHitDrag.translation).length > .1f)
                        assertTrue("The release hit must not move the movie", Pose.distance(afterHitDrag, screen.pose()) < .001f)
                        val scaleBefore = screen.scale
                        val center = screen.pose().translation
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.DOWN, center + Vector3(-.24f, 0f, 0f), Vector3(-.12f, 0f, -.30f))
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.DOWN,
                            center + Vector3(.24f, 0f, 0f), Vector3(.12f, 0f, -.30f))
                        repeat(19) { frame ->
                            delay(15)
                            input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.MOVE,
                                center + Vector3(-.42f, 0f, 0f), Vector3(-.23f, 0f, -.30f))
                            if (frame == 0) assertEquals("The first pointer sample cannot jump the zoom", scaleBefore, screen.scale, .001f)
                            input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.MOVE,
                                center + Vector3(.42f, 0f, 0f), Vector3(.23f, 0f, -.30f))
                        }
                        assertTrue("Two native pointers resize from their separation", screen.scale > scaleBefore * 1.22f)
                        val zoomed = screen.scale
                        val afterZoom = screen.pose()
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.LEFT, InputEvent.Action.UP, center)
                        assertTrue("Releasing one hand re-bases the grab at its current pose", Pose.distance(afterZoom, screen.pose()) < .001f)
                        repeat(18) { input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.MOVE,
                            center + Vector3(.54f, 0f, 0f), Vector3(.34f, 0f, -.30f)) }
                        assertTrue("The remaining hand can immediately place the screen", screen.pose().translation.x - afterZoom.translation.x > .14f)
                        assertEquals("Remaining hand movement must not zoom", zoomed, screen.scale, .001f)
                        input(InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT, InputEvent.Action.UP, center)
                        adjustment.reset()
                        val singlePointerScale = screen.scale
                        val singlePointerAim = screen.pose().transformPoint(Vector3(.30f, .12f, 0f))
                        val leftTarget = screen.pose().transformPoint(Vector3(-.30f, .12f, 0f)) * .30f
                        val rightTarget = singlePointerAim * .30f
                        var trackedTime = android.os.SystemClock.uptimeMillis()
                        fun spreadFrame(left: Vector3, right: Vector3, leftGap: Float?, rightGap: Float?) {
                            trackedTime += 16L
                            screen.updateHandCursor(Vector3.Zero, left, right, leftGap, rightGap)
                            screen.updateTrackedGestures(Vector3.Zero, left, right, leftGap, rightGap, trackedTime)
                            screen.updateTrackedSpread(Vector3.Zero, Pose(left), Pose(right), leftGap, rightGap, trackedTime)
                        }
                        spreadFrame(leftTarget, rightTarget, null, .014f)
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT,
                            InputEvent.Action.DOWN, singlePointerAim)
                        repeat(8) { spreadFrame(leftTarget - Vector3(.1f, 0f, 0f), rightTarget, .014f, .014f) }
                        assertEquals("An already-closed idle hand cannot join the screen grab", singlePointerScale, screen.scale, .001f)
                        spreadFrame(leftTarget, rightTarget, .050f, .014f)
                        spreadFrame(leftTarget, rightTarget, .014f, .014f)
                        repeat(20) { spreadFrame(leftTarget - Vector3(.09f, 0f, 0f), rightTarget + Vector3(.09f, 0f, 0f), .014f, .014f) }
                        assertTrue("A second tracked hand can resize when XR keeps a single gaze pointer",
                            screen.scale > singlePointerScale * 1.25f)
                        input(InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT,
                            InputEvent.Action.UP, singlePointerAim)
                        spreadFrame(leftTarget, rightTarget, .050f, .050f)
                        screen.hideControls()
                        assertTrue("Explicit Hide disables menu input immediately", !screen.controlsInteractive)
                        screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                        assertTrue("Explicit Hide removes the menu after the fade", !screen.controlsVisible)
                        delay(100)
                        val jointEye = Vector3.Zero
                        val jointAim = screen.pose().transformPoint(Vector3(.35f, .14f, 0f)) * .30f
                        var jointTime = android.os.SystemClock.uptimeMillis()
                        fun joint(point: Vector3, gap: Float, delta: Long = 16) {
                            jointTime += delta
                            screen.updateHandCursor(jointEye, point, null, gap, null)
                            screen.updateTrackedGestures(jointEye, point, null, gap, null, jointTime)
                        }
                        val beforeJointTap = screen.pose()
                        joint(jointAim, .05f)
                        joint(jointAim, .012f)
                        assertTrue("The pointer's joint stream captures a pinch without a native down", screen.hasBodyPress)
                        joint(jointAim + Vector3(.015f, 0f, 0f), .05f)
                        assertTrue("Joint-only tap reveals controls on release", screen.controlsVisible)
                        assertTrue(Pose.distance(beforeJointTap, screen.pose()) < .01f)

                        joint(jointAim, .012f)
                        joint(jointAim, .05f)
                        screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                        assertTrue("A second joint-only tap hides controls", !screen.controlsVisible)
                        val palm = Pose(jointAim)
                        screen.updatePalms(palm, null)
                        joint(jointAim, .012f)
                        repeat(18) { index ->
                            val rotation = Quaternion.fromAxisAngle(Vector3.Up, 30f)
                            val moved = jointAim + Vector3(.09f, .04f, 0f)
                            screen.updatePalms(Pose(moved, rotation), null)
                            joint(moved, .014f, if (index == 0) 150L else 16L)
                        }
                        assertTrue("A held joint pinch can translate and rotate",
                            Pose.distance(beforeJointTap, screen.pose()) > .09f &&
                                Quaternion.angle(beforeJointTap.rotation, screen.pose().rotation) > 10f)
                        val lastHeldPose = screen.pose()
                        screen.updatePalms(Pose(jointAim, Quaternion.fromAxisAngle(Vector3.Up, -40f)), null)
                        joint(jointAim, .05f)
                        joint(jointAim, .052f)
                        assertTrue("Opening fingers cannot rotate or shift the last held pose",
                            Pose.distance(lastHeldPose, screen.pose()) < .001f &&
                                Quaternion.angle(lastHeldPose.rotation, screen.pose().rotation) < .03f)
                        assertTrue("A drag does not toggle the overlay", !screen.controlsVisible)
                        val wristInputs = listOf(
                            Triple(PalmSide.LEFT, InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT),
                            Triple(PalmSide.RIGHT, InputEvent.Source.GAZE_AND_GESTURE, InputEvent.Pointer.DEFAULT),
                            Triple(PalmSide.LEFT, InputEvent.Source.HANDS, InputEvent.Pointer.LEFT),
                            Triple(PalmSide.RIGHT, InputEvent.Source.HANDS, InputEvent.Pointer.RIGHT),
                        )
                        for ((side, source, pointer) in wristInputs) {
                            val initial = screen.pose()
                            val gaze = initial.transformPoint(Vector3(.23f, .13f, 0f))
                            val startPalm = Pose(gaze * .30f)
                            screen.updateHandCursor(Vector3.Zero, null, null, null, null)
                            screen.updatePalms(null, null)
                            movieInput(pointer, InputEvent.Action.DOWN, gaze, source = source)
                            val firstFrame = android.os.SystemClock.uptimeMillis()
                            fun sample(pose: Pose, gap: Float, now: Long) {
                                val left = pose.takeIf { side == PalmSide.LEFT }
                                val right = pose.takeIf { side == PalmSide.RIGHT }
                                val leftGap = gap.takeIf { left != null }
                                val rightGap = gap.takeIf { right != null }
                                screen.updatePalms(left, right)
                                screen.updateHandCursor(Vector3.Zero, left?.translation, right?.translation, leftGap, rightGap)
                                screen.updateTrackedGestures(Vector3.Zero, left?.translation, right?.translation, leftGap, rightGap, now)
                            }
                            sample(startPalm, .014f, firstFrame)
                            val movedPalm = Pose(startPalm.translation + Vector3(.08f, .04f, -.06f),
                                Quaternion.fromAxisAngle(Vector3.Forward, 30f))
                            repeat(18) { index -> sample(movedPalm, .014f, firstFrame + 145L + index * 16L) }
                            val lastHeld = screen.pose()
                            assertTrue("A $source pinch with $pointer picks up the $side wrist after capture",
                                (lastHeld.translation - initial.translation).length > .09f &&
                                    Quaternion.angle(initial.rotation, lastHeld.rotation) > 15f)
                            sample(startPalm, .050f, firstFrame + 450L)
                            movieInput(pointer, InputEvent.Action.MOVE, gaze, gaze + Vector3(.25f, .2f, 0f), source)
                            movieInput(pointer, InputEvent.Action.UP, gaze, source = source)
                            assertTrue("The $side wrist release keeps the last held pose",
                                Pose.distance(lastHeld, screen.pose()) < .001f &&
                                    Quaternion.angle(lastHeld.rotation, screen.pose().rotation) < .03f)
                            assertTrue("The held native pinch leaves the overlay hidden", !screen.controlsVisible)
                        }
                        val placed = screen.pose()
                        screen.setFollow(true)
                        val turn = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, 30f))
                        screen.updateView(Pose.Identity, null, time)
                        screen.renderFollow(time)
                        for (frame in 1..150) {
                            time += 16
                            screen.updateView(turn, null, time)
                            screen.renderFollow(time)
                            if (frame == 5) {
                                assertTrue("Follow should ease into a turn", Quaternion.angle(placed.rotation, screen.pose().rotation) < 3f)
                            }
                        }
                        assertTrue("Follow should retain the placed offset", Pose.distance(turn compose placed, screen.pose()) < 0.01f)
                        val parked = screen.pose()
                        val lookingAway = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, 52f))
                        screen.updateView(lookingAway, null, time + 150)
                        val recoveryPanel = screen.attachControls(android.view.View(activity), pixels)
                        screen.recallControls()
                        assertTrue("Recall enables controls", screen.controlsVisible)
                        val recalledPose = recoveryPanel.getPose(androidx.xr.scenecore.Space.ACTIVITY)
                        assertTrue("Recall aligns the panel with the current head pose",
                            Pose.distance(centeredCinemaPose(lookingAway), recalledPose) < .02f)
                        assertTrue("Recalling the menu preserves the parked movie pose", Pose.distance(parked, screen.pose()) < .01f)
                        screen.hideControls()
                        screen.updateControlsVisibility(false, android.os.SystemClock.uptimeMillis() + 300L)
                        assertTrue("Hide closes the recalled panel", !screen.controlsVisible && !screen.controlsRecalled)
                        screen.detachControls(recoveryPanel)
                        screen.setFollow(false)
                        screen.recenter()
                        screen.useLaunchPanelIfUntracked()
                        val provisional = screen.pose()
                        assertTrue("Temporary placement uses the last tracked view", Pose.distance(provisional, centeredCinemaPose(lookingAway)) < .02f)
                        movieInput(InputEvent.Pointer.DEFAULT, InputEvent.Action.DOWN, provisional.translation)
                        screen.updateView(Pose.Identity, centeredCinemaPose(Pose.Identity), time + 500L)
                        screen.updateView(Pose.Identity, centeredCinemaPose(Pose.Identity), time + 850L)
                        assertTrue("Late head tracking cannot take over a held surface grab", Pose.distance(provisional, screen.pose()) < .02f)
                        movieInput(InputEvent.Pointer.DEFAULT, InputEvent.Action.UP, provisional.translation)
                        screen.updateView(lookingAway, centeredCinemaPose(lookingAway), time + 1200L)
                        screen.beginCenter()
                        screen.updateTrackedGestures(Vector3.Zero, Vector3(.1f, 0f, -.3f), null, .014f, null, time + 1216L)
                        assertTrue("Center waits until the hand has opened", screen.awaitingCenter)
                        screen.updateTrackedGestures(Vector3.Zero, Vector3(.1f, 0f, -.3f), null, .05f, null, time + 1232L)
                        val targetHead = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, -25f))
                        screen.updateView(targetHead, centeredCinemaPose(targetHead), time + 1248L)
                        screen.updateTrackedGestures(Vector3.Zero, Vector3(.1f, 0f, -.3f), null, .014f, null, time + 1264L)
                        assertTrue("Pinching confirms centering", !screen.awaitingCenter)
                        screen.updateView(targetHead, centeredCinemaPose(targetHead), time + 1280L)
                        assertTrue("Center uses the head direction at confirmation",
                            Pose.distance(centeredCinemaPose(targetHead), screen.pose()) < .02f)
                        val pendingTarget = screen.movieInputNodes().first()
                        val pendingInput = InputEvent(InputEvent.Source.GAZE_AND_GESTURE,
                            InputEvent.Pointer.DEFAULT, time + 1296L, Vector3.Zero, screen.pose().translation,
                            InputEvent.Action.HOVER_MOVE, emptyList())
                        screen.dispose()
                        screen.onVideoInput(pendingInput, pendingTarget, fromMovieTarget = true)
                    } finally {
                        adjustment.reset()
                        screen.dispose()
                        // The test owns the session. Release it while the activity's render
                        // bridge is still present, before ActivityScenario starts its closing activity.
                        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                    }
                }
            }
        }
    }
}
