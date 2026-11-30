package io.github.wu4ngg.simplejobqueue.models

enum class AppRole {
    ALL,
    RECEIVER,
    API,
    WORKER;
    companion object {
        fun parse(code: String): AppRole =
            entries.find { it.toCode() == code.lowercase() }
                ?: throw IllegalArgumentException("$code is invalid, valid codes are ${entries.joinToString { it.toCode() }}")
    }
    val runsWorker: Boolean get() = this == WORKER || this == ALL
    val needsDatabase: Boolean get() = this == API || this == WORKER || this == ALL
    val servesReceiver: Boolean get() = this == RECEIVER || this == ALL
    val servesApi: Boolean get() = this == API || this == ALL
}

fun AppRole.toCode(): String = when (this) {
    AppRole.ALL -> "all"
    AppRole.RECEIVER -> "receiver"
    AppRole.API -> "api"
    AppRole.WORKER -> "worker"
}