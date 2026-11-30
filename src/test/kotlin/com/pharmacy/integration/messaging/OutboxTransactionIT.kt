package com.pharmacy.integration.messaging

import com.github.database.rider.core.api.dataset.DataSet
import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.messaging.Outbox
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

/**
 * The outbox guarantee: an event is committed together with the state change, or not at all.
 *
 * These tests opt out of the usual per-test transaction (NOT_SUPPORTED). Inside a test transaction
 * `Outbox.enqueue` would always find one and MANDATORY could never fail, and rollback wouldn't be real.
 * Data committed here is wiped by CleanDatabaseExtension before the next test.
 */
class OutboxTransactionIT : IntegrationTestBase() {

    @Autowired lateinit var outbox: Outbox
    @Autowired lateinit var orderService: OrderService
    @Autowired lateinit var tx: TransactionTemplate

    private fun statusOfOrder(): String =
        jdbc.sql("select status from orders where id = :id").param("id", ORDER_ID)
            .query(String::class.java).single()

    private fun outboxKeys(): List<String> =
        jdbc.sql("select routing_key from outbox order by id").query(String::class.java).list()

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `enqueue outside a transaction fails fast instead of committing on its own`() {
        assertThrows<IllegalTransactionStateException> {
            outbox.enqueue("order.received", OrderEvent(ORDER_ID, OrderStatus.RECEIVED))
        }
        assertEquals(0, count("outbox"))
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DataSet("datasets/medications.yml", "datasets/order-stock-reserved.yml")
    fun `rolled back status change leaves no event behind`() {
        assertThrows<IllegalStateException> {
            tx.executeWithoutResult {
                orderService.transition(ORDER_ID, OrderStatus.STOCK_RESERVED, OrderStatus.AWAITING_PHARMACIST)
                error("something fails later in the same transaction")
            }
        }

        assertEquals("STOCK_RESERVED", statusOfOrder())
        assertEquals(emptyList<String>(), outboxKeys())
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DataSet("datasets/medications.yml", "datasets/order-stock-reserved.yml")
    fun `committed status change and its event are stored together`() {
        tx.executeWithoutResult {
            orderService.transition(ORDER_ID, OrderStatus.STOCK_RESERVED, OrderStatus.AWAITING_PHARMACIST)
        }

        assertEquals("AWAITING_PHARMACIST", statusOfOrder())
        assertEquals(listOf("order.awaiting_pharmacist"), outboxKeys())
    }
}
