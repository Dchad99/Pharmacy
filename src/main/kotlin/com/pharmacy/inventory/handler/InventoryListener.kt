package com.pharmacy.inventory.handler

import com.pharmacy.inventory.service.InventoryService
import com.pharmacy.messaging.Queues
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/** RabbitMQ entry point of the inventory module. Thin: decisions are in the services. */
@Component
class InventoryListener(
    private val orders: OrderService,
    private val inventory: InventoryService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** order.received -> reserve stock -> STOCK_RESERVED or OUT_OF_STOCK. One transaction, acked after commit. */
    @RabbitListener(queues = [Queues.INVENTORY_RESERVE])
    @Transactional
    fun onOrderReceived(event: OrderEvent) {
        val order = orders.lockForProcessing(event.orderId)
        if (order == null || order.status != OrderStatus.RECEIVED) {
            log.info("Skipping reservation for {} (status={})", event.orderId, order?.status)
            return
        }
        val result = inventory.reserve(order.id, orders.items(order.id))
        if (result.reserved) {
            orders.transition(order.id, OrderStatus.RECEIVED, OrderStatus.STOCK_RESERVED)
        } else {
            orders.transition(
                order.id, OrderStatus.RECEIVED, OrderStatus.OUT_OF_STOCK,
                "Out of stock: ${result.shortages.joinToString()}.",
            )
        }
    }

    /** order.rejected -> give the reserved boxes back. */
    @RabbitListener(queues = [Queues.INVENTORY_RELEASE])
    @Transactional
    fun onOrderRejected(event: OrderEvent) {
        val released = inventory.release(event.orderId)
        log.info("Released {} reserved item(s) for rejected order {}", released, event.orderId)
    }
}
