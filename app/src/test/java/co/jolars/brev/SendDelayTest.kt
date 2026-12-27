package co.jolars.brev

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SendDelayTest {
    @Test
    fun choicesRoundTripAndUnknownSettingsUseTenSeconds() {
        SendDelay.entries.forEach { assertEquals(it, SendDelay.fromSeconds(it.seconds)) }
        assertEquals(SendDelay.Ten, SendDelay.fromSeconds(-1))
        assertEquals(SendDelay.Off, SendDelay.fromSeconds(0))
    }

    @Test
    fun undoWinsEvenIfSendNowIsTappedAfterward() = runBlocking {
        val window = SendWindow(10)
        val result = async(start = CoroutineStart.UNDISPATCHED) { window.awaitSend() }
        assertFalse(result.isCompleted)
        window.undo()
        window.sendNow()
        assertFalse(result.await())
    }

    @Test
    fun sendNowSkipsDelayAndCannotBeReversed() = runBlocking {
        val window = SendWindow(30)
        window.sendNow()
        window.undo()
        assertTrue(withTimeout(2000) { window.awaitSend() })
    }

    @Test
    fun elapsedWindowReleasesSendAutomatically() = runBlocking {
        val window = SendWindow(1)
        val result = async { window.awaitSend() }
        delay(100)
        assertFalse(result.isCompleted)
        assertTrue(withTimeout(3000) { result.await() })
    }

    @Test
    fun cancellingScopeDoesNotReleaseSend() = runBlocking {
        val window = SendWindow(10)
        var sent = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) { sent = window.awaitSend() }
        job.cancelAndJoin()
        assertFalse(sent)
    }
}
