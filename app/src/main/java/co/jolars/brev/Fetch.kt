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
    val retention: Retention = Retention.Quarter,
    val bodyOverrides: Map<String, Retention> = emptyMap(),
) {
    fun bodies(key: String) = bodyOverrides[key] ?: retention

    fun interval(key: String) = overrides[key] ?: default

    fun schedules(keys: List<String>) = keys.groupBy(::interval) - FetchInterval.Manual

    fun json() =
        JSONObject()
            .put("retention", retention.days)
            .put("bodies", JSONObject(bodyOverrides.mapValues { it.value.days }))
            .put("default", default.minutes)
            .put("overrides", JSONObject(overrides.mapValues { it.value.minutes }))

    companion object {
        fun parse(json: JSONObject): FetchSettings {
            fun interval(minutes: Int) =
                FetchInterval.entries.find { it.minutes == minutes } ?: FetchInterval.Manual
            val overrides = json.optJSONObject("overrides") ?: JSONObject()
            val bodies = json.optJSONObject("bodies") ?: JSONObject()
            fun retention(days: Int) =
                Retention.entries.find { it.days == days } ?: Retention.Quarter
            return FetchSettings(
                interval(json.optInt("default")),
                overrides.keys().asSequence().associateWith { interval(overrides.optInt(it)) },
                retention(json.optInt("retention", 90)),
                bodies.keys().asSequence().associateWith { retention(bodies.optInt(it)) },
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

private const val SYNC = 101

internal const val MOVES = 102
internal const val DRAFTS = 103

internal fun scheduleSync(app: Application, id: Int = SYNC) {
    val scheduler = app.getSystemService(JobScheduler::class.java)
    if (scheduler.getPendingJob(id) == null) {
        val job =
            JobInfo.Builder(id, ComponentName(app, FetchService::class.java))
                .apply { if (id == DRAFTS) setMinimumLatency(60000) }
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS)
            throw MailFailure("Cannot schedule mail download.")
    }
}

class FetchService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val interval =
            FetchInterval.entries.firstOrNull {
                it.minutes == params.jobId && it != FetchInterval.Manual
            }
        if (interval == null && params.jobId !in setOf(SYNC, MOVES, DRAFTS)) return false
        jobs[params.jobId] = scope.launch {
            var retry = params.jobId == MOVES || params.jobId == DRAFTS
            try {
                val client = MailClient.shared(application)
                if (params.jobId == DRAFTS) {
                    client.load()
                    retry = client.drafts.retry()
                } else if (params.jobId == MOVES) retry = client.retryMoves()
                else {
                    if (interval != null) client.fetch(interval)
                    client.sync(interval)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave existing headers intact and try again at the next interval.
            } finally {
                if (isActive) {
                    jobs.remove(params.jobId)
                    jobFinished(params, retry)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return params.jobId in setOf(SYNC, MOVES, DRAFTS)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
