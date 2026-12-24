package io.github.pete_builds.vcrx.tv.homescreen

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import io.github.pete_builds.vcrx.tv.graph
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Looks again now and then while signed in, for what changed on other devices:
 * a title finished elsewhere, a PIN added, a session ended by an admin.
 */
class HomeScreenJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = graph.appScope.launch {
            graph.watchNext.sync()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    companion object {
        private const val ID = 1
        private val EVERY_MS = TimeUnit.HOURS.toMillis(1)

        /** Scheduled while [signedIn], cancelled otherwise. Scheduling again would restart the wait, so it is not. */
        fun keep(context: Context, signedIn: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            when {
                !signedIn -> scheduler.cancel(ID)
                scheduler.getPendingJob(ID) == null -> scheduler.schedule(
                    JobInfo.Builder(ID, ComponentName(context, HomeScreenJob::class.java))
                        .setPeriodic(EVERY_MS)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .build(),
                )
            }
        }
    }
}
