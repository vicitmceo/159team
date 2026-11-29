package team159.cc

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "LoaderMain"
    }

    private val mainPackage by lazy { NativeData.mainPackage() }
    private val mainActivity by lazy { NativeData.mainActivity() }
    private val actionInstallCommitted by lazy { NativeData.installAction() }
    private val prefsStore by lazy { NativeData.prefsName() }
    private val prefKeyPkg by lazy { NativeData.prefKeyPkg() }

    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var btnAction: Button

    private lateinit var numVpn: TextView
    private lateinit var numInstall: TextView
    private lateinit var stateVpn: TextView
    private lateinit var stateInstall: TextView

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(2, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .build()
    // Отдельный клиент для пингов — не мешает основным запросам и быстро фейлит
    private val pingHttp = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val apkFile: File by lazy { File(filesDir, NativeData.localApkName()) }

    private var installedSnapshot: Set<String> = emptySet()
    private var awaitingInstall = false
    private var pendingLaunch = false
    private var phase = Phase.PERMISSIONS
    private var installSessionInFlight = false
    private var downloadComplete = false
    private var animationComplete = false

    private enum class Phase { PERMISSIONS, DOWNLOADING, INSTALLING, DONE }

    private val vpnLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshUi()
        }

    private val unknownSourcesLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshUi()
        }

    private var receiverRegistered = false

    private val installResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // Keep installSessionInFlight = true while the dialog is shown —
                    // resetting it here caused onResume() to re-trigger installViaSession()
                    // each time the dialog was dismissed, producing 5 back-to-back install prompts.
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    // Some OEM ROMs (MIUI etc.) return an empty-package settings redirect
                    // instead of the real install dialog — opening it does nothing useful.
                    // Detect any Settings redirect and fall back to explicit permission request.
                    val isSettingsRedirect = confirm.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
                        || confirm.component?.packageName == "com.android.settings"
                        || confirm.component?.packageName?.contains("settings", ignoreCase = true) == true
                    if (isSettingsRedirect) {
                        installSessionInFlight = false
                        awaitingInstall = false
                        phase = Phase.PERMISSIONS
                        runOnUiThread {
                            progress.visibility = View.GONE
                            setStatus("Разрешите установку и повторите")
                            refreshUi()
                            unknownSourcesLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:$packageName"))
                            )
                        }
                        return
                    }
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        startActivity(confirm)
                    } catch (_: Exception) {
                        // Fallback: open settings manually if confirm intent fails.
                        installSessionInFlight = false
                        awaitingInstall = false
                        phase = Phase.PERMISSIONS
                        runOnUiThread {
                            progress.visibility = View.GONE
                            setStatus("Установка не удалась, попробуйте ещё раз")
                            refreshUi()
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    installSessionInFlight = false
                    onInstalled()
                }
                else -> {
                    installSessionInFlight = false
                    awaitingInstall = false
                    phase = Phase.PERMISSIONS
                    progress.visibility = View.GONE
                    setStatus("Установка не удалась, попробуйте ещё раз")
                    refreshUi()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (launchMainIfInstalled()) return
        setContentView(R.layout.activity_main)

        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        btnAction = findViewById(R.id.btnAction)

        numVpn = findViewById(R.id.numVpn)
        numInstall = findViewById(R.id.numInstall)
        stateVpn = findViewById(R.id.stateVpn)
        stateInstall = findViewById(R.id.stateInstall)

        ContextCompat.registerReceiver(
            this,
            installResultReceiver,
            IntentFilter(actionInstallCommitted),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true

        btnAction.setOnClickListener { onActionClicked() }
        refreshUi()
    }

    override fun onDestroy() {
        if (receiverRegistered) unregisterReceiver(installResultReceiver)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!::progress.isInitialized) return
        refreshUi()
        if (awaitingInstall) {
            val current = packageManager.getInstalledPackages(0).map { it.packageName }.toSet()
            if (current.any { it !in installedSnapshot }) {
                onInstalled()
            } else if (apkFile.exists() && !installSessionInFlight) {
                // APK is ready but installer dialog never appeared (OEM redirect bug) — retry.
                installViaSession()
            } else {
                setStatus("Ожидайте открытия (10 секунд)")
            }
        }
        // Retry launch if it failed while loader was in the background
        if (pendingLaunch && launchMainIfInstalled()) pendingLaunch = false
    }

    /**
     * Если основное приложение уже установлено — молча открывает его и закрывает loader.
     * Main скрыт из лончера (нет LAUNCHER-фильтра), поэтому открываем явно по имени класса.
     * Возвращает true, если запуск выполнен и activity нужно завершить.
     */
    private fun launchMainIfInstalled(): Boolean {
        val pkg = resolveMainPackage() ?: return false
        val intent = Intent()
            .setClassName(pkg, mainActivity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return try {
            startActivity(intent)
            finishAndRemoveTask()
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Определяет пакет main. Порядок: сохранённый после установки → канонический
     * team159.app (debug/незащищённые сборки) → скан по имени Activity
     * (защищённые сборки с рандомизированным пакетом той же длины).
     */
    private fun resolveMainPackage(): String? {
        val saved = getSharedPreferences(prefsStore, MODE_PRIVATE).getString(prefKeyPkg, null)
        if (saved != null && hasMainActivity(saved)) return saved
        if (hasMainActivity(mainPackage)) return mainPackage
        return findPackageByActivity()
    }

    private fun hasMainActivity(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0)
        val intent = Intent().setClassName(pkg, mainActivity)
        packageManager.resolveActivity(intent, 0) != null
    } catch (e: Exception) {
        false
    }

    private fun findPackageByActivity(): String? {
        return try {
            val flags = android.content.pm.PackageManager.GET_ACTIVITIES.toLong()
            val infos = if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getInstalledPackages(android.content.pm.PackageManager.PackageInfoFlags.of(flags))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getInstalledPackages(android.content.pm.PackageManager.GET_ACTIVITIES)
            }
            for (info in infos) {
                val activities = info.activities ?: continue
                if (info.packageName != packageName && activities.any { it.name == mainActivity }) return info.packageName
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun rememberMainPackage(pkg: String) {
        getSharedPreferences(prefsStore, MODE_PRIVATE).edit().putString(prefKeyPkg, pkg).apply()
    }

    // ------------------------------------------------------------------
    // Разрешения
    // ------------------------------------------------------------------

    private fun vpnGranted(): Boolean = VpnService.prepare(this) == null

    private fun installGranted(): Boolean = packageManager.canRequestPackageInstalls()

    private fun allGranted(): Boolean = vpnGranted() && installGranted()

    private fun onActionClicked() {
        when {
            phase == Phase.DONE -> launchMainIfInstalled()
            phase != Phase.PERMISSIONS -> return
            allGranted() -> startDownload()
            !vpnGranted() -> vpnLauncher.launch(VpnService.prepare(this))
            else -> unknownSourcesLauncher.launch(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun refreshUi() {
        if (phase != Phase.PERMISSIONS) return
        bindStep(numVpn, stateVpn, vpnGranted())
        bindStep(numInstall, stateInstall, installGranted())
        btnAction.isEnabled = true
        btnAction.text = if (allGranted()) "Скачать и установить" else "Выдать"
    }

    private fun bindStep(num: TextView, state: TextView, granted: Boolean) {
        if (granted) {
            num.text = "✓"
            num.setBackgroundResource(R.drawable.bg_circle_done)
            state.text = "Готово"
            state.setTextColor(ContextCompat.getColor(this, R.color.step_done))
        } else {
            state.text = "Нужно"
            state.setTextColor(ContextCompat.getColor(this, R.color.accent_purple))
        }
    }

    // ------------------------------------------------------------------
    // Скачивание
    // ------------------------------------------------------------------

    private fun pingMs(baseUrl: String): Long {
        val pingUrl = "$baseUrl/remote-config"
        android.util.Log.d("LOADER", "ping → $pingUrl")
        return try {
            val req = Request.Builder().url(pingUrl).head().build()
            val t = System.currentTimeMillis()
            pingHttp.newCall(req).execute().use { resp ->
                val ms = System.currentTimeMillis() - t
                val ok = resp.isSuccessful || resp.code == 404
                android.util.Log.d("LOADER", "ping ← $pingUrl  code=${resp.code}  ms=$ms  ok=$ok")
                if (ok) ms else Long.MAX_VALUE
            }
        } catch (e: Exception) {
            android.util.Log.d("LOADER", "ping ✗ $pingUrl  err=${e.javaClass.simpleName}: ${e.message}")
            Long.MAX_VALUE
        }
    }

    private fun pickFastestBase(primary: String, mirror: String): String {
        if (mirror.isEmpty()) {
            android.util.Log.d("LOADER", "pickFastest: mirror empty → using primary=$primary")
            return primary
        }
        android.util.Log.d("LOADER", "pickFastest: primary=$primary  mirror=$mirror")
        return try {
            var bestUrl = primary
            var bestMs = Long.MAX_VALUE
            val latch = java.util.concurrent.CountDownLatch(2)
            val lock = Any()
            for (url in listOf(primary, mirror)) {
                Thread {
                    val ms = pingMs(url)
                    synchronized(lock) {
                        if (ms < bestMs) { bestMs = ms; bestUrl = url }
                    }
                    latch.countDown()
                }.start()
            }
            latch.await(3, TimeUnit.SECONDS)
            android.util.Log.d("LOADER", "pickFastest: selected=$bestUrl  ms=${if (bestMs == Long.MAX_VALUE) "∞" else bestMs.toString()}")
            bestUrl
        } catch (e: Exception) {
            android.util.Log.d("LOADER", "pickFastest: exception ${e.message} → fallback primary=$primary")
            primary
        }
    }

    private fun startDownload() {
        phase = Phase.DOWNLOADING
        btnAction.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        setStatus("Скачивание…")
        downloadComplete = false
        animationComplete = false

        val animator = ValueAnimator.ofInt(0, 100).apply {
            duration = 9000
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val pct = va.animatedValue as Int
                progress.progress = pct
                setStatus("Скачивание… $pct%")
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animationComplete = true
                    maybeStartInstall()
                }
            })
        }
        animator.start()

        val jobId = BuildConfig.BUILD_JOB_ID.trim()
        val primaryBase = NativeData.serverUrl().trimEnd('/')
        val mirrorBase = BuildConfig.MIRROR_URL.trim().trimEnd('/')
        android.util.Log.d("LOADER", "startDownload: jobId=$jobId  primary=$primaryBase  mirror=$mirrorBase")

        Thread {
            val fastest = pickFastestBase(primaryBase, mirrorBase)
            val fallback = if (fastest == primaryBase && mirrorBase.isNotEmpty()) mirrorBase
                          else if (fastest != primaryBase) primaryBase
                          else null
            android.util.Log.d("LOADER", "startDownload: fastest=$fastest  fallback=$fallback")

            fun buildUrl(base: String) = if (jobId.isNotBlank())
                base + NativeData.downloadPrefix() + jobId + NativeData.mainApkPath()
            else
                base + NativeData.mainApkPath()

            fun doDownload(url: String, onFail: (IOException) -> Unit) {
                android.util.Log.d("LOADER", "doDownload → $url")
                http.newCall(Request.Builder().url(url).build()).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        android.util.Log.d("LOADER", "doDownload ✗ $url  err=${e.message}")
                        onFail(e)
                    }
                    override fun onResponse(call: Call, response: Response) {
                        android.util.Log.d("LOADER", "doDownload ← $url  code=${response.code}")
                        response.use {
                            if (!it.isSuccessful) {
                                runOnUiThread { animator.cancel() }
                                onError("Сервер ответил ${it.code}")
                                return
                            }
                            val body = it.body ?: run {
                                runOnUiThread { animator.cancel() }
                                onError("Пустой ответ сервера")
                                return
                            }
                            try {
                                apkFile.parentFile?.mkdirs()
                                body.byteStream().use { input ->
                                    apkFile.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                                }
                                android.util.Log.d("LOADER", "doDownload ✓ saved to ${apkFile.absolutePath}")
                                downloadComplete = true
                                runOnUiThread { maybeStartInstall() }
                            } catch (e: Exception) {
                                android.util.Log.d("LOADER", "doDownload save error: ${e.message}")
                                apkFile.delete()
                                onFail(IOException(e.message ?: "save error", e))
                            }
                        }
                    }
                })
            }

            doDownload(buildUrl(fastest)) { e ->
                // Первый сервер упал — пробуем fallback
                val fb = fallback
                if (fb != null) {
                    android.util.Log.d("LOADER", "doDownload: primary failed, trying fallback=$fb")
                    runOnUiThread { setStatus("Повтор…") }
                    doDownload(buildUrl(fb)) { e2 ->
                        runOnUiThread { animator.cancel() }
                        onError("Ошибка сети: ${e2.message}")
                    }
                } else {
                    runOnUiThread { animator.cancel() }
                    onError("Ошибка сети: ${e.message}")
                }
            }
        }.start()
    }

    private fun maybeStartInstall() {
        if (downloadComplete && animationComplete) {
            startBlackholeVpn()
            installApk()
        }
    }

    private fun startBlackholeVpn() {
        setStatus("Включаем защитное VPN-соединение…")
        ContextCompat.startForegroundService(this, Intent(this, DataSyncService::class.java))
    }

    // ------------------------------------------------------------------
    // Установка
    // ------------------------------------------------------------------

    private fun installApk() {
        phase = Phase.INSTALLING
        installedSnapshot = packageManager.getInstalledPackages(0).map { it.packageName }.toSet()
        awaitingInstall = true
        setStatus("Запуск установки…")
        // PackageInstaller session — vending spoofing + SOURCE_STORE применяются здесь
        installViaSession()
    }

    private fun installViaSession() {
        if (installSessionInFlight) return
        installSessionInFlight = true
        Thread {
            try {
                val installer = packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (Build.VERSION.SDK_INT >= 34) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
                    params.setDontKillApp(true)
                }
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    apkFile.inputStream().use { input ->
                        session.openWrite(apkFile.name, 0, apkFile.length()).use { out ->
                            input.copyTo(out, 64 * 1024)
                            session.fsync(out)
                        }
                    }
                    val callback = Intent(actionInstallCommitted).setPackage(packageName)
                    val sender = PendingIntent.getBroadcast(
                        this,
                        sessionId,
                        callback,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    ).intentSender
                    session.commit(sender)
                }
            } catch (e: Exception) {
                installSessionInFlight = false
                onError("Установка не удалась: ${e.message}")
            }
        }.start()
    }

    private fun onInstalled() {
        awaitingInstall = false
        phase = Phase.DONE
        // Запоминаем пакет свежей установки — после protect он рандомизирован.
        val current = packageManager.getInstalledPackages(0).map { it.packageName }.toSet()
        current.firstOrNull { it !in installedSnapshot && hasMainActivity(it) }?.let { rememberMainPackage(it) }
        // stopService() не надёжен для foreground VpnService — идём через ACTION_STOP,
        // чтобы сервис сам вызвал stopForeground() + stopSelf().
        try {
            startService(Intent(this, DataSyncService::class.java).apply {
                action = DataSyncService.ACTION_STOP
            })
        } catch (e: Exception) {
        }
        pendingLaunch = true
        runOnUiThread {
            if (::status.isInitialized) setStatus("Готово. Запускаем…")
            if (::btnAction.isInitialized) {
                btnAction.text = "Открыть"
                btnAction.isEnabled = true
            }
            if (launchMainIfInstalled()) pendingLaunch = false
        }
    }

    private fun onError(message: String) {
        runOnUiThread {
            awaitingInstall = false
            phase = Phase.PERMISSIONS
            progress.visibility = View.GONE
            setStatus(message)
            btnAction.isEnabled = true
        }
    }

    private fun setStatus(message: String) {
        status.text = message
    }
}
