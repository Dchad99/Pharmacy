package com.pharmacy.unit.order

import com.pharmacy.inventory.service.InventoryService
import com.pharmacy.messaging.Outbox
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.InvalidTransitionException
import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.model.OrderStatus.APPROVED
import com.pharmacy.order.model.OrderStatus.AWAITING_PHARMACIST
import com.pharmacy.order.model.OrderStatus.COLLECTED
import com.pharmacy.order.model.OrderStatus.NEEDS_ATTENTION
import com.pharmacy.order.model.OrderStatus.RECEIVED
import com.pharmacy.order.model.OrderStatus.REJECTED
import com.pharmacy.order.repository.OrderRepository
import com.pharmacy.order.service.OrderService
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.UUID

class OrderServiceTest {

    private val orders = mockk<OrderRepository>()
    private val outbox = mockk<Outbox>(relaxed = true)
    private val inventory = mockk<InventoryService>()
    private val service = OrderService(orders, outbox, inventory)

    private val id = UUID.randomUUID()

    private fun order(status: OrderStatus, previous: OrderStatus? = null) =
        Order(id, "A-001", "Anna Smith", status, previous, null, Instant.now(), Instant.now())

    // ---- transitions ----

    @Test
    fun `transition announces the new status when the order actually moved`() {
        every { orders.updateStatus(id, AWAITING_PHARMACIST, APPROVED, null) } returns true

        assertTrue(service.transition(id, AWAITING_PHARMACIST, APPROVED))
        verify(exactly = 1) { outbox.enqueue("order.approved", OrderEvent(id, APPROVED)) }
    }

    @Test
    fun `stale or duplicate message moves nothing and announces nothing`() {
        every { orders.updateStatus(id, AWAITING_PHARMACIST, APPROVED, null) } returns false

        assertFalse(service.transition(id, AWAITING_PHARMACIST, APPROVED))
        verify { outbox wasNot Called }
    }

    @Test
    fun `illegal transition is refused before touching the database`() {
        assertThrows<InvalidTransitionException> { service.transition(id, RECEIVED, APPROVED) }
        verify { orders wasNot Called }
        verify { outbox wasNot Called }
    }

    // ---- staff actions ----

    @Test
    fun `staff cannot push a failed order forward, only reject it`() {
        every { orders.lockForUpdate(id) } returns order(NEEDS_ATTENTION, previous = APPROVED)
        every { orders.updateStatus(id, NEEDS_ATTENTION, REJECTED, "no stock") } returns true

        assertThrows<InvalidTransitionException> { service.staffAction(id, APPROVED) }
        service.staffAction(id, REJECTED, "no stock")

        verify(exactly = 1) { outbox.enqueue("order.rejected", OrderEvent(id, REJECTED)) }
    }

    @Test
    fun `retry restores the status the order had before the failure`() {
        every { orders.lockForUpdate(id) } returns order(NEEDS_ATTENTION, previous = APPROVED)
        every { orders.updateStatus(id, NEEDS_ATTENTION, APPROVED, null) } returns true

        service.retry(id)

        verify(exactly = 1) { outbox.enqueue("order.approved", OrderEvent(id, APPROVED)) }
    }

    @Test
    fun `retry is refused when nothing failed`() {
        every { orders.lockForUpdate(id) } returns order(AWAITING_PHARMACIST)

        assertThrows<InvalidTransitionException> { service.retry(id) }
        verify { outbox wasNot Called }
    }

    @Test
    fun `dead letter for a collected order is ignored`() {
        every { orders.lockForUpdate(id) } returns order(COLLECTED)

        service.flagForAttention(id, "failed")

        verify(exactly = 0) { orders.updateStatus(any(), any(), any(), any()) }
    }

    // ---- check-in ----

    @Test
    fun `invalid prescriptions are rejected before anything is written`() {
        every { inventory.medicationIds() } returns setOf("ibuprofen")

        assertThrows<IllegalArgumentException> { service.submit(" ", listOf("ibuprofen" to 1)) }
        assertThrows<IllegalArgumentException> { service.submit("Anna", emptyList()) }
        assertThrows<IllegalArgumentException> { service.submit("Anna", listOf("ibuprofen" to 1, "ibuprofen" to 2)) }
        assertThrows<IllegalArgumentException> { service.submit("Anna", listOf("aspirin" to 1)) }

        verify(exactly = 0) { orders.insert(any(), any(), any(), any()) }
        verify { outbox wasNot Called }
    }

    @Test
    fun `check-in stores the order with a trimmed name and announces it`() {
        every { inventory.medicationIds() } returns setOf("ibuprofen")
        every { orders.nextTicket() } returns "A-007"
        every { orders.insert(any(), any(), any(), any()) } just Runs
        every { orders.find(any()) } returns order(RECEIVED)

        service.submit("  Anna Smith ", listOf("ibuprofen" to 2))

        verify { orders.insert(any(), "A-007", "Anna Smith", listOf("ibuprofen" to 2)) }
        verify(exactly = 1) { outbox.enqueue("order.received", any()) }
    }
}
