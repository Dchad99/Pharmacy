package com.pharmacy.integration.messaging

import com.github.database.rider.core.api.dataset.DataSet
import com.github.database.rider.core.api.dataset.ExpectedDataSet
import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.config.assertSqlCount
import com.pharmacy.inventory.handler.InventoryListener
import com.pharmacy.messaging.Messaging
import com.pharmacy.messaging.OutboxRelay
import com.pharmacy.messaging.Queues
import com.pharmacy.order.events.OrderEvent
import com.pharmacy.order.handler.DeadLetterListener
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.repository.OrderRepository
import com.pharmacy.packaging.handler.PackagingQueueListener
import com.pharmacy.pharmacist.handler.PharmacistQueueListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.amqp.core.AnonymousQueue
import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.core.TopicExchange
import org.springframework.amqp.rabbit.core.RabbitAdmin
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * The message consumers, called directly with the event they would receive from RabbitMQ.
 * Runs inside the test transaction, exactly like the listener's own @Transactional would.
 */
class ConsumersIT : IntegrationTestBase() {

    @Autowired lateinit var inventoryListener: InventoryListener
    @Autowired lateinit var pharmacistListener: PharmacistQueueListener
    @Autowired lateinit var packagingListener: PackagingQueueListener
    @Autowired lateinit var deadLetterListener: DeadLetterListener
    @Autowired lateinit var outboxRelay: OutboxRelay
    @Autowired lateinit var orders: OrderRepository
    @Autowired lateinit var rabbit: RabbitTemplate
    @Autowired lateinit var rabbitAdmin: RabbitAdmin

    private fun statusOf(id: UUID = ORDER_ID) = orders.find(id)!!.status

    private fun outboxKeys(): List<String> =
        jdbc.sql("select routing_key from outbox order by id").query(String::class.java).list()

