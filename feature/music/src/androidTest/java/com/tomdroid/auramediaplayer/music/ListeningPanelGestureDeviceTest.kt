package com.tomdroid.auramediaplayer.music

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListeningPanelGestureDeviceTest {
    @Test
    fun backgroundTapsToggleControlsAndChildButtonsKeepTheirOwnPresses() {
        val capabilities = ListeningCapabilities(hasSession = true, fullSpaceAvailable = true, spatialUi = true)
        val state = mutableStateOf(reduceListening(ListeningState(), ListeningIntent.ShowListening(capabilities)).state)
        var activations = 0
        fun toggle() { state.value = reduceListening(state.value, ListeningIntent.ToggleControls).state }

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    if (state.value.presentation.controlsVisible) {
                        Box(Modifier.fillMaxSize().listeningPanelGesture(onToggle = ::toggle)) {
                            Box(Modifier.size(100.dp).clickable { activations++ })
                        }
                    } else {
                        HiddenListeningControls(zoom = 1f, onZoom = {}, onToggle = ::toggle)
                    }
                }
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()

            scenario.onActivity {
                val content = it.findViewById<View>(android.R.id.content)
                content.tap(20f, 20f)
                assertEquals(1, activations)
                assertTrue(state.value.presentation.controlsVisible)
                content.tap(content.width * .8f, content.height * .8f)
                assertFalse(state.value.presentation.controlsVisible)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val content = it.findViewById<View>(android.R.id.content)
                content.tap(content.width * .8f, content.height * .8f)
                assertTrue(state.value.presentation.controlsVisible)
                assertEquals(1, activations)
            }
        }
    }

    private fun View.tap(x: Float, y: Float) {
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }
}
