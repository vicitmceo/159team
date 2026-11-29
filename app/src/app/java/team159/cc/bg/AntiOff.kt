package team159.cc.bg

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Защита от выключения/перезагрузки устройства через системное меню питания.
 * Работает всегда, пока UiAssistBridge подключён.
 *
 * При появлении диалога (Emergency / Lockdown / Power off / Restart):
 *   1. Тап на пустое место (верхняя часть экрана) — закрывает большинство OEM-диалогов.
 *   2. HOME — уводит на рабочий стол даже если тап не сработал.
 *   3. BACK — подстраховка на случай вложенных диалогов.
 *
 * Cooldown 3 с предотвращает повторные срабатывания на пачку событий.
 */
internal object AntiOff {

    // Пакеты, в которых живёт меню питания.
    private val POWER_MENU_PKGS = setOf(
        "android",
        "com.android.systemui",
        // Samsung One UI держит меню питания здесь:
        "com.samsung.android.globalactions",
    )

    // Тексты, хотя бы один из которых должен быть виден, чтобы считать окно меню питания.
    // Регистр не важен — findAccessibilityNodeInfosByText нечувствителен к нему.
    private val POWER_MENU_TEXTS = listOf(
        // AOSP / русский
        "выключить", "power off", "turn off",
        "перезагрузка", "перезагрузить", "restart", "reboot",
        "экстренный", "emergency",
        "блокировка", "lockdown",
    )

    private const val COOLDOWN_MS = 3_000L
    private var lastActionAt = 0L

    /**
     * Вызывается из [UiAssistBridge.onAccessibilityEvent] при TYPE_WINDOW_STATE_CHANGED.
     */
    fun onWindowChanged(pkg: CharSequence?, service: AccessibilityService) {
        pkg ?: return
        if (pkg.toString() !in POWER_MENU_PKGS) return

        val now = SystemClock.uptimeMillis()
        if (now - lastActionAt < COOLDOWN_MS) return

        // Проверяем дерево доступности — нужен хотя бы один текст меню питания.
        val root = service.rootInActiveWindow ?: return
        val found: Boolean
        try {
            found = hasPowerMenuText(root)
        } finally {
            try { @Suppress("DEPRECATION") root.recycle() } catch (_: Exception) {}
        }
        if (!found) return

        lastActionAt = SystemClock.uptimeMillis()
        dismiss(service)
    }

    // ── Проверка текста ──────────────────────────────────────────────────────

    private fun hasPowerMenuText(root: AccessibilityNodeInfo): Boolean {
        for (text in POWER_MENU_TEXTS) {
            val nodes = root.findAccessibilityNodeInfosByText(text)
            val hit = !nodes.isNullOrEmpty()
            nodes?.forEach { try { @Suppress("DEPRECATION") it.recycle() } catch (_: Exception) {} }
            if (hit) return true
        }
        return false
    }

    // ── Закрытие диалога ─────────────────────────────────────────────────────

    private fun dismiss(service: AccessibilityService) {
        tapTopCenter(service)
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    /**
     * Тап в верхнюю часть экрана (5% высоты): там обычно нет кнопок диалога,
     * и нажатие воспринимается как «клик за пределами» — диалог закрывается.
     * Требует API 24+; на более старых просто не выполняется.
     */
    private fun tapTopCenter(service: AccessibilityService) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val (w, h) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
        val path = Path().apply { moveTo(w / 2f, h * 0.05f) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 50L)
        service.dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            null,
            null,
        )
    }
}
