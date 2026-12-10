package de.wearinternet.browser.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import de.wearinternet.browser.Prefs

/**
 * Plant die automatische Update-Prüfung über Androids JobScheduler (keine Zusatzbibliothek,
 * kein dauerhaft laufender Dienst). Bedingungen wie von Google für Wear OS empfohlen:
 * Uhr lädt und ist im WLAN – dann kostet der große Download keinen Akku und läuft schnell.
 */
object AutoUpdate {
    private const val JOB_PERIODIC = 4201
    private const val JOB_SOON = 4202
    private const val PERIOD_MS = 12L * 60 * 60 * 1000

    /** Regelmäßige Prüfung einrichten (oder entfernen, wenn abgeschaltet). Billig, darf oft aufgerufen werden. */
    fun ensureScheduled(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!Updater.isConfigured() || !Prefs(context).autoUpdateCheck) {
            scheduler.cancel(JOB_PERIODIC)
            scheduler.cancel(JOB_SOON)
            return
        }
        if (scheduler.getPendingJob(JOB_PERIODIC) != null) return
        scheduler.schedule(job(context, JOB_PERIODIC).setPeriodic(PERIOD_MS).build())
    }

    /** Ein bekanntes Update beim nächsten Laden im WLAN holen (nicht erst beim nächsten regulären Lauf). */
    fun scheduleSoon(context: Context) {
        val prefs = Prefs(context)
        if (!Updater.isConfigured() || !prefs.autoUpdateCheck || !prefs.autoInstallUpdates) return
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_SOON) != null) return
        scheduler.schedule(job(context, JOB_SOON).build())
    }

    private fun job(context: Context, id: Int): JobInfo.Builder =
        JobInfo.Builder(id, ComponentName(context, UpdateJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresCharging(true)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .setEstimatedNetworkBytes(250L * 1024 * 1024, 4L * 1024)
            .setPersisted(true) // übersteht Neustarts der Uhr
}

/** Führt die automatische Update-Prüfung aus (nur in der GitHub-Variante im Manifest eingetragen). */
class UpdateJobService : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        Updater.runAutomatic(applicationContext, params.network, { stopped }) { reschedule ->
            jobFinished(params, reschedule)
        }
        return true
    }

    /** Ladekabel gezogen oder WLAN weg: anhalten, der Download wird später fortgesetzt. */
    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
