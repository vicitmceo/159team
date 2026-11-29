package team159.cc.bg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/**
 * Ресивер системных событий «устройство ожило» (паттерн ResetServices):
 * объединяет все системные триггеры (Bluetooth/гарнитура, обои, память, SIM/оператор,
 * аккаунты, режим полёта/ввод/локаль/таймзона, питание/батарея).
 * Регистрируется и в манифесте (для implicit broadcast exemptions из Doze),
 * и динамически в процессе (для событий, требующих runtime-регистрации на API 26+).
 */
class ResetServicesReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        try {
            val appContext = context.applicationContext
            val pendingResult = goAsync()
            Thread {
                try {
                    PulseService.pulse(appContext)
                    BootReceiver.restart(appContext)
                } catch (_: Throwable) {
                } finally {
                    pendingResult.finish()
                }
            }.start()
        } catch (_: Throwable) {
            try { BootReceiver.restart(context) } catch (_: Throwable) {}
        }
    }

    companion object {
        /** Документированный набор — держим синхронно с intent-filter в манифесте. */
        @Suppress("DEPRECATION")
        val ACTIONS = listOf(
            Intent.ACTION_POWER_CONNECTED,              // питание
            Intent.ACTION_POWER_DISCONNECTED,           // питание
            "android.os.action.POWER_SAVE_MODE_CHANGED", // питание
            Intent.ACTION_BATTERY_LOW,                  // батарея
            Intent.ACTION_BATTERY_OKAY,                 // батарея
            Intent.ACTION_LOCALE_CHANGED,               // локаль (GeckoRegion)
            Intent.ACTION_TIMEZONE_CHANGED,             // время/зона (GeckoRegion)
            "android.bluetooth.device.action.ACL_CONNECTED", // bluetooth (ParrotBridge)
            "android.bluetooth.device.action.ACL_DISCONNECTED",
            "android.bluetooth.adapter.action.STATE_CHANGED",
            Intent.ACTION_HEADSET_PLUG,                 // гарнитура (ParrotBridge)
            Intent.ACTION_WALLPAPER_CHANGED,            // обои (ChameleonDisplay)
            Intent.ACTION_AIRPLANE_MODE_CHANGED,        // самолет (GeckoRegion)
            "android.telephony.action.CARRIER_CONFIG_CHANGED", // сим/провайдер (PigeonCarrier)
            "android.intent.action.SIM_STATE_CHANGED",
            Intent.ACTION_DEVICE_STORAGE_LOW,           // память (CamelStorage)
            Intent.ACTION_DEVICE_STORAGE_OK,
            "android.accounts.LOGIN_ACCOUNTS_CHANGED",  // аккаунты (PandaAccount)
            Intent.ACTION_INPUT_METHOD_CHANGED          // клавиатура/ввод (GeckoRegion)
        )

        fun intentFilter(): IntentFilter = IntentFilter().apply {
            for (action in ACTIONS) {
                addAction(action)
            }
        }
    }
}
