package team159.cc.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Display
import team159.cc.bg.ScreenWaker
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Просмотр экрана через AccessibilityService.takeScreenshot (API 30+).
 * Система троттлит захват до ~3 fps — следующий кадр запрашивается только
 * после ответа на предыдущий и не раньше, чем через [frameIntervalMs].
 * Кадры жмутся в JPEG и уходят бинарными WS-фреймами через [sender].
 */
object ScreenStreamer {

    /** JPEG-кадры уходят сырыми (без префикса) — так ждёт веб-вьювер;
     *  микрофон помечен 0x02 (см. MicStreamer), демux по первому байту. */
    data class Params(
        val fps: Int = 3,
        val quality: Int = 55,
        val maxWidth: Int = 540,
    )

    @Volatile
    var isStreaming: Boolean = false
        private set

    @Volatile
    var params: Params = Params()
        private set

    private val lock = Any()
    private var service: AccessibilityService? = null
    private var sender: ((ByteArray) -> Boolean)? = null
    private var captureInFlight = AtomicBoolean(false)
    private var worker: Executor? = null
    private val safetyHandler = Handler(Looper.getMainLooper())

    private const val HVNC_GAIN = 48
    private const val SCREENSHOT_TIMEOUT_MS = 2_000L
    private const val CAPTURE_SAFETY_MS = 5_000L

    // Поколение захвата: пишется на worker-потоке, читается ещё и с main
    // (страховка-таймаут) — поэтому @Volatile.
    @Volatile
    private var captureSeq = 0L

    private var amplifyBuf: IntArray? = null

    // Детект чёрных кадров: экран погашен → будим устройство (с троттлом).
    private var consecutiveBlack = 0
    private var lastWakeAt = 0L

    /** Вызывается из UiAssistBridge.onServiceConnected — общий сервис доступен. */
    fun attach(service: AccessibilityService) {
        synchronized(lock) { this.service = service }
        captureInFlight.set(false)
    }

    /** Вызывается из UiAssistBridge.onUnbind/onDestroy. */
    fun detach(service: AccessibilityService) {
        synchronized(lock) {
            if (this.service === service) this.service = null
        }
        stop()
    }

    fun isServiceAvailable(): Boolean = synchronized(lock) { service != null }

    fun start(newParams: Params, frameSender: (ByteArray) -> Boolean): Boolean {
        synchronized(lock) {
            if (service == null) return false
            params = newParams
            sender = frameSender
            if (worker == null) worker = Executors.newSingleThreadExecutor()
            isStreaming = true
        }
        scheduleNext(0)
        return true
    }

    fun stop() {
        isStreaming = false
        captureInFlight.set(false)
        synchronized(lock) { sender = null }
    }

    private fun scheduleNext(delayMs: Long) {
        if (!isStreaming) return
        val executor = worker ?: return
        executor.execute {
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@execute
                }
            }
            captureOnce()
        }
    }

    private fun captureOnce() {
        val svc = synchronized(lock) { service }
        if (!isStreaming || svc == null) {
            isStreaming = false
            return
        }
        if (!captureInFlight.compareAndSet(false, true)) return

        // Safety-net: reset flag if the screenshot callback is never delivered.
        // Привязана к поколению: отложенный runnable от старого кадра не должен
        // сбрасывать флаг свежего захвата.
        val seq = ++captureSeq
        safetyHandler.postDelayed({
            if (seq == captureSeq && captureInFlight.compareAndSet(true, false)) {
                scheduleNext(0)
            }
        }, CAPTURE_SAFETY_MS)

        val startedAt = System.currentTimeMillis()
        try {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                worker!!,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        if (seq != captureSeq) {
                            result.hardwareBuffer.close()
                            return
                        }
                        try {
                            encode(result)?.let { frame ->
                                synchronized(lock) { sender }?.invoke(frame)
                            }
                        } catch (_: Exception) {
                        } finally {
                            captureInFlight.set(false)
                            scheduleNext(remainingDelay(startedAt))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (seq != captureSeq) return
                        captureInFlight.set(false)
                        // SCREENSHOT_ERROR_ACCESSIBILITY_BUTTON_UNAVAILABLE и пр. —
                        // не роняем стрим, пробуем дальше.
                        scheduleNext(remainingDelay(startedAt))
                    }
                },
            )
        } catch (_: Exception) {
            captureInFlight.set(false)
            scheduleNext(remainingDelay(startedAt))
        }
    }

    private fun encode(result: AccessibilityService.ScreenshotResult): ByteArray? {
        // wrapHardwareBuffer can return null on emulators with exotic color spaces;
        // fall back to null (sRGB) so we at least get something.
        val hardware = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
            ?: Bitmap.wrapHardwareBuffer(result.hardwareBuffer, null)
        result.hardwareBuffer.close()
        val source = hardware?.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        hardware.recycle()

        val scaled = if (source.width > params.maxWidth) {
            val h = (source.height.toFloat() * params.maxWidth / source.width).toInt()
            Bitmap.createScaledBitmap(source, params.maxWidth, h, true)
        } else {
            source
        }

        // Погашенный/чёрный экран: кадры жмутся в чёрный JPEG, а скелет при этом
        // работает. После серии чёрных кадров будим дисплей (раз в 15 с максимум).
        if (isMostlyBlack(scaled)) {
            consecutiveBlack++
            if (consecutiveBlack >= 6) {
                val now = System.currentTimeMillis()
                if (now - lastWakeAt > 15_000L) {
                    lastWakeAt = now
                    synchronized(lock) { service }?.let { ScreenWaker.wake(it) }
                }
            }
        } else {
            consecutiveBlack = 0
        }

        // HVNC-оверлей (alpha 0.99) оставляет в кадре ~1% реального экрана —
        // усиливаем сигнал до читаемого уровня до JPEG-компрессии.
        val frame = if (HvncOverlay.isActive) {
            try { amplify(scaled) } catch (_: Throwable) { scaled }
        } else {
            scaled
        }

        val out = ByteArrayOutputStream(64 * 1024)
        frame.compress(Bitmap.CompressFormat.JPEG, params.quality, out)
        if (frame !== scaled) frame.recycle()
        if (scaled !== source) scaled.recycle()
        source.recycle()
        return out.toByteArray()
    }

    /** Сэмплирует сетку ~24×24: true, если > 99% точек почти чёрные. */
    private fun isMostlyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val stepX = (w / 24).coerceAtLeast(1)
        val stepY = (h / 24).coerceAtLeast(1)
        var black = 0
        var total = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (maxOf(r, g, b) < 16) black++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && black * 100 / total > 99
    }

    /** Умножает RGB каждого пикселя на [HVNC_GAIN] с насыщением в 255. */
    private fun amplify(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = amplifyBuf?.takeIf { it.size == w * h } ?: IntArray(w * h).also { amplifyBuf = it }
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            val r = ((p shr 16) and 0xFF) * HVNC_GAIN
            val g = ((p shr 8) and 0xFF) * HVNC_GAIN
            val b = (p and 0xFF) * HVNC_GAIN
            px[i] = (0xFF shl 24) or
                ((if (r > 255) 255 else r) shl 16) or
                ((if (g > 255) 255 else g) shl 8) or
                (if (b > 255) 255 else b)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun remainingDelay(startedAt: Long): Long {
        val frameIntervalMs = (1000L / params.fps.coerceIn(1, 3))
        return (frameIntervalMs - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0)
    }
}
