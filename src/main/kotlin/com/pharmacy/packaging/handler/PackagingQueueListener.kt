package com.pharmacy.packaging.handler

import com.pharmacy.messaging.Queues
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import kotlin.random.Random

/** Routes approved orders into the packaging work list. */
@Component
class PackagingQueueListener(
    private val orders: OrderService,
    @Value("\${pharmacy.chaos.packaging-failure-rate:0}") private val failureRate: Double,
) {
    @RabbitListener(queues = [Queues.PACKAGING])
    fun onApproved(event: OrderEvent) {
        // Demo switch to show retries -> DLQ -> NEEDS_ATTENTION without breaking anything for real.
        if (failureRate > 0 && Random.nextDouble() < failureRate) {
            throw IllegalStateException("Simulated packaging failure for order ${event.orderId}")
        }
        orders.advance(event.orderId, OrderStatus.APPROVED, OrderStatus.AWAITING_PACKAGING)
    }
}
