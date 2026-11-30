package com.pharmacy.order.service

import com.pharmacy.common.NotFoundException
import com.pharmacy.inventory.service.InventoryService
import com.pharmacy.messaging.Outbox
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.InvalidTransitionException
import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderItem
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.repository.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class OrderService(
    private val orders: OrderRepository,
    private val outbox: Outbox,
    private val inventory: InventoryService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun submit(patientName: String, items: List<Pair<String, Int>>): Order {
        require(patientName.isNotBlank()) { "Patient name is required" }
        require(items.isNotEmpty()) { "A prescription needs at least one medication" }
        require(items.map { it.first }.toSet().size == items.size) { "Each medication can appear only once" }
        val known = inventory.medicationIds()
        items.forEach { (medicationId, _) -> require(medicationId in known) { "Unknown medication: $medicationId" } }

        val id = UUID.randomUUID()
        orders.insert(id, orders.nextTicket(), patientName.trim(), items)
        outbox.enqueue(OrderStatus.RECEIVED.routingKey, OrderEvent(id, OrderStatus.RECEIVED))
        log.info("Order {} received", id)
        return orders.find(id)!!
    }

    /** For other modules' consumers: row-locks the order for the rest of their transaction. */
    @Transactional
    fun lockForProcessing(id: UUID): Order? = orders.lockForUpdate(id)

    fun items(orderId: UUID): List<OrderItem> = orders.items(orderId)

    /**
     * Moves the order from [expected] to [next] and, in the same transaction, writes the status event to the outbox.
     * Returns false if the order is no longer in [expected] (duplicate or stale message).
     */
    @Transactional
    fun transition(id: UUID, expected: OrderStatus, next: OrderStatus, note: String? = null): Boolean {
        if (!expected.canTransitionTo(next)) throw InvalidTransitionException(expected, next)
        val moved = orders.updateStatus(id, expected, next, note)
        if (moved) {
            outbox.enqueue(next.routingKey, OrderEvent(id, next))
            log.info("Order {}: {} -> {}", id, expected, next)
        }
        return moved
    }

    /** For message consumers: idempotent, quietly skips messages that are no longer relevant. */
    @Transactional
    fun advance(id: UUID, expected: OrderStatus, next: OrderStatus) {
        if (!transition(id, expected, next)) {
            log.info("Order {} is no longer {}, ignoring duplicate/stale message", id, expected)
        }
    }

    /** For staff buttons: fails loudly (409) if the action doesn't fit the current status. */
    @Transactional
    fun staffAction(id: UUID, next: OrderStatus, note: String? = null) {
        val order = orders.lockForUpdate(id) ?: throw NotFoundException("Order $id not found")
        val allowed = order.status.canTransitionTo(next) &&
            (order.status != OrderStatus.NEEDS_ATTENTION || next == OrderStatus.REJECTED)
        if (!allowed) throw InvalidTransitionException(order.status, next)
        transition(id, order.status, next, note)
    }

    /** Called when a message for this order lands in the dead-letter queue. */
    @Transactional
    fun flagForAttention(id: UUID, reason: String) {
        val order = orders.lockForUpdate(id) ?: return
        if (!order.status.canTransitionTo(OrderStatus.NEEDS_ATTENTION)) return
        transition(id, order.status, OrderStatus.NEEDS_ATTENTION, reason)
    }

    /**
     * Restores the status the order had before it failed. That re-emits the same routing key,
     * so the step that failed is simply tried again.
     */
    @Transactional
    fun retry(id: UUID) {
        val order = orders.lockForUpdate(id) ?: throw NotFoundException("Order $id not found")
        val previous = order.previousStatus
        if (order.status != OrderStatus.NEEDS_ATTENTION || previous == null) {
            throw InvalidTransitionException(order.status, previous ?: order.status)
        }
        transition(id, OrderStatus.NEEDS_ATTENTION, previous)
    }
}
