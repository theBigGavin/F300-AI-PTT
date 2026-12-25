package com.f300.aiptt

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.File

/**
 * Durable "pending anchor" outbox and JobScheduler retry for audit-anchor remote reporting.
 *
 * When an anchor POST still fails after [AuditAnchorReporter]'s immediate single retry (e.g. the
 * device is offline or the management endpoint is down at boot), the anchor JSON is kept in the
 * app-private files directory and a persisted JobScheduler job is scheduled with exponential
 * backoff. The job re-reads the current `auditAnchorUrl`/`auditAnchorToken` from config and posts
 * the pending anchor when connectivity returns, even if the app was not resumed again. The outbox
 * is capped at [MAX_JOB_ATTEMPTS] background attempts per pending anchor; the next onResume always
 * attempts a fresh anchor and, on failure, overwrites the pending file and resets the counter.
 *
 * The pending file contains only the same non-secret anchor JSON that is exported to
 * `audit-anchor.json`; the bearer token is never persisted here.
 */
internal object AuditAnchorOutbox {
    const val FILE_NAME = "audit-anchor-pending.json"
    const val ATTEMPTS_FILE_NAME = "audit-anchor-pending.attempts"
    const val JOB_ID = 0x46533001
    const val MAX_JOB_ATTEMPTS = 5
    const val RETRY_MIN_LATENCY_MS = 5_000L
    const val RETRY_BACKOFF_MS = 10_000L

    fun pendingFile(dir: File): File = File(dir, FILE_NAME)
    fun attemptsFile(dir: File): File = File(dir, ATTEMPTS_FILE_NAME)

    /** Writes [json] atomically and resets the background attempt counter. */
    fun save(dir: File, json: String): Boolean {
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val target = pendingFile(dir)
            val temp = File(dir, FILE_NAME + ".tmp")
            temp.writeText(json, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    return false
                }
            }
            attemptsFile(dir).writeText("0")
            true
        } catch (_: Exception) {
            false
        }
    }

    fun read(dir: File): String? = try {
        val file = pendingFile(dir)
        if (file.isFile) file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() } else null
    } catch (_: Exception) {
        null
    }

    fun clear(dir: File) {
        pendingFile(dir).delete()
        attemptsFile(dir).delete()
    }

    fun attempts(dir: File): Int = try {
        val file = attemptsFile(dir)
        if (file.isFile) file.readText(Charsets.UTF_8).trim().toIntOrNull()?.coerceAtLeast(0) ?: 0 else 0
    } catch (_: Exception) {
        0
    }

    /** Increments and persists the background attempt counter; returns the new value. */
    fun recordAttempt(dir: File): Int {
        val next = attempts(dir) + 1
        try {
            attemptsFile(dir).writeText(next.toString())
        } catch (_: Exception) {
            // Counter persistence is best effort; the job still runs.
        }
        return next
    }

    fun save(context: Context, json: String): Boolean = save(context.filesDir, json)
    fun read(context: Context): String? = read(context.filesDir)
    fun clear(context: Context) = clear(context.filesDir)
    fun recordAttempt(context: Context): Int = recordAttempt(context.filesDir)

    /**
     * Schedules (or replaces) the persisted background retry job. Requires RECEIVE_BOOT_COMPLETED
     * for persisted jobs (already declared by the app). Any failure is swallowed: reporting must
     * never affect the UI.
     */
    fun scheduleRetry(context: Context) {
        try {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            scheduler.cancel(JOB_ID)
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, AuditAnchorRetryJobService::class.java))
                .setMinimumLatency(RETRY_MIN_LATENCY_MS)
                .setBackoffCriteria(RETRY_BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            scheduler.schedule(job)
        } catch (_: Exception) {
        }
    }

    fun cancelRetry(context: Context) {
        try {
            (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)?.cancel(JOB_ID)
        } catch (_: Exception) {
        }
    }
}

/**
 * JobScheduler entry point for delivering a pending audit anchor after a failed report. Runs on
 * the main thread only to start a short-lived worker; network I/O is never done on the main thread.
 */
class AuditAnchorRetryJobService : JobService() {
    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val pending = AuditAnchorOutbox.read(this)
        if (pending == null) {
            AuditAnchorOutbox.clear(this)
            return false
        }
        val config = AppConfig.load(this)
        val url = config.auditAnchorUrl
        val caPem = config.auditAnchorCaPem
        if (!AuditAnchorReporter.isActive(url, caPem)) return false
        val attempt = AuditAnchorOutbox.recordAttempt(this)
        val exportedAt = AuditAnchorReportStatus.exportedAtOf(pending)
        worker = Thread({
            val outcome = AuditAnchorReporter.postDetailed(url, pending, config.auditAnchorToken, caPem)
            val attemptedAt = System.currentTimeMillis()
            val delivered = outcome.ok
            AuditAnchorReportStatusStore.write(
                this,
                AuditAnchorReportStatus.fromOutcome(
                    outcome, exportedAt, attemptedAt, pendingRetained = !delivered, retryAttempt = attempt,
                ),
            )
            when {
                delivered -> {
                    AuditAnchorOutbox.clear(this)
                    jobFinished(params, false)
                }
                attempt >= AuditAnchorOutbox.MAX_JOB_ATTEMPTS -> {
                    // Give up background retries for this pending anchor; the next resume overwrites
                    // it with a fresh anchor and resets the attempt counter.
                    jobFinished(params, false)
                }
                else -> jobFinished(params, true)
            }
        }, "f300-audit-anchor-job").apply {
            isDaemon = true
            start()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        return true
    }
}
