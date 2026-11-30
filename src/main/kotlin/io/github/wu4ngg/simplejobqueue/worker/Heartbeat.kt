package io.github.wu4ngg.simplejobqueue.worker

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

class Heartbeat(private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
    @Volatile
    private var lastBeat: ComparableTimeMark = timeSource.markNow()

    fun beat() {
        lastBeat = timeSource.markNow()
    }

    fun isStale(threshold: Duration): Boolean {
        return lastBeat.elapsedNow() > threshold
    }
}
