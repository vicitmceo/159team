package team159.cc.bg

import android.os.Build

object HyperOsDetector {
    val isHyperOs: Boolean by lazy {
        try {
            Build.VERSION.INCREMENTAL.startsWith("OS")
        } catch (_: Exception) { false }
    }
}
