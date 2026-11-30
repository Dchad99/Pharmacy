package com.pharmacy.order.model

/**
 * The prescription-to-patient state machine.
 *
 *   RECEIVED -> STOCK_RESERVED -> AWAITING_PHARMACIST -> APPROVED -> AWAITING_PACKAGING -> READY_FOR_PICKUP -> COLLECTED
 *        \-> OUT_OF_STOCK                    \-> REJECTED
 *
 * Any active order can be moved to NEEDS_ATTENTION when a message ends up in the dead-letter queue.
 * From there staff either retry (back to the previous status) or reject.
 */
enum class OrderStatus {
    RECEIVED,
    STOCK_RESERVED,
    OUT_OF_STOCK,
    AWAITING_PHARMACIST,
    APPROVED,
    REJECTED,
    AWAITING_PACKAGING,
    READY_FOR_PICKUP,
    COLLECTED,
    NEEDS_ATTENTION;

    /** Every status change is published to RabbitMQ under this routing key, e.g. `order.approved`. */
    val routingKey: String get() = "order." + name.lowercase()

    fun canTransitionTo(next: OrderStatus): Boolean = when {
        next == NEEDS_ATTENTION -> this != NEEDS_ATTENTION && this != COLLECTED
        this == NEEDS_ATTENTION -> true // retry restores the previous status; staff may also reject
        else -> next in normalNextSteps()
    }

    private fun normalNextSteps(): Set<OrderStatus> = when (this) {
        RECEIVED -> setOf(STOCK_RESERVED, OUT_OF_STOCK)
        STOCK_RESERVED -> setOf(AWAITING_PHARMACIST)
        AWAITING_PHARMACIST -> setOf(APPROVED, REJECTED)
        APPROVED -> setOf(AWAITING_PACKAGING)
        AWAITING_PACKAGING -> setOf(READY_FOR_PICKUP)
        READY_FOR_PICKUP -> setOf(COLLECTED)
        else -> emptySet()
    }

    companion object {
        /** Orders still moving through the pipeline, used for "N people ahead of you". */
        val IN_PROGRESS: Set<OrderStatus> =
            setOf(RECEIVED, STOCK_RESERVED, AWAITING_PHARMACIST, APPROVED, AWAITING_PACKAGING, NEEDS_ATTENTION)
    }
}

class InvalidTransitionException(from: OrderStatus, to: OrderStatus) :
    RuntimeException("Cannot move an order from $from to $to")
