package com.pharmacy.unit.order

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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OrderStatusTest {

    @Test
    fun `happy path is allowed step by step`() {
        val path = listOf(RECEIVED, STOCK_RESERVED, AWAITING_PHARMACIST, APPROVED, AWAITING_PACKAGING, READY_FOR_PICKUP, COLLECTED)
        path.zipWithNext().forEach { (from, to) -> assertTrue(from.canTransitionTo(to), "$from -> $to") }
    }

    @Test
    fun `pharmacist approval cannot be skipped`() {
        assertFalse(STOCK_RESERVED.canTransitionTo(APPROVED))
        assertFalse(AWAITING_PHARMACIST.canTransitionTo(AWAITING_PACKAGING))
        assertFalse(RECEIVED.canTransitionTo(READY_FOR_PICKUP))
    }

    @Test
    fun `terminal states stay terminal`() {
        OrderStatus.entries.filter { it != NEEDS_ATTENTION }.forEach { next ->
            assertFalse(COLLECTED.canTransitionTo(next), "COLLECTED -> $next")
            assertFalse(OUT_OF_STOCK.canTransitionTo(next), "OUT_OF_STOCK -> $next")
        }
    }

    @Test
    fun `any open order can be flagged for attention, collected ones cannot`() {
        assertTrue(RECEIVED.canTransitionTo(NEEDS_ATTENTION))
        assertTrue(APPROVED.canTransitionTo(NEEDS_ATTENTION))
        assertTrue(REJECTED.canTransitionTo(NEEDS_ATTENTION)) // e.g. releasing stock failed
        assertFalse(COLLECTED.canTransitionTo(NEEDS_ATTENTION))
        assertFalse(NEEDS_ATTENTION.canTransitionTo(NEEDS_ATTENTION))
    }

    @Test
    fun `routing keys are derived from the status`() {
        assertEquals("order.received", RECEIVED.routingKey)
        assertEquals("order.ready_for_pickup", READY_FOR_PICKUP.routingKey)
    }
}
