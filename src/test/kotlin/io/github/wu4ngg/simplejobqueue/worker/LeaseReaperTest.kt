package io.github.wu4ngg.simplejobqueue.worker

import io.github.wu4ngg.simplejobqueue.endpoints.InMemoryEndpointRepository
import io.github.wu4ngg.simplejobqueue.models.DeliveryStatus
import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.github.wu4ngg.simplejobqueue.queue.InMemoryDeliveryQueue
import io.github.wu4ngg.simplejobqueue.queue.TestClock
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private class FlakyReapQueue(
    private val delegate: DeliveryQueue,
    private val onSecondTick: () -> Unit,
) : DeliveryQueue by delegate {
    private var calls = 0

    override suspend fun reapExpired(): Int {
        calls++
        if (calls == 1) throw RuntimeException("db blip")
        val rows = delegate.reapExpired()
        if (calls == 2) onSecondTick()
        return rows
    }
}

class LeaseReaperTest {
    val clock = TestClock(now = Instant.parse("2026-01-01T00:00:00Z"))
    val registry = SimpleMeterRegistry()

    @Test
    fun `reapOnce reaps expired lease and increments metric`(): Unit = runBlocking {
        val queue = InMemoryDeliveryQueue(clock, lease = Duration.ofSeconds(60))
        val endpointRep = InMemoryEndpointRepository()
        val endpoint = endpointRep.create("https://example.com")
        val delivery = queue.enqueue(endpoint.id, "{}")
        val claim = queue.claimNext()
        assertNotNull(claim)
        val claimedDelivery = queue.find(claim.delivery.id)
        assertNotNull(claimedDelivery)
        assertEquals(DeliveryStatus.IN_FLIGHT, claimedDelivery.status)
        assertEquals(1, claimedDelivery.attempts)
        clock.advance(Duration.ofSeconds(60))
        val reaper = LeaseReaper(
            queue,
            registry,
            instanceId = "abc"
        )
        assertEquals(0.0, registry.get("sjq.lease.reaped").counter().count())
        reaper.reapOnce()
        val reapedDelivery = queue.find(delivery.id)
        assertNotNull(reapedDelivery)
        assertEquals(DeliveryStatus.PENDING, reapedDelivery.status)
        assertEquals(1, reapedDelivery.attempts)
        assertEquals(1.0, registry.get("sjq.lease.reaped").counter().count())
    }

    @Test
    fun `reap loop still survives when reapExpired throws exception`(): Unit = runBlocking {
        val queue = InMemoryDeliveryQueue(clock, lease = Duration.ofSeconds(60))
        val endpointRep = InMemoryEndpointRepository()
        val endpoint = endpointRep.create("https://example.com")
        val delivery = queue.enqueue(endpoint.id, "{}")
        val claim = queue.claimNext()
        assertNotNull(claim)
        val claimedDelivery = queue.find(claim.delivery.id)
        assertNotNull(claimedDelivery)
        assertEquals(DeliveryStatus.IN_FLIGHT, claimedDelivery.status)
        assertEquals(1, claimedDelivery.attempts)
        clock.advance(Duration.ofSeconds(60))
        val secondTickDone = CompletableDeferred<Unit>()
        val flakyQueue = FlakyReapQueue(queue) {
            secondTickDone.complete(Unit)
        }
        val reaper = LeaseReaper(
            flakyQueue,
            registry = registry,
            instanceId = "abc"
        )
        withTimeout(2.seconds) {
            val job = launch { reaper.run(10.milliseconds) }
            secondTickDone.await()
            job.cancelAndJoin()
        }
        val reapedDelivery = queue.find(delivery.id)
        assertNotNull(reapedDelivery)
        assertEquals(DeliveryStatus.PENDING, reapedDelivery.status)
        assertEquals(1, reapedDelivery.attempts)
        assertEquals(1.0, registry.get("sjq.lease.reaped").counter().count())
    }
}