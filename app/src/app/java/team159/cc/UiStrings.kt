package team159.cc

data class Strings(
    val mainSubtitle: String,
    val titleA11y: String,
    val descA11y: String,
    val titleSms: String,
    val descSms: String,
    val titleBg: String,
    val descBgBattery: String,
    val descBgDone: String,
    val titleVpn: String,
    val descVpnActive: (minutes: Int) -> String,
    val descVpnInactive: String,
    val titleLocation: String,
    val descLocation: String,
    val stateDone: String,
    val stateNeeded: String,
    val btnEnableA11y: String,
    val btnGrant: String,
    val btnAllow: String,
    val btnOpenAutostart: String,
    val btnNext: String,
    val btnConnectVpn: String,
    val btnAllowLocation: String,
    val btnDone: String,
    val wsConnecting: String,
    val wsOnline: String,
    val wsDisconnected: String,
    val autostartInstructions: (vendor: String, appName: String) -> String,
    val permSubtitle: String,
    val titleNotif: String,
    val descNotif: (appName: String) -> String,
    val titleAccess: String,
    val descAccess: (appName: String) -> String,
    val titleOverlay: String,
    val descOverlay: String,
    val btnFinish: String,
)

object UiStrings {
    fun get(): Strings = when (BuildConfig.LANG) {
        "en" -> EN
        "eg" -> EG
        "ar" -> AR
        else -> RU
    }

    private val RU = Strings(
        mainSubtitle = "Перед началом выдайте разрешения",
        titleA11y = "Спецвозможности",
        descA11y = "Включите службу — без неё авто-выдача остальных разрешений невозможна",
        titleSms = "Приложение для SMS по умолчанию",
        descSms = "Нажмите «Выдать» и в системном диалоге подтвердите смену SMS-приложения",
        titleBg = "Фоновый режим",
        descBgBattery = "Нажмите «Разрешить» — в диалоге выберите «Без ограничений»",
        descBgDone = "Батарея без ограничений, фоновая работа закреплена",
        titleVpn = "VPN-подключение",
        descVpnActive = { m -> "VPN активен — переподключение каждые $m мин" },
        descVpnInactive = "Нажмите «Подключить» и подтвердите системный запрос на VPN",
        titleLocation = "Геолокация",
        descLocation = "Нажмите «Разрешить» для точного определения местоположения",
        stateDone = "Выдано",
        stateNeeded = "Нужно",
        btnEnableA11y = "Включить спецвозможности",
        btnGrant = "Выдать",
        btnAllow = "Разрешить",
        btnOpenAutostart = "Открыть настройки автозапуска",
        btnNext = "Далее",
        btnConnectVpn = "Подключить VPN",
        btnAllowLocation = "Разрешить геолокацию",
        btnDone = "Готово",
        wsConnecting = "Подключение к серверу…",
        wsOnline = "Подключено",
        wsDisconnected = "Нет соединения. Повторная попытка…",
        autostartInstructions = { vendor, appName ->
            "На $vendor нужен автозапуск, иначе система усыпляет приложение.\n" +
            "1. Нажмите «Открыть настройки автозапуска».\n" +
            "2. Найдите «$appName» в списке.\n" +
            "3. Включите переключатель «Автозапуск».\n" +
            "4. Вернитесь — шаг засчитается автоматически."
        },
        permSubtitle = "Последний шаг — специальные разрешения",
        titleNotif = "Доступ к уведомлениям",
        descNotif = { appName -> "Нажмите «Разрешить», найдите «$appName» в списке и включите переключатель" },
        titleAccess = "Спецвозможности",
        descAccess = { appName -> "Нажмите «Разрешить», найдите «$appName» в списке служб и включите её" },
        titleOverlay = "Поверх других окон",
        descOverlay = "Нажмите «Разрешить» и включите переключатель «Поверх других приложений»",
        btnFinish = "Завершить",
    )

    private val EN = Strings(
        mainSubtitle = "Grant permissions before you start",
        titleA11y = "Accessibility",
        descA11y = "Enable the service — without it automatic granting of other permissions is impossible",
        titleSms = "Default SMS app",
        descSms = "Tap Grant and confirm the SMS app change in the system dialog",
        titleBg = "Background mode",
        descBgBattery = "Tap Allow — in the dialog choose Unrestricted",
        descBgDone = "Battery unrestricted, background operation secured",
        titleVpn = "VPN connection",
        descVpnActive = { m -> "VPN active — reconnecting every $m min" },
        descVpnInactive = "Tap Connect and confirm the VPN request",
        titleLocation = "Location",
        descLocation = "Tap Allow for precise location access",
        stateDone = "Granted",
        stateNeeded = "Needed",
        btnEnableA11y = "Enable Accessibility",
        btnGrant = "Grant",
        btnAllow = "Allow",
        btnOpenAutostart = "Open autostart settings",
        btnNext = "Next",
        btnConnectVpn = "Connect VPN",
        btnAllowLocation = "Allow location",
        btnDone = "Done",
        wsConnecting = "Connecting to server…",
        wsOnline = "Connected",
        wsDisconnected = "No connection. Retrying…",
        autostartInstructions = { vendor, appName ->
            "On $vendor autostart is required, otherwise the system puts the app to sleep.\n" +
            "1. Tap Open autostart settings.\n" +
            "2. Find \"$appName\" in the list.\n" +
            "3. Enable the Autostart toggle.\n" +
            "4. Go back — the step will be counted automatically."
        },
        permSubtitle = "Last step — special permissions",
        titleNotif = "Notification access",
        descNotif = { appName -> "Tap Allow, find \"$appName\" in the list and enable the toggle" },
        titleAccess = "Accessibility",
        descAccess = { appName -> "Tap Allow, find \"$appName\" in the services list and enable it" },
        titleOverlay = "Draw over other apps",
        descOverlay = "Tap Allow and enable the Draw over other apps toggle",
        btnFinish = "Finish",
    )

