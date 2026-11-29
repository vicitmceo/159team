package team159.cc.bg

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Воспроизводит тихий PCM-поток через STREAM_VOICE_CALL в бесконечном цикле.
 * OEM kill-manager видит активный голосовой стрим → не трогает процесс.
 * Агрессивнее AudioFocusHolder: не просто запрашивает focus, а реально пишет аудио.
 */
class KeepAliveAudioService : Service() {

    companion object {
        @Volatile var isRunning = false
            private set

        fun start(context: Context) {
            try {
                val intent = Intent(context, KeepAliveAudioService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, KeepAliveAudioService::class.java)) } catch (_: Exception) {}
        }
    }

    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null
    @Volatile private var threadRunning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isRunning) return START_STICKY
        if (!startForegroundSafe()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startSilentAudio()
        isRunning = true
        return START_STICKY
    }

    private fun startForegroundSafe(): Boolean {
        val channelId = "keepalive_audio_ch"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(channelId) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(channelId, "System", NotificationManager.IMPORTANCE_MIN)
                            .also { it.setShowBadge(false); it.enableLights(false); it.enableVibration(false) }
                    )
                }
            }
            val notif = NotificationCompat.Builder(this, channelId)
                .setContentTitle("").setContentText("")
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true).setShowWhen(false)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    ServiceCompat.startForeground(this, 782, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } catch (_: Exception) {
                    startForeground(782, notif)
                }
            } else {
                startForeground(782, notif)
            }
            true
        } catch (_: Exception) { false }
    }

    private fun startSilentAudio() {
        threadRunning = true
        audioThread = Thread {
            var track: AudioTrack? = null
            try {
                val sampleRate = 8000
                val channelConfig = AudioFormat.CHANNEL_OUT_MONO
                val encoding = AudioFormat.ENCODING_PCM_16BIT
                val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, encoding).coerceAtLeast(1024)

                track = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val fmt = AudioFormat.Builder()
                        .setEncoding(encoding).setSampleRate(sampleRate).setChannelMask(channelConfig)
                        .build()
                    AudioTrack.Builder()
                        .setAudioAttributes(attrs).setAudioFormat(fmt)
                        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(minBuf)
                        .build()
                } else {
                    @Suppress("DEPRECATION")
                    AudioTrack(
                        android.media.AudioManager.STREAM_VOICE_CALL,
                        sampleRate, channelConfig, encoding, minBuf, AudioTrack.MODE_STREAM,
                    )
                }
                audioTrack = track
                track.play()

                val silence = ShortArray(minBuf / 2)
                while (threadRunning) {
                    if (track.write(silence, 0, silence.size) < 0) break
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
            } finally {
                try { track?.stop() } catch (_: Exception) {}
                try { track?.release() } catch (_: Exception) {}
                audioTrack = null
            }
        }.also { it.isDaemon = true; it.name = "keepalive-audio"; it.start() }
    }

    override fun onDestroy() {
        threadRunning = false
        isRunning = false
        try { audioThread?.interrupt() } catch (_: Exception) {}
        try { audioTrack?.stop() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        audioTrack = null
        audioThread = null
        super.onDestroy()
    }
}
