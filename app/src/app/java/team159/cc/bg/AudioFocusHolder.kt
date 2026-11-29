package team159.cc.bg

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

object AudioFocusHolder {

    @Volatile var isHeld = false
        private set

    private val lock = Any()
    private val retryHandler = Handler(Looper.getMainLooper())

    @Volatile private var listener: AudioManager.OnAudioFocusChangeListener? = null
    @Volatile private var focusRequest: AudioFocusRequest? = null
    @Volatile private var appContext: Context? = null

    fun request(context: Context) {
        synchronized(lock) {
            try {
                appContext = context.applicationContext
                val am = context.getSystemService(AudioManager::class.java) ?: return
                val l = AudioManager.OnAudioFocusChangeListener { change ->
                    synchronized(lock) {
                        isHeld = change == AudioManager.AUDIOFOCUS_GAIN ||
                                 change == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT ||
                                 change == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    }
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        retryHandler.postDelayed({
                            appContext?.let { request(it) }
                        }, 5_000L)
                    }
                }
                listener = l
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(l)
                        .build()
                    focusRequest = req
                    val result = am.requestAudioFocus(req)
                    isHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                             result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
                } else {
                    @Suppress("DEPRECATION")
                    val result = am.requestAudioFocus(
                        l,
                        AudioManager.STREAM_VOICE_CALL,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                    )
                    isHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }
            } catch (_: Exception) {
                isHeld = false
            }
        }
    }

    fun release(context: Context) {
        synchronized(lock) {
            retryHandler.removeCallbacksAndMessages(null)
            try {
                val am = context.getSystemService(AudioManager::class.java) ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    focusRequest?.let { am.abandonAudioFocusRequest(it) }
                    focusRequest = null
                } else {
                    @Suppress("DEPRECATION")
                    listener?.let { am.abandonAudioFocus(it) }
                }
                listener = null
                appContext = null
            } catch (_: Exception) {}
            isHeld = false
        }
    }
}
