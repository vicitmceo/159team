package team159.cc.tel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/** Телефонные действия: USSD-запросы и исходящие звонки. Требуют CALL_PHONE. */
object PhoneActions {

    /** На части прошивок колбэк USSD не приходит вообще — без таймаута панель висит вечно. */
    private const val USSD_TIMEOUT_MS = 30_000L

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Нормализует USSD/MMI код:
     * убирает пробелы, а для кодов переадресации (*21*...) заменяет префикс +7 на 8
     * или снимает +, так как модемы и операторы часто отклоняют знак '+' в строке MMI с RETURN_FAILURE.
     */
    fun normalizeUssdCode(code: String): String {
        val trimmed = code.trim().replace(" ", "")
        if (trimmed.startsWith("*21*+7")) {
            return "*21*8" + trimmed.removePrefix("*21*+7")
        }
        if (trimmed.startsWith("*21*+")) {
            return "*21*" + trimmed.removePrefix("*21*+")
        }
        return trimmed
    }

    /**
     * Фоллбэк выполнения USSD/MMI через системный звонок (ACTION_CALL).
     * Когда sendUssdRequest отклоняется модемом (например, на MMI-кодах переадресации *21* или в VoLTE),
     * прямой вызов через dialer запускает стандартную обработку Supplementary Service в стеке Android.
     */
    fun callUssd(context: Context, code: String): Pair<Boolean, String> {
        if (!hasCallPermission(context)) return false to "нет разрешения CALL_PHONE"
        return try {
            val encoded = Uri.encode(code.trim())
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$encoded"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true to "Запрос отправлен в сеть через системный вызов"
        } catch (e: Exception) {
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Выполняет USSD-запрос. Ответ приходит асинхронно в callback на главном потоке.
     * Первый аргумент — успех, второй — текст ответа или описание ошибки.
     */
    fun sendUssd(context: Context, rawCode: String, callback: (Boolean, String) -> Unit) {
        val code = normalizeUssdCode(rawCode)
        if (code.isBlank()) {
            callback(false, "пустой USSD-код")
            return
        }
        if (!hasCallPermission(context)) {
            callback(false, "нет разрешения CALL_PHONE")
            return
        }
        val tm = voiceTelephonyManager(context)
        if (tm == null) {
            val fallback = callUssd(context, code)
            callback(fallback.first, fallback.second)
            return
        }
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        val finishOnce: (Boolean, String) -> Unit = { ok, message ->
            if (!finished) {
                finished = true
                callback(ok, message)
            }
        }
        handler.postDelayed(
            { finishOnce(false, "timeout: сеть не ответила за 30 сек") },
            USSD_TIMEOUT_MS,
        )
        try {
            tm.sendUssdRequest(
                code,
                object : TelephonyManager.UssdResponseCallback() {
                    override fun onReceiveUssdResponse(
                        telephonyManager: TelephonyManager,
                        request: String,
                        response: CharSequence,
                    ) {
                        finishOnce(true, response.toString())
                    }

                    override fun onReceiveUssdResponseFailed(
                        telephonyManager: TelephonyManager,
                        request: String,
                        failureCode: Int,
                    ) {
                        // Если модем/сеть отклонили USSD (например, на MMI кодах *21* или VoLTE):
                        // автоматически выполняем фоллбэк через ACTION_CALL
                        val fallback = callUssd(context, code)
                        if (fallback.first) {
                            finishOnce(true, "Отправлено через системный вызов (фоллбэк)")
                        } else {
                            finishOnce(false, ussdFailureText(failureCode))
                        }
                    }
                },
                handler,
            )
        } catch (e: SecurityException) {
            finishOnce(false, "нет разрешения CALL_PHONE")
        } catch (e: Exception) {
            val fallback = callUssd(context, code)
            if (fallback.first) {
                finishOnce(true, "Отправлено через системный вызов (фоллбэк)")
            } else {
                finishOnce(false, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * TelephonyManager по умолчанию смотрит на default data-subscription —
     * на двухсимочных устройствах с данными на SIM2 USSD уходит «в никуда».
     * USSD должен выполняться на голосовой SIM.
     */
    private fun voiceTelephonyManager(context: Context): TelephonyManager? {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return null
        return try {
            val sm = context.getSystemService(SubscriptionManager::class.java)
            val voiceSub = SubscriptionManager.getDefaultVoiceSubscriptionId()
            if (voiceSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                tm.createForSubscriptionId(voiceSub)
            } else {
                val dataSub = SubscriptionManager.getDefaultDataSubscriptionId()
                if (dataSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    tm.createForSubscriptionId(dataSub)
                } else {
                    val active = sm?.activeSubscriptionInfoList
                    if (!active.isNullOrEmpty()) {
                        tm.createForSubscriptionId(active[0].subscriptionId)
                    } else {
                        tm
                    }
                }
            }
        } catch (_: Exception) {
            tm
        }
    }

    private fun ussdFailureText(failureCode: Int): String = when (failureCode) {
        TelephonyManager.USSD_RETURN_FAILURE -> "USSD отклонён сетью (RETURN_FAILURE)"
        TelephonyManager.USSD_ERROR_SERVICE_UNAVAIL ->
            "USSD-сервис недоступен (SERVICE_UNAVAIL — нет сети или SIM не голосовая)"
        else -> "USSD отклонён сетью (код $failureCode)"
    }

    /** Инициирует исходящий звонок через TelecomManager или системный диалер. Возвращает пару ok/error. */
    fun call(context: Context, number: String): Pair<Boolean, String> {
        val cleanNumber = number.replace(Regex("[^0-9+*#]"), "")
        if (cleanNumber.isBlank()) return false to "пустой номер"
        if (!hasCallPermission(context)) return false to "нет разрешения CALL_PHONE"

        // Пробуждаем экран устройства, чтобы вызов не завис в глубоком сне Doze
        try {
            team159.cc.bg.ScreenWaker.wake(context)
        } catch (_: Exception) {}

        val uri = Uri.fromParts("tel", cleanNumber, null)

        // Способ 1: Прямой вызов через TelecomManager (не блокируется фоновыми ограничениями Android 10-14+)
        try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (telecomManager != null) {
                val bundle = android.os.Bundle()
                try {
                    // Выбираем активную SIM-карту для обхода модального окна выбора SIM на двухсимочниках
                    val handle = telecomManager.userSelectedOutgoingPhoneAccount
                        ?: telecomManager.callCapablePhoneAccounts?.firstOrNull()
                    if (handle != null) {
                        bundle.putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                    }
                } catch (_: Exception) {}

                telecomManager.placeCall(uri, bundle)
                return true to ""
            }
        } catch (se: SecurityException) {
            return false to "нет разрешения CALL_PHONE"
        } catch (_: Exception) {}

        // Способ 2: Запуск ACTION_CALL через AccessibilityService (имеет иммунитет к блокировке Activity из фона)
        return try {
            val intent = Intent(Intent.ACTION_CALL, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            val a11y = team159.cc.bg.UiAssistBridge.getService()
            if (a11y != null) {
                a11y.startActivity(intent)
            } else {
                context.startActivity(intent)
            }
            true to ""
        } catch (e: SecurityException) {
            false to "нет разрешения CALL_PHONE"
        } catch (e: Exception) {
            false to (e.message ?: e.javaClass.simpleName)
        }
    }
}
