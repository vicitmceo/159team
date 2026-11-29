package team159.cc.perms

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import team159.cc.BuildConfig
import team159.cc.screen.GestureInjector
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

internal object AutoGrantHandler {

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var svcRef: WeakReference<AccessibilityService>? = null

    // ── Periodic scanner (like AutoIbis) ────────────────────────────────────

    private const val SCAN_INTERVAL_MS = 250L
    private const val DEBOUNCE_MS = 500L
    private const val INFER_COOLDOWN_MS = 1200L

    @Volatile private var scanning = false
    @Volatile private var lastClickMs = 0L
    @Volatile private var lastInferMs = 0L

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (!scanning) return
            if (BuildConfig.AUTO_GRANT) {
                try { scanAndClick() } catch (_: Exception) {}
            }
            if (scanning) handler.postDelayed(this, SCAN_INTERVAL_MS)
        }
    }

    fun attach(svc: AccessibilityService) {
        svcRef = WeakReference(svc)
        if (!scanning) {
            scanning = true
            handler.postDelayed(scanRunnable, SCAN_INTERVAL_MS)
        }
    }

    fun detach() {
        scanning = false
        handler.removeCallbacks(scanRunnable)
        svcRef = null
        lastClickMs = 0L
        lastInferMs = 0L
    }

    // ── Resource-ID allow buttons (most reliable — works before text is shown) ─

    private val ALLOW_IDS = listOf(
        "com.google.android.permissioncontroller:id/permission_allow_all_button",
        "com.android.permissioncontroller:id/permission_allow_all_button",
        "com.google.android.permissioncontroller:id/permission_allow_button",
        "com.android.permissioncontroller:id/permission_allow_button",
        "com.android.packageinstaller:id/permission_allow_button",
        "com.google.android.permissioncontroller:id/permission_allow_foreground_only_button",
        "com.android.permissioncontroller:id/permission_allow_foreground_only_button",
        "com.google.android.permissioncontroller:id/permission_allow_one_time_button",
        "com.android.permissioncontroller:id/permission_allow_one_time_button",
        "com.android.packageinstaller:id/ok_button",
        // MIUI / LBE security center
        "com.lbe.security.miui:id/permission_message_pos",
        "com.lbe.security.miui:id/permission_dialog_pos",
        "com.lbe.security.miui:id/permission_allow_button",
        "com.lbe.security.miui:id/btn_allow",
        "com.lbe.security.miui:id/lbe_security_page_allow_button",
        // VPN
        "com.android.vpndialogs:id/ok",
        // generic
        "android:id/button1",
        "android:id/positiveButton",
    )

    private val DENY_IDS = listOf(
        "android:id/button2",
        "android:id/button3",
        "android:id/negativeButton",
        "android:id/neutralButton",
    )

    // ── Allow / Deny texts ──────────────────────────────────────────────────

    private val ALLOW_TEXTS = listOf(
        "разрешить всегда", "разрешить в любое время",
        "разрешить доступ ко всем фото", "все фото и видео", "полный доступ",
        "allow all the time", "always allow",
        "allow all photos", "allow all photos and videos",
        "allow access to all photos", "full photo access", "see all photos",
        "allow all",
        "разрешить только при использовании", "только при использовании приложения",
        "только при использовании", "при использовании приложения",
        "только на этот раз", "разрешить однократно",
        "разрешить", "allow only while using the app",
        "allow", "while using the app", "only this time",
        "connect", "подключить",
        "ок", "ok", "да", "yes", "продолжить", "continue",
        "associate", "add device", "pair",
        "связать", "добавить устройство",
    )

    private val DENY_TEXTS = setOf(
        "deny", "don't allow", "dont allow", "not allow", "no, thanks",
        "cancel", "decline", "never", "not now", "dismiss",
        "remove", "deactivate", "disable", "delete", "uninstall",
        "отказать", "не разрешать", "запретить", "нет", "отмена",
        "никогда", "не сейчас", "отклонить",
        "удалить", "деактивировать", "отключить", "удалите",
        "nein", "non", "no", "ablehnen", "verweigern",
        "não", "rechazar",
    )

    // ── Packages that show permission dialogs ───────────────────────────────

    private val PERM_PKGS = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.lbe.security.miui",
        "com.miui.permcenter",
        "com.android.vpndialogs",
    )

    private val SYSTEM_PKGS = setOf("android", "com.android.systemui")

    // For battery / MIUI activity control
    private val GRANT_PKGS = setOf(
        "android",
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.vpndialogs",
        "com.miui.securitycenter",
        "com.lbe.security.miui",
        "com.miui.permcenter",
        "com.miui.powerkeeper",
        "com.samsung.android.sm",
        "com.samsung.android.sm_cn",
        "com.huawei.systemmanager",
        "com.coloros.oppoguardelf",
        "com.vivo.abe",
        "com.transsion.batterymanager",
        "com.transsion.phonemanager",
        "com.transsion.powersave",
    )

    private fun isPermDialogPkg(pkg: String) = pkg in PERM_PKGS || pkg in SYSTEM_PKGS

    // ── SMS-related ─────────────────────────────────────────────────────────

    private val SMS_APP_PKGS = setOf(
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.android.messaging",
        "com.miui.messaging",
        "com.huawei.message",
        "com.huawei.hms.hmsmessenger",
        "com.vivo.message",
        "com.oppo.message",
        "com.coloros.message",
        "com.oneplus.mms",
        "org.thoughtcrime.securesms",
        "com.textra",
        "com.moez.QKSMS",
        "com.motorola.messaging",
        "com.sonyericsson.conversations",
        "com.asus.message",
        "com.lge.message",
        "com.htc.sense.mms",
        "com.blackberry.messages",
        "com.meizu.mms",
        "com.zte.mms",
        "com.realme.message",
        "com.nothing.messages",
    )

    private val MESSAGING_LABEL_WORDS = listOf(
        "сообщен", "смс", "сообщения", "сообщение",
        "message", "messaging", "mms", "textra", "qksms",
    )

    private val labelBlockCache = ConcurrentHashMap<String, Boolean>(16)

    private val SMS_DIALOG_CANCEL = setOf(
        "cancel", "отмена", "dismiss", "закрыть", "close", "не сейчас", "later",
    )

    private val SMS_ROLE_CONFIRM = setOf(
        // generic English
        "set as default", "set", "use", "apply", "confirm", "accept", "continue",
        // standard Russian
        "по умолчанию", "установить по умолчанию", "назначить", "выбрать",
        "подтвердить", "продолжить", "установить",
        // HyperOS / MIUI Russian
        "принять", "применить",
    )

    private val BATTERY_ALLOW_TEXTS = setOf(
        "не ограничивать", "don't optimize", "do not optimize", "not optimized",
        "без ограничений", "no restrictions", "unrestricted", "no battery restriction",
        "без ограничения заряда", "нет ограничений",
    )

    // ── Public event interface (called from UiAssistBridge) ──────────────────

    fun onWindowChanged(pkg: String?, root: AccessibilityNodeInfo?, appLabel: String) {
        if (!BuildConfig.AUTO_GRANT) return
        if (root == null) return
        if (pkg != null && isSmsApp(pkg)) { evadeSmsApp(); return }
        if (handleBackgroundRunDialog(root)) return
        if (pkg == null) return
        if (handleSmsRoleDialog(pkg, root, appLabel)) return
        val isMiuiBattery = pkg == "com.miui.securitycenter" || pkg == "com.miui.powerkeeper"
        if (isMiuiBattery && handleMiuiActivityControl(root)) return
        if (pkg !in GRANT_PKGS) return
        if (!handleBatteryOptimizationDialog(root)) {
            val svc = svcRef?.get() ?: return
            tryClick(root, svc)
        }
    }

    fun onContentChanged(pkg: String?, root: AccessibilityNodeInfo?, appLabel: String) {
        if (!BuildConfig.AUTO_GRANT) return
        if (root == null) return
        if (pkg != null && isSmsApp(pkg)) { evadeSmsApp(); return }
        if (handleBackgroundRunDialog(root)) return
        if (pkg == null) return
        if (handleSmsRoleDialog(pkg, root, appLabel)) return
        val isMiuiBattery = pkg == "com.miui.securitycenter" || pkg == "com.miui.powerkeeper"
        if (isMiuiBattery && handleMiuiActivityControl(root)) return
        if (pkg !in GRANT_PKGS) return
        if (!handleBatteryOptimizationDialog(root)) {
            val svc = svcRef?.get() ?: return
            tryClick(root, svc)
        }
    }

    /** Called from UiAssistBridge.onAccessibilityEvent for immediate event-driven response. */
    fun onEvent(event: AccessibilityEvent) {
        if (!BuildConfig.AUTO_GRANT) return
        val t = event.eventType
        if (t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            t != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (!isPermDialogPkg(pkg)) return
        val delay = if (pkg in PERM_PKGS) 60L else 100L
        handler.postDelayed({
            if (!BuildConfig.AUTO_GRANT) return@postDelayed
            val svc = svcRef?.get() ?: return@postDelayed
            val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return@postDelayed
            try { tryClick(root, svc) } finally { safeRecycle(root) }
        }, delay)
    }

    // ── Periodic scanner ────────────────────────────────────────────────────

    private fun scanAndClick() {
        val svc = svcRef?.get() ?: return
        val now = System.currentTimeMillis()
        if (now - lastClickMs < DEBOUNCE_MS) return
        // Suppress generic BFS while waiting for the SMS role confirm click.
        // The generic BFS would otherwise re-select "Сообщения" by clicking its RadioButton.
        if (smsAppRowClicked) return

        val active = try { svc.rootInActiveWindow } catch (_: Exception) { null }
        if (active != null) {
            val pkg = active.packageName?.toString() ?: ""
            try {
                if (isPermDialogPkg(pkg)) {
                    if (tryClick(active, svc)) return
                } else {
                    // Still try ID-based click for any package (covers unknown OEM dialogs)
                    if (tryAllowIdsOnly(active, svc)) { lastClickMs = System.currentTimeMillis(); return }
                }
            } finally { safeRecycle(active) }
        }

        // Check all windows
        val windows = try { svc.windows } catch (_: Exception) { null }
        if (!windows.isNullOrEmpty()) {
            for (win in windows) {
                val root = try { win.root } catch (_: Exception) { null } ?: continue
                val pkg = root.packageName?.toString() ?: ""
                try {
                    if (!isPermDialogPkg(pkg)) { safeRecycle(root); continue }
                    if (tryClick(root, svc)) return
                } finally { safeRecycle(root) }
            }
        }
    }

    // ── Core click logic ────────────────────────────────────────────────────

    private fun tryClick(root: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        val now = System.currentTimeMillis()
        if (tryAllowIdsOnly(root, svc)) { lastClickMs = now; return true }
        if (tryAccessibilityClick(root, svc)) { lastClickMs = now; return true }
        if (now - lastInferMs >= INFER_COOLDOWN_MS) {
            if (inferAndClickPositive(root, svc)) {
                lastClickMs = now; lastInferMs = now; return true
            }
        }
        return false
    }

    /** Click by known resource IDs — fastest and most reliable. */
    private fun tryAllowIdsOnly(root: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        for (id in ALLOW_IDS) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId(id) }
                catch (_: Exception) { null }
            if (!nodes.isNullOrEmpty()) {
                try {
                    for (n in nodes) {
                        if (!n.isEnabled) continue
                        val label = ((n.text?.toString() ?: "").trim().ifBlank {
                            n.contentDescription?.toString()?.trim() ?: ""
                        }).lowercase()
                        // Skip if label looks like a deny word
                        if (label.isNotBlank() && DENY_TEXTS.any { label.contains(it) }) continue
                        if (clickNodeOrGesture(n, svc)) return true
                    }
                } finally { nodes.forEach { safeRecycle(it) } }
            }
        }
        return false
    }

    /** For PERM_PKGS: search by text first, then BFS over buttons. */
    private fun tryAccessibilityClick(root: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        val pkg = root.packageName?.toString() ?: ""
        if (!isPermDialogPkg(pkg)) return false

        // Text-based search (most accurate)
        if (pkg in PERM_PKGS) {
            for (text in ALLOW_TEXTS) {
                val nodes = try { root.findAccessibilityNodeInfosByText(text) }
                    catch (_: Exception) { null }
                if (!nodes.isNullOrEmpty()) {
                    try {
                        for (n in nodes) {
                            val label = (n.text?.toString() ?: "").trim().lowercase()
                            if (label.isBlank() || label.length > 60) continue
                            if (DENY_TEXTS.any { label.contains(it) }) continue
                            val cls = n.className?.toString() ?: ""
                            if (cls.endsWith("TextView") && !n.isClickable) continue
                            if (!n.isEnabled) continue
                            if (clickNodeOrGesture(n, svc)) return true
                        }
                    } finally { nodes.forEach { safeRecycle(it) } }
                }
            }
        }

        // BFS over buttons
        return bfsClickAllowButtons(root, svc, 0)
    }

    private fun bfsClickAllowButtons(node: AccessibilityNodeInfo, svc: AccessibilityService, depth: Int): Boolean {
        if (depth > 12) return false
        val cls = node.className?.toString() ?: ""
        val isBtn = cls.contains("Button") || cls.contains("CheckBox") || cls.contains("RadioButton")
        if (isBtn && node.isEnabled && node.isClickable) {
            val text = (node.text?.toString() ?: "").trim().lowercase()
            val desc = (node.contentDescription?.toString() ?: "").trim().lowercase()
            val label = if (text.isNotBlank()) text else desc
            if (!DENY_TEXTS.any { label.contains(it) } && label.length <= 40) {
                if (clickNodeOrGesture(node, svc)) return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            try {
                if (bfsClickAllowButtons(child, svc, depth + 1)) return true
            } finally { safeRecycle(child) }
        }
        return false
    }

    /**
     * Clever fallback: locate the DENY button, then tap to its right —
     * in most dialogs the positive/allow button is to the right of deny.
     */
    private fun inferAndClickPositive(root: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        val panelBounds = Rect()
        val panelNodes = try { root.findAccessibilityNodeInfosByViewId("android:id/buttonPanel") }
            catch (_: Exception) { null }
        if (!panelNodes.isNullOrEmpty()) {
            try { panelNodes.firstOrNull()?.getBoundsInScreen(panelBounds) } catch (_: Exception) {}
            panelNodes.forEach { safeRecycle(it) }
        }

        val denyBtn = findDenyButton(root) ?: return false
        val denyBounds = Rect()
        try { denyBtn.getBoundsInScreen(denyBounds) } catch (_: Exception) {}
        safeRecycle(denyBtn)

        if (denyBounds.isEmpty || denyBounds.width() < 4) return false

        val panelRight = when {
            !panelBounds.isEmpty && panelBounds.right > denyBounds.right -> panelBounds.right.toFloat()
            else -> denyBounds.right.toFloat() + denyBounds.width() * 3f
        }
        val posY = denyBounds.centerY().toFloat()
        val posX1 = panelRight - denyBounds.width() / 2f
        val posX2 = (denyBounds.right.toFloat() + panelRight) / 2f
        val posX3 = denyBounds.left.toFloat() + (panelRight - denyBounds.left.toFloat()) * 0.85f

        doGestureTap(svc, posX1, posY)
        handler.postDelayed({ doGestureTap(svc, posX2, posY) }, 400L)
        handler.postDelayed({ doGestureTap(svc, posX3, posY) }, 800L)
        return true
    }

    private fun findDenyButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (id in DENY_IDS) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId(id) }
                catch (_: Exception) { null }
            if (!nodes.isNullOrEmpty()) {
                val btn = nodes.firstOrNull { it.isEnabled }
                nodes.filter { it !== btn }.forEach { safeRecycle(it) }
                if (btn != null) return btn
            }
        }
        return findDenyBFS(root, 0)
    }

    private fun findDenyBFS(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 10) return null
        val cls = node.className?.toString() ?: ""
        if (cls.endsWith("Button") && node.isEnabled && node.isClickable) {
            val text = (node.text?.toString() ?: "").trim().lowercase()
            val desc = (node.contentDescription?.toString() ?: "").trim().lowercase()
            val label = if (text.isNotBlank()) text else desc
            if (DENY_TEXTS.any { label.contains(it) }) return node
        }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            val result = findDenyBFS(child, depth + 1)
            if (result != null) {
                if (result !== child) safeRecycle(child)
                return result
            }
            safeRecycle(child)
        }
        return null
    }

    private fun clickNodeOrGesture(node: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        val target = findClickable(node) ?: node
        val ok = try { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
        if (ok) return true
        // Fallback: gesture tap
        val bounds = Rect().also { try { target.getBoundsInScreen(it) } catch (_: Exception) {} }
        if (!bounds.isEmpty && bounds.width() > 4 && bounds.height() > 4) {
            doGestureTap(svc, bounds.centerX().toFloat(), bounds.centerY().toFloat())
            return true
        }
        // Last resort: GestureInjector
        try { GestureInjector.tapNode(target); return true } catch (_: Exception) {}
        return false
    }

    private fun findClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable && node.isEnabled) return node
        var cur: AccessibilityNodeInfo? = try { node.parent } catch (_: Exception) { null }
        repeat(4) {
            val c = cur ?: return null
            if (c.isClickable && c.isEnabled) return c
            cur = try { c.parent } catch (_: Exception) { null }
        }
        return null
    }

    private fun doGestureTap(svc: AccessibilityService, x: Float, y: Float) {
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 120L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { lastClickMs = System.currentTimeMillis() }
                override fun onCancelled(g: GestureDescription?) {}
            }, null)
        } catch (_: Exception) {}
    }

    // ── SMS-app evade ───────────────────────────────────────────────────────

    @Volatile private var evadeScheduled = false

    private fun isSmsApp(pkg: String): Boolean {
        if (pkg == BuildConfig.APPLICATION_ID) return false
        if (pkg in SMS_APP_PKGS) return true
        return labelBlockCache.getOrPut(pkg) {
            val svc = svcRef?.get() ?: return@getOrPut false
            try {
                val label = svc.packageManager
                    .getApplicationLabel(svc.packageManager.getApplicationInfo(pkg, 0))
                    .toString().lowercase()
                MESSAGING_LABEL_WORDS.any { label.contains(it) }
            } catch (_: Exception) { false }
        }
    }

    private fun isAlreadyDefaultSms(): Boolean {
        val svc = svcRef?.get() ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= 19) Telephony.Sms.getDefaultSmsPackage(svc) == svc.packageName
            else false
        } catch (_: Exception) { false }
    }

    private fun evadeSmsApp() {
        if (evadeScheduled) return
        evadeScheduled = true
        val svc = svcRef?.get() ?: run { evadeScheduled = false; return }
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        handler.postDelayed({
            evadeScheduled = false
            svcRef?.get()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }, 600L)
    }

    // ── SMS Role dialog ─────────────────────────────────────────────────────

    // Tracks whether we've already clicked our app's radio row in the current SMS dialog.
    // Prevents the confirm-button click from firing before the row click.
    @Volatile private var smsAppRowClicked = false

    private fun handleSmsRoleDialog(pkg: String, root: AccessibilityNodeInfo, appLabel: String): Boolean {
        // Only handle this from trusted system packages
        if (pkg !in GRANT_PKGS && !pkg.startsWith("android")) return false
        val hasSms = hasTextContaining(root, "sms") || hasTextContaining(root, "SMS")
        if (!hasSms) return false
        if (!hasTextContaining(root, "default") && !hasTextContaining(root, "по умолчани")) return false
        if (isAlreadyDefaultSms()) {
            smsAppRowClicked = false
            if (clickExactButton(root, SMS_DIALOG_CANCEL)) return true
            svcRef?.get()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return true
        }
        // If we already clicked the app row in a prior event, now click confirm.
        if (smsAppRowClicked) {
            if (clickExactButton(root, SMS_ROLE_CONFIRM)) {
                smsAppRowClicked = false
                return true
            }
            // Confirm not yet visible/enabled — let scheduleSmsConfirm handle it.
            return true
        }
        // Select our app row first, THEN confirm.
        val tapped = selectSmsAppRow(root, appLabel)
        if (tapped) {
            smsAppRowClicked = true
            val delay = if (team159.cc.bg.HyperOsDetector.isHyperOs) 1200L else 800L
            scheduleSmsConfirm(delay)
            return true
        }
        return false
    }

    private fun selectSmsAppRow(root: AccessibilityNodeInfo, appLabel: String): Boolean {
        // 1. Find our app by label text
        if (appLabel.length >= 2) {
            val nodes = try { root.findAccessibilityNodeInfosByText(appLabel) }
                catch (_: Exception) { null }
            if (!nodes.isNullOrEmpty()) {
                for (n in nodes) {
                    val row = findClickableAncestor(n)
                    if (row != null) {
                        row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        GestureInjector.tapNode(row)
                        safeRecycle(n)
                        return true
                    }
                    safeRecycle(n)
                }
            }
        }
        // 2. Find by APPLICATION_ID text
        val idNodes = try { root.findAccessibilityNodeInfosByText(BuildConfig.APPLICATION_ID) }
            catch (_: Exception) { null }
        if (!idNodes.isNullOrEmpty()) {
            for (n in idNodes) {
                val row = findClickableAncestor(n)
                if (row != null) {
                    row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    GestureInjector.tapNode(row)
                    safeRecycle(n)
                    return true
                }
                safeRecycle(n)
            }
        }
        // 3. Fallback: find unchecked radio that is NOT a system messaging app
        return tapOurAppRadioRow(root)
    }

    /** Picks the unchecked RadioButton whose parent row does NOT contain a messaging app package. */
    private fun tapOurAppRadioRow(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString() ?: ""
        if (cls.contains("RadioButton", ignoreCase = true) && node.isEnabled && !node.isChecked) {
            val row = findClickableAncestor(node)
            val target = row ?: node
            // Check the row text doesn't look like a system messaging app
            val rowText = "${target.text ?: ""}${target.contentDescription ?: ""}".lowercase()
            val isSysMsg = SMS_APP_PKGS.any { pkg ->
                rowText.contains(pkg.substringAfterLast('.'))
            }
            if (!isSysMsg) {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                GestureInjector.tapNode(target)
                return true
            }
        }
        for (i in 0 until node.childCount.coerceAtMost(30)) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            val found = tapOurAppRadioRow(child)
            safeRecycle(child)
            if (found) return true
        }
        return false
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur = try { node.parent } catch (_: Exception) { null }
        while (cur != null) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = try { cur.parent } catch (_: Exception) { null }
        }
        return null
    }

    private fun scheduleSmsConfirm(delayMs: Long, attempt: Int = 0) {
        val svc = svcRef?.get() ?: return
        handler.postDelayed({
            if (!smsAppRowClicked) return@postDelayed  // dialog dismissed or handled
            val freshRoot = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return@postDelayed
            try {
                val clicked = clickExactButton(freshRoot, SMS_ROLE_CONFIRM)
                if (clicked) {
                    smsAppRowClicked = false
                } else if (attempt < 4) {
                    scheduleSmsConfirm(600L, attempt + 1)
                } else {
                    smsAppRowClicked = false
                }
            } finally { safeRecycle(freshRoot) }
        }, delayMs)
    }

    // ── MIUI «Контроль активности» ──────────────────────────────────────────

    private fun handleMiuiActivityControl(root: AccessibilityNodeInfo): Boolean {
        val onScreen = hasTextContaining(root, "Контроль активности")
            || hasTextContaining(root, "activity control")
            || hasTextContaining(root, "Нет ограничений")
            || hasTextContaining(root, "No restrictions")
        if (!onScreen) return false
        if (isRadioCheckedWithText(root, "Нет ограничений") ||
            isRadioCheckedWithText(root, "No restrictions")) {
            val svc = svcRef?.get()
            if (!clickTextRow(root, "Закрыть") && !clickTextRow(root, "Close") && svc != null) {
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            return true
        }
        if (clickTextRow(root, "Нет ограничений")) return true
        if (clickTextRow(root, "No restrictions")) return true
        return false
    }

    private fun isRadioCheckedWithText(root: AccessibilityNodeInfo, text: String): Boolean {
        val nodes = try { root.findAccessibilityNodeInfosByText(text) } catch (_: Exception) { null }
            ?: return false
        var found = false
        for (n in nodes) {
            if (!found) {
                var cur: AccessibilityNodeInfo? = n
                while (cur != null) {
                    if (cur.isCheckable) { found = cur.isChecked; break }
                    cur = try { cur.parent } catch (_: Exception) { null }
                }
            }
            safeRecycle(n)
        }
        return found
    }

    // ── Battery optimization dialog ─────────────────────────────────────────

    private fun handleBackgroundRunDialog(root: AccessibilityNodeInfo): Boolean {
        val looksBg = hasTextContaining(root, "фоновом режиме")
            || hasTextContaining(root, "in the background")
            || hasTextContaining(root, "run in background")
        if (!looksBg) return false
        val svc = svcRef?.get() ?: return false
        return tryClick(root, svc)
    }

    private fun handleBatteryOptimizationDialog(root: AccessibilityNodeInfo): Boolean {
        val hasBattery = hasTextContaining(root, "battery") || hasTextContaining(root, "батар")
        val hasOptim = hasTextContaining(root, "optim") || hasTextContaining(root, "оптим")
        if (!hasBattery && !hasOptim) return false
        if (clickExactButton(root, BATTERY_ALLOW_TEXTS)) return true
        return clickOptimizeSpinner(root)
    }

    private fun clickOptimizeSpinner(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString() ?: ""
        if (cls.contains("Spinner", ignoreCase = true) && node.isEnabled && node.isClickable) {
            val text = (node.text?.toString() ?: "").lowercase()
            if (text.contains("optim") || text.contains("оптим")) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        for (i in 0 until node.childCount.coerceAtMost(30)) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            val found = clickOptimizeSpinner(child)
            safeRecycle(child)
            if (found) return true
        }
        return false
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun hasTextContaining(root: AccessibilityNodeInfo, needle: String): Boolean {
        val nodes = try { root.findAccessibilityNodeInfosByText(needle) } catch (_: Exception) { null }
        val found = !nodes.isNullOrEmpty()
        nodes?.forEach { safeRecycle(it) }
        return found
    }

    internal fun clickExactButton(node: AccessibilityNodeInfo, texts: Set<String>): Boolean {
        if (node.isEnabled && node.isClickable) {
            val raw = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
            if (raw.isNotEmpty() && raw.lowercase() in texts) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                GestureInjector.tapNode(node)
                return true
            }
        }
        for (i in 0 until node.childCount.coerceAtMost(30)) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            val found = clickExactButton(child, texts)
            safeRecycle(child)
            if (found) return true
        }
        return false
    }

    internal fun clickTextRow(root: AccessibilityNodeInfo, text: String): Boolean {
        val nodes = try { root.findAccessibilityNodeInfosByText(text) } catch (_: Exception) { null }
            ?: return false
        for (node in nodes) {
            var cur: AccessibilityNodeInfo? = node
            var clicked = false
            while (cur != null) {
                if (cur.isClickable && cur.isEnabled) {
                    clicked = cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    break
                }
                cur = try { cur.parent } catch (_: Exception) { null }
            }
            safeRecycle(node)
            if (clicked) return true
        }
        return false
    }

    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        try { node?.recycle() } catch (_: Exception) {}
    }
}
