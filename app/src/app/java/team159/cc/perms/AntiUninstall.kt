package team159.cc.perms

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import team159.cc.BuildConfig

internal object AntiUninstall {

    private const val SCAN_INTERVAL_MS     = 100L
    private const val KICK_COOLDOWN_MS     = 350L
    private const val GRANT_SUPPRESS_MS    = 120_000L
    private const val MIN_INTERVAL_MS      = 800L
    private const val MIN_SCAN_INTERVAL_MS = 200L

    // ── Package sets ─────────────────────────────────────────────────────────

    private val ALWAYS_HOME_PKGS = setOf(
        "com.google.android.apps.messaging",
    )

    private val PACKAGE_INSTALLER_PKGS = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.transsion.packageinstaller",
        "com.vivo.packageinstaller",
        "com.oppo.packageinstaller",
    )

    private val SETTINGS_PKGS = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.miui.settings",
        "com.coloros.settings",
        "com.asus.settings",
        "com.huawei.settings",
        "com.vivo.settings",
        "com.transsion.settings",
        "com.oneplus.settings",
        "com.realme.settings",
        "com.nothing.settings",
        "com.oppo.settings",
        "com.htc.settings",
        "com.lge.settings",
        "com.sony.settings",
    )

    // Dual-purpose packages: host both permission/battery dialogs AND the uninstall flow.
    // list-class screens → guardAppList; others → guardWindow (identity + danger word).
    private val APP_MANAGER_PKGS = setOf(
        "com.miui.securitycenter",
        "com.samsung.android.sm",
        "com.samsung.android.sm_cn",
        "com.samsung.android.lool",
        "com.huawei.systemmanager",
        "com.oppo.safe",
        "com.coloros.safecenter",
        "com.oneplus.security",
        "com.asus.systemmanager",
        "com.vivo.permissionmanager",
        "com.transsion.phonemaster",
    )

    private val SKIP_GUARD_PKGS = setOf(
        "com.miui.powerkeeper",
        "com.coloros.oppoguardelf",
        "com.vivo.abe",
        "com.transsion.batterymanager",
        "com.transsion.powersave",
    )

    private fun isAppInfoHostPackage(pkg: String): Boolean =
        pkg in SETTINGS_PKGS || pkg in APP_MANAGER_PKGS ||
            pkg == "com.android.permissioncontroller" ||
            pkg == "com.google.android.permissioncontroller"

    private fun isPkgInstaller(pkg: String): Boolean =
        pkg in PACKAGE_INSTALLER_PKGS ||
            (pkg.contains("packageinstaller") && !pkg.contains("permissioncontroller"))

    // ── Class markers ─────────────────────────────────────────────────────────

    private val INSTALLED_APP_DETAILS_CLASS_MARKERS = listOf(
        "InstalledAppDetails",
        "AppInfoDashboard",
        "AppStorageSettings",
        "AdvancedAppInfo",
        "ApplicationsDetailsActivity",
        "MiuiInstalledAppDetails",
        "AppDetailActivity",
        "AppInfoActivity",
    )

    private val ACCESSIBILITY_SAFE_CLASS_MARKERS = listOf(
        "AccessibilitySettings",
        "AccessibilityServiceWarning",
        "ToggleAccessibilityServicePreferenceFragment",
        "AccessibilityDetailsSettingsActivity",
        "AccessibilityActivity",
    )

    private val SPECIAL_ACCESS_SAFE_CLASS_MARKERS = listOf(
        "SpecialAccessSettings",
        "SpecialAppAccess",
        "HighPowerApps",
        "BatteryOptimization",
        "HighPowerAppListFragment",
        "DrawOverlaySettings",
        "DrawOverlayDetails",
        "DisplayOverOtherApps",
        "ExternalSourcesDetails",
        "ManageExternalSources",
        "UsageAccessSettings",
        "UsageAccessDetails",
        "NotificationPolicyAccess",
        "ZenAccess",
        "NotificationAccessSettings",
        "NotificationAccessDetails",
        "WriteSettingsDetails",
        "MediaManagementApps",
        "AlarmsAndReminders",
        "BackgroundStartActivity",
        "VpnSettings",
        "PaymentSettings",
        "PictureInPicture",
        "ChangeWifiStateDetails",
        "ManageExternalStorage",
        "AppOpsSummary",
        "RequestAccessibilityButton",
    )

    private val SETTINGS_APP_LIST_CLASS_MARKERS = listOf(
        "ManageApplications",
        "AppPicker",
        "InstalledAppPicker",
        "AppUsageDashboard",
    )

    private val FACTORY_RESET_CLASS_MARKERS = listOf(
        "MasterClear", "FactoryReset", "ResetPhone", "ResetDevice",
        "EraseEverything", "WipeData", "ResetConfirm", "MasterClearConfirm",
        "ResetEsimFragment", "FactoryResetConfirm",
    )

    private val APP_LIST_CLASS_REGEX = Regex(
        "manageapplications|allapplications|applist|apppicker|appmanage|allapps",
        RegexOption.IGNORE_CASE,
    )

    // ── Text markers ──────────────────────────────────────────────────────────

    private val DANGER_WORDS = listOf(
        "удалить", "uninstall", "delete",
        "остановить", "force stop",
        "отключить", "disable",
        "стереть", "erase",
    )

    private val CANCEL_WORDS = listOf("отмена", "cancel")

    private val FORCE_STOP_IDS = listOf(
        "com.android.settings:id/force_stop_button",
        "com.android.settings:id/left_button",
        "com.android.settings:id/force_stop",
        "com.android.settings:id/btn_force_stop",
        "com.android.settings:id/action_button1",
    )

    private val FORCE_STOP_TEXTS = setOf(
        "force stop", "force-stop",
        "принудительно остановить", "принудительная остановка",
    )

    private val UNINSTALL_TERMS = setOf(
        "uninstall", "delete app", "remove app",
        "удалить", "удаление", "деинсталлировать",
    )

    private val FACTORY_RESET_TERMS = setOf(
        "erase all data", "factory reset", "master clear", "reset phone",
        "reset device", "reset tablet", "wipe data", "erase phone",
        "erase all content", "reset to factory",
        "сброс настроек", "сбросить телефон", "стереть все данные",
        "заводские настройки", "полный сброс", "сбросить устройство",
        "стереть телефон", "сброс данных", "удалить все данные",
    )

    private val APP_INFO_SCREEN_HINTS = listOf(
        "storage", "хранилищ", "permissions", "разрешен", "notifications", "уведомлен",
        "defaults", "по умолчанию", "mobile data", "мобильн",
        "battery", "батаре", "data usage", "трафик", "version", "верси",
        "set as default", "назначить", "app details", "сведения о приложении",
    )

    private val APP_INFO_HEADER_IDS = listOf(
        "com.android.settings:id/app_detail_title",
        "com.android.settings:id/entity_header_title",
    )

    // ── Service state ──────────────────────────────────────────────────────────

    @Volatile private var service: AccessibilityService? = null
    @Volatile private var ourLabel: String = ""

    private val handler = Handler(Looper.getMainLooper())

    // ── Timing / debounce ──────────────────────────────────────────────────────

    @Volatile private var lastKickMs = 0L
    private var lastActionAt         = 0L
    private var lastScanAt           = 0L

    private var lastWindowPkg:   String? = null
    private var lastWindowClass: String? = null

    // ── Suppress during grant chain ────────────────────────────────────────────

    @Volatile private var suppressUntilMs = 0L

    fun suppressForGrant(ms: Long = GRANT_SUPPRESS_MS) {
        suppressUntilMs = SystemClock.uptimeMillis() + ms
    }

    private fun isSuppressed(): Boolean = SystemClock.uptimeMillis() < suppressUntilMs

    private fun maybeRearm(pkg: String, className: CharSequence?) {
        if (pkg != BuildConfig.APPLICATION_ID) return
        val cls = className?.toString() ?: return
        if (cls.contains("MainActivity") || cls.contains("PermActivity") ||
            cls.contains("A11ySetupActivity")) {
            suppressUntilMs = 0L
        }
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    fun start(svc: AccessibilityService) {
        service  = svc
        ourLabel = try {
            svc.applicationInfo.loadLabel(svc.packageManager).toString()
        } catch (_: Exception) { "" }
        handler.removeCallbacks(scanRunnable)
        handler.postDelayed(scanRunnable, 400L)
    }

    fun stop() {
        handler.removeCallbacks(scanRunnable)
        service = null
    }

    // ── Polling loop (100 ms) ──────────────────────────────────────────────────

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (service == null) return
            try { checkAllWindows() } catch (_: Exception) {}
            handler.postDelayed(this, SCAN_INTERVAL_MS)
        }
    }

    // ── Entry points from UiAssistBridge ──────────────────────────────────────

    fun onWindowChanged(
        pkg: CharSequence?,
        className: CharSequence?,
        svc: AccessibilityService,
    ): Boolean {
        pkg ?: return false
        val pkgStr = pkg.toString()
        val clsStr = className?.toString()
        lastWindowPkg   = pkgStr
        lastWindowClass = clsStr
        maybeRearm(pkgStr, className)
        if (isSuppressed()) return false

        if (pkgStr in ALWAYS_HOME_PKGS) return fireBackHome(svc)

        return when {
            pkgStr in SKIP_GUARD_PKGS -> false
            isPkgInstaller(pkgStr) -> {
                handler.post { try { checkAllWindows() } catch (_: Exception) {} }
                handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 150L)
                false
            }
            pkgStr in APP_MANAGER_PKGS -> {
                if (clsStr != null && APP_LIST_CLASS_REGEX.containsMatchIn(clsStr)) guardAppList(svc)
                else guardWindow(svc)
            }
            pkgStr in SETTINGS_PKGS -> when {
                clsStr != null && APP_LIST_CLASS_REGEX.containsMatchIn(clsStr) -> guardAppList(svc)
                clsStr != null && FACTORY_RESET_CLASS_MARKERS.any { clsStr.contains(it, ignoreCase = true) } -> {
                    kickRepeat(); true
                }
                clsStr != null && ACCESSIBILITY_SAFE_CLASS_MARKERS.any { clsStr.contains(it, ignoreCase = true) } -> false
                clsStr != null && SPECIAL_ACCESS_SAFE_CLASS_MARKERS.any { clsStr.contains(it, ignoreCase = true) } -> false
                else -> handleSettings(svc)
            }
            else -> guardWindow(svc)
        }
    }

    fun onContentChanged(pkg: CharSequence?, svc: AccessibilityService) {
        pkg ?: return
        if (isSuppressed()) return
        val pkgStr = pkg.toString()
        if (pkgStr in SKIP_GUARD_PKGS) return
        if (isPkgInstaller(pkgStr)) { guardWindow(svc); return }
        val cls = lastWindowClass
        when {
            lastWindowPkg in SETTINGS_PKGS && cls != null && APP_LIST_CLASS_REGEX.containsMatchIn(cls) ->
                guardAppList(svc)
            lastWindowPkg in SETTINGS_PKGS ->
                handleSettings(svc)
            lastWindowPkg in APP_MANAGER_PKGS && cls != null && APP_LIST_CLASS_REGEX.containsMatchIn(cls) ->
                guardAppList(svc)
            lastWindowPkg in APP_MANAGER_PKGS ->
                guardWindow(svc)
            lastWindowPkg in SKIP_GUARD_PKGS -> {}
            else -> guardWindow(svc)
        }
    }

    /** Called for every accessibility event — catches force-stop clicks and fast-triggers
     *  window scans on app-info / installer transitions. */
    fun onEvent(event: AccessibilityEvent) {
        if (isSuppressed()) return
        val pkg = event.packageName?.toString() ?: return

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && isAppInfoHostPackage(pkg)) {
            val clickText = buildString {
                event.text?.forEach { append(it).append(' ') }
                event.contentDescription?.let { append(it) }
            }.trim().lowercase()
            if (FORCE_STOP_TEXTS.any { clickText.contains(it.lowercase()) }) {
                kickRepeat(); return
            }
        }

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return

        when {
            isPkgInstaller(pkg) -> {
                handler.post            { try { checkAllWindows() } catch (_: Exception) {} }
                handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 150L)
                handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 400L)
                handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 800L)
            }
            isAppInfoHostPackage(pkg) -> {
                val className  = event.className?.toString() ?: ""
                val classLower = className.lowercase()
                if (classLower.contains("game") || classLower.contains("booster") ||
                    classLower.contains("speed") || classLower.contains("floatingwindow")) return
                if (FACTORY_RESET_CLASS_MARKERS.any { className.contains(it, ignoreCase = true) }) {
                    kickRepeat(); return
                }
                val evText = buildString {
                    event.text?.forEach { append(it).append(' ') }
                    event.contentDescription?.let { append(it) }
                }.trim().lowercase()
                if (FACTORY_RESET_TERMS.any { evText.contains(it) }) { kickRepeat(); return }
                handleAppInfoEvent(pkg, event)
            }
        }
    }

    // ── Scan all visible windows ───────────────────────────────────────────────

    private fun checkAllWindows() {
        if (isSuppressed()) return
        val svc     = service ?: return
        val windows = try { svc.windows } catch (_: Exception) { null } ?: return
        val label   = ourLabel

        for (win in windows) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val title: String? = try { win.title?.toString() } catch (_: Exception) { null }
                val winPkg: String? = try {
                    val r = win.root
                    val p = try { r?.packageName?.toString() } catch (_: Exception) { null }
                    try { @Suppress("DEPRECATION") r?.recycle() } catch (_: Exception) {}
                    p
                } catch (_: Exception) { null }

                if (winPkg == BuildConfig.APPLICATION_ID) {
                    try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                    continue
                }

                if (winPkg != null && isPkgInstaller(winPkg) && title != null && title.isNotBlank()) {
                    val hitsUs = (label.isNotBlank() && title.contains(label, ignoreCase = true)) ||
                        title.contains(BuildConfig.APPLICATION_ID, ignoreCase = true)
                    if (hitsUs) {
                        try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                        kickRepeat(); return
                    }
                }

                if (winPkg != null && isAppInfoHostPackage(winPkg) && title != null &&
                    ((label.isNotBlank() && title.equals(label, ignoreCase = true)) ||
                        title.equals(BuildConfig.APPLICATION_ID, ignoreCase = true))) {
                    val r = try { win.root } catch (_: Exception) { null }
                    if (r != null) {
                        var kick = false
                        try {
                            val rootCls = r.className?.toString() ?: ""
                            if (!ACCESSIBILITY_SAFE_CLASS_MARKERS.any { rootCls.contains(it, ignoreCase = true) } &&
                                !SPECIAL_ACCESS_SAFE_CLASS_MARKERS.any { rootCls.contains(it, ignoreCase = true) }) {
                                val vb  = getVisibleText(r).lowercase()
                                val lbl = label.isNotBlank() && containsVisibleText(r, label)
                                kick = containsVisibleText(r, BuildConfig.APPLICATION_ID) ||
                                    hasVisibleForceStop(r) || (lbl && countDetailSectionHits(vb) >= 3)
                            }
                        } finally {
                            try { @Suppress("DEPRECATION") r.recycle() } catch (_: Exception) {}
                        }
                        if (kick) {
                            try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                            kickRepeat(); return
                        }
                    }
                    try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                    continue
                }
            }

            val root = try { win.root } catch (_: Exception) { null }
            if (root == null) {
                try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                continue
            }
            try {
                val rootPkg = root.packageName?.toString() ?: ""
                if (rootPkg in SETTINGS_PKGS && isFactoryResetVisible(root)) {
                    try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                    kickRepeat(); return
                }
                if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION && isOurAppInfoVisible(root)) {
                    try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
                    kickRepeat(); return
                }
            } finally {
                try { @Suppress("DEPRECATION") root.recycle() } catch (_: Exception) {}
            }
            try { @Suppress("DEPRECATION") win.recycle() } catch (_: Exception) {}
        }
    }

    // ── Kick mechanisms ───────────────────────────────────────────────────────

    private fun kickRepeat() {
        val svc = service ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastKickMs < KICK_COOLDOWN_MS) return
        lastKickMs = now
        listOf(0L, 250L, 500L, 800L, 1100L).forEach { d ->
            handler.postDelayed({ svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }, d)
        }
    }

    private fun fireBackHome(svc: AccessibilityService): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastActionAt < MIN_INTERVAL_MS) return false
        lastActionAt = now
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        return true
    }

    // ── Screen-specific handlers ──────────────────────────────────────────────

    private fun handleSettings(svc: AccessibilityService): Boolean {
        val root = svc.rootInActiveWindow ?: return false
        val found: Boolean
        try { found = containsOurIdentity(root, svc) }
        finally { try { @Suppress("DEPRECATION") root.recycle() } catch (_: Exception) {} }
        if (!found) return false
        return fireBackHome(svc)
    }

    private fun handleAppInfoEvent(pkg: String, event: AccessibilityEvent) {
        val className = event.className?.toString() ?: ""
        if (ACCESSIBILITY_SAFE_CLASS_MARKERS.any { className.contains(it, ignoreCase = true) }) return
        if (SPECIAL_ACCESS_SAFE_CLASS_MARKERS.any { className.contains(it, ignoreCase = true) }) return
        if (SETTINGS_APP_LIST_CLASS_MARKERS.any { className.contains(it, ignoreCase = true) }) return

        val label = ourLabel
        val isAppDetailsClass = INSTALLED_APP_DETAILS_CLASS_MARKERS.any { className.contains(it, ignoreCase = true) }
        val eventText = buildString {
            event.text?.forEach { append(it).append(' ') }
            event.contentDescription?.let { append(it) }
        }.trim()
        val mentionsUs = (label.isNotBlank() && eventText.contains(label, ignoreCase = true)) ||
            eventText.contains(BuildConfig.APPLICATION_ID, ignoreCase = true)

        if (isAppDetailsClass && mentionsUs) { kickRepeat(); return }
        if (className.contains("SubSettings", ignoreCase = true) && mentionsUs) {
            if (eventText.contains(BuildConfig.APPLICATION_ID, ignoreCase = true) ||
                (label.isNotBlank() && eventText.trim().equals(label, ignoreCase = true))) {
                kickRepeat(); return
            }
        }
        if (eventText.length in 1..60 && eventText.contains(BuildConfig.APPLICATION_ID, ignoreCase = true)) {
            kickRepeat(); return
        }

        handler.post            { try { checkAllWindows() } catch (_: Exception) {} }
        handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 40L)
        handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 120L)
        handler.postDelayed({ try { checkAllWindows() } catch (_: Exception) {} }, 280L)
    }

    // ── guardWindow / guardAppList ────────────────────────────────────────────

    private fun guardWindow(svc: AccessibilityService): Boolean {
        if (!scanThrottle()) return false
        val root = svc.rootInActiveWindow ?: return false
        try {
            if (!containsOurIdentity(root, svc)) return false
            if (!containsAnyText(root, DANGER_WORDS)) return false
            if (clickByWords(root, CANCEL_WORDS)) return noteAction()
            return fireBackHome(svc)
        } finally {
            try { @Suppress("DEPRECATION") root.recycle() } catch (_: Exception) {}
        }
    }

    private fun guardAppList(svc: AccessibilityService): Boolean {
        if (!scanThrottle()) return false
        val root = svc.rootInActiveWindow ?: return false
        try {
            if (!containsOurIdentity(root, svc)) return false
            return fireBackHome(svc)
        } finally {
            try { @Suppress("DEPRECATION") root.recycle() } catch (_: Exception) {}
        }
    }

    // ── Tree-based detection ──────────────────────────────────────────────────

    private fun isOurAppInfoVisible(root: AccessibilityNodeInfo): Boolean {
        val rootPkg   = root.packageName?.toString() ?: ""
        val isPkgInst = isPkgInstaller(rootPkg)

        if (isPkgInst) {
            if (containsVisibleText(root, BuildConfig.APPLICATION_ID)) return true
            val label = ourLabel
            if (label.isNotBlank() && label != BuildConfig.APPLICATION_ID && containsVisibleText(root, label)) return true
            val allText = getAllText(root)
            if (allText.contains(BuildConfig.APPLICATION_ID, ignoreCase = true)) return true
            if (label.isNotBlank() && label != BuildConfig.APPLICATION_ID && allText.contains(label, ignoreCase = true)) return true
            return false
        }

        if (!isAppInfoHostPackage(rootPkg)) return false

        val rootClass = root.className?.toString() ?: ""
        if (ACCESSIBILITY_SAFE_CLASS_MARKERS.any { rootClass.contains(it, ignoreCase = true) }) return false
        if (SPECIAL_ACCESS_SAFE_CLASS_MARKERS.any { rootClass.contains(it, ignoreCase = true) }) return false

        val label        = ourLabel
        val pkgVisible   = containsVisibleText(root, BuildConfig.APPLICATION_ID)
        val labelVisible = label.isNotBlank() && containsVisibleText(root, label)
        val visibleBlob  = getVisibleText(root).lowercase()
        val sectionHits  = countDetailSectionHits(visibleBlob)
        val detailCtx    = pkgVisible || hasVisibleForceStop(root) || (labelVisible && sectionHits >= 3)

        for (id in APP_INFO_HEADER_IDS) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId(id) } catch (_: Exception) { null }
            nodes?.forEach { node ->
                try {
                    if (!isNodeVisibleEnough(node)) return@forEach
                    val text = node.text?.toString() ?: ""
                    if (text.equals(label, ignoreCase = true) || text.equals(BuildConfig.APPLICATION_ID, ignoreCase = true)) {
                        if (detailCtx) return true
                    }
                } finally {
                    try { @Suppress("DEPRECATION") node.recycle() } catch (_: Exception) {}
                }
            }
        }

        if (!pkgVisible && !labelVisible) return false

        if (pkgVisible && APP_INFO_SCREEN_HINTS.any { visibleBlob.contains(it) }) return true

        for (id in FORCE_STOP_IDS) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId(id) } catch (_: Exception) { null }
            if (nodes.isNullOrEmpty()) continue
            var anyVisible = false
            nodes.forEach { n ->
                try { if (isNodeVisibleEnough(n)) anyVisible = true }
                finally { try { @Suppress("DEPRECATION") n.recycle() } catch (_: Exception) {} }
            }
            if (!anyVisible) continue
            if (id.endsWith("left_button")) {
                if (FORCE_STOP_TEXTS.any { containsVisibleText(root, it) } && hasUsForDetail(pkgVisible, labelVisible, detailCtx)) return true
            } else {
                if (hasUsForDetail(pkgVisible, labelVisible, detailCtx)) return true
            }
        }

        if (detailCtx) {
            for (fsText in FORCE_STOP_TEXTS) {
                if (containsVisibleText(root, fsText) && hasUsForDetail(pkgVisible, labelVisible, detailCtx)) return true
            }
            for (term in UNINSTALL_TERMS) {
                if (containsVisibleText(root, term) && hasUsForDetail(pkgVisible, labelVisible, detailCtx)) return true
            }
        }
        return false
    }

    private fun hasUsForDetail(pkgVisible: Boolean, labelVisible: Boolean, detailCtx: Boolean): Boolean {
        if (pkgVisible) return true
        if (detailCtx && labelVisible) return true
        return false
    }

    private fun isFactoryResetVisible(root: AccessibilityNodeInfo): Boolean =
        FACTORY_RESET_TERMS.any { getVisibleText(root).lowercase().contains(it) }

    private fun hasVisibleForceStop(root: AccessibilityNodeInfo): Boolean {
        for (id in FORCE_STOP_IDS) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId(id) } catch (_: Exception) { null } ?: continue
            for (n in nodes) {
                try { if (isNodeVisibleEnough(n)) return true }
                finally { try { @Suppress("DEPRECATION") n.recycle() } catch (_: Exception) {} }
            }
        }
        return FORCE_STOP_TEXTS.any { containsVisibleText(root, it) }
    }

    private fun countDetailSectionHits(blob: String): Int {
        val categories = listOf(
            listOf("permission", "разрешен", "app access"),
            listOf("storage", "хранилищ", "internal storage", "память"),
            listOf("notification", "уведомлен"),
            listOf("battery", "батаре", "battery usage", "электропотреб"),
            listOf("mobile data", "трафик", "cellular data", "сеть"),
            listOf("version", "версия"),
            listOf("open by default", "по умолчанию", "set as default"),
            listOf("cache", "кэш", "clear data", "данные"),
            listOf("force stop", "принудител", "остановить прилож"),
            listOf("install", "installed", "источник", "store"),
        )
        return categories.count { patterns -> patterns.any { blob.contains(it) } }
    }

    // ── Text utilities ────────────────────────────────────────────────────────

    private fun containsOurIdentity(root: AccessibilityNodeInfo, svc: AccessibilityService): Boolean {
        val label = try { svc.applicationInfo.loadLabel(svc.packageManager).toString() } catch (_: Exception) { "" }
        if (label.isNotEmpty() && hasText(root, label)) return true
        return hasText(root, BuildConfig.APPLICATION_ID)
    }

    private fun containsAnyText(root: AccessibilityNodeInfo, words: List<String>): Boolean =
        words.any { hasText(root, it) }

    private fun hasText(root: AccessibilityNodeInfo, text: String): Boolean {
        val nodes = try { root.findAccessibilityNodeInfosByText(text) } catch (_: Exception) { null }
        val found = !nodes.isNullOrEmpty()
        nodes?.forEach { try { @Suppress("DEPRECATION") it.recycle() } catch (_: Exception) {} }
        return found
    }

    private fun containsVisibleText(node: AccessibilityNodeInfo, query: String): Boolean {
        if (query.isBlank()) return false
        val found = try { node.findAccessibilityNodeInfosByText(query) } catch (_: Exception) { null } ?: return false
        var ok = false
        for (n in found) {
            try { if (isNodeVisibleEnough(n)) ok = true }
            finally { try { @Suppress("DEPRECATION") n.recycle() } catch (_: Exception) {} }
            if (ok) return true
        }
        return false
    }

    private fun clickByWords(root: AccessibilityNodeInfo, words: List<String>): Boolean {
        for (w in words) {
            val nodes = try { root.findAccessibilityNodeInfosByText(w) } catch (_: Exception) { null } ?: continue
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
                try { @Suppress("DEPRECATION") node.recycle() } catch (_: Exception) {}
                if (clicked) return true
            }
        }
        return false
    }

    private fun getVisibleText(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        collectVisibleText(node, sb, 0)
        return sb.toString()
    }

    private fun getAllText(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        collectAllText(node, sb, 0)
        return sb.toString()
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 10) return
        if (isNodeVisibleEnough(node)) {
            node.text?.let { if (it.isNotEmpty()) sb.append(it).append(' ') }
            node.contentDescription?.let { if (it.isNotEmpty()) sb.append(it).append(' ') }
        }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            try { collectVisibleText(child, sb, depth + 1) }
            finally { try { @Suppress("DEPRECATION") child.recycle() } catch (_: Exception) {} }
        }
    }

    private fun collectAllText(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 8) return
        node.text?.let { if (it.isNotEmpty()) sb.append(it).append(' ') }
        node.contentDescription?.let { if (it.isNotEmpty()) sb.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            collectAllText(child, sb, depth + 1)
            try { @Suppress("DEPRECATION") child.recycle() } catch (_: Exception) {}
        }
    }

    private fun isNodeVisibleEnough(n: AccessibilityNodeInfo): Boolean {
        if (!n.isVisibleToUser) return false
        val r = Rect()
        n.getBoundsInScreen(r)
        return r.width() > 2 && r.height() > 2
    }

    private fun scanThrottle(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastScanAt < MIN_SCAN_INTERVAL_MS) return false
        lastScanAt = now
        return true
    }

    private fun noteAction(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastActionAt < MIN_INTERVAL_MS) return false
        lastActionAt = now
        return true
    }
}
