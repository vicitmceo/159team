package team159.cc.screen

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Инжект тапов через AccessibilityService.dispatchGesture.
 * Координаты приходят нормализованными (0..1) от ширины/высоты экрана.
 * Когда активен [HvncOverlay], оверлей на момент жеста становится
 * not-touchable, чтобы тап ушёл в приложение под ним.
 */
object GestureInjector {

    private val lock = Any()
    private var service: AccessibilityService? = null
    private val handler = Handler(Looper.getMainLooper())

    private const val GESTURE_SAFETY_MS = 300L

    fun attach(service: AccessibilityService) {
        synchronized(lock) { this.service = service }
    }

    fun detach(service: AccessibilityService) {
        synchronized(lock) {
            if (this.service === service) this.service = null
        }
    }

    fun isServiceAvailable(): Boolean = synchronized(lock) { service != null }

    /** Тап в точке (nx, ny), где nx/ny — доли от ширины/высоты дисплея. */
    fun tap(nx: Float, ny: Float) {
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return
        val path = Path().apply {
            val (px, py) = physicalPx(nx, ny) ?: return
            val (maxX, maxY) = physicalPx(1f, 1f) ?: return
            moveTo(px, py)
            lineTo((px + 1f).coerceAtMost(maxX), (py + 1f).coerceAtMost(maxY))
        }
        dispatch(path, durationMs = 60L)
    }

    /** Тап по центру accessibility-ноды (fallback, когда performAction молчит). */
    fun tapNode(node: AccessibilityNodeInfo) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return
        val svc = synchronized(lock) { service } ?: return
        val wm = svc.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val b = wm.currentWindowMetrics.bounds
        tap(rect.centerX().toFloat() / b.width(), rect.centerY().toFloat() / b.height())
    }

    /** Свайп от (x1,y1) до (x2,y2), координаты нормализованные 0..1. */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300L) {
        if (x1 !in 0f..1f || y1 !in 0f..1f || x2 !in 0f..1f || y2 !in 0f..1f) return
        val path = Path().apply {
            val (sx, sy) = physicalPx(x1, y1) ?: return
            val (ex, ey) = physicalPx(x2, y2) ?: return
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        dispatch(path, durationMs = durationMs.coerceIn(50L, 3000L))
    }

    /** Долгое нажатие (~700 мс) в точке (nx, ny). */
    fun longPress(nx: Float, ny: Float) {
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return
        val path = Path().apply {
            val (px, py) = physicalPx(nx, ny) ?: return
            moveTo(px, py)
            lineTo(px + 1f, py)
        }
        dispatch(path, durationMs = 700L)
    }

    // ------------------------------------------------------------------ helpers

    private fun physicalPx(nx: Float, ny: Float): Pair<Float, Float>? {
        val svc = synchronized(lock) { service } ?: return null
        val wm = svc.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
        val b = wm.currentWindowMetrics.bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return null
        return (nx * w).coerceIn(0f, w - 1f) to (ny * h).coerceIn(0f, h - 1f)
    }

    private fun dispatch(path: Path, durationMs: Long) {
        val svc = synchronized(lock) { service } ?: return
        val stroke = android.accessibilityservice.GestureDescription
            .StrokeDescription(path, 0L, durationMs)
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        val hvncActive = HvncOverlay.isActive
        val run = Runnable {
            val dispatched = svc.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(g: android.accessibilityservice.GestureDescription?) {
                        if (hvncActive) HvncOverlay.setTouchable(true)
                    }
                    override fun onCancelled(g: android.accessibilityservice.GestureDescription?) {
                        if (hvncActive) HvncOverlay.setTouchable(true)
                    }
                },
                handler,
            )
            if (hvncActive) {
                if (!dispatched) {
                    // Gesture rejected synchronously — callback will never fire.
                    HvncOverlay.setTouchable(true)
                } else {
                    // Safety-net: restore touchable if callback never fires (OEM bug).
                    handler.postDelayed({ HvncOverlay.setTouchable(true) }, GESTURE_SAFETY_MS)
                }
            }
        }
        if (hvncActive) {
            HvncOverlay.setTouchable(false)
            handler.postDelayed(run, 200)
        } else {
            run.run()
        }
    }
}
