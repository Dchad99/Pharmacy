package com.pharmacy.order.events

import com.pharmacy.order.model.OrderStatus
import java.util.UUID

/** The only message type on the bus: "order X is now in status Y". Consumers re-read the DB for details. */
data class OrderEvent(val orderId: UUID, val status: OrderStatus)
