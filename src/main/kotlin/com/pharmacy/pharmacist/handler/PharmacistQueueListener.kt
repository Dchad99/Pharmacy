package com.pharmacy.pharmacist.handler

import com.pharmacy.messaging.Queues
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component

/**
 * Routes reserved orders into the pharmacist's work list.
 * Inventory only knows "stock is reserved"; deciding that a pharmacist reviews next is this module's job.
 */
@Component
class PharmacistQueueListener(private val orders: OrderService) {

    @RabbitListener(queues = [Queues.PHARMACIST_REVIEW])
    fun onStockReserved(event: OrderEvent) {
        orders.advance(event.orderId, OrderStatus.STOCK_RESERVED, OrderStatus.AWAITING_PHARMACIST)
    }
}
