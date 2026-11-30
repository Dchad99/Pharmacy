package com.pharmacy.order.service

import org.springframework.http.MediaType
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the open Server-Sent-Events connections of this instance.
 * Patients subscribe to their own order; the waiting-room board subscribes to everything.
 */
@Component
class StatusBroadcaster {

    private val orderSubscribers = ConcurrentHashMap<UUID, MutableSet<SseEmitter>>()
    private val boardSubscribers: MutableSet<SseEmitter> = ConcurrentHashMap.newKeySet()

    fun subscribeOrder(orderId: UUID, initial: Any): SseEmitter {
        val emitter = SseEmitter(TIMEOUT_MS)
        orderSubscribers.compute(orderId) { _, set -> (set ?: ConcurrentHashMap.newKeySet()).also { it.add(emitter) } }
        val cleanup = Runnable {
            orderSubscribers.computeIfPresent(orderId) { _, set -> set.remove(emitter); if (set.isEmpty()) null else set }
        }
        emitter.onCompletion(cleanup)
        emitter.onTimeout(cleanup)
        emitter.onError { cleanup.run() }
        send(emitter, initial) // the client always starts from the current state, also after a reconnect
        return emitter
    }

    fun subscribeBoard(initial: Any): SseEmitter {
        val emitter = SseEmitter(TIMEOUT_MS)
        boardSubscribers.add(emitter)
        emitter.onCompletion { boardSubscribers.remove(emitter) }
        emitter.onTimeout { boardSubscribers.remove(emitter) }
        emitter.onError { boardSubscribers.remove(emitter) }
        send(emitter, initial)
        return emitter
    }

    fun subscribedOrderIds(): Set<UUID> = orderSubscribers.keys.toSet()

    fun pushOrder(orderId: UUID, view: Any) {
        orderSubscribers[orderId]?.forEach { send(it, view) }
    }

    fun pushBoard(board: Any) {
        boardSubscribers.forEach { send(it, board) }
    }

    /** Keeps idle connections alive through proxies and detects dead clients. */
    @Scheduled(fixedRate = 15_000)
    fun heartbeat() {
        (orderSubscribers.values.flatten() + boardSubscribers).forEach { emitter ->
            try {
                emitter.send(SseEmitter.event().comment("ping"))
            } catch (e: Exception) {
                emitter.completeWithError(e)
            }
        }
    }

    private fun send(emitter: SseEmitter, payload: Any) {
        try {
            emitter.send(SseEmitter.event().name("status").data(payload, MediaType.APPLICATION_JSON))
        } catch (e: Exception) {
            emitter.completeWithError(e)
        }
    }

    companion object {
        private const val TIMEOUT_MS = 30 * 60 * 1000L // browsers reconnect automatically after this
    }
}
