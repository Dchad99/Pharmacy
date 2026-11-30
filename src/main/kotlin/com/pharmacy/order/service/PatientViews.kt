package com.pharmacy.order.service

import com.pharmacy.order.dto.BoardResponse
import com.pharmacy.order.dto.PatientViewResponse
import com.pharmacy.order.dto.PatientViewResponse.State
import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderItem
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.model.OrderStatus.APPROVED
import com.pharmacy.order.model.OrderStatus.AWAITING_PACKAGING
import com.pharmacy.order.model.OrderStatus.AWAITING_PHARMACIST
import com.pharmacy.order.model.OrderStatus.COLLECTED
import com.pharmacy.order.model.OrderStatus.NEEDS_ATTENTION
import com.pharmacy.order.model.OrderStatus.OUT_OF_STOCK
import com.pharmacy.order.model.OrderStatus.READY_FOR_PICKUP
import com.pharmacy.order.model.OrderStatus.RECEIVED
import com.pharmacy.order.model.OrderStatus.REJECTED
import com.pharmacy.order.model.OrderStatus.STOCK_RESERVED
import com.pharmacy.order.repository.OrderRepository
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Turns an internal order into what the patient sees, so the waiting-room screen never shows
 * things like "STOCK_RESERVED". Pure function, unit-tested in PatientViewMapperTest.
 */
object PatientViewMapper {
    const val TOTAL_STEPS = 4

    fun toResponse(order: Order, items: List<OrderItem>, aheadOfYou: Int): PatientViewResponse {
        val copy = describe(order.status, order)
        return PatientViewResponse(
            id = order.id,
            ticket = order.ticket,
            firstName = order.patientName.substringBefore(' '),
            step = copy.step,
            totalSteps = TOTAL_STEPS,
            state = copy.state,
            title = copy.title,
            message = copy.message,
            aheadOfYou = if (copy.state == State.IN_PROGRESS || copy.state == State.DELAYED) aheadOfYou else null,
            items = items.map { "${it.medicationName} × ${it.quantity}" },
            updatedAt = order.updatedAt,
        )
    }

    private data class Copy(val step: Int, val state: State, val title: String, val message: String)

    private fun describe(status: OrderStatus, order: Order): Copy = when (status) {
        RECEIVED, STOCK_RESERVED ->
            Copy(1, State.IN_PROGRESS, "Prescription received", "We're checking that everything is in stock.")
        AWAITING_PHARMACIST ->
            Copy(2, State.IN_PROGRESS, "Pharmacist check", "A pharmacist is reviewing your prescription.")
        APPROVED, AWAITING_PACKAGING ->
            Copy(3, State.IN_PROGRESS, "Preparing your medication", "Your medication is being picked and packed.")
        READY_FOR_PICKUP ->
            Copy(4, State.READY, "Ready for pickup!", "Please come to the counter and show ticket ${order.ticket}.")
        COLLECTED ->
            Copy(4, State.DONE, "All done", "Thanks for visiting. Get well soon!")
        OUT_OF_STOCK ->
            Copy(
                1, State.ACTION_NEEDED, "Some medication is out of stock",
                "${order.note ?: ""} Please come to the counter - the pharmacist will suggest an alternative.".trim(),
            )
        REJECTED ->
            Copy(
                2, State.ACTION_NEEDED, "The pharmacist would like a word",
                "Please come to the counter with ticket ${order.ticket}.",
            )
        NEEDS_ATTENTION -> {
            // Keep the patient on the step where it got stuck; don't expose technical details.
            val stuckAt = order.previousStatus?.takeIf { it != NEEDS_ATTENTION }
                ?.let { describe(it, order).step } ?: 1
            Copy(
                stuckAt, State.DELAYED, "Taking a little longer than usual",
                "Our staff has been notified and is on it. You don't need to do anything.",
            )
        }
    }
}

/** Read side for the patient screen and the waiting-room board. */
@Service
class PatientViews(private val orders: OrderRepository) {

    fun forOrder(id: UUID): PatientViewResponse? =
        orders.find(id)?.let { PatientViewMapper.toResponse(it, orders.items(it.id), orders.countAhead(it)) }

    fun board(): BoardResponse {
        val open = orders.findByStatuses(OrderStatus.IN_PROGRESS + READY_FOR_PICKUP)
        return BoardResponse(
            preparing = open.filter { it.status != READY_FOR_PICKUP }.map { it.ticket },
            ready = open.filter { it.status == READY_FOR_PICKUP }.map { it.ticket },
        )
    }
}
