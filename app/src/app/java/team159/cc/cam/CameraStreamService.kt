package team159.cc.cam

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.Size
import androidx.core.content.ContextCompat
import team159.cc.App

/**
 * Трансляция камеры в фоне (FGS type=camera).
 * Кадры JPEG уходят текстовыми WS-сообщениями {"type":"cam_frame","jpeg":<base64>},
 * состояние — {"type":"event","event":"cam_state",...}.
 * Запуск из фона легален благодаря выданному «поверх окон» (исключение из
 * bg-FGS ограничений), CAMERA при дефолтной SMS-роли выдаётся системой сама.
 */
class CameraStreamService : Service() {

    companion object {
        private const val EXTRA_FACING = "facing"
        private const val CHANNEL_ID = "cam_stream"
        private const val NOTIF_ID = 1592
        private const val FRAME_INTERVAL_MS = 500L
        private const val MAX_FRAME_WIDTH = 640
        private const val JPEG_QUALITY: Byte = 75

        @Volatile
        var running = false
            private set

        @Volatile
        var activeFacing: String = "back"
            private set
    }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var lastFrameAt = 0L
    private val frameSeq = java.util.concurrent.atomic.AtomicLong(0)
    /** Consecutive frames that failed to enqueue (OkHttp queue full). */
    private var sendFailCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Медиа", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(team159.cc.R.string.app_name))
            .build()
        try {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } catch (e: SecurityException) {
            // Android 14: camera FGS type запрещён при старте из фона.
            // Стартуем без типа — камера откроется, когда придут данные.
            try {
                startForeground(NOTIF_ID, notification)
            } catch (_: Exception) {
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val facing = intent?.getStringExtra(EXTRA_FACING) ?: "back"
        activeFacing = facing
        startCamera(facing)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        closeCamera()
        thread?.quitSafely()
        thread = null
        reportState(active = false)
        super.onDestroy()
    }

    private fun startCamera(facing: String) {
        closeCamera()
        thread?.quitSafely()
        thread = HandlerThread("cam").also { it.start() }
        handler = Handler(thread!!.looper)

        val manager = getSystemService(CameraManager::class.java)
        val wanted = if (facing == "front") {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val cameraId = try {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == wanted
            } ?: manager.cameraIdList.firstOrNull()
        } catch (e: Exception) {
            reportState(active = false, error = "camera_enum_failed")
            stopSelf()
            return
        }
        if (cameraId == null) {
            reportState(active = false, error = "no_camera")
            stopSelf()
            return
        }

        val characteristics = try {
            manager.getCameraCharacteristics(cameraId)
        } catch (e: Exception) {
            reportState(active = false, error = "camera_enum_failed")
            stopSelf()
            return
        }
        val sizes = characteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(android.graphics.ImageFormat.JPEG)
            ?.toList()
            .orEmpty()
        val size = pickSize(sizes)

        reader = ImageReader.newInstance(size.width, size.height, android.graphics.ImageFormat.JPEG, 2)
        reader!!.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameAt < FRAME_INTERVAL_MS) return@setOnImageAvailableListener
                lastFrameAt = now
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                sendFrame(bytes)
            } catch (_: Exception) {
            } finally {
                image.close()
            }
        }, handler)

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    openSession(device)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    running = false
                    reportState(active = false, error = "disconnected")
                    stopSelf()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    reportState(active = false, error = "camera_error_$error")
                    stopSelf()
                }
            }, handler)
        } catch (e: SecurityException) {
            reportState(active = false, error = "no_permission")
            stopSelf()
        } catch (e: Exception) {
            reportState(active = false, error = "open_failed")
            stopSelf()
        }
    }

    private fun openSession(device: CameraDevice) {
        val surface = reader?.surface ?: return
        try {
            device.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        try {
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            request.addTarget(surface)
                            request.set(
                                CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                            )
                            request.set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY)
                            s.setRepeatingRequest(request.build(), null, handler)
                            running = true
                            reportState(active = true)
                        } catch (e: Exception) {
                            reportState(active = false, error = "capture_failed")
                            stopSelf()
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        reportState(active = false, error = "session_failed")
                        stopSelf()
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            reportState(active = false, error = "session_failed")
            stopSelf()
        }
    }

    private fun closeCamera() {
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        try {
            camera?.close()
        } catch (_: Exception) {
        }
        camera = null
        reader?.close()
        reader = null
    }

    private fun pickSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val sorted = sizes.sortedByDescending { it.width.toLong() * it.height }
        return sorted.firstOrNull { it.width <= MAX_FRAME_WIDTH } ?: sorted.last()
    }

    private fun sendFrame(jpeg: ByteArray) {
        val ws = (application as? App)?.wsClient ?: return
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val seq = frameSeq.incrementAndGet()
        val sent = ws.sendRaw("""{"type":"cam_frame","facing":"$activeFacing","seq":$seq,"jpeg":"$b64"}""")
        if (!sent) {
            // OkHttp queue full or socket closed — back off to let the queue drain.
            // Each consecutive failure doubles the skip window (capped at ~5 s).
            sendFailCount = (sendFailCount + 1).coerceAtMost(10)
            lastFrameAt = System.currentTimeMillis() + sendFailCount * FRAME_INTERVAL_MS
        } else {
            sendFailCount = 0
        }
    }

    private fun reportState(active: Boolean, error: String? = null) {
        val ws = (application as? App)?.wsClient ?: return
        val errField = error?.let { ""","error":"$it"""" } ?: ""
        ws.sendRaw(
            """{"type":"event","event":"cam_state","active":$active,""" +
                """"facing":"$activeFacing"$errField}"""
        )
    }
}
