package io.github.wu4ngg.simplejobqueue.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.healthRoutes(isAlive: () -> Boolean, isReady: suspend () -> Boolean) {
    get("/healthz") {
        val alive = isAlive()
        if (!alive) {
            call.respond(HttpStatusCode.ServiceUnavailable)
        } else {
            call.respond(HttpStatusCode.OK)
        }
    }

    get("/readyz") {
        val ready = isReady()
        if (!ready) {
            call.respond(HttpStatusCode.ServiceUnavailable)
        } else {
            call.respond(HttpStatusCode.OK)
        }
    }
}