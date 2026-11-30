package io.github.wu4ngg.simplejobqueue.worker

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class HeartbeatTest {
    private val time = TestTimeSource()
    @Test
    fun `fresh heartbeat is not stale`() {
        val heartbeat = Heartbeat(time)
        assertFalse(heartbeat.isStale(60.seconds))
    }

    @Test
    fun `heartbeat stales after 60 seconds and not stale after a new beat`() {
        val heartbeat = Heartbeat(time)
        time += 61.seconds
        assertTrue(heartbeat.isStale(60.seconds))
        heartbeat.beat()
        assertFalse(heartbeat.isStale(60.seconds))
    }
}
