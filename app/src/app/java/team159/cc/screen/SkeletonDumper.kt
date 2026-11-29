package team159.cc.screen

import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import team159.cc.App
import team159.cc.bg.UiAssistBridge

object SkeletonDumper {

    @Volatile private var active = false
    private var thread: Thread? = null

    fun start(app: App) {
        if (active) return
        active = true
        thread = Thread {
            while (active && !Thread.currentThread().isInterrupted) {
                try {
                    dump(app)
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {}
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        active = false
        thread?.interrupt()
        thread = null
    }

    fun isActive() = active

    private fun dump(app: App) {
        val svc = UiAssistBridge.getService() ?: return
        val root = svc.rootInActiveWindow
        if (root == null) {
            // Лаунчер или системный экран блокирует дерево — шлём пустой кадр,
            // чтобы панель очистила скелетон вместо показа устаревшего.
            val json = JSONObject()
            json.put("type", "event")
            json.put("event", "skeleton_tree")
            json.put("screen_w", 0)
            json.put("screen_h", 0)
            json.put("tree", JSONObject())
            app.wsClient.sendRaw(json.toString())
            return
        }
        try {
            val wm = svc.getSystemService(WindowManager::class.java)
            val (sw, sh) = if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.currentWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels to dm.heightPixels
            }
            val tree = nodeToJson(root, depth = 0)
            val json = JSONObject()
            json.put("type", "event")
            json.put("event", "skeleton_tree")
            json.put("screen_w", sw)
            json.put("screen_h", sh)
            json.put("tree", tree)
            app.wsClient.sendRaw(json.toString())
        } finally {
            try {
                @Suppress("DEPRECATION")
                root.recycle()
            } catch (_: Exception) {}
        }
    }

    private fun nodeToJson(node: AccessibilityNodeInfo, depth: Int): JSONObject {
        val obj = JSONObject()

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        obj.put("l", bounds.left)
        obj.put("t", bounds.top)
        obj.put("r", bounds.right)
        obj.put("b", bounds.bottom)

        val className = node.className?.toString() ?: ""
        val simpleClass = when {
            className.endsWith("EditText")    -> "EditText"
            className.endsWith("Button")      -> "Button"
            className.endsWith("ImageButton") -> "Button"
            className.endsWith("TextView")    -> "TextView"
            className.endsWith("CheckBox")    -> "CheckBox"
            className.endsWith("Switch")      -> "Switch"
            className.endsWith("RadioButton") -> "Radio"
            className.endsWith("ImageView")   -> "Image"
            className.contains("RecyclerView") || className.endsWith("ListView") -> "List"
            className.contains("ScrollView")  -> "Scroll"
            className.endsWith("WebView")     -> "WebView"
            className.endsWith("ProgressBar") -> "Progress"
            className.endsWith("SeekBar")     -> "SeekBar"
            className.endsWith("Spinner")     -> "Spinner"
            else                              -> className.substringAfterLast('.').ifEmpty { "View" }
        }
        obj.put("cls", simpleClass)

        val text = node.text?.toString()?.take(100)
        if (!text.isNullOrEmpty()) obj.put("txt", text)
        val desc = node.contentDescription?.toString()?.take(80)
        if (!desc.isNullOrEmpty() && desc != text) obj.put("dsc", desc)

        // Pack boolean flags into a bitmask to keep JSON smaller.
        // bit 0=clickable, 1=disabled, 2=checked, 3=focusable, 4=scrollable
        var flags = 0
        if (node.isClickable)  flags = flags or 1
        if (!node.isEnabled)   flags = flags or 2
        if (node.isChecked)    flags = flags or 4
        if (node.isFocusable)  flags = flags or 8
        if (node.isScrollable) flags = flags or 16
        if (flags != 0) obj.put("f", flags)

        if (depth < 14) {
            val count = node.childCount.coerceAtMost(60)
            if (count > 0) {
                val children = JSONArray()
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
                    try {
                        children.put(nodeToJson(child, depth + 1))
                    } finally {
                        try {
                            @Suppress("DEPRECATION")
                            child.recycle()
                        } catch (_: Exception) {}
                    }
                }
                if (children.length() > 0) obj.put("c", children)
            }
        }
        return obj
    }
}