    // ---- inventory.reserve ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-received.yml")
    @ExpectedDataSet("expected/stock-reserved.yml", orderBy = ["id", "ticket", "medication_id"])
    fun `reserves every item, moves the order on and announces it - in one transaction`() {
        inventoryListener.onOrderReceived(OrderEvent(ORDER_ID, OrderStatus.RECEIVED))

        // lock order, items, lock stock rows | 2 x stock, order status | 2 x reservation, outbox event
        assertSqlCount(select = 3, update = 3, insert = 3)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-out-of-stock.yml")
    fun `out of stock reserves nothing and names the missing medication`() {
        inventoryListener.onOrderReceived(OrderEvent(ORDER_ID, OrderStatus.RECEIVED))

        assertSqlCount(select = 3, update = 1, insert = 1)
        val order = orders.find(ORDER_ID)!!
        assertEquals(OrderStatus.OUT_OF_STOCK, order.status)
        assertEquals("Out of stock: Atorvastatin 20 mg.", order.note)
        assertEquals(1, available("atorvastatin"))
        assertEquals(20, available("ibuprofen")) // the item that WAS available is not reserved either
        assertEquals(0, count("stock_reservations"))
        assertEquals(listOf("order.out_of_stock"), outboxKeys())
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-received.yml")
    fun `duplicate delivery reserves only once`() {
        val event = OrderEvent(ORDER_ID, OrderStatus.RECEIVED)
        inventoryListener.onOrderReceived(event)
        inventoryListener.onOrderReceived(event)

        assertEquals(OrderStatus.STOCK_RESERVED, statusOf())
        assertEquals(18, available("ibuprofen"))
        assertEquals(listOf("order.stock_reserved"), outboxKeys())
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `event for an unknown order is acknowledged and ignored`() {
        inventoryListener.onOrderReceived(OrderEvent(UUID.randomUUID(), OrderStatus.RECEIVED))
        assertEquals(0, count("outbox"))
    }

    // ---- inventory.release ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-rejected.yml")
    @ExpectedDataSet("expected/stock-released.yml", orderBy = ["id"])
    fun `rejection puts reserved stock back - and only once`() {
        inventoryListener.onOrderRejected(OrderEvent(ORDER_ID, OrderStatus.REJECTED))
        assertSqlCount(delete = 1, update = 1)

        inventoryListener.onOrderRejected(OrderEvent(ORDER_ID, OrderStatus.REJECTED)) // redelivery
        assertEquals(0, count("stock_reservations"))
    }

    // ---- pharmacist.review / packaging ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-stock-reserved.yml")
    fun `reserved order lands in the pharmacist work list`() {
        pharmacistListener.onStockReserved(OrderEvent(ORDER_ID, OrderStatus.STOCK_RESERVED))

        assertSqlCount(update = 1, insert = 1)
        assertEquals(OrderStatus.AWAITING_PHARMACIST, statusOf())
        assertEquals(listOf("order.awaiting_pharmacist"), outboxKeys())
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-received.yml")
    fun `stale event does not move an order that is somewhere else`() {
        pharmacistListener.onStockReserved(OrderEvent(ORDER_ID, OrderStatus.STOCK_RESERVED))

        assertSqlCount(update = 1) // the conditional update matched 0 rows
        assertEquals(OrderStatus.RECEIVED, statusOf())
        assertEquals(0, count("outbox"))
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-approved.yml")
    fun `approved order lands in the packaging work list`() {
        packagingListener.onApproved(OrderEvent(ORDER_ID, OrderStatus.APPROVED))

        assertEquals(OrderStatus.AWAITING_PACKAGING, statusOf())
        assertEquals(listOf("order.awaiting_packaging"), outboxKeys())
    }

    // ---- dead letters ----

    private fun deadLetter(body: String, queue: String): Message {
        val props = MessageProperties().apply {
            contentType = MessageProperties.CONTENT_TYPE_JSON
            setHeader("x-death", listOf(mapOf("queue" to queue, "count" to 3L, "reason" to "rejected")))
        }
        return Message(body.toByteArray(), props)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-approved.yml")
    @ExpectedDataSet("expected/needs-attention.yml")
    fun `message that failed all retries flags the order for staff`() {
        deadLetterListener.onDeadLetter(
            deadLetter("""{"orderId":"$ORDER_ID","status":"APPROVED"}""", Queues.PACKAGING),
        )
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-approved.yml")
    @ExpectedDataSet("expected/needs-attention.yml")
    fun `dead letter that waited in retry queues still names the step that failed`() {
        // x-death is newest first: the dead letter's own retry wait, then the rejection, then the step's retry waits
        val props = MessageProperties().apply {
            contentType = MessageProperties.CONTENT_TYPE_JSON
            setHeader(
                "x-death",
                listOf(
                    mapOf("queue" to "pharmacy.dead-letters.retry-5000ms", "count" to 1L, "reason" to "expired"),
                    mapOf("queue" to Queues.PACKAGING, "count" to 1L, "reason" to "rejected"),
                    mapOf("queue" to "packaging.retry-5000ms", "count" to 2L, "reason" to "expired"),
                ),
            )
        }
        deadLetterListener.onDeadLetter(Message("""{"orderId":"$ORDER_ID","status":"APPROVED"}""".toByteArray(), props))
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `dead letter for an already collected order changes nothing`() {
        val dana = UUID.fromString("44444444-4444-4444-4444-444444444444")
        deadLetterListener.onDeadLetter(deadLetter("""{"orderId":"$dana","status":"READY_FOR_PICKUP"}""", "packaging"))

        assertEquals(OrderStatus.COLLECTED, statusOf(dana))
        assertEquals(0, count("outbox"))
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `unreadable dead letter is logged, not re-thrown`() {
        deadLetterListener.onDeadLetter(deadLetter("not json", Queues.INVENTORY_RESERVE))
        assertEquals(0, count("outbox"))
    }

    // ---- outbox relay ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-received.yml")
    fun `relay publishes pending events to RabbitMQ and marks them as sent`() {
        val payload = """{"orderId":"$ORDER_ID","status":"RECEIVED"}"""
        jdbc.sql("insert into outbox (routing_key, payload) values ('order.received', :payload)")
            .param("payload", payload).update()
        // A private probe queue bound like inventory.reserve: other cached test contexts may have
        // listeners running on the real queues, so the test must not compete with them.
        rabbitAdmin.initialize()
        val probe = AnonymousQueue()
        rabbitAdmin.declareQueue(probe)
        rabbitAdmin.declareBinding(BindingBuilder.bind(probe).to(TopicExchange(Messaging.EXCHANGE)).with("order.received"))

        outboxRelay.publishPending()

        val message = rabbit.receive(probe.name, 5_000)
        assertNotNull(message, "event should be routed by 'order.received'")
        assertEquals(payload, String(message!!.body))
        assertEquals(MessageProperties.CONTENT_TYPE_JSON, message.messageProperties.contentType)
        assertEquals(
            0,
            // only our row: listeners of other cached test contexts may react to the event and add rows of their own
            jdbc.sql("select count(*) from outbox where routing_key = 'order.received' and published_at is null")
                .query(Long::class.javaObjectType).single().toInt(),
        )
    }
}
