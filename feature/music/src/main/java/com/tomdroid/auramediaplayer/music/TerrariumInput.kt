package com.tomdroid.auramediaplayer.music

import android.annotation.SuppressLint

import com.tomdroid.auramediaplayer.spatial.pointAtReach
import com.tomdroid.auramediaplayer.spatial.hitsVolume
import com.tomdroid.auramediaplayer.spatial.PointerCapture
import com.tomdroid.auramediaplayer.spatial.smoothingFraction
import android.graphics.Color
import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity

/** Native hit surfaces cover the body of the model and share the housing's transform. */
@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class TerrariumInput(
    session: Session,
    private val housing: Entity,
    private val outline: Entity,
    private val capture: PointerCapture<InputEvent.Pointer, Entity>,
    private val halfSize: Vector3,
    private val round: Boolean,
    private val onTap: () -> Unit,
    private val onRelease: (Pose) -> Unit,
) {
    private val surfaces = mutableListOf<SurfaceEntity>()
    private var pointer: InputEvent.Pointer? = null
    private var initialPose = Pose.Identity
    private var initialOrigin = Vector3.Zero
    private var initialAim = Vector3.Zero
    private var reach = 0f
    private var submitted = Pose.Identity
    private var lastTime = 0L
    private var rotating = false
    private var dragged = false
    private var closed = false
    private val hovered = mutableSetOf<InputEvent.Pointer>()

    init {
        val sides = listOf(0f, 90f, 180f, 270f).map { angle ->
            val rotation = Quaternion.fromAxisAngle(Vector3.Up, angle)
            Pose(Pose(rotation = rotation).transformVector(Vector3(0f, 0f, .18f)), rotation)
        }
        val top = Pose(Vector3(0f, .20f, 0f), Quaternion.fromAxisAngle(Vector3.Right, -90f))
        try {
            for (localPose in sides + top) {
                val target = SurfaceEntity.create(session, shape = SurfaceEntity.Shape.Quad(FloatSize2d(.36f, .40f)),
                    pose = localPose, parent = housing)
                surfaces += target
                target.setSurfacePixelDimensions(IntSize2d(16, 16))
                val surface = target.getSurface()
                val canvas = surface.lockCanvas(null)
                try { canvas.drawColor(Color.argb(1, 0, 0, 0)) } finally { surface.unlockCanvasAndPost(canvas) }
                check(target.addComponent(InteractableComponent.create(session) { event -> onInput(event) }))
            }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    @SuppressLint("RestrictedApi")
    private fun onInput(event: InputEvent) {
        if (closed || housing.isDisposed || housing.parent == null) return
        when (event.action) {
            InputEvent.Action.HOVER_ENTER, InputEvent.Action.HOVER_MOVE -> {
                if (hits(event)) hovered.add(event.pointerType) else hovered.remove(event.pointerType)
                outline.setEnabled(pointer != null || hovered.isNotEmpty())
            }
            InputEvent.Action.HOVER_EXIT -> {
                hovered.remove(event.pointerType)
                outline.setEnabled(pointer != null || hovered.isNotEmpty())
            }
            InputEvent.Action.DOWN -> if (pointer == null && hits(event) && capture.acquire(event.pointerType, housing)) {
                pointer = event.pointerType
                outline.setEnabled(true)
                initialPose = housing.getPose(Space.ACTIVITY)
                submitted = initialPose
                initialOrigin = event.origin
                val ray = event.direction - event.origin
                if (ray.length < .0001f) { capture.release(event.pointerType, housing); pointer = null; return }
                initialAim = ray.toNormalized()
                rotating = false
                dragged = false
                reach = (initialPose.translation - event.origin).length
                lastTime = SystemClock.uptimeMillis()
            }
            InputEvent.Action.MOVE -> if (pointer == event.pointerType) {
                val ray = event.direction - event.origin
                if (ray.length < .0001f) return
                val shift = if (event.source == InputEvent.Source.HANDS) {
                    (event.origin - initialOrigin) * 2.15f
                } else {
                    pointAtReach(event.origin, ray, reach) - pointAtReach(initialOrigin, initialAim, reach)
                }
                val now = SystemClock.uptimeMillis()
                val fraction = smoothingFraction((now - lastTime).coerceAtLeast(8L), 26f)
                lastTime = now
                val aim = ray.toNormalized()
                fun orientation(direction: Vector3): Quaternion {
                    val up = if (kotlin.math.abs(direction dot Vector3.Up) > .98f) Vector3.Forward else Vector3.Up
                    return Quaternion.fromLookTowards(direction, up)
                }
                val turn = orientation(aim) * orientation(initialAim).inverse
                if (!rotating && shift.length < .04f && Quaternion.angle(Quaternion.Identity, turn) > 18f) rotating = true
                if (rotating || shift.length > .055f) dragged = true
                val rotation = if (rotating) turn * initialPose.rotation else initialPose.rotation
                val target = if (rotating) initialPose.translation else initialPose.translation + shift
                submitted = Pose(submitted.translation + (target - submitted.translation) * fraction,
                    Quaternion.slerp(submitted.rotation, rotation, fraction))
                housing.setPose(submitted, Space.ACTIVITY)
            }
            InputEvent.Action.UP, InputEvent.Action.CANCEL -> if (pointer == event.pointerType) {
                capture.release(event.pointerType, housing)
                pointer = null
                outline.setEnabled(hovered.isNotEmpty())
                onRelease(submitted)
                if (event.action == InputEvent.Action.UP && !dragged) onTap()
            }
        }
    }

    private fun hits(event: InputEvent): Boolean {
        val inverse = housing.getPose(Space.ACTIVITY).inverse
        return hitsVolume(inverse.transformPoint(event.origin),
            inverse.transformVector(event.direction - event.origin), halfSize, round)
    }

    fun close() {
        if (closed) return
        closed = true
        pointer?.let { capture.release(it, housing) }
        pointer = null
        surfaces.forEach { surface ->
            surface.removeAllComponents()
            surface.parent = null
        }
        surfaces.clear()
    }
}
