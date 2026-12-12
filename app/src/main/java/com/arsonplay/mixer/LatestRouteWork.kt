package com.arsonplay.mixer

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The route worker has one current job and at most one pending intent. */
internal class LatestRouteWork(private val worker: Executor) {
    private val pending = AtomicReference<(() -> Unit)?>(null)
    private val draining = AtomicBoolean(false)

    fun submit(onFailure: (RuntimeException) -> Unit = { throw it }, task: () -> Unit) {
        pending.set {
            try { task() }
            catch (failure: RuntimeException) { onFailure(failure) }
        }
        if (draining.compareAndSet(false, true)) worker.execute(::drain)
    }

    private fun drain() {
        do {
            try {
                while (true) {
                    val work = pending.getAndSet(null) ?: break
                    work()
                }
            } finally {
                draining.set(false)
            }
        } while (pending.get() != null && draining.compareAndSet(false, true))
    }
}
