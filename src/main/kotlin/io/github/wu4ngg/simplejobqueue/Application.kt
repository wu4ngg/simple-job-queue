package io.github.wu4ngg.simplejobqueue

import io.github.wu4ngg.simplejobqueue.db.configureDatabase
import io.github.wu4ngg.simplejobqueue.queue.DeliveryQueue
import io.github.wu4ngg.simplejobqueue.repositories.EndpointRepository
import io.github.wu4ngg.simplejobqueue.endpoints.PostgresEndpointRepository
import io.github.wu4ngg.simplejobqueue.etc.testReceiver
import io.github.wu4ngg.simplejobqueue.models.AppRole
import io.github.wu4ngg.simplejobqueue.queue.PostgresDeliveryQueue
import io.github.wu4ngg.simplejobqueue.routes.apiRoutes
import io.github.wu4ngg.simplejobqueue.routes.deliveryRoutes
import io.github.wu4ngg.simplejobqueue.worker.DeliveryWorker
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.server.application.*
import io.ktor.server.routing.routing
import kotlinx.coroutines.launch
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

fun Application.module() {
    val role = AppRole.parse(environment.config.property("app.role").getString())
    val instanceId = environment.config.propertyOrNull("app.instanceId")?.getString() ?: UUID.randomUUID().toString().take(8)
    configureSerialization()
    configureStatusPages()
    configureMonitoring()
        if (role.needsDatabase) {
            val ds = configureDatabase()
            val leaseSeconds = environment.config.property("queue.leaseSeconds").getString().toLong()
            val endpoints: EndpointRepository = PostgresEndpointRepository(ds)
            val queue: DeliveryQueue = PostgresDeliveryQueue(ds, Duration.ofSeconds(leaseSeconds))
            if (role.servesApi) {
                routing {
                    apiRoutes(endpoints, queue)
                    deliveryRoutes(queue)
                }
            }
            if (role.runsWorker) {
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
                )
                launch { worker.run(500.milliseconds) }
            }
        }
        if (role.servesReceiver) {
            val failRate = environment.config.property("testReceiver.flakyReceiverFailureRate")
                .getString().toDouble()
            routing {
                testReceiver(failRate)
            }
        }
}