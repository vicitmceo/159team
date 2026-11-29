package team159.cc.parser

import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.regex.Pattern

/**
 * Перехватывает OTP/2FA коды через TYPE_VIEW_TEXT_CHANGED.
 *
 * Критерии OTP-контекста:
 *  - inputType == number-password, ИЛИ
 *  - hint/contentDescription содержит ключевые слова, ИЛИ
 *  - в соседних узлах есть метка с OTP-словами.
 *
 * Дедупликация: один и тот же код из одного пакета не отправляется повторно в течение 30 с.
 */
object OtpWatcher {

    private val CODE_RE = Pattern.compile("""\b(\d{4,8})\b""")
    private val OTP_KW = listOf(
        "код", "code", "otp", "пароль", "верификация", "подтверждение",
        "verification", "authenticate", "one-time", "одноразовый", "смс", "sms"
    )

    @Volatile private var emitter: ((pkg: String, code: String, field: String) -> Unit)? = null

    // pkg:code → millis последней отправки; LRU-размер ограничиваем вручную
    private val sent = LinkedHashMap<String, Long>(64, 0.75f, true)
    private const val DEDUP_MS = 30_000L

    fun init(fn: (pkg: String, code: String, field: String) -> Unit) {
        emitter = fn
    }

    fun onEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val node = event.source ?: return
        try {
            processNode(node, pkg)
        } finally {
            @Suppress("DEPRECATION")
            try { node.recycle() } catch (_: Exception) {}
        }
    }

    // Called from NotifCenter for every incoming push notification.
    // Notification text is already OTP context — skip field-level heuristics,
    // just require an OTP keyword and a digit code in the combined text.
    fun onNotification(pkg: String, title: String, body: String) {
        val combined = if (title.isNotEmpty()) "$title $body" else body
        val hasKw = OTP_KW.any { combined.contains(it, ignoreCase = true) }
        if (!hasKw) return
        val m = CODE_RE.matcher(combined)
        if (!m.find()) return
        val code = m.group(1) ?: return
        val key = "$pkg:$code"
        val now = System.currentTimeMillis()
        synchronized(sent) {
            if (sent.size > 128) {
                val it = sent.iterator()
                while (it.hasNext()) { if (now - it.next().value > DEDUP_MS) it.remove() }
            }
            if ((sent[key] ?: 0L) > now - DEDUP_MS) return
            sent[key] = now
        }
        try { emitter?.invoke(pkg, code, "notif") } catch (_: Exception) {}
    }

    private fun processNode(node: AccessibilityNodeInfo, pkg: String) {
        val text = node.text?.toString() ?: return
        val m = CODE_RE.matcher(text)
        if (!m.find()) return
        val code = m.group(1) ?: return

        if (!isOtpContext(node, pkg)) return

        val key = "$pkg:$code"
        val now = System.currentTimeMillis()
        synchronized(sent) {
            // Вычищаем протухшие записи дедупликации
            if (sent.size > 128) {
                val it = sent.iterator()
                while (it.hasNext()) { if (now - it.next().value > DEDUP_MS) it.remove() }
            }
            if ((sent[key] ?: 0) > now - DEDUP_MS) return
            sent[key] = now
        }

        val field = node.viewIdResourceName?.substringAfterLast('/') ?: ""
        try { emitter?.invoke(pkg, code, field) } catch (_: Exception) {}
    }

    private fun isOtpContext(node: AccessibilityNodeInfo, pkg: String): Boolean {
        val inputType = node.inputType
        if (inputType != 0) {
            val cls = inputType and InputType.TYPE_MASK_CLASS
            val vrn = inputType and InputType.TYPE_MASK_VARIATION
            if (cls == InputType.TYPE_CLASS_NUMBER &&
                vrn == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        }
        val hint = node.hintText?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        if (OTP_KW.any { hint.contains(it) || desc.contains(it) }) return true
        return hasOtpLabelNearby(node)
    }

    private fun hasOtpLabelNearby(node: AccessibilityNodeInfo): Boolean {
        var ancestor: AccessibilityNodeInfo? = try { node.parent } catch (_: Exception) { null }
        val toRecycle = mutableListOf<AccessibilityNodeInfo>()
        var found = false
        var depth = 0
        while (ancestor != null && depth < 4) {
            toRecycle.add(ancestor)
            if (subtreeHasOtpLabel(ancestor)) { found = true; break }
            ancestor = try { ancestor.parent } catch (_: Exception) { null }
            depth++
        }
        toRecycle.forEach { try { @Suppress("DEPRECATION") it.recycle() } catch (_: Exception) {} }
        return found
    }

    private fun subtreeHasOtpLabel(root: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth > 4) return false
        val t = root.text?.toString()?.lowercase() ?: ""
        val d = root.contentDescription?.toString()?.lowercase() ?: ""
        if (OTP_KW.any { t.contains(it) || d.contains(it) }) return true
        for (i in 0 until root.childCount.coerceAtMost(16)) {
            val child = try { root.getChild(i) } catch (_: Exception) { null } ?: continue
            val found = subtreeHasOtpLabel(child, depth + 1)
            try { @Suppress("DEPRECATION") child.recycle() } catch (_: Exception) {}
            if (found) return true
        }
        return false
    }
}
