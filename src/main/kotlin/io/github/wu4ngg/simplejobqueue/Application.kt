package io.github.wu4ngg.simplejobqueue

import io.github.wu4ngg.simplejobqueue.db.configureDatabase
import io.github.wu4ngg.simplejobqueue.db.isReachable
import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.github.wu4ngg.simplejobqueue.repositories.EndpointRepository
import io.github.wu4ngg.simplejobqueue.endpoints.PostgresEndpointRepository
import io.github.wu4ngg.simplejobqueue.etc.testReceiver
import io.github.wu4ngg.simplejobqueue.models.AppRole
import io.github.wu4ngg.simplejobqueue.queue.PostgresDeliveryQueue
import io.github.wu4ngg.simplejobqueue.routes.apiRoutes
import io.github.wu4ngg.simplejobqueue.routes.deliveryRoutes
import io.github.wu4ngg.simplejobqueue.routes.healthRoutes
import io.github.wu4ngg.simplejobqueue.worker.DeliveryWorker
import io.github.wu4ngg.simplejobqueue.worker.Heartbeat
import io.github.wu4ngg.simplejobqueue.worker.LeaseReaper
import io.github.wu4ngg.simplejobqueue.worker.QueueDepthMetrics
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.server.application.*
import io.ktor.server.metrics.micrometer.MicrometerMetrics
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

fun Application.module() {
    val micrometerRegistry = PrometheusMeterRegistry(
        PrometheusConfig.DEFAULT
    )
    install(MicrometerMetrics) {
        registry = micrometerRegistry
        distributionStatisticConfig = DistributionStatisticConfig
            .Builder()
            .percentilesHistogram(true)
            .build()
    }
    val role = AppRole.parse(environment.config.property("app.role").getString())
    val instanceId =
        environment.config.propertyOrNull("app.instanceId")?.getString() ?: UUID.randomUUID().toString().take(8)
    val leaseSeconds = environment.config.property("queue.leaseSeconds").getString().toLong()
    val threshold = leaseSeconds.seconds
    configureSerialization()
    configureStatusPages()
    configureMonitoring()
    val heartbeat = if (role.runsWorker) Heartbeat() else null
    val isAlive = { heartbeat == null || !heartbeat.isStale(threshold) }
    val ds = if (role.needsDatabase) configureDatabase() else null
    val isReady: suspend () -> Boolean = { ds == null || ds.isReachable() }
    if (ds != null) {
        val endpoints: EndpointRepository = PostgresEndpointRepository(ds)
        val queue: DeliveryQueue = PostgresDeliveryQueue(ds, Duration.ofSeconds(leaseSeconds))
        if (role.servesApi) {
            routing {
                apiRoutes(endpoints, queue)
                deliveryRoutes(queue)
            }
        }
        if (heartbeat != null) {
            val client = HttpClient(CIO) {
                install(HttpTimeout) {
                    requestTimeoutMillis = 10_000
                    connectTimeoutMillis = 3_000
                }
            }
            monitor.subscribe(ApplicationStopped) {
                client.close()
            }
            val worker = DeliveryWorker(
                queue = queue,
                endpoints = endpoints,
                client = client,
                instanceId = instanceId,
                heartbeat = heartbeat,
                registry = micrometerRegistry
            )
            val depthMetric = QueueDepthMetrics(queue = queue, registry = micrometerRegistry)
            val reaper = LeaseReaper(queue = queue, registry = micrometerRegistry, instanceId = instanceId)
            launch { depthMetric.run(15.seconds) }
            val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val workerJob = workerScope.launch { worker.run(500.milliseconds) }
            monitor.subscribe(ApplicationStopping) {
                worker.requestStop()
                log.info("worker $instanceId --> draining...")
                runBlocking {
                    val drained = withTimeoutOrNull(15.seconds) {
                        workerJob.join()
                    }
                    if (drained == null) {
                        log.warn("worker $instanceId --> draining timed out.")
                        workerScope.cancel()
                        withTimeoutOrNull(2.seconds) { workerJob.join() }
                    } else {
                        log.info("worker $instanceId --> drain successful.")
                        workerScope.cancel()
                    }
                }

            }
            launch { reaper.run(15.seconds) }
        }
    }
    if (role.servesReceiver) {
        val failRate = environment.config.property("testReceiver.flakyReceiverFailureRate")
            .getString().toDouble()
        val delayMillis = environment.config.property("testReceiver.delayMillis").getString().toLong()

        routing {
            testReceiver(failRate, delayDuration = delayMillis.milliseconds)
        }
    }
    routing {
        healthRoutes(isAlive, isReady)
        get("/metrics") {
            call.respondText(micrometerRegistry.scrape())
        }
    }
}