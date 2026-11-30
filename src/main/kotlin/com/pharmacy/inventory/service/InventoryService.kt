package com.pharmacy.inventory.service

import com.pharmacy.common.NotFoundException
import com.pharmacy.inventory.model.Medication
import com.pharmacy.inventory.model.ReservationResult
import com.pharmacy.inventory.repository.InventoryRepository
import com.pharmacy.order.model.OrderItem
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * The inventory module's public API. Controllers, the inventory consumer and other modules
 * go through this service; nobody outside the module touches [InventoryRepository].
 */
@Service
class InventoryService(private val inventory: InventoryRepository) {

    fun catalog(): List<Medication> = inventory.all()

    fun medicationIds(): Set<String> = inventory.medicationIds()

    /**
     * All-or-nothing: locks the stock rows, and only if every item is available takes the stock
     * and records the reservation. Otherwise nothing is touched and the short items are named.
     */
    @Transactional
    fun reserve(orderId: UUID, items: List<OrderItem>): ReservationResult {
        val stock = inventory.lockStock(items.map { it.medicationId })
        val shortages = items.filter { (stock[it.medicationId] ?: 0) < it.quantity }.map { it.medicationName }
        if (shortages.isNotEmpty()) return ReservationResult(shortages)

        items.forEach { item ->
            inventory.take(item.medicationId, item.quantity)
            inventory.addReservation(orderId, item.medicationId, item.quantity)
        }
        return ReservationResult(emptyList())
    }

    /** Puts reserved stock back on the shelf. Idempotent: a second call finds no reservations. */
    @Transactional
    fun release(orderId: UUID): Int {
        val released = inventory.removeReservations(orderId)
        released.forEach { (medicationId, quantity) -> inventory.putBack(medicationId, quantity) }
        return released.size
    }

    @Transactional
    fun restock(medicationId: String, quantity: Int) {
        require(quantity in 1..1000) { "Quantity must be between 1 and 1000" }
        if (!inventory.putBack(medicationId, quantity)) throw NotFoundException("Unknown medication $medicationId")
    }
}
