package com.pharmacy.unit.order

import com.pharmacy.order.dto.PatientViewResponse
import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderItem
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.PatientViewMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class PatientViewTest {

    private fun order(status: OrderStatus, previous: OrderStatus? = null, note: String? = null) = Order(
        id = UUID.randomUUID(),
        ticket = "A-042",
        patientName = "Anna Smith",
        status = status,
        previousStatus = previous,
        note = note,
        createdAt = Instant.now(),
        updatedAt = Instant.now(),
    )

    private val items = listOf(OrderItem("ibuprofen", "Ibuprofen 400 mg", 2))

    @Test
    fun `internal statuses are folded into four patient steps`() {
        assertEquals(1, PatientViewMapper.toResponse(order(OrderStatus.STOCK_RESERVED), items, 0).step)
        assertEquals(2, PatientViewMapper.toResponse(order(OrderStatus.AWAITING_PHARMACIST), items, 0).step)
        assertEquals(3, PatientViewMapper.toResponse(order(OrderStatus.APPROVED), items, 0).step)
        assertEquals(4, PatientViewMapper.toResponse(order(OrderStatus.READY_FOR_PICKUP), items, 0).step)
    }

    @Test
    fun `ready view tells the patient where to go and hides the queue position`() {
        val view = PatientViewMapper.toResponse(order(OrderStatus.READY_FOR_PICKUP), items, 3)
        assertEquals(PatientViewResponse.State.READY, view.state)
        assertTrue(view.message.contains("A-042"))
        assertNull(view.aheadOfYou)
    }

    @Test
    fun `a failed order stays on the step where it got stuck and shows a calm message`() {
        val view = PatientViewMapper.toResponse(order(OrderStatus.NEEDS_ATTENTION, previous = OrderStatus.APPROVED), items, 1)
        assertEquals(PatientViewResponse.State.DELAYED, view.state)
        assertEquals(3, view.step)
        assertTrue(!view.message.contains("Processing failed"))
    }

    @Test
    fun `only first name and plain item names are exposed`() {
        val view = PatientViewMapper.toResponse(order(OrderStatus.RECEIVED), items, 2)
        assertEquals("Anna", view.firstName)
        assertEquals(listOf("Ibuprofen 400 mg × 2"), view.items)
        assertEquals(2, view.aheadOfYou)
    }
}
