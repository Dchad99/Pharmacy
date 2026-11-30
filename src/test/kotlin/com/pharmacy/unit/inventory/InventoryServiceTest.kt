package com.pharmacy.unit.inventory

import com.pharmacy.common.NotFoundException
import com.pharmacy.inventory.repository.InventoryRepository
import com.pharmacy.inventory.service.InventoryService
import com.pharmacy.order.model.OrderItem
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class InventoryServiceTest {

    private val repository = mockk<InventoryRepository>(relaxed = true)
    private val service = InventoryService(repository)
    private val orderId = UUID.randomUUID()

    private val ibuprofen = OrderItem("ibuprofen", "Ibuprofen 400 mg", 2)
    private val atorvastatin = OrderItem("atorvastatin", "Atorvastatin 20 mg", 5)

    @Test
    fun `reserves every item when all are available`() {
        every { repository.lockStock(listOf("ibuprofen")) } returns mapOf("ibuprofen" to 20)

        val result = service.reserve(orderId, listOf(ibuprofen))

        assertTrue(result.reserved)
        verify(exactly = 1) { repository.take("ibuprofen", 2) }
        verify(exactly = 1) { repository.addReservation(orderId, "ibuprofen", 2) }
    }

    @Test
    fun `one short item means nothing is reserved - all or nothing`() {
        every { repository.lockStock(any()) } returns mapOf("ibuprofen" to 20, "atorvastatin" to 1)

        val result = service.reserve(orderId, listOf(ibuprofen, atorvastatin))

        assertFalse(result.reserved)
        assertEquals(listOf("Atorvastatin 20 mg"), result.shortages)
        verify(exactly = 0) { repository.take(any(), any()) }
        verify(exactly = 0) { repository.addReservation(any(), any(), any()) }
    }

    @Test
    fun `release puts every reserved item back`() {
        every { repository.removeReservations(orderId) } returns listOf("ibuprofen" to 2, "amoxicillin" to 1)

        assertEquals(2, service.release(orderId))
        verify { repository.putBack("ibuprofen", 2) }
        verify { repository.putBack("amoxicillin", 1) }
    }

    @Test
    fun `releasing twice is harmless`() {
        every { repository.removeReservations(orderId) } returns emptyList()

        assertEquals(0, service.release(orderId))
        verify(exactly = 0) { repository.putBack(any(), any()) }
    }

    @Test
    fun `restock validates quantity and medication`() {
        every { repository.putBack("aspirin", 5) } returns false

        assertThrows<IllegalArgumentException> { service.restock("ibuprofen", 0) }
        assertThrows<NotFoundException> { service.restock("aspirin", 5) }
    }
}
