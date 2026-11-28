package com.allen.vybe

import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Uses the real Choreographer clock, with identical gestures for before/after device measurements. */
class UiSmoothnessTest {
    @Test fun navigationAndScrollingFrameTimes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        foregroundTestApp()
        val samples = Collections.synchronizedList(mutableListOf<Long>())
        val collector = HandlerThread("frame-measurements").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            samples.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION))
        }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                SystemClock.sleep(2000)
                scenario.onActivity { it.window.addOnFrameMetricsAvailableListener(listener, Handler(collector.looper)) }
                repeat(6) {
                    for (tab in listOf(1, 2, 0)) {
                        tapTab(scenario, tab)
                        SystemClock.sleep(350)
                    }
                    swipe(scenario, upward = true)
                    swipe(scenario, upward = false)
                }
                SystemClock.sleep(500)
            } finally {
                scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
                collector.quitSafely(); collector.join(3000)
            }
        }
        val times = synchronized(samples) { samples.sorted().map { it / 1_000_000.0 } }
        assertTrue("Frame measurement requires a visible activity", times.size >= 30)
        fun percentile(p: Double) = times[((times.size - 1) * p).toInt()]
        val result = "frames=${times.size}, medianMs=${percentile(.5)}, p90Ms=${percentile(.9)}, p95Ms=${percentile(.95)}, maxMs=${times.last()}, over16ms=${times.count { it > 16.67 }}, over32ms=${times.count { it > 32 }}"
        Log.i("VYBE_PERFORMANCE", result)
        context.getExternalFilesDir(null)?.resolve("ui-frame-times.txt")?.writeText(result + "\n" + times.joinToString(","))
    }

    private fun tapTab(scenario: ActivityScenario<MainActivity>, tab: Int) {
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            val density = root.resources.displayMetrics.density
            val bottom = root.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
            val x = root.width * (tab * 2 + 1) / 6f
            val y = root.height - bottom - 40 * density
            val time = SystemClock.uptimeMillis()
            dispatch(activity, time, time, MotionEvent.ACTION_DOWN, x, y)
            dispatch(activity, time, time + 30, MotionEvent.ACTION_UP, x, y)
        }
    }

    private fun swipe(scenario: ActivityScenario<MainActivity>, upward: Boolean) {
        val start = SystemClock.uptimeMillis()
        for (step in 0..18) {
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                val fraction = step / 18f
                val y = root.height * if(upward) .68f - .35f * fraction else .33f + .35f * fraction
                dispatch(activity, start, SystemClock.uptimeMillis(), when(step) { 0 -> MotionEvent.ACTION_DOWN; 18 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, root.width / 2f, y)
            }
            SystemClock.sleep(16)
        }
        SystemClock.sleep(250)
    }

    private fun dispatch(activity: MainActivity, down: Long, time: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, time, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
    }
}
