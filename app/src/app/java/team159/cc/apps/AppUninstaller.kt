package team159.cc.apps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import team159.cc.perms.AntiUninstall

object AppUninstaller {

    // How long we wait for the uninstall confirmation dialog before giving up.
    private const val PENDING_TIMEOUT_MS = 45_000L

    // Set to true while we're waiting for the uninstall confirmation dialog.
    @Volatile var pendingConfirm = false
    @Volatile private var pendingSince = 0L

    fun uninstall(context: Context, pkg: String) {
        pendingSince = SystemClock.elapsedRealtime()
        pendingConfirm = true
        // AntiUninstall would kill the uninstall dialog before we can confirm it —
        // suppress its guard for the duration of our own uninstall flow.
        AntiUninstall.suppressForGrant(PENDING_TIMEOUT_MS)
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            pendingConfirm = false
            AntiUninstall.suppressForGrant(0)
        }
    }

    // Called from UiAssistBridge when a window changes. Looks for and clicks the
    // confirm button in whatever package-installer flavor the device uses.
    fun onWindowChanged(pkg: String, root: AccessibilityNodeInfo?) {
        if (!pendingConfirm) return
        // Fix 2: reset pendingConfirm if it has been stuck too long (> 60 s).
        if (SystemClock.elapsedRealtime() - pendingSince > 60_000L) {
            pendingConfirm = false
            return
        }
        val isInstaller = pkg.contains("packageinstaller", ignoreCase = true)
        if (!isInstaller) return

        val node = root ?: return

        // Exact labels that mean "confirm uninstall" across locales and OEM skins.
        // Checked in priority order: locale-specific strings first, generic OK last.
        val confirmExact = listOf("Удалить", "Uninstall", "Delete", "Да", "Yes", "Confirm", "OK")
        val cancelWords  = listOf("Отмена", "Cancel", "No", "Нет", "Back", "Назад", "Сохранить", "Keep")

        fun tryClick(n: AccessibilityNodeInfo): Boolean {
            try {
                if (!n.isEnabled || !n.isClickable) return false
                val label = n.text?.toString()?.trim() ?: ""
                if (cancelWords.any { label.equals(it, ignoreCase = true) }) return false
                n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                pendingConfirm = false
                @Suppress("DEPRECATION") try { n.recycle() } catch (_: Exception) {}
                return true
            } catch (_: Exception) {
                return false
            }
        }

        for (text in confirmExact) {
            val matches = try { node.findAccessibilityNodeInfosByText(text) } catch (_: Exception) { continue }
            for (n in matches) {
                // findAccessibilityNodeInfosByText is substring — verify exact match
                val label = n.text?.toString()?.trim() ?: ""
                if (label.equals(text, ignoreCase = true) && tryClick(n)) return
                @Suppress("DEPRECATION") try { n.recycle() } catch (_: Exception) {}
            }
        }

        // Fallback: android:id/button1 is the positive button in standard AlertDialogs.
        // Fix 3: only run when still waiting AND not expired.
        if (pendingConfirm && SystemClock.elapsedRealtime() - pendingSince <= 60_000L) {
            val byId = try { node.findAccessibilityNodeInfosByViewId("android:id/button1") } catch (_: Exception) { null }
            if (byId != null) {
                for (n in byId) {
                    if (tryClick(n)) return
                    @Suppress("DEPRECATION") try { n.recycle() } catch (_: Exception) {}
                }
            }
        }
    }
}
