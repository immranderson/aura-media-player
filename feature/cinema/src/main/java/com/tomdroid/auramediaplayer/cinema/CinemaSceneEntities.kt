package com.tomdroid.auramediaplayer.cinema

import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon

internal fun Entity.detachFromScene() {
    try {
        removeAllComponents()
        parent = null
    } catch (closedSession: IllegalStateException) {
        // The Activity can destroy its XR session before Compose disposes the content.
        Log.d("AuraScreen", "XR entity already released during teardown", closedSession)
    }
}

internal fun Entity.useCinemaCirclePointer(session: Session): SpatialPointerComponent? = runCatching {
    val pointer = SpatialPointerComponent.create(session)
    if (addComponent(pointer)) pointer.apply { spatialPointerIcon = SpatialPointerIcon.CIRCLE } else null
}.onFailure { Log.d("AuraScreen", "XR runtime uses the system cursor", it) }.getOrNull()
