package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.arcore.Anchor
import androidx.xr.arcore.AnchorCreateSuccess
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.AnchorSpace
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Owns the room anchor and reparenting of the shared screen root. */
internal class CinemaRoomAnchor(
    private val session: Session,
    private val root: Entity,
    private val onStateChanged: () -> Unit,
) {
    private val scene = session.scene
    private var anchorSpace: AnchorSpace? = null
    private var closed = false
    var pinned by mutableStateOf(false)
        private set
    var pinning by mutableStateOf(false)
        private set

    @SuppressLint("MissingPermission")
    suspend fun pin(following: Boolean): Boolean {
        if (closed || pinned || pinning || following) return pinned
        pinning = true
        onStateChanged()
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
            if (!tracked || closed) return false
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
            if (!closed) onStateChanged()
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
        onStateChanged()
    }

    fun dispose() {
        closed = true
        anchorSpace?.anchor?.detach()
        anchorSpace = null
    }

    private companion object {
        const val TAG = "AuraScreen"
    }
}
