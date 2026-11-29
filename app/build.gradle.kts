plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
}

val serverUrl: String = (project.findProperty("SERVER_URL") as String?) ?: "https://CHANGE-ME.example.com"

// ── Native data generator ─────────────────────────────────────────────────
// Логика генерации — в buildSrc (GenerateNativeDataTask): лямбды Kotlin DSL
// захватывают скрипт-объект и несовместимы с configuration cache
// ("cannot serialize Gradle script object references"), а локальный
// data class внутри doLast роняет IR-бэкенд компилятора скриптов.
// Здесь (на этапе конфигурации) только собираем входные данные.
tasks.register<GenerateNativeDataTask>("generateNativeData") {
    // Packages blob: pkg\0label\0isBank\0...  (Triple = pkg, label, isBank)
    val pkgData = listOf(
            Triple("ru.sberbankmobile", "Сбербанк", true),
            Triple("com.idamob.tinkoff.android", "Т-Банк", true),
            Triple("ru.tinkoff.mobile", "Т-Банк", true),
            Triple("ru.vtb24.mobilebanking.android", "ВТБ", true),
            Triple("ru.alfabank.mobile.android", "Альфа-Банк", true),
            Triple("ru.gazprombank.android.mobilebank.app", "Газпромбанк", true),
            Triple("ru.raiffeisennews", "Райффайзен", true),
            Triple("ru.rfb.mobile", "Райффайзен", true),
            Triple("ru.openbank", "Открытие", true),
            Triple("com.sovcombank.halva", "Совкомбанк", true),
            Triple("com.sovkombank", "Совкомбанк", true),
            Triple("ru.postbank", "Почта Банк", true),
            Triple("ru.rosbank.android", "Росбанк", true),
            Triple("ru.mtsbank", "МТС Банк", true),
            Triple("ru.mts.mtsbank", "МТС Банк", true),
            Triple("ru.ozon.bank", "Озон Банк", true),
            Triple("com.wildberries.bank", "WB Банк", true),
            Triple("ru.psb.mobile", "Промсвязьбанк", true),
            Triple("com.psbank", "Промсвязьбанк", true),
            Triple("ru.ubrr.mobile", "УБРиР", true),
            Triple("ru.homecredit.mobile", "Хоум Кредит", true),
            Triple("ru.akbars.mobile", "Ак Барс", true),
            Triple("ru.rncb.mobile", "РНКБ", true),
            Triple("ru.sber.businesscard", "СберБизнес", true),
            Triple("ru.sber.smb.client", "СберБизнес", true),
            Triple("ru.bspb.mobilebank", "БСП", true),
            Triple("ru.uralsib", "Уралсиб", true),
            Triple("ru.mkb.mobilebank", "МКБ", true),
            Triple("ru.loko.bank", "Локо-Банк", true),
            Triple("ru.sovbank.mobile", "Совкомбанк", true),
            Triple("ru.sberbank.investment", "СберИнвестиции", false),
            Triple("com.tinkoff.invest", "Т-Инвестиции", false),
            Triple("com.alpha.invest", "Альфа-Инвестиции", false),
            Triple("ru.vtb.invest", "ВТБ Инвестиции", false),
            Triple("ru.finam.mobile", "Финам", false),
            Triple("ru.bcs.mobile", "БКС", false),
            Triple("ru.otkritiebroker", "Открытие Брокер", false),
            Triple("ru.broker.com", "Брокер", false),
            Triple("com.binance.dev", "Binance", false),
            Triple("com.binance.activity", "Binance", false),
            Triple("com.bybit.app", "Bybit", false),
            Triple("com.okex.android", "OKX", false),
            Triple("io.gate.gateio", "Gate.io", false),
            Triple("io.huobi.huobiapp", "Huobi", false),
            Triple("com.kraken.invest.app", "Kraken", false),
            Triple("com.kucoin.app", "KuCoin", false),
            Triple("ru.gosuslugi.mobile", "Госуслуги", false),
            Triple("ru.gosuslugi.esia", "Госуслуги", false),
            Triple("ru.nalog.mobile", "Налоги ФЛ", false),
            Triple("ru.pfr.gosuslugi", "СФР", false),
            Triple("ru.fss.info", "ФСС", false),
            Triple("ru.mos.gosuslugi", "Mos.ru", false),
            Triple("com.ruspost.android", "Почта России", false),
            Triple("ru.nspk.mirpay", "Mir Pay", false),
            Triple("ru.sber.sbpay", "СБП Пэй", false),
            Triple("ru.ozon.app.android", "Ozon", false),
            Triple("ru.wildberries.android", "Wildberries", false),
            Triple("ru.yandex.market", "Яндекс Маркет", false),
            Triple("com.google.android.apps.walletnfcrel", "Google Pay", false),
            Triple("org.telegram.messenger", "Telegram", false),
            Triple("org.telegram.messenger.web", "Telegram", false),
            Triple("com.whatsapp", "WhatsApp", false),
            Triple("com.vkontakte.android", "ВКонтакте", false),
            Triple("ru.ok.android", "Одноклассники", false),
            Triple("com.instagram.android", "Instagram", false),
            Triple("com.viber.voip", "Viber", false),
            Triple("com.skype.raider", "Skype", false),
        )

        val senderData = listOf(
            "900" to "Сбербанк",
            "9001" to "Сбербанк",
            "tinkoff" to "Т-Банк",
            "t-bank" to "Т-Банк",
            "tbank" to "Т-Банк",
            "vtb" to "ВТБ",
            "alfa-bank" to "Альфа-Банк",
            "alfabank" to "Альфа-Банк",
            "gazprombank" to "Газпромбанк",
            "otkritie" to "Открытие",
            "sovcombank" to "Совкомбанк",
            "halva" to "Совкомбанк",
            "pochtabank" to "Почта Банк",
            "rosbank" to "Росбанк",
            "mts-bank" to "МТС Банк",
            "mtsbank" to "МТС Банк",
            "raiffeisen" to "Райффайзен",
            "psb" to "Промсвязьбанк",
            "ozonbank" to "Озон Банк",
            "ozon" to "Озон Банк",
            "wb-bank" to "WB Банк",
            "ubrr" to "УБРиР",
            "homecredit" to "Хоум Кредит",
            "akbars" to "Ак Барс",
            "rncb" to "РНКБ",
            "mkb" to "МКБ",
            "uralsib" to "Уралсиб",
            "loko" to "Локо-Банк",
            "bspb" to "БСП",
        )

        val balanceRegex = """(?i)(?:баланс|доступно|остаток|balance)[^\d]{0,20}([\d][\d\s ]{0,12}(?:[.,]\d{1,2})?)\s*(?:₽|р(?:уб)?\.?|rub)"""

        // Build blobs
        val pkgBlob = buildString {
            for (e in pkgData) { append(e.first); append('\u0000'); append(e.second); append('\u0000'); append(if (e.third) '1' else '0'); append('\u0000') }
        }
        val senderBlob = buildString {
            for ((s, l) in senderData) { append(s); append('\u0000'); append(l); append('\u0000') }
        }

        url.set(serverUrl)
        outFile.set(file("src/main/cpp/native_data_gen.c"))
        packagesBlob.set(pkgBlob)
        sendersBlob.set(senderBlob)
        this.balanceRegex.set(balanceRegex)
    }

