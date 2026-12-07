package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import kotlin.math.hypot

/** Anchor the primary XR pinch to the last hovered panel pixel, then preserve drag displacement.
 * Compose still owns press, slop, seek, release and cancellation for its actual control.
 */
internal class PlaybackPanelInput(
    context: Context,
    private val interactive: () -> Boolean,
    private val hover: (Boolean) -> Unit,
    private val touch: (Boolean) -> Unit,
) : FrameLayout(context) {
    private data class Pointer(val device: Int, val id: Int, val tool: Int)
    private data class Aim(val x: Float, val y: Float, val exited: Long? = null)
    private val aims = mutableMapOf<Pointer, Aim>()

    private fun pointer(event: MotionEvent) = Pointer(event.deviceId, event.getPointerId(0), event.getToolType(0))
    private var dx = 0f
    private var dy = 0f
    private var holding = false

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (!interactive()) { clear(); return false }
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            val key = pointer(event)
            aims[key]?.let { aims[key] = it.copy(exited = event.eventTime) }
            hover(aims.values.any { it.exited == null })
        } else {
            aims[pointer(event)] = Aim(event.x, event.y)
            hover(true)
        }
        return super.dispatchHoverEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!interactive() && event.actionMasked != MotionEvent.ACTION_CANCEL) { clear(); return false }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val target = aims.remove(pointer(event))
            val exitTime = target?.exited
            dx = 0f
            dy = 0f
            // Android can emit hover-exit immediately before synthesizing the touch.
            if (target != null && (exitTime == null || event.eventTime - exitTime in 0..80) &&
                hypot(target.x - event.x, target.y - event.y) <= 24f * resources.displayMetrics.density) {
                dx = target.x - event.x
                dy = target.y - event.y
            }
            holding = true
            touch(true)
        }
        val adjusted = MotionEvent.obtain(event)
        try {
            adjusted.offsetLocation(dx, dy)
            return super.dispatchTouchEvent(adjusted)
        } finally {
            adjusted.recycle()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) release()
        }
    }

    private fun clear() {
        aims.clear()
        release()
    }

    private fun release() {
        dx = 0f
        dy = 0f
        if (holding) touch(false)
        holding = false
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }
}
