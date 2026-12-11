package com.day.auraglass.core

import java.util.concurrent.CopyOnWriteArrayList

/** Cancels an observation. Always cancel in onDetached/onDestroy to avoid leaks. */
fun interface Subscription {
    fun cancel()
}

/**
 * A tiny observable value (dependency-free stand-in for StateFlow).
 * Observers get the current value immediately, then every distinct change.
 * All AuraGlass producers and consumers run on the main thread.
 */
class ValueStream<T>(initial: T) {
    private val observers = CopyOnWriteArrayList<(T) -> Unit>()

    @Volatile
    var value: T = initial
        set(v) {
            if (v == field) return
            field = v
            for (o in observers) o(v)
        }

    fun observe(observer: (T) -> Unit): Subscription {
        observers += observer
        observer(value)
        return Subscription { observers -= observer }
    }
}

/** Fire-and-forget events (dependency-free stand-in for SharedFlow). */
class EventStream<T> {
    private val observers = CopyOnWriteArrayList<(T) -> Unit>()

    fun emit(event: T) {
        for (o in observers) o(event)
    }

    fun observe(observer: (T) -> Unit): Subscription {
        observers += observer
        return Subscription { observers -= observer }
    }
}
