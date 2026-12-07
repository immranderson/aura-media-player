package com.tomdroid.auramediaplayer.cinema

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.tomdroid.auramediaplayer.playerui.SeekBar
import org.junit.Assert.*
import org.junit.Test

class ScrubPinchTest {
    @Test fun hoveredSliderOwnsPressAndDragThroughRelease() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var panel: PlaybackPanelInput
            var height = 0
            var seeks = 0
            var position = 0L
            var captured = false
            scenario.onActivity { activity ->
                panel = PlaybackPanelInput(activity, { true }, {}, { captured = it })
                val compose = ComposeView(activity)
                panel.addView(compose)
                activity.setContentView(panel)
                compose.setContent {
                    Box(Modifier.fillMaxWidth()) {
                        SeekBar(0, 100000, true, 1, { position = it; seeks++ }, Modifier.fillMaxWidth().height(100.dp).onGloballyPositioned { height = it.size.height }, true)
                    }
                }
            }
            val limit = SystemClock.uptimeMillis() + 6000
            while (height == 0 && SystemClock.uptimeMillis() < limit) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                SystemClock.sleep(25)
            }
            assertTrue(height > 0)
            for (id in listOf(0, 1)) {
                var before = 0
                scenario.onActivity { before = seeks }
                val start = SystemClock.uptimeMillis()
                fun send(action: Int, fraction: Float, y: Float) {
                    scenario.onActivity {
                        val coords = MotionEvent.PointerCoords().apply { x = panel.width * fraction; this.y = y; pressure = 1f }
                        val property = MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(property), arrayOf(coords),
                            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                        try {
                            if (action == MotionEvent.ACTION_HOVER_MOVE) panel.dispatchGenericMotionEvent(event)
                            else panel.dispatchTouchEvent(event)
                        } finally { event.recycle() }
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                }
                val aimY = height * .96f
                send(MotionEvent.ACTION_HOVER_MOVE, .31f, aimY)
                send(MotionEvent.ACTION_DOWN, .31f, aimY + 9)
                scenario.onActivity { assertTrue(captured) }
                SystemClock.sleep(1550)
                send(MotionEvent.ACTION_MOVE, .60f, aimY + 20)
                send(MotionEvent.ACTION_MOVE, .78f, aimY + 20)
                send(MotionEvent.ACTION_UP, .78f, aimY + 20)
                scenario.onActivity {
                    assertFalse(captured)
                    assertEquals(before + 1, seeks)
                    assertTrue(position > 65000)
                }
            }
        }
    }
}
