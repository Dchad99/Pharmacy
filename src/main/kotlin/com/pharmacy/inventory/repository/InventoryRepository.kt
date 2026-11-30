package com.pharmacy.inventory.repository

import com.pharmacy.inventory.model.Medication
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/** Data access only. Rules (all-or-nothing reservation, validation) live in [InventoryService]. */
@Repository
class InventoryRepository(private val jdbc: JdbcClient) {

    private val mapper = RowMapper { rs, _ ->
        Medication(rs.getString("id"), rs.getString("name"), rs.getString("category"), rs.getInt("available"))
    }

    fun all(): List<Medication> = jdbc.sql("select * from medications order by name").query(mapper).list()

    fun medicationIds(): Set<String> = jdbc.sql("select id from medications").query(String::class.java).list().toSet()

    fun available(medicationId: String): Int? =
        jdbc.sql("select available from medications where id = :id")
            .param("id", medicationId)
            .query(Int::class.javaObjectType)
            .optional()
            .orElse(null)

    /**
     * Locks the stock rows of these medications until the transaction ends and returns id -> available.
     * Rows are locked in a fixed order (by id) so two concurrent orders can't deadlock each other.
     */
    fun lockStock(medicationIds: Collection<String>): Map<String, Int> =
        jdbc.sql("select id, available from medications where id in (:ids) order by id for update")
            .param("ids", medicationIds)
            .query(RowMapper { rs, _ -> rs.getString("id") to rs.getInt("available") })
            .list()
            .toMap()

    fun take(medicationId: String, quantity: Int) {
        jdbc.sql("update medications set available = available - :qty where id = :id")
            .param("qty", quantity)
            .param("id", medicationId)
            .update()
    }

    /** Returns false if the medication doesn't exist. */
    fun putBack(medicationId: String, quantity: Int): Boolean =
        jdbc.sql("update medications set available = available + :qty where id = :id")
            .param("qty", quantity)
            .param("id", medicationId)
            .update() == 1

    fun addReservation(orderId: UUID, medicationId: String, quantity: Int) {
        jdbc.sql("insert into stock_reservations (order_id, medication_id, quantity) values (:order, :med, :qty)")
            .param("order", orderId)
            .param("med", medicationId)
            .param("qty", quantity)
            .update()
    }

    /** Deletes and returns the order's reservations (medication id -> quantity). */
    fun removeReservations(orderId: UUID): List<Pair<String, Int>> =
        jdbc.sql("delete from stock_reservations where order_id = :order returning medication_id, quantity")
            .param("order", orderId)
            .query(RowMapper { rs, _ -> rs.getString("medication_id") to rs.getInt("quantity") })
            .list()
}
