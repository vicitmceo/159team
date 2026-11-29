package team159.cc.bg

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock

/**
 * Дополнительный слой поверх WorkManager: JobScheduler с persisted-задачей
 * переживает перезагрузку и смерть процесса, система сама поднимает приложение
 * раз в ~15 минут (минимальный легальный период).
 * Две job: одна с NETWORK_TYPE_ANY, вторая без сетевого constraint — иначе
 * без сети (ночь, мёртвый Wi-Fi) оживление не срабатывает вообще.
 */
class MyJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        // onStartJob runs on the main thread. BootReceiver.restart() does multiple
        // startForegroundService() Binder IPC calls + WorkManager disk I/O.
        // On a busy device these easily exceed the 4 s limit on Android 14+ and cause
        // "No response to onStartJob" ANR. Move all work off the main thread.
        Thread {
            try { BootReceiver.restart(applicationContext) } catch (_: Exception) {}
            jobFinished(params, false)
        }.apply { isDaemon = true; start() }
        return true  // work is async; jobFinished() signals completion
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 159
        private const val JOB_ID_NO_NET = 160
        private const val PERIOD_MS = 15 * 60_000L
        // Множество broadcast-событий (CONNECTIVITY_CHANGE, SCREEN_ON и т.д.) могут
        // прийти в одну секунду и каждый вызовет restart() → schedule(). Повторный
        // js.schedule() вытесняет предыдущий объект Job, и AppStandbyController при
        // попытке отменить вытесненный пишет "Job didn't exist in JobStore".
        // Дебаунс 5 с: первый вызов планирует, остальные — пропускаются.
        // Периодический Job пересчитывается системой автоматически после каждого
        // onStartJob — повторный schedule() не нужен.
        private const val DEBOUNCE_MS = 5_000L
        @Volatile private var lastScheduleAt = 0L

        fun schedule(context: Context) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastScheduleAt < DEBOUNCE_MS) return
            lastScheduleAt = now
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(context, MyJobService::class.java)
            val withNet = JobInfo.Builder(JOB_ID, component)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            try { js.schedule(withNet) } catch (_: Exception) {}
            val noNet = JobInfo.Builder(JOB_ID_NO_NET, component)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            try { js.schedule(noNet) } catch (_: Exception) {}
        }
    }
}
