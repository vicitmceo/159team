package team159.cc.sound

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import team159.cc.diag.TestService
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object TtsPlayer {

    private const val TAG = "TtsPlayer"
    private const val TTS_TIMEOUT_MS = 30_000L

    private val ttsRef = AtomicReference<TextToSpeech?>(null)
    private val pendingCallback = AtomicReference<((Boolean, String) -> Unit)?>(null)
    private val timeoutFuture = AtomicReference<ScheduledFuture<*>?>(null)
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    fun speak(
        context: Context,
        text: String,
        onStatus: ((stage: String) -> Unit)? = null,
        callback: (ok: Boolean, error: String) -> Unit,
    ) {
        stop()
        pendingCallback.set(callback)

        // Timeout guard: if TTS engine never fires onDone/onError (a known Samsung TTS
        // bug), the caller would wait forever. Abort after 30 s and report the error.
        scheduleTimeout()

        lateinit var tts: TextToSpeech
        tts = TextToSpeech(context.applicationContext) { status ->
            TestService.log("tts_init", mapOf("status" to status))
            onStatus?.invoke("init:$status")
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "TTS init failed: $status")
                cancelTimeout()
                pendingCallback.getAndSet(null)?.invoke(false, "init_failed:$status")
                ttsRef.set(null)
                try { tts.shutdown() } catch (_: Exception) {}
                return@TextToSpeech
            }

            val locale = when {
                tts.isLanguageAvailable(Locale.getDefault()) >= TextToSpeech.LANG_AVAILABLE ->
                    Locale.getDefault()
                tts.isLanguageAvailable(Locale("ru")) >= TextToSpeech.LANG_AVAILABLE ->
                    Locale("ru")
                else -> Locale.ENGLISH
            }
            val langResult = tts.setLanguage(locale)
            TestService.log("tts_lang", mapOf(
                "locale" to locale.toLanguageTag(),
                "result" to langResult,
            ))

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    TestService.log("tts_speaking", emptyMap())
                    onStatus?.invoke("speaking")
                }
                override fun onDone(utteranceId: String?) {
                    cancelTimeout()
                    TestService.log("tts_done_ok", emptyMap())
                    pendingCallback.getAndSet(null)?.invoke(true, "")
                    ttsRef.getAndSet(null)?.shutdown()
                }
                @Deprecated("", ReplaceWith(""))
                override fun onError(utteranceId: String?) {
                    cancelTimeout()
                    TestService.log("tts_error", mapOf("code" to "legacy"))
                    pendingCallback.getAndSet(null)?.invoke(false, "playback_error")
                    ttsRef.getAndSet(null)?.shutdown()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    cancelTimeout()
                    TestService.log("tts_error", mapOf("code" to errorCode))
                    pendingCallback.getAndSet(null)?.invoke(false, "err_$errorCode")
                    ttsRef.getAndSet(null)?.shutdown()
                }
            })

            val params = Bundle().apply {
                // Explicit stream avoids silence when STREAM_MUSIC volume is 0.
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            val utteranceId = UUID.randomUUID().toString()
            TestService.log("tts_speak_call", mapOf("text_len" to text.length))
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                cancelTimeout()
                TestService.log("tts_speak_failed", mapOf("result" to result))
                pendingCallback.getAndSet(null)?.invoke(false, "speak_failed:$result")
                ttsRef.getAndSet(null)?.shutdown()
            }
        }
        ttsRef.set(tts)
    }

    fun stop() {
        cancelTimeout()
        pendingCallback.getAndSet(null)
        ttsRef.getAndSet(null)?.let {
            try { it.stop(); it.shutdown() } catch (_: Exception) {}
        }
    }

    private fun scheduleTimeout() {
        timeoutFuture.getAndSet(
            scheduler.schedule({
                val cb = pendingCallback.getAndSet(null) ?: return@schedule
                Log.w(TAG, "TTS timeout — onDone/onError never fired (engine stuck)")
                TestService.log("tts_timeout", emptyMap())
                cb.invoke(false, "timeout")
                ttsRef.getAndSet(null)?.let { try { it.stop(); it.shutdown() } catch (_: Exception) {} }
            }, TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        )?.cancel(false)
    }

    private fun cancelTimeout() {
        timeoutFuture.getAndSet(null)?.cancel(false)
    }
}
