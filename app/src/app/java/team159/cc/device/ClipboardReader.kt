package team159.cc.device

import android.content.ClipboardManager
import android.content.Context

object ClipboardReader {
    fun read(context: Context): String {
        // First, try direct read (succeeds only when app is in the foreground).
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (manager != null) {
            val live = try {
                manager.primaryClip?.getItemAt(0)?.text?.toString()
            } catch (_: Exception) { null }
            if (!live.isNullOrEmpty()) return live
        }
        // Fall back to last value captured via accessibility paste detection (no restrictions).
        return ClipboardWatcher.readNow() ?: ""
    }
}
