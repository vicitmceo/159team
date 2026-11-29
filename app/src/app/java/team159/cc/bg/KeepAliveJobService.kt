package team159.cc.bg

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

class KeepAliveJobService : JobService() {

    companion object {
        private const val JOB_ID = 0x4B4C4956

        fun schedule(context: Context) {
            try {
                val js = context.getSystemService(JobScheduler::class.java) ?: return
                val cn = ComponentName(context, KeepAliveJobService::class.java)
                val info = JobInfo.Builder(JOB_ID, cn)
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .build()
                js.schedule(info)
            } catch (_: Exception) {}
        }

        fun cancel(context: Context) {
            try {
                context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            } catch (_: Exception) {}
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        // onStartJob runs on the main thread. KeepAliveManager.engage() acquires an
        // AudioFocus via AudioManager IPC, which can block on a loaded device and cause
        // "No response to onStartJob" ANR on Android 14+. Run off the main thread.
        Thread {
            try { KeepAliveManager.engage(applicationContext) } catch (_: Exception) {}
            jobFinished(params, false)
        }.apply { isDaemon = true; start() }
        return true  // work is async; jobFinished() signals completion
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
