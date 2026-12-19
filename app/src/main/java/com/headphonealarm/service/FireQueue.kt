package com.headphonealarm.service

/** Identity of one delivery. A snooze and a regular alarm may share the same row. */
internal data class FireRequest(
    val id: Long,
    val isSnooze: Boolean,
    val snoozeAt: Long,
    val regularGeneration: Long
)

internal data class Delivery(val request: FireRequest, val receivedAt: Long)

/**
 * Main-thread FIFO. Only the head may consume its stored occurrence. Pending alarms
 * remain recoverable from DataStore if Android reclaims the process during a ring.
 */
internal class FireQueue {
    private val deliveries = linkedMapOf<FireRequest, Delivery>()

    fun isEmpty() = deliveries.isEmpty()

    /** Return a delivery only when transitioning from idle to ringing. */
    fun offer(request: FireRequest, receivedAt: Long): Delivery? {
        if (request in deliveries) return null
        val delivery = Delivery(request, receivedAt)
        deliveries[request] = delivery
        return delivery.takeIf { deliveries.size == 1 }
    }

    fun advance(): Delivery? {
        val iterator = deliveries.values.iterator()
        if (!iterator.hasNext()) return null
        iterator.next()
        iterator.remove()
        return if (iterator.hasNext()) iterator.next() else null
    }

    fun clear() = deliveries.clear()
}
