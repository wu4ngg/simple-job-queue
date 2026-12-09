package io.github.wu4ngg.simplejobqueue

import io.ktor.server.application.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.request.path
import org.slf4j.event.Level
val UNLOGGED_PATHS = setOf<String>("/healthz", "/readyz", "/metrics")
fun Application.configureMonitoring() {
    install(CallLogging) {
        level = Level.INFO
        filter { call -> call.request.path() !in UNLOGGED_PATHS }
    }
}
