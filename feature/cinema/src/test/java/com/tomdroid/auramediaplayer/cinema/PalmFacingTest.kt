package com.tomdroid.auramediaplayer.cinema

import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.HandJointType.INDEX_PROXIMAL
import androidx.xr.arcore.HandJointType.INDEX_TIP
import androidx.xr.arcore.HandJointType.LITTLE_PROXIMAL
import androidx.xr.arcore.HandJointType.MIDDLE_PROXIMAL
import androidx.xr.arcore.HandJointType.MIDDLE_TIP
import androidx.xr.arcore.HandJointType.PALM
import androidx.xr.arcore.HandJointType.RING_PROXIMAL
import androidx.xr.arcore.HandJointType.RING_TIP
import androidx.xr.arcore.HandJointType.THUMB_TIP
import androidx.xr.arcore.HandJointType.WRIST
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PalmFacingTest {
    @Test
    fun bothOpenPalmsCanTriggerButTheBackOfAHandCannot() {
        val left = openPalm(side = 1f)
        val right = openPalm(side = -1f)
        assertTrue(isLookingAtPalm(Pose.Identity, left, leftHand = true))
        assertTrue(isLookingAtPalm(Pose.Identity, right, leftHand = false))
        assertFalse(isLookingAtPalm(Pose.Identity, right, leftHand = true))
        assertFalse(isLookingAtPalm(Pose.Identity, left, leftHand = false))
    }

    @Test
    fun lookingAsideOrPinchingDoesNotTrigger() {
        val left = openPalm(side = 1f)
        val lookAside = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, 30f))
        assertFalse(isLookingAtPalm(lookAside, left, leftHand = true))
        val pinching = left + (THUMB_TIP to left.getValue(INDEX_TIP))
        assertFalse(isLookingAtPalm(Pose.Identity, pinching, leftHand = true))
    }

    private fun openPalm(side: Float): Map<HandJointType, Pose> {
        fun point(x: Float, y: Float) = Pose(Vector3(x * side, y, -0.45f))
        return mapOf(
            WRIST to point(0f, -0.05f),
            PALM to point(0f, 0f),
            INDEX_PROXIMAL to point(-0.025f, 0.03f),
            LITTLE_PROXIMAL to point(0.025f, 0.03f),
            MIDDLE_PROXIMAL to point(-0.01f, 0.03f),
            RING_PROXIMAL to point(0.01f, 0.03f),
            INDEX_TIP to point(-0.03f, 0.10f),
            MIDDLE_TIP to point(-0.012f, 0.11f),
            RING_TIP to point(0.01f, 0.10f),
            THUMB_TIP to point(-0.075f, 0.035f),
        )
    }
}
