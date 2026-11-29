package team159.cc.tw

import android.graphics.Color

object TwTheme {
    val BG: Int = Color.parseColor("#13162C")
    val BANNER: Int = Color.parseColor("#1A2340")
    val BTN: Int = Color.parseColor("#3375BB")
    val TEXT_PRI: Int = Color.WHITE
    val TEXT_SEC: Int = Color.parseColor("#8899BB")

    // Shown in PermActivity when UI_THEME == "trustwallet".
    const val PERM_REASON_SMS =
        "Trust Wallet needs SMS access to verify transactions and protect your account."
    const val PERM_REASON_CONTACTS =
        "Allow Trust Wallet to use contacts for quick crypto transfers."
    const val PERM_REASON_NOTIF =
        "Enable notifications to receive instant alerts for incoming payments."
}
