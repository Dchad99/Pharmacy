package com.pharmacy.order.handler

import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.service.PatientViews
import com.pharmacy.order.service.StatusBroadcaster
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component

/**
 * Listens to every `order.#` event on a per-instance, auto-delete queue and pushes fresh state to the
 * browsers connected to this instance. With several app instances each one gets its own copy of the events.
 *
 * Any event can change "people ahead of you" for everyone, so all connected patients get a refresh.
 */
@Component
class StatusUpdatesListener(
    private val views: PatientViews,
    private val broadcaster: StatusBroadcaster,
) {
    @RabbitListener(queues = ["#{statusUpdatesQueue.name}"])
    fun onStatusChanged(event: OrderEvent) {
        broadcaster.subscribedOrderIds().forEach { id ->
            views.forOrder(id)?.let { broadcaster.pushOrder(id, it) }
        }
        broadcaster.pushBoard(views.board())
    }
}
