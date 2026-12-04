package com.pharmacy.order.handler

import com.fasterxml.jackson.databind.ObjectMapper
import com.pharmacy.messaging.Messaging
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.service.OrderService
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component

/**
 * Lives in the order module because it changes an order's status; messaging only provides the plumbing
 * (the dead-letter exchange and queue declared in RabbitTopology).
 *
 * A message lands here after its consumer failed all retries.
 * Instead of failing silently, the order is flagged NEEDS_ATTENTION: staff see it highlighted
 * with a Retry button, the patient sees "taking a little longer" instead of a frozen screen.
 */
@Component
class DeadLetterListener(private val orders: OrderService, private val mapper: ObjectMapper) {

    private val log = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [Messaging.DEAD_LETTER_QUEUE])
    fun onDeadLetter(message: Message) {
        // x-death lists every hop, newest first. The failing step is where it was *rejected*;
        // "expired" entries are just the waits in the retry queues.
        val failedQueue = message.messageProperties.xDeathHeader
            ?.firstOrNull { it["reason"]?.toString() == "rejected" }
            ?.get("queue") ?: "unknown"
        val event = try {
            mapper.readValue(message.body, OrderEvent::class.java)
        } catch (e: Exception) {
            log.error("Unreadable dead letter from {}: {}", failedQueue, String(message.body))
            return
        }
        log.error("Order {} failed in '{}' after all retries", event.orderId, failedQueue)
        orders.flagForAttention(event.orderId, "Processing failed in '$failedQueue' after retries")
    }
}
