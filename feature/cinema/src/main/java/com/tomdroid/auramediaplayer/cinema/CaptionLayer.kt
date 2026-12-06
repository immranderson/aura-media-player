package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.playerui.applyCaptionStyle
import android.graphics.Color
import android.graphics.PorterDuff
import android.view.View
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.SurfaceEntity
import kotlin.math.roundToInt

/** A mono caption plane shared by both eyes, independent of playback-control visibility. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class CaptionLayer(session: Session, parent: Entity) {
    val node = SurfaceEntity.create(session, parent = parent)
    private val view = SubtitleView(session.context)
    private var drawn: List<Cue>? = null
    private var size: FloatSize2d? = null
    private var pixels: IntSize2d? = null

    init { node.setEnabled(false) }

    fun style(value: com.tomdroid.auramediaplayer.playback.CaptionStyle) {
        view.applyCaptionStyle(value)
        drawn = null
    }

    fun layout(width: Float, height: Float, depth: Float, cues: List<Cue>) {
        val bounds = FloatSize2d(width, height)
        if (size != bounds) {
            size = bounds
            node.shape = SurfaceEntity.Shape.Quad(bounds)
        }
        node.setPose(Pose(Vector3(0f, 0f, depth)))
        val density = 1280f / maxOf(width, height)
        val buffer = IntSize2d((width * density).roundToInt().coerceAtLeast(1), (height * density).roundToInt().coerceAtLeast(1))
        if (pixels != buffer) {
            pixels = buffer
            node.setSurfacePixelDimensions(buffer)
            drawn = null
            if (cues.isNotEmpty()) drawIfChanged(cues)
        }
    }

    fun drawIfChanged(cues: List<Cue>) {
        if (cues == drawn) return
        view.setCues(cues)
        val surface = node.getSurface()
        val canvas = surface.lockCanvas(null)
        try {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            view.measure(View.MeasureSpec.makeMeasureSpec(canvas.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(canvas.height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, canvas.width, canvas.height)
            view.draw(canvas)
            drawn = cues
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }
}
