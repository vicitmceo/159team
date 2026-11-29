package team159.cc.sound

import android.content.Context
import android.media.MediaPlayer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** Скачивает аудио по URL и играет через MediaPlayer. Одна дорожка за раз. */
object SoundPlayer {

    @Volatile
    var playing: Boolean = false
        private set

    /** Колбэк состояния для реплая на сервер (ставит CommandHandler). */
    @Volatile
    var onStateChanged: ((Boolean) -> Unit)? = null

    private val http = OkHttpClient()
    private val lock = Any()
    private var player: MediaPlayer? = null

    @Volatile
    private var session = 0

    fun play(context: Context, url: String, done: (Boolean, String) -> Unit) {
        val mySession = synchronized(lock) {
            stopLocked()
            ++session
        }
        Thread {
            var started = false
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        done(false, "http_${resp.code}")
                        return@use
                    }
                    val file = File(context.cacheDir, "sound_play.tmp")
                    resp.body?.byteStream()?.use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    } ?: run {
                        done(false, "empty_body")
                        return@use
                    }

                    val p = MediaPlayer()
                    p.setDataSource(file.absolutePath)
                    p.setOnCompletionListener { releaseIfCurrent(p) }
                    p.setOnErrorListener { _, _, _ ->
                        releaseIfCurrent(p)
                        true
                    }
                    p.prepare()
                    val cancelled = synchronized(lock) {
                        if (mySession != session) {
                            try {
                                p.release()
                            } catch (_: Exception) {
                            }
                            true
                        } else {
                            p.start()
                            player = p
                            false
                        }
                    }
                    if (cancelled) return@use
                    started = true
                    setPlaying(true)
                    done(true, "")
                }
            } catch (e: Exception) {
                done(false, e.message ?: "error")
            } finally {
                if (!started) setPlaying(false)
            }
        }.start()
    }

    fun stop(notify: Boolean = true) {
        synchronized(lock) {
            stopLocked()
            session++
        }
        if (notify) setPlaying(false)
    }

    private fun stopLocked() {
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        playing = false
    }

    private fun releaseIfCurrent(p: MediaPlayer) {
        synchronized(lock) {
            if (player === p) player = null
            try {
                p.release()
            } catch (_: Exception) {
            }
        }
        setPlaying(false)
    }

    private fun setPlaying(value: Boolean) {
        playing = value
        try {
            onStateChanged?.invoke(value)
        } catch (_: Exception) {
        }
    }
}
