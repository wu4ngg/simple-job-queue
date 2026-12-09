package io.github.wu4ngg.simplejobqueue.worker

import io.github.wu4ngg.simplejobqueue.models.Delivery
import io.github.wu4ngg.simplejobqueue.models.MAX_ATTEMPTS
import io.github.wu4ngg.simplejobqueue.models.decideFailedOutcome
import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.github.wu4ngg.simplejobqueue.repositories.EndpointRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory
import kotlin.time.Duration

class DeliveryWorker(
    private val queue: DeliveryQueue,
    private val endpoints: EndpointRepository,
    private val client: HttpClient,
    private val instanceId: String,
    private val heartbeat: Heartbeat,
    private val registry: MeterRegistry
) {
    private val log = LoggerFactory.getLogger(DeliveryWorker::class.java)
    private fun recordOutcome(applied: Boolean, delivery: Delivery, appliedOutcome: String) {
        if (!applied) {
            log.warn(
                "worker --> lost lease: instance $instanceId, delivery ${delivery.id}, attempt ${delivery.attempts}"
            )
            increaseAttemptsMetric("lost_lease")
        } else {
            increaseAttemptsMetric(appliedOutcome)
        }
    }

    private fun recordReaped(rows: Double) {
        registry.counter("sjq.lease.reaped").increment(rows)
    }

    /**
     * Increases sjq.delivery.attempt's outcome by 1
     * An outcome can be "failed", "succeeded", "dead", "lost_lease"
     */
    private fun increaseAttemptsMetric(outcome: String) {

        registry.counter("sjq.delivery.attempts", "outcome", outcome).increment()
    }

    private fun postTimer(result: String) = Timer.builder("sjq.delivery.post")
        .tag("result", result)
        .publishPercentileHistogram()
        .register(registry)


    suspend fun processNext(): Boolean {
        val claim = queue.claimNext() ?: return false
        val delivery = claim.delivery
        log.info("worker $instanceId --> claiming ${delivery.endpointId}: (id: ${delivery.id}, attempt #${delivery.attempts})")
        val endpoint = endpoints.get(delivery.endpointId)
        if (endpoint == null) {
            val res = queue.markFailed(claim, "Endpoint not found")
            val outcome = decideFailedOutcome(delivery.attempts)
            recordOutcome(res, delivery, outcome)
            return true
        }
        val sample = Timer.start(registry)
        val result: HttpResponse = try {
            client.post(endpoint.url) {
                contentType(ContentType.Application.Json)
                setBody(delivery.payload)
                header("X-Delivery-Id", delivery.id)
                header("X-Delivery-Attempt", delivery.attempts)
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            val timer = postTimer("error")
            sample.stop(timer)
            val res = queue.markFailed(claim, "${ex::class.simpleName}: ${ex.message}")
            val outcome = decideFailedOutcome(delivery.attempts)
            recordOutcome(res, delivery, outcome)
            return true
        }
        val timer = postTimer("${result.status.value / 100}xx")
        sample.stop(timer)
        if (result.status.isSuccess()) {
            val res = queue.markSucceeded(claim)
            recordOutcome(res, delivery, "succeeded")
        } else {
            val res = queue.markFailed(claim, "HTTP ${result.status.value}")
            val outcome = decideFailedOutcome(delivery.attempts)
            recordOutcome(res, delivery, outcome)
        }
        return true
    }

    suspend fun run(idleDelay: Duration) {
        log.info("Starting worker $instanceId")
        var willDelay: Boolean
        try {
            while (currentCoroutineContext().isActive) {
                heartbeat.beat()
                try {
                    val process = processNext()
                    if (!process) {
                        val rows = queue.reapExpired()
                        recordReaped(rows.toDouble())
                        if (rows > 0) {
                            log.warn("worker $instanceId --> Reaping $rows inflight deliveries.")
                        }
                    }
                    willDelay = !process
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    log.error("Exception occurred while processing delivery", ex)
                    willDelay = true
                }
                if (willDelay) {
                    delay(idleDelay)
                }
            }
        } finally {
            log.info("Ending worker $instanceId")
        }

    }
}
