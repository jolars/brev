package co.jolars.brev

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SwipeExitTest {
    @Test
    fun rowFinishesInDragDirectionBeforeCollapsing() {
        for (direction in listOf(-1f, 1f)) {
            val action = if (direction < 0) SwipeAction.Delete else SwipeAction.Archive
            val exit = SwipeExit(action, direction * 180f, 400)
            val frames = mutableListOf<Pair<Float, Float>>()
            val clock =
                object : MonotonicFrameClock {
                    var nanos = 0L

                    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                        nanos += 16_000_000L
                        val result = onFrame(nanos)
                        frames.add(direction * exit.offset.value to exit.remaining.value)
                        return result
                    }
                }
            runBlocking(clock) { exit.finish() }
            assertTrue(frames.any { (x, height) -> x > 180f && x < 400f && height == 1f })
            assertTrue(frames.any { (x, height) -> x == 400f && height > 0f && height < 1f })
            assertTrue(
                frames.zipWithNext().all { (a, b) -> b.first >= a.first && b.second <= a.second }
            )
            assertEquals(400f to 0f, frames.last())
        }
    }
}
