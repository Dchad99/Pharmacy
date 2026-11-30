package com.pharmacy.order.repository

import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderItem
import com.pharmacy.order.model.OrderStatus
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.util.UUID

@Repository
class OrderRepository(private val jdbc: JdbcClient) {

    private val orderMapper = RowMapper { rs, _ ->
        Order(
            id = rs.getObject("id", UUID::class.java),
            ticket = rs.getString("ticket"),
            patientName = rs.getString("patient_name"),
            status = OrderStatus.valueOf(rs.getString("status")),
            previousStatus = rs.getString("previous_status")?.let { OrderStatus.valueOf(it) },
            note = rs.getString("note"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant(),
        )
    }

    private val itemMapper = RowMapper { rs, _ ->
        OrderItem(rs.getString("medication_id"), rs.getString("name"), rs.getInt("quantity"))
    }

    fun nextTicket(): String {
        val n = jdbc.sql("select nextval('ticket_seq')").query(Long::class.javaObjectType).single()
        return "A-%03d".format(n % 1000)
    }

    fun insert(id: UUID, ticket: String, patientName: String, items: List<Pair<String, Int>>) {
        jdbc.sql("insert into orders (id, ticket, patient_name, status) values (:id, :ticket, :name, :status)")
            .param("id", id)
            .param("ticket", ticket)
            .param("name", patientName)
            .param("status", OrderStatus.RECEIVED.name)
            .update()
        items.forEach { (medicationId, quantity) ->
            jdbc.sql("insert into order_items (order_id, medication_id, quantity) values (:id, :med, :qty)")
                .param("id", id)
                .param("med", medicationId)
                .param("qty", quantity)
                .update()
        }
    }

    fun find(id: UUID): Order? =
        jdbc.sql("select * from orders where id = :id").param("id", id).query(orderMapper).optional().orElse(null)

    /** Row lock so two deliveries of the same message can't process one order concurrently. */
    fun lockForUpdate(id: UUID): Order? =
        jdbc.sql("select * from orders where id = :id for update").param("id", id).query(orderMapper).optional().orElse(null)

    fun items(orderId: UUID): List<OrderItem> =
        jdbc.sql(
            """
            select i.medication_id, m.name, i.quantity
            from order_items i join medications m on m.id = i.medication_id
            where i.order_id = :id order by m.name
            """,
        ).param("id", orderId).query(itemMapper).list()

    /** Items for many orders in one query (avoids N+1 on the staff work lists). */
    fun itemsFor(orderIds: Collection<UUID>): Map<UUID, List<OrderItem>> {
        if (orderIds.isEmpty()) return emptyMap()
        return jdbc.sql(
            """
            select i.order_id, i.medication_id, m.name, i.quantity
            from order_items i join medications m on m.id = i.medication_id
            where i.order_id in (:ids) order by m.name
            """,
        )
            .param("ids", orderIds)
            .query(RowMapper { rs, _ -> rs.getObject("order_id", UUID::class.java) to itemMapper.mapRow(rs, 0)!! })
            .list()
            .groupBy({ it.first }, { it.second })
    }

    /**
     * Conditional update: only moves the order if it is still in [expected].
     * This is what makes every consumer idempotent - a redelivered message simply matches 0 rows.
     */
    fun updateStatus(id: UUID, expected: OrderStatus, next: OrderStatus, note: String?): Boolean =
        jdbc.sql(
            """
            update orders
            set status = :next, previous_status = status, note = :note, updated_at = now()
            where id = :id and status = :expected
            """,
        )
            .param("id", id)
            .param("expected", expected.name)
            .param("next", next.name)
            .param("note", note)
            .update() == 1

    fun countAhead(order: Order): Int =
        jdbc.sql("select count(*) from orders where status in (:statuses) and created_at < :createdAt")
            .param("statuses", OrderStatus.IN_PROGRESS.map { it.name })
            .param("createdAt", Timestamp.from(order.createdAt))
            .query(Long::class.javaObjectType)
            .single()
            .toInt()

    fun findByStatuses(statuses: Collection<OrderStatus>): List<Order> =
        jdbc.sql("select * from orders where status in (:statuses) order by created_at")
            .param("statuses", statuses.map { it.name })
            .query(orderMapper)
            .list()

    /** Everything still open plus what was closed in the last 30 minutes. */
    fun findForStaff(): List<Order> =
        jdbc.sql(
            """
            select * from orders
            where status not in ('COLLECTED', 'REJECTED', 'OUT_OF_STOCK') or updated_at > now() - interval '30 minutes'
            order by created_at
            """,
        ).query(orderMapper).list()
}