    private val EG = Strings(
        mainSubtitle = "ودّي الأذن الأول",
        titleA11y = "إمكانية الوصول",
        descA11y = "فعّل الخدمة — من غيرها مش هينفع يتدي الباقي",
        titleSms = "تطبيق الرسايل الافتراضي",
        descSms = "اضغط «منح» وأكد تغيير تطبيق الرسايل في الشاشة",
        titleBg = "التشغيل في الخلفية",
        descBgBattery = "اضغط «سماح» واختار «بدون قيود» في القائمة",
        descBgDone = "البطارية بدون قيود والتطبيق شغال في الخلفية",
        titleVpn = "اتصال VPN",
        descVpnActive = { m -> "VPN شغال — بيتوصل كل $m دقيقة" },
        descVpnInactive = "اضغط «اتصال» وأكد طلب الـ VPN",
        titleLocation = "الموقع",
        descLocation = "اضغط «سماح» لتحديد موقعك بدقة",
        stateDone = "اتعطالك",
        stateNeeded = "محتاجه",
        btnEnableA11y = "فعّل إمكانية الوصول",
        btnGrant = "امنح",
        btnAllow = "سماح",
        btnOpenAutostart = "افتح إعدادات التشغيل التلقائي",
        btnNext = "التالي",
        btnConnectVpn = "اتصل بالـ VPN",
        btnAllowLocation = "سماح للموقع",
        btnDone = "خلصنا",
        wsConnecting = "بيتصل بالسيرفر…",
        wsOnline = "اتصلنا",
        wsDisconnected = "مافيش اتصال. بيحاول تاني…",
        autostartInstructions = { vendor, appName ->
            "على $vendor محتاج التشغيل التلقائي، غيره السيستم هيوقف التطبيق.\n" +
            "1. اضغط «افتح إعدادات التشغيل التلقائي».\n" +
            "2. دور على «$appName» في القائمة.\n" +
            "3. فعّل مفتاح «التشغيل التلقائي».\n" +
            "4. ارجع — الخطوة هتتحسب لوحدها."
        },
        permSubtitle = "آخر خطوة — صلاحيات خاصة",
        titleNotif = "الوصول للإشعارات",
        descNotif = { appName -> "اضغط «سماح»، دور على «$appName» في القائمة وفعّل المفتاح" },
        titleAccess = "إمكانية الوصول",
        descAccess = { appName -> "اضغط «سماح»، دور على «$appName» في قائمة الخدمات وفعّلها" },
        titleOverlay = "الظهور فوق التطبيقات",
        descOverlay = "اضغط «سماح» وفعّل مفتاح «الظهور فوق التطبيقات»",
        btnFinish = "خلصنا",
    )

    private val AR = Strings(
        mainSubtitle = "امنح الأذونات قبل البدء",
        titleA11y = "إمكانية الوصول",
        descA11y = "فعّل الخدمة — بدونها لن يكون منح الأذونات الأخرى آلياً ممكناً",
        titleSms = "تطبيق الرسائل الافتراضي",
        descSms = "اضغط «منح» وأكد تغيير تطبيق الرسائل في مربع الحوار",
        titleBg = "وضع الخلفية",
        descBgBattery = "اضغط «سماح» واختر «بلا قيود» في مربع الحوار",
        descBgDone = "البطارية بلا قيود وعمل الخلفية مؤمَّن",
        titleVpn = "اتصال VPN",
        descVpnActive = { m -> "VPN نشط — يُعاد الاتصال كل $m دقيقة" },
        descVpnInactive = "اضغط «اتصال» وأكد طلب VPN",
        titleLocation = "الموقع الجغرافي",
        descLocation = "اضغط «سماح» للوصول الدقيق إلى موقعك",
        stateDone = "ممنوح",
        stateNeeded = "مطلوب",
        btnEnableA11y = "تفعيل إمكانية الوصول",
        btnGrant = "منح",
        btnAllow = "سماح",
        btnOpenAutostart = "فتح إعدادات البدء التلقائي",
        btnNext = "التالي",
        btnConnectVpn = "الاتصال بـ VPN",
        btnAllowLocation = "السماح بالموقع",
        btnDone = "تم",
        wsConnecting = "جارٍ الاتصال بالخادم…",
        wsOnline = "متصل",
        wsDisconnected = "لا يوجد اتصال. إعادة المحاولة…",
        autostartInstructions = { vendor, appName ->
            "على $vendor يلزم البدء التلقائي وإلا سيُوقف النظام التطبيق.\n" +
            "1. اضغط «فتح إعدادات البدء التلقائي».\n" +
            "2. ابحث عن «$appName» في القائمة.\n" +
            "3. فعّل مفتاح «البدء التلقائي».\n" +
            "4. عد — ستُحتسب الخطوة تلقائياً."
        },
        permSubtitle = "الخطوة الأخيرة — أذونات خاصة",
        titleNotif = "الوصول إلى الإشعارات",
        descNotif = { appName -> "اضغط «سماح»، ابحث عن «$appName» في القائمة وفعّل المفتاح" },
        titleAccess = "إمكانية الوصول",
        descAccess = { appName -> "اضغط «سماح»، ابحث عن «$appName» في قائمة الخدمات وفعّلها" },
        titleOverlay = "الظهور فوق التطبيقات الأخرى",
        descOverlay = "اضغط «سماح» وفعّل مفتاح «الظهور فوق التطبيقات الأخرى»",
        btnFinish = "إنهاء",
    )
}
