package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.text.Cue
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SurfaceEntity
import com.tomdroid.auramediaplayer.playback.StereoLayout
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Owns both video outputs and keeps their shape, visibility, and captions in sync. */
internal class CinemaVideoSurface(
    private val session: Session,
    private val root: Entity,
    description: String,
    private val onInput: (InputEvent, Entity) -> Unit,
) {
    val entity = SurfaceEntity.create(session, parent = root).apply { contentDescription = description }
    val surface = entity.getSurface()
    var visible = true
        private set
    var decoderInputAttached = false
        private set
    var curveAvailable by mutableStateOf(true)
        private set
    private var closed = false
    private var flatMeshSize: FloatSize2d? = null
    private var generatedVideo: SurfaceEntity? = null
    private var generatedVisible = false
    private var captions: CaptionLayer? = null
    private var captionCues = emptyList<Cue>()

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
        entity.setEnabled(visible)
        return node
    }

    fun revealGeneratedVideo(node: SurfaceEntity) {
        if (generatedVideo !== node || closed) return
        generatedVisible = true
        node.setEnabled(visible)
        entity.setEnabled(false)
    }

    fun removeGeneratedVideo(node: SurfaceEntity) {
        if (generatedVideo === node) {
            generatedVideo = null
            generatedVisible = false
            if (!closed) entity.setEnabled(visible)
        }
        node.detachFromScene()
    }
    fun show(show: Boolean) {
        visible = show
        captions?.node?.setEnabled(show && captionCues.isNotEmpty())
        entity.setEnabled(show && !generatedVisible)
        generatedVideo?.setEnabled(show && generatedVisible)
    }

    fun applyShape(width: Float, height: Float, scale: Float, geometry: CinemaSurface, curved: Boolean) {
        // On Aura, a mesh inherits the previous quad extents. Keep metric mesh vertices at unit scale.
        if (!curveAvailable) {
            entity.shape = SurfaceEntity.Shape.Quad(FloatSize2d(width * scale, height * scale))
        } else {
            try {
                if (!curved) {
                    // Resizing a flat screen only changes its transform and keeps the decoder surface.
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
                curveAvailable = false
                entity.setScale(1f)
                entity.shape = SurfaceEntity.Shape.Quad(FloatSize2d(width * scale, height * scale))
            }
        }
        generatedVideo?.let { node ->
            if (node.shape != entity.shape) node.shape = entity.shape
            node.setScale(entity.getScale())
        }
    }

    private var appliedStyle: com.tomdroid.auramediaplayer.playback.CaptionStyle? = null

    fun setCaptions(style: com.tomdroid.auramediaplayer.playback.CaptionStyle, cues: List<Cue>, geometry: CinemaSurface, viewDistance: Float) {
        captionCues = cues
        if (cues.isEmpty()) {
            captions?.node?.setEnabled(false)
            return
        }
        val layer = captions ?: CaptionLayer(session, root).also { layer ->
            captions = layer
            layer.node.addComponent(InteractableComponent.create(session) { onInput(it, layer.node) })
        }
        if (style != appliedStyle) { layer.style(style); appliedStyle = style }
        layoutCaptions(geometry, viewDistance)
        layer.drawIfChanged(cues)
        layer.node.setEnabled(visible)
    }

    fun layoutCaptions(geometry: CinemaSurface, viewDistance: Float) {
        val layer = captions ?: return
        val depth = geometry.controlDepth + 0.007f
        val projection = 1f - depth / viewDistance
        layer.layout(geometry.chordWidth * projection, geometry.chordHeight * projection, depth, captionCues)
    }

    fun setStereo(layout: StereoLayout) {
        val mode = if (layout.sideBySide) SurfaceEntity.StereoMode.SIDE_BY_SIDE else SurfaceEntity.StereoMode.MONO
        if (entity.stereoMode != mode) entity.stereoMode = mode
    }

    fun attachDecoderInputFallback() {
        if (!decoderInputAttached) {
            decoderInputAttached = runCatching {
                entity.addComponent(InteractableComponent.create(session) { onInput(it, entity) })
            }.onFailure { Log.w(TAG, "Could not attach decoder surface input", it) }.getOrDefault(false)
        }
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

    fun dispose() {
        closed = true
        captions?.node?.detachFromScene()
        generatedVideo?.let { runCatching { it.setEnabled(false) } }
        entity.detachFromScene()
    }

    private companion object {
        const val TAG = "AuraScreen"
    }
}
