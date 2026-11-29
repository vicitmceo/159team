package team159.cc.device

import android.content.Context

object ClipboardWatcher {

    @Volatile private var emitter: ((text: String) -> Unit)? = null

    // Last value captured via accessibility paste detection.
    // Populated by UiAssistBridge → onPastedText(); never via primaryClip
    // (Android 12+ denies background primaryClip access for non-focused processes).
    @Volatile private var lastEmitted: String? = null
    @Volatile private var lastEmittedTime: Long = 0L

    fun init(fn: (text: String) -> Unit) {
        emitter = fn
    }

    // Called from UiAssistBridge.onServiceConnected — kept for API compatibility,
    // but no listener is registered because primaryClip reads from a background
    // OnPrimaryClipChangedListener are denied on Android 12+ and produce logspam.
    @Suppress("UNUSED_PARAMETER")
    fun attach(context: Context) {}

    // Called from UiAssistBridge when TYPE_VIEW_TEXT_CHANGED detects a large insertion
    // (paste) in a focused field.  This works on all Android versions.
    fun onPastedText(text: String) {
        emit(text)
    }

    // Returns the last clipboard text captured via the accessibility paste path.
    // Used by ClipboardReader for manual read_clipboard commands.
    fun readNow(): String? = lastEmitted

    private fun emit(text: String) {
        if (text.isEmpty()) return
        val now = System.currentTimeMillis()
        if (text == lastEmitted && (now - lastEmittedTime) < 500L) return
        lastEmitted = text
        lastEmittedTime = now
        emitter?.invoke(text)
    }

    fun detach() {
        lastEmitted = null
        emitter = null
    }
}
