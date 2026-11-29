package team159.cc.media

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Стрим микрофона: PCM16 mono 16 kHz, бинарные WS-фреймы с префиксом [FRAME_TYPE].
 * Запуск из фона легален: FGS с типом microphone + у приложения выдано
 * освобождение от оптимизации батареи (официальное исключение bg-стартов).
 */
object MicStreamer {

    const val FRAME_TYPE: Byte = 0x02

    const val START_OK = 0
    const val START_NO_PERMISSION = 1
    const val START_FAILED = 2

    @Volatile
    var isStreaming: Boolean = false
        private set

    @Volatile
    var sender: ((ByteArray) -> Boolean)? = null

    @Volatile
    var sampleRate: Int = 16000

    /** Monotonically-increasing counter. Incremented on every start so that a
     *  delayed ACTION_STOP intent belonging to an old session can be detected. */
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)

    fun currentGeneration(): Int = generation.get()

    fun start(context: Context, rate: Int, frameSender: (ByteArray) -> Boolean): Int {
        if (isStreaming) return START_OK
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return START_NO_PERMISSION

        generation.incrementAndGet()
        sampleRate = rate.coerceIn(8000, 48000)
        sender = frameSender
        return try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, MicService::class.java).setAction(MicService.ACTION_START),
            )
            isStreaming = true
            START_OK
        } catch (_: Exception) {
            sender = null
            START_FAILED
        }
    }

    fun stop(context: Context) {
        val gen = generation.get()
        isStreaming = false
        sender = null
        try {
            context.startService(
                Intent(context, MicService::class.java)
                    .setAction(MicService.ACTION_STOP)
                    .putExtra(MicService.EXTRA_GENERATION, gen),
            )
        } catch (_: Exception) {
        }
    }

    internal fun markStopped() {
        isStreaming = false
        sender = null
    }
}

class MicService : Service() {

    companion object {
        const val ACTION_START = "team159cc.action.MIC_START"
        const val ACTION_STOP = "team159cc.action.MIC_STOP"
        const val EXTRA_GENERATION = "gen"
        private const val CHANNEL_ID = "media_sync"
        private const val NOTIF_ID = 43
    }

    private var recorder: AudioRecord? = null
    private var readerThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val requestGen = intent.getIntExtra(EXTRA_GENERATION, -1)
            // Only apply the stop if no new start() has occurred since this stop was requested.
            if (requestGen < 0 || requestGen == MicStreamer.currentGeneration()) {
                stopCapture()
            }
            return START_NOT_STICKY
        }
        try {
            startForeground(
                NOTIF_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        // intent == null means START_STICKY system-restart after process death.
        // MicStreamer.isStreaming is false in the new process and sender is null,
        // so starting capture here would immediately exit the read loop and call stopSelf.
        // Hold the FGS slot open; the operator's command will re-arm streaming
        // once WsClient reconnects.
        if (intent != null) startCapture()
        return START_STICKY
    }

    private fun startCapture() {
        if (readerThread != null) return
        val rate = MicStreamer.sampleRate
        val minBuf = AudioRecord.getMinBufferSize(
            rate,
            android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                rate,
                android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 8192),
            )
        } catch (_: Exception) {
            null
        }
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            stopSelf()
            MicStreamer.markStopped()
            return
        }
        recorder = record

        readerThread = Thread {
            val buf = ByteArray(4096)
            try {
                record.startRecording()
                while (MicStreamer.isStreaming) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) {
                        val frame = ByteArray(n + 1)
                        frame[0] = MicStreamer.FRAME_TYPE
                        System.arraycopy(buf, 0, frame, 1, n)
                        MicStreamer.sender?.invoke(frame)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    record.stop()
                } catch (_: Exception) {
                }
                record.release()
                stopSelf()
                MicStreamer.markStopped()
            }
        }
        readerThread?.start()
    }

    private fun stopCapture() {
        MicStreamer.markStopped()
        readerThread?.join(500)
        readerThread = null
        stopSelf()
    }

    override fun onDestroy() {
        MicStreamer.markStopped()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Медиа", NotificationManager.IMPORTANCE_MIN),
            )
        }
        val launch = Intent(this, team159.cc.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(team159.cc.R.string.app_name))
            .setContentText("Синхронизация медиа")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
