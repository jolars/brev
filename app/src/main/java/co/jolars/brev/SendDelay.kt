package co.jolars.brev

import androidx.compose.runtime.*
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class SendDelay(val seconds: Int) {
    Off(0),
    Five(5),
    Ten(10),
    Twenty(20),
    Thirty(30);

    val label
        get() = if (this == Off) "Off" else "$seconds seconds"

    companion object {
        fun fromSeconds(value: Int) = entries.find { it.seconds == value } ?: Ten
    }
}

// One decision per send. A stale tap cannot affect a subsequent draft or send twice.
internal class SendWindow(seconds: Int) {
    private val started = TimeSource.Monotonic.markNow()
    private val durationMillis = seconds * 1000L
    private val decision = CompletableDeferred<Boolean>()
    var remaining by mutableIntStateOf(seconds)
        private set

    fun undo() {
        decision.complete(false)
    }

    fun sendNow() {
        decision.complete(true)
    }

    suspend fun awaitSend(): Boolean = coroutineScope {
        val timer = launch {
            while (true) {
                val left = durationMillis - started.elapsedNow().inWholeMilliseconds
                if (left <= 0) break
                remaining = ((left + 999) / 1000).toInt()
                delay(left - (remaining - 1) * 1000L)
            }
            sendNow()
        }
        try {
            decision.await()
        } finally {
            timer.cancel()
        }
    }
}
