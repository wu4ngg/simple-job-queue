package io.github.wu4ngg.simplejobqueue.worker

import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory
import kotlin.time.Duration

class LeaseReaper(
    private val queue: DeliveryQueue,
    private val registry: MeterRegistry,
    private val instanceId: String
) {
    private val log = LoggerFactory.getLogger(LeaseReaper::class.java)
    private val reapedCounter = registry.counter("sjq.lease.reaped")

    internal suspend fun reapOnce() {
        try {
            val rows = queue.reapExpired()
            if (rows > 0) {
                log.warn("LeaseReaper {} --> reaped {} deliveries", instanceId, rows)
                reapedCounter.increment(rows.toDouble())
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            log.error("LeaseReaper $instanceId --> reaping failed", ex)
        }
    }

    suspend fun run(interval: Duration) {
        try {
            while (currentCoroutineContext().isActive) {
                reapOnce()
                delay(interval)
            }
        } finally {
            log.info("LeaseReaper $instanceId --> stopped")
        }
    }
}