package com.novalink.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject
import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

class RemoteAccessibilityService : AccessibilityService() {
    private data class ActiveStroke(
        var stroke: GestureDescription.StrokeDescription? = null,
        var lastX: Float,
        var lastY: Float,
        val pending: ArrayDeque<PointF> = ArrayDeque(),
        var ending: Boolean = false,
        var dispatching: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeStroke: ActiveStroke? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        finishActiveStroke()
    }

    override fun onDestroy() {
        finishActiveStroke()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun screenSize(): Pair<Float, Float> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels.toFloat() to metrics.heightPixels.toFloat()
    }

    private fun pointFrom(json: JSONObject, width: Float, height: Float): PointF {
        val x = json.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f) * width
        val y = json.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f) * height
        return PointF(x, y)
    }

    private fun handlePacket(packet: JSONObject) {
        when (packet.optString("type")) {
            "gesture:start" -> {
                finishActiveStroke()
                val json = packet.optJSONObject("point") ?: return
                val (width, height) = screenSize()
                val point = pointFrom(json, width, height)
                activeStroke = ActiveStroke(lastX = point.x, lastY = point.y)
            }
            "gesture:move", "gesture:end" -> {
                val state = activeStroke ?: return
                val (width, height) = screenSize()
                val points = packet.optJSONArray("points")
                if (points != null) {
                    for (i in 0 until points.length()) {
                        val item = points.optJSONObject(i) ?: continue
                        state.pending.addLast(pointFrom(item, width, height))
                    }
                }
                if (packet.optString("type") == "gesture:end") state.ending = true
                pumpStroke(state)
            }
            "gesture" -> performSingleGesture(packet)
        }
    }

    private fun pumpStroke(state: ActiveStroke) {
        if (activeStroke !== state || state.dispatching) return
        if (state.pending.isEmpty() && !state.ending) return

        val segment = ArrayList<PointF>(16)
        while (state.pending.isNotEmpty() && segment.size < 16) {
            segment.add(state.pending.removeFirst())
        }
        val isFinal = state.ending && state.pending.isEmpty()
        val path = Path().apply {
            moveTo(state.lastX, state.lastY)
            if (segment.isEmpty()) {
                lineTo(state.lastX + 0.5f, state.lastY + 0.5f)
            } else {
                segment.forEach { lineTo(it.x, it.y) }
            }
        }
        val duration = max(16L, min(48L, segment.size * 16L))
        val nextStroke = try {
            val previous = state.stroke
            if (previous == null) {
                GestureDescription.StrokeDescription(path, 0L, duration, !isFinal)
            } else {
                previous.continueStroke(path, 0L, duration, !isFinal)
            }
        } catch (_: Exception) {
            activeStroke = null
            return
        }

        state.dispatching = true
        val accepted = dispatchGesture(
            GestureDescription.Builder().addStroke(nextStroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    state.dispatching = false
                    state.stroke = nextStroke
                    if (segment.isNotEmpty()) {
                        state.lastX = segment.last().x
                        state.lastY = segment.last().y
                    }
                    if (isFinal) {
                        if (activeStroke === state) activeStroke = null
                    } else {
                        pumpStroke(state)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    state.dispatching = false
                    if (activeStroke === state) activeStroke = null
                }
            },
            mainHandler
        )
        if (!accepted) {
            state.dispatching = false
            if (activeStroke === state) activeStroke = null
        }
    }

    private fun finishActiveStroke() {
        val state = activeStroke ?: return
        state.ending = true
        pumpStroke(state)
    }

    private fun performSingleGesture(packet: JSONObject) {
        val points = packet.optJSONArray("points") ?: return
        if (points.length() == 0) return
        val (width, height) = screenSize()
        val path = Path()
        var first: PointF? = null
        var last: PointF? = null
        for (i in 0 until points.length()) {
            val json = points.optJSONObject(i) ?: continue
            val point = pointFrom(json, width, height)
            if (first == null) {
                first = point
                path.moveTo(point.x, point.y)
            } else {
                path.lineTo(point.x, point.y)
            }
            last = point
        }
        if (first == null || last == null) return
        if (points.length() == 1) path.lineTo(last.x + 0.5f, last.y + 0.5f)

        val kind = packet.optString("kind", "tap")
        val requested = packet.optLong("durationMs", 100L)
        val duration = when (kind) {
            "tap" -> 70L
            "longpress" -> max(550L, requested).coerceAtMost(5000L)
            else -> max(70L, min(220L, requested / 3L))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()
        dispatchGesture(gesture, null, mainHandler)
    }

    companion object {
        @Volatile var instance: RemoteAccessibilityService? = null
            private set

        fun dispatch(packet: JSONObject) {
            instance?.mainHandler?.post { instance?.handlePacket(packet) }
        }

        fun cancelGesture() {
            instance?.mainHandler?.post { instance?.finishActiveStroke() }
        }
    }
}