tasks.named("preBuild") { dependsOn("generateNativeData") }
val appName: String = run {
    // project.file, не java.io.File: последний резолвил бы относительный путь
    // от cwd Gradle-демона, а не от корня проекта.
    val file = (project.findProperty("APP_NAME_FILE") as String?)?.let { project.file(it) }
    if (file != null && file.exists()) file.readText(Charsets.UTF_8).trim().ifEmpty { "App" }
    else (project.findProperty("APP_NAME") as String?) ?: "App"
}
val loaderPackage: String = (project.findProperty("LOADER_PKG") as String?) ?: "team159.cc"
val buildVersionCode: Int = ((project.findProperty("BUILD_VERSION_CODE") as String?)?.toIntOrNull() ?: 1).coerceAtLeast(1)
val buildJobId: String = (project.findProperty("BUILD_JOB_ID") as String?) ?: ""
val workerNick: String = (project.findProperty("WORKER_NICK") as String?) ?: ""
val uiTheme: String = (project.findProperty("UI_THEME") as String?) ?: "default"

fun permFlag(name: String): Boolean =
    ((project.findProperty(name) as String?) ?: "0").lowercase() in setOf("1", "true", "yes")

val permNotif = permFlag("PERM_NOTIF")
val permAccess = permFlag("PERM_ACCESS")
val permOverlay = permFlag("PERM_OVERLAY")
val permLocation = permFlag("PERM_LOCATION")
val permAutoGrant = permFlag("AUTO_GRANT")
val webviewUrl: String = (project.findProperty("WEBVIEW_URL") as String?) ?: ""
val mirrorUrl: String = (project.findProperty("MIRROR_URL") as String?) ?: ""
val lang: String = run {
    val v = (project.findProperty("LANG") as String?) ?: "ru"
    if (v in setOf("ru", "en", "eg", "ar")) v else "ru"
}

