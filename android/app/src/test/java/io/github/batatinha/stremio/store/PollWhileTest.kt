package io.github.batatinha.stremio.store

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PollWhileTest {
    @Test fun pollsOnlyWhileVisible() = runBlocking {
        val visible = MutableStateFlow(false)
        val runs = AtomicInteger()
        val job = launch(Dispatchers.Default) { pollWhile(visible, 20) { runs.incrementAndGet() } }

        // In the background: nothing.
        delay(300)
        assertEquals(0, runs.get())

        // Back on screen: right away, then every interval.
        visible.value = true
        withTimeout(2_000) { while (runs.get() < 3) delay(5) }

        // Background again: at most the run already waiting out its interval.
        visible.value = false
        delay(50)
        val stopped = runs.get()
        delay(300)
        assertTrue("ran ${runs.get() - stopped} times in the background", runs.get() - stopped <= 1)

        job.cancelAndJoin()
    }
}
