package io.github.wu4ngg.simplejobqueue.worker

import io.github.wu4ngg.simplejobqueue.models.DeliveryStatus
import io.github.wu4ngg.simplejobqueue.models.toCode
import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.ktor.utils.io.CancellationException
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

class QueueDepthMetrics(private val queue: DeliveryQueue, private val registry: MeterRegistry) {
    private val log = LoggerFactory.getLogger(QueueDepthMetrics::class.java)
    private val pendingDepth = AtomicLong(0)
    private val inFlightDepth = AtomicLong(0)

    init {
        registry.gauge("sjq.queue.depth", Tags.of("status", DeliveryStatus.PENDING.toCode()), pendingDepth)
        registry.gauge("sjq.queue.depth", Tags.of("status", DeliveryStatus.IN_FLIGHT.toCode()), inFlightDepth)
    }

    suspend fun run(interval: Duration) {
        try {
            while (currentCoroutineContext().isActive) {
                try {
                    val depth = queue.depth()
                    pendingDepth.set(depth.pending)
                    inFlightDepth.set(depth.inflight)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    log.warn("Exception occurred while refreshing depth metric", ex)
                }
                delay(interval)
            }
        } finally {
            log.info("ending depth metrics gague refresh")
        }
    }
}