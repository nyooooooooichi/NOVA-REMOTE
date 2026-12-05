package com.novalink.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

class RemoteAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun performRemoteGesture(packet: JSONObject) {
        val points = packet.optJSONArray("points") ?: return
        if (points.length() == 0) return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        val path = Path()
        for (i in 0 until points.length()) {
            val point = points.optJSONObject(i) ?: continue
            val x = point.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f) * width
            val y = point.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f) * height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (points.length() == 1) {
            val point = points.optJSONObject(0) ?: return
            val x = point.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f) * width
            val y = point.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f) * height
            path.lineTo(x + 0.5f, y + 0.5f)
        }
        val kind = packet.optString("kind", "tap")
        val requested = packet.optLong("durationMs", 100L)
        val duration = when (kind) {
            "tap" -> 70L
            "longpress" -> max(550L, requested).coerceAtMost(5000L)
            else -> max(80L, requested).coerceAtMost(2500L)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()
        Handler(Looper.getMainLooper()).post {
            dispatchGesture(gesture, null, null)
        }
    }

    companion object {
        @Volatile var instance: RemoteAccessibilityService? = null
            private set

        fun dispatch(packet: JSONObject) {
            instance?.performRemoteGesture(packet)
        }
    }
}
