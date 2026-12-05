package com.tomdroid.auramediaplayer.music

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import androidx.xr.arcore.RenderViewpoint
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class VolumeEyes(val left: Vector3, val right: Vector3) {
    fun relativeTo(pose: Pose, radius: Float): VolumeEyes {
        val inverse = pose.inverse
        return VolumeEyes(inverse.transformPoint(left) * (1f / radius), inverse.transformPoint(right) * (1f / radius))
    }

    fun movedFrom(previous: VolumeEyes) =
        (left - previous.left).length > .007f || (right - previous.right).length > .007f
}

internal class TerrariumViewpoints(session: Session) {
    private val left = runCatching { RenderViewpoint.left(session) }.getOrNull()
    private val right = runCatching { RenderViewpoint.right(session) }.getOrNull()

    fun eyes(head: Pose): VolumeEyes {
        val leftOffset = left?.state?.value?.localPose?.translation
        val rightOffset = right?.state?.value?.localPose?.translation
        if (leftOffset != null && rightOffset != null && (leftOffset - rightOffset).length in 0.04f..0.09f) {
            return VolumeEyes(head.transformPoint(leftOffset), head.transformPoint(rightOffset))
        }
        return VolumeEyes(head.transformPoint(Vector3(-.032f, 0f, 0f)), head.transformPoint(Vector3(.032f, 0f, 0f)))
    }
}

/** Draw each eye's view of a housing-local density field onto the same transparent surface. */
@SuppressLint("RestrictedApi")
@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class TerrariumVolume(context: Context, session: Session, private val housing: Entity, globe: Boolean) {
    private val painter = TerrariumVolumePainter(context, globe)
    private val halfExtent = if (globe) .165f else .154f
    private val node = SurfaceEntity.create(
        session, shape = SurfaceEntity.Shape.Quad(FloatSize2d(2f * PROJECTION_RADIUS, 2f * PROJECTION_RADIUS)),
        stereoMode = SurfaceEntity.StereoMode.SIDE_BY_SIDE, parent = housing,
    )
    private val surface = try {
        node.setEnabled(false)
        node.setSurfacePixelDimensions(IntSize2d(VOLUME_WIDTH, VOLUME_HEIGHT))
        node.getSurface()
    } catch (failure: RuntimeException) {
        detach()
        throw failure
    }

    private var lastEyes: VolumeEyes? = null
    private var lastLevels = Levels.Quiet
    private var lastTime = 0f

    suspend fun draw(eyes: VolumeEyes, levels: Levels, time: Float) {
        val local = eyes.relativeTo(housing.getPose(Space.ACTIVITY), halfExtent)
        val previous = lastEyes
        if (previous != null && !local.movedFrom(previous) && levels == lastLevels && time == lastTime) return
        val first = previous == null
        val projection = VolumeProjection.from(local, PROJECTION_RADIUS / halfExtent)
        if (projection == null) {
            node.setEnabled(false)
            lastEyes = null
            return
        }
        node.setPose(projection.pose)
        withContext(Dispatchers.Default) {
            val canvas = surface.lockHardwareCanvas()
            try {
                if (first) Log.d("TerrariumVolume", "Rendering stereo volume buffer ${canvas.width}×${canvas.height}")
                painter.draw(canvas, projection, levels, time)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            if (first) Log.d("TerrariumVolume", "Submitted first stereo volume frame")
        }
        if (first) node.setEnabled(true)
        lastEyes = local
        lastLevels = levels
        lastTime = time
    }

    fun close() = detach()

    private fun detach() {
        // The XR session can close before this scene's coroutine is cancelled.
        runCatching { node.parent = null }
    }
}

private const val PROJECTION_RADIUS = .28f
internal const val VOLUME_SIDE = 320
internal const val VOLUME_WIDTH = VOLUME_SIDE * 2
internal const val VOLUME_HEIGHT = VOLUME_SIDE

internal class VolumeProjection private constructor(
    val eyes: VolumeEyes,
    val pose: Pose,
    val across: Vector3,
    val up: Vector3,
) {
    companion object {
        fun from(eyes: VolumeEyes, radius: Float): VolumeProjection? {
            val midpoint = (eyes.left + eyes.right) * .5f
            if (midpoint.length < .001f) return null
            val pose = Pose(rotation = Quaternion.fromLookTowards(midpoint, Vector3.Up))
            return VolumeProjection(eyes, pose, pose.transformVector(Vector3.Right) * radius,
                pose.transformVector(Vector3.Up) * radius)
        }
    }
}

internal class TerrariumVolumePainter(context: Context, globe: Boolean) {
    private val shader = RuntimeShader(context.resources.openRawResource(R.raw.terrarium_volume).bufferedReader().use { it.readText() })
    private val paint = Paint().apply { shader = this@TerrariumVolumePainter.shader }

    init {
        val bitmap = checkNotNull(BitmapFactory.decodeResource(
            context.resources, if (globe) R.drawable.nebula_density else R.drawable.galaxy_density,
        ))
        val atlas = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        atlas.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        shader.setInputBuffer("densityAtlas", atlas)
        shader.setFloatUniform("globe", if (globe) 1f else 0f)
        shader.setFloatUniform("imageSize", VOLUME_SIDE.toFloat())
    }

    fun draw(canvas: Canvas, projection: VolumeProjection, levels: Levels, time: Float) {
        val (left, right) = projection.eyes
        shader.setFloatUniform("leftEye", left.x, left.y, left.z)
        shader.setFloatUniform("rightEye", right.x, right.y, right.z)
        shader.setFloatUniform("across", projection.across.x, projection.across.y, projection.across.z)
        shader.setFloatUniform("up", projection.up.x, projection.up.y, projection.up.z)
        shader.setFloatUniform("audio", levels.bass, levels.mid, levels.high, levels.onset)
        shader.setFloatUniform("time", time)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val save = canvas.save()
        canvas.scale(canvas.width.toFloat() / VOLUME_WIDTH, canvas.height.toFloat() / VOLUME_HEIGHT)
        canvas.drawRect(0f, 0f, VOLUME_WIDTH.toFloat(), VOLUME_HEIGHT.toFloat(), paint)
        canvas.restoreToCount(save)
    }
}