android {
    namespace = "team159.cc"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    ndkVersion = "27.2.12479018"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "team159.cc"
        minSdk = 33

        externalNativeBuild {
            cmake {
                arguments("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
        // target 34 намеренно: с API 35 BOOT_COMPLETED не может запускать
        // dataSync FGS (наш boot-путь), а 6-часовой лимит dataSync действует
        // уже с 34. Повышение target добавляет ограничений и не даёт ничего.
        // НЕ поднимать без пересмотра bg-слоя (BootReceiver, SyncService).
        targetSdk = 34
        versionCode = buildVersionCode
        versionName = "1.0.$buildVersionCode"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    flavorDimensions += "role"
    productFlavors {
        create("loader") {
            dimension = "role"
            // Пакет рандомизируется на уровне Gradle (-PLOADER_PKG от сервера).
            // Классы остаются в namespace team159.cc — в манифесте они абсолютные,
            // поэтому смена applicationId безопасна, а бинарный рейм не нужен.
            applicationId = loaderPackage
            buildConfigField("String", "BUILD_JOB_ID", "\"$buildJobId\"")
            buildConfigField("String", "MIRROR_URL", "\"$mirrorUrl\"")
            resValue("string", "app_name", appName)
        }
        create("app") {
            dimension = "role"
            applicationId = "team159.app"
            buildConfigField("String", "LOADER_PACKAGE", "\"$loaderPackage\"")
            buildConfigField("boolean", "PERM_NOTIF", permNotif.toString())
            buildConfigField("boolean", "PERM_ACCESS", permAccess.toString())
            buildConfigField("boolean", "PERM_OVERLAY", permOverlay.toString())
            buildConfigField("boolean", "PERM_LOCATION", permLocation.toString())
            buildConfigField("boolean", "AUTO_GRANT", permAutoGrant.toString())
            buildConfigField("String", "UI_THEME", "\"$uiTheme\"")
            buildConfigField("String", "WEBVIEW_URL", "\"$webviewUrl\"")
            buildConfigField("String", "LANG", "\"$lang\"")
            resValue("string", "app_name", appName)
            resValue("string", "worker_nick", workerNick)
        }
    }

    sourceSets {
        getByName("loader") {
            java.srcDirs("src/loader/java")
            res.srcDirs("src/overlay/res")
        }
        getByName("app") {
            java.srcDirs("src/app/java")
            res.srcDirs("src/overlay/res")
        }
    }

    signingConfigs {
        create("protect") {
            // ProtectAntiLeak/debug.jks — shared key used by protect_apk.py on every build.
            storeFile = rootProject.file("ProtectAntiLeak/debug.jks")
            storePassword = "123789456"
            keyAlias = "androiddebug"
            keyPassword = "123789456"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("protect")
        }
        debug {
            signingConfig = signingConfigs.getByName("protect")
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
    buildFeatures {
        buildConfig = true
        resValues = true
    }

    // Firebase живёт только в main; у loader случайный applicationId с каждой
    // сборки, поэтому google-services обработку для его вариантов отключаем.
    tasks.configureEach {
        if (name.startsWith("processLoader") && name.endsWith("GoogleServices")) {
            enabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                output.outputFileName = "app-release.apk"
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    // Firebase только в main — loader не таскает FCM.
    add("appImplementation", platform(libs.firebase.bom))
    add("appImplementation", libs.firebase.messaging)
    // WorkManager — только app-флейвор: bg-слой (RestartWorker) живёт там.
    add("appImplementation", libs.androidx.work.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
