package io.github.wu4ngg.simplejobqueue.worker

import io.github.wu4ngg.simplejobqueue.endpoints.InMemoryEndpointRepository
import io.github.wu4ngg.simplejobqueue.models.DeliveryStatus
import io.github.wu4ngg.simplejobqueue.models.Endpoint
import io.github.wu4ngg.simplejobqueue.queue.InMemoryDeliveryQueue
import io.github.wu4ngg.simplejobqueue.queue.TestClock
import io.github.wu4ngg.simplejobqueue.repositories.EndpointRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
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

private class SlowEndpointRepository(
    private val delegate: EndpointRepository,
    private val inFlightStarted: CompletableDeferred<Unit>,
    private val releaseDelivery: CompletableDeferred<Unit>,
) : EndpointRepository by delegate {
    override suspend fun get(id: String): Endpoint? {
        inFlightStarted.complete(Unit)
        releaseDelivery.await()
        return null
    }
}

class DeliveryWorkerTest {
    val clock = TestClock(now = Instant.parse("2026-01-01T00:00:00Z"))

    @Test
    fun `requestStop finishes inflight delivery and does not claim next`(): Unit = runBlocking {
        val queue = InMemoryDeliveryQueue(clock, Duration.ofSeconds(60))
        val inFlightStarted = CompletableDeferred<Unit>()
        val releaseDelivery = CompletableDeferred<Unit>()
        val del = queue.enqueue("1", "{}")
        clock.advance(Duration.ofSeconds(1))
        val del2 = queue.enqueue("2", "{}")
        val slowEndpoint =
            SlowEndpointRepository(
                delegate = InMemoryEndpointRepository(),
                inFlightStarted = inFlightStarted,
                releaseDelivery = releaseDelivery
            )
        HttpClient(CIO).use { client ->
            val worker = DeliveryWorker(
                queue = queue,
                endpoints = slowEndpoint,
                client = client,
                instanceId = "test",
                heartbeat = Heartbeat(),
                registry = SimpleMeterRegistry(),
            )
            withTimeout(2.seconds) {
                val job = launch { worker.run(10.milliseconds) }
                inFlightStarted.await()
                worker.requestStop()
                releaseDelivery.complete(Unit)
                job.join()
            }
        }
        val first = queue.find(del.id)
        assertNotNull(first)
        assertEquals(1, first.attempts)
        assertEquals(DeliveryStatus.PENDING, first.status)
        assertEquals("Endpoint not found", first.lastError)
        val second = queue.find(del2.id)
        assertNotNull(second)
        assertEquals(0, second.attempts)
        assertEquals(DeliveryStatus.PENDING, second.status)
    }
}