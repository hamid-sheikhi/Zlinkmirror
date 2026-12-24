package ir.zlinkmirror.touch

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import ir.zlinkmirror.protocol.TouchEvent
import ir.zlinkmirror.util.AppLog

class ZLinkTouchService : AccessibilityService() {

    companion object {
        @Volatile var instance: ZLinkTouchService? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var lastX = 0f
    private var lastY = 0f
    private var busy = false
    private var pendingUp = false
    private var pendingX = 0f
    private var pendingY = 0f
    private var hasPendingMove = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppLog.add("Touch service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        resetGesture()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        resetGesture()
        super.onDestroy()
    }

    fun handleRemoteTouch(ev: TouchEvent, phoneW: Int, phoneH: Int, touchMode: Int) {
        val (mx, my) = mapCoords(ev.x, ev.y, phoneW, phoneH, touchMode)
        mainHandler.post {
            if (ev.isDown) {
                if (activeStroke == null && !busy) {
                    startStroke(mx, my)
                } else {
                    pendingX = mx
                    pendingY = my
                    hasPendingMove = true
                }
            } else {
                if (activeStroke != null && !busy) {
                    finishStroke(mx, my)
                } else if (activeStroke != null) {
                    pendingX = mx
                    pendingY = my
                    pendingUp = true
                }
            }
        }
    }

    private fun mapCoords(rawX: Int, rawY: Int, phoneW: Int, phoneH: Int, mode: Int): Pair<Float, Float> {
        val x = rawX.coerceIn(0, phoneW - 1).toFloat()
        val y = rawY.coerceIn(0, phoneH - 1).toFloat()
        return when (mode) {
            1 -> (phoneH - 1 - y) to x
            2 -> y to (phoneW - 1 - x)
            else -> x to y
        }
    }

    private fun startStroke(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 40L, true)
        lastX = x
        lastY = y
        activeStroke = stroke
        dispatch(stroke)
    }

    private fun continueStrokeTo(x: Float, y: Float, willContinue: Boolean) {
        val prev = activeStroke ?: return
        val path = Path().apply { moveTo(lastX, lastY); lineTo(x, y) }
        val next = try {
            prev.continueStroke(path, 0L, if (willContinue) 40L else 12L, willContinue)
        } catch (_: IllegalArgumentException) {
            resetGesture()
            return
        }
        lastX = x
        lastY = y
        activeStroke = if (willContinue) next else null
        dispatch(next)
    }

    private fun finishStroke(x: Float, y: Float) {
        continueStrokeTo(x, y, false)
    }

    private fun dispatch(stroke: GestureDescription.StrokeDescription) {
        busy = true
        val desc = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(desc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                busy = false
                if (pendingUp) {
                    val ux = pendingX
                    val uy = pendingY
                    pendingUp = false
                    hasPendingMove = false
                    finishStroke(ux, uy)
                } else if (hasPendingMove && activeStroke != null) {
                    val mx = pendingX
                    val my = pendingY
                    hasPendingMove = false
                    continueStrokeTo(mx, my, true)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                resetGesture()
            }
        }, mainHandler)

        if (!ok) resetGesture()
    }

    private fun resetGesture() {
        busy = false
        activeStroke = null
        pendingUp = false
        hasPendingMove = false
    }
}