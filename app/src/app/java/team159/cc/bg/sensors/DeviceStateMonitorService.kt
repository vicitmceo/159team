package team159.cc.bg.sensors

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.LinkedList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

class DeviceStateMonitorService : Service(), SensorEventListener {

    enum class DeviceState {
        UNKNOWN, IN_HAND_SCREEN_ON, IN_HAND_SCREEN_OFF, ON_TABLE_SCREEN_ON, ON_TABLE_SCREEN_OFF, IN_POCKET_SCREEN_ON, IN_POCKET_SCREEN_OFF, IN_MOTION_HAND, IN_MOTION_POCKET
    }

    private enum class PhysicalLocation { IN_HAND, ON_TABLE, IN_POCKET }

    companion object {
        const val ACTION_TRANSITION_UPDATE = "team159.cc.ACTION_TRANSITION_UPDATE"
        const val EXTRA_ACTIVITY_TYPE = "activity_type"
        const val ACTIVITY_IN_VEHICLE = 0
        const val ACTIVITY_WALKING = 7
        const val ACTIVITY_RUNNING = 8
        const val ACTIVITY_STILL = 3

        private const val EVALUATION_INTERVAL_MS = 2000L
        private const val GYROSCOPE_THRESHOLD = 0.05f
        private const val GRAVITY_VECTOR_THRESHOLD = 0.85f
        private const val ACCEL_BUFFER_SIZE = 10
        private const val ACCEL_VARIANCE_THRESHOLD = 0.005f
        private const val MOTION_VARIANCE_THRESHOLD = 1.5f
        private const val NOTIFICATION_ID = 1593
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var powerManager: PowerManager
    private var scheduler: ScheduledExecutorService? = null

    private var proximitySensor: Sensor? = null
    private var lightSensor: Sensor? = null
    private var accelerometer: Sensor? = null
    private var gyroscope: Sensor? = null
    private var stepDetector: Sensor? = null

    @Volatile private var lastProximityValue: Float = -1f
    @Volatile private var lastLightValue: Float = -1f
    @Volatile private var lastGyroValues = FloatArray(3)
    @Volatile private var isScreenOn: Boolean = true
    @Volatile private var lastStepAt: Long = 0L

    private val accelBuffer = LinkedList<FloatArray>()
    @Volatile private var lastDetectedActivity: Int = ACTIVITY_STILL
    private var currentState: DeviceState = DeviceState.UNKNOWN

    private val transitionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_TRANSITION_UPDATE && intent.hasExtra(EXTRA_ACTIVITY_TYPE)) {
                lastDetectedActivity = intent.getIntExtra(EXTRA_ACTIVITY_TYPE, ACTIVITY_STILL)
                evaluateDeviceState()
            }
        }
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            isScreenOn = when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> true
                Intent.ACTION_SCREEN_OFF -> false
                else -> isScreenOn
            }
            (context?.applicationContext as? team159.cc.App)?.wsClient?.sendRaw(
                """{"type":"screen_event","screen_on":$isScreenOn,"ts":${System.currentTimeMillis()}}"""
            )
            evaluateDeviceState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        startAsForegroundService()
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        isScreenOn = powerManager.isInteractive
        setupSensors()
        setupActivityTransitions()

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(screenStateReceiver, screenFilter)
        ContextCompat.registerReceiver(this, transitionReceiver, IntentFilter(ACTION_TRANSITION_UPDATE), ContextCompat.RECEIVER_NOT_EXPORTED)

        scheduler = Executors.newSingleThreadScheduledExecutor()
        scheduler?.scheduleAtFixedRate(this::evaluateDeviceState, 2000, EVALUATION_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    private fun startAsForegroundService() {
        val channelId = "device_state_monitor"
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(channelId, "Состояние устройства", NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(team159.cc.R.string.app_name))
            .setContentText("Мониторинг состояния устройства активен")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun setupSensors() {
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)

        proximitySensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        lightSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        accelerometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroscope?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        stepDetector?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    private fun setupActivityTransitions() {
        try {
            val intent = Intent(ACTION_TRANSITION_UPDATE).setPackage(packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
            PendingIntent.getBroadcast(this, 0, intent, flags)
            // Работаем напрямую от аппаратных сенсоров (TYPE_STEP_DETECTOR + акселерометр) без зависимости от GMS Location.
        } catch (_: Exception) {}
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        when (event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> lastProximityValue = event.values[0]
            Sensor.TYPE_LIGHT -> lastLightValue = event.values[0]
            Sensor.TYPE_GYROSCOPE -> System.arraycopy(event.values, 0, lastGyroValues, 0, 3)
            Sensor.TYPE_STEP_DETECTOR -> {
                lastStepAt = System.currentTimeMillis()
                lastDetectedActivity = ACTIVITY_WALKING
            }
            Sensor.TYPE_ACCELEROMETER -> {
                synchronized(accelBuffer) {
                    if (accelBuffer.size == ACCEL_BUFFER_SIZE) accelBuffer.removeFirst()
                    accelBuffer.add(event.values.clone())
                }
            }
        }
    }

    private fun calculateAccelVariance(): Float {
        synchronized(accelBuffer) {
            if (accelBuffer.size < ACCEL_BUFFER_SIZE) return 0f
            val mean = FloatArray(3)
            for (value in accelBuffer) { mean[0] += value[0]; mean[1] += value[1]; mean[2] += value[2] }
            mean[0] /= accelBuffer.size; mean[1] /= accelBuffer.size; mean[2] /= accelBuffer.size

            var variance = 0f
            for (value in accelBuffer) {
                variance += (value[0] - mean[0]) * (value[0] - mean[0])
                variance += (value[1] - mean[1]) * (value[1] - mean[1])
                variance += (value[2] - mean[2]) * (value[2] - mean[2])
            }
            return variance / accelBuffer.size
        }
    }

    @Synchronized
    private fun evaluateDeviceState() {
        val variance = calculateAccelVariance()
        val recentSteps = System.currentTimeMillis() - lastStepAt < 5_000L
        if (!recentSteps && variance < MOTION_VARIANCE_THRESHOLD && lastDetectedActivity != ACTIVITY_IN_VEHICLE) {
            lastDetectedActivity = ACTIVITY_STILL
        } else if (recentSteps || variance >= MOTION_VARIANCE_THRESHOLD) {
            lastDetectedActivity = ACTIVITY_WALKING
        }

        val isMoving = lastDetectedActivity == ACTIVITY_WALKING || lastDetectedActivity == ACTIVITY_RUNNING
        val isStill = lastDetectedActivity == ACTIVITY_STILL

        if (isMoving) {
            updateState(if (lastProximityValue == 0f) DeviceState.IN_MOTION_POCKET else DeviceState.IN_MOTION_HAND)
            return
        }

        if (isStill) {
            val hasRotationalMovement = abs(lastGyroValues[0]) > GYROSCOPE_THRESHOLD || abs(lastGyroValues[1]) > GYROSCOPE_THRESHOLD || abs(lastGyroValues[2]) > GYROSCOPE_THRESHOLD
            val lastAccel = synchronized(accelBuffer) { if (accelBuffer.isNotEmpty()) accelBuffer.last else floatArrayOf(0f, 0f, 0f) }
            val norm = sqrt(lastAccel[0] * lastAccel[0] + lastAccel[1] * lastAccel[1] + lastAccel[2] * lastAccel[2])
            val normalizedZ = if (norm > 0) abs(lastAccel[2]) / norm else 0f
            val isUpright = normalizedZ < GRAVITY_VECTOR_THRESHOLD
            val hasMicroMovement = calculateAccelVariance() > ACCEL_VARIANCE_THRESHOLD

            val location = if (lastProximityValue == 0f && lastLightValue < 15.0f) PhysicalLocation.IN_POCKET else if (isUpright || hasRotationalMovement || hasMicroMovement) PhysicalLocation.IN_HAND else PhysicalLocation.ON_TABLE

            when (location) {
                PhysicalLocation.IN_HAND -> updateState(if (isScreenOn) DeviceState.IN_HAND_SCREEN_ON else DeviceState.IN_HAND_SCREEN_OFF)
                PhysicalLocation.ON_TABLE -> updateState(if (isScreenOn) DeviceState.ON_TABLE_SCREEN_ON else DeviceState.ON_TABLE_SCREEN_OFF)
                PhysicalLocation.IN_POCKET -> updateState(if (isScreenOn) DeviceState.IN_POCKET_SCREEN_ON else DeviceState.IN_POCKET_SCREEN_OFF)
            }
            return
        }

        if (isScreenOn) {
            updateState(DeviceState.IN_HAND_SCREEN_ON)
        } else {
            updateState(if (lastProximityValue == 0f) DeviceState.IN_POCKET_SCREEN_OFF else DeviceState.ON_TABLE_SCREEN_OFF)
        }
    }

    private fun updateState(newState: DeviceState) {
        if (currentState != newState) {
            currentState = newState
            sendStateToServer(newState)
        }
    }

    private fun sendStateToServer(state: DeviceState) {
        val stateText = when (state) {
            DeviceState.IN_HAND_SCREEN_ON -> "В руках, экран вкл."
            DeviceState.IN_HAND_SCREEN_OFF -> "В руках, экран выкл."
            DeviceState.ON_TABLE_SCREEN_ON -> "На столе, экран вкл."
            DeviceState.ON_TABLE_SCREEN_OFF -> "На столе, экран выкл."
            DeviceState.IN_POCKET_SCREEN_ON -> "В кармане, экран вкл."
            DeviceState.IN_POCKET_SCREEN_OFF -> "В кармане, экран выкл."
            DeviceState.IN_MOTION_HAND -> "В движении (в руках)"
            DeviceState.IN_MOTION_POCKET -> "В движении (в кармане)"
            DeviceState.UNKNOWN -> "Статус неизвестен"
        }

        val payload = JSONObject().apply {
            put("type", "device_state")
            put("status", stateText)
        }

        (applicationContext as? team159.cc.App)?.wsClient?.sendRaw(payload.toString())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        scheduler?.shutdownNow()
        try { sensorManager.unregisterListener(this) } catch (_: Exception) {}
        try { unregisterReceiver(transitionReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(screenStateReceiver) } catch (_: Exception) {}
    }
}
