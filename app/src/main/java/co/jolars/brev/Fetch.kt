package co.jolars.brev

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONObject

// Keep the cached header page consistent with successful local mailbox changes.
internal fun JSONObject.applyChange(request: JSONObject): Boolean {
    val id = request.optJSONObject("id") ?: return false
    if (id.getString("folder") != Folder.Inbox.name) return false
    val messages = getJSONArray("messages")
    for (index in 0 until messages.length()) {
        val row = messages.getJSONObject(index)
        if (
            row.getLong("uid") != id.getLong("uid") ||
                row.getLong("validity") != id.getLong("validity")
        )
            continue
        when (request.getString("op")) {
            "seen" -> row.put("seen", request.getBoolean("seen"))
            "archive",
            "delete" -> messages.remove(index)
            else -> return false
        }
        return true
    }
    return false
}

enum class FetchInterval(val minutes: Int, val label: String) {
    Manual(0, "Manual"),
    QuarterHour(15, "Every 15 minutes"),
    HalfHour(30, "Every 30 minutes"),
    Hour(60, "Hourly");

    val millis
        get() = TimeUnit.MINUTES.toMillis(minutes.toLong())
}

data class FetchSettings(
    val default: FetchInterval = FetchInterval.Manual,
    val overrides: Map<String, FetchInterval> = emptyMap(),
) {
    fun interval(key: String) = overrides[key] ?: default

    fun schedules(keys: List<String>) = keys.groupBy(::interval) - FetchInterval.Manual

    fun json() =
        JSONObject()
            .put("default", default.minutes)
            .put("overrides", JSONObject(overrides.mapValues { it.value.minutes }))

    companion object {
        fun parse(json: JSONObject): FetchSettings {
            fun interval(minutes: Int) =
                FetchInterval.entries.find { it.minutes == minutes } ?: FetchInterval.Manual
            val overrides = json.optJSONObject("overrides") ?: JSONObject()
            return FetchSettings(
                interval(json.optInt("default")),
                overrides.keys().asSequence().associateWith { interval(overrides.optInt(it)) },
            )
        }
    }
}

internal fun scheduleFetch(app: Application, intervals: Set<FetchInterval>) {
    val scheduler = app.getSystemService(JobScheduler::class.java)
    val service = ComponentName(app, FetchService::class.java)
    for (interval in FetchInterval.entries) {
        if (interval == FetchInterval.Manual) continue
        val id = interval.minutes
        val pending = scheduler.getPendingJob(id)
        if (interval !in intervals) {
            if (pending != null) scheduler.cancel(id)
        } else if (pending == null) {
            val job =
                JobInfo.Builder(id, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setPeriodic(interval.millis)
                    .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS)
                throw MailFailure("Android could not schedule automatic fetching.")
        }
    }
}

class FetchService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val interval =
            FetchInterval.entries.firstOrNull {
                it.minutes == params.jobId && it != FetchInterval.Manual
            } ?: return false
        jobs[params.jobId] = scope.launch {
            try {
                MailClient.shared(application).fetch(interval)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave existing headers intact and try again at the next interval.
            } finally {
                if (isActive) {
                    jobs.remove(params.jobId)
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
