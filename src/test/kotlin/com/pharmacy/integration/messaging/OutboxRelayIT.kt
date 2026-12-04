package com.pharmacy.integration.messaging

import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.messaging.Messaging
import com.pharmacy.messaging.OutboxRelay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.amqp.core.AnonymousQueue
import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.Queue
import org.springframework.amqp.core.TopicExchange
import org.springframework.amqp.rabbit.core.RabbitAdmin
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.util.UUID

/**
 * The relay decides per message: one event the broker refuses must not hold back the others,
 * and an event no queue is bound for must not be marked as published.
 *
 * Uses `test.*` routing keys with private queues, so nothing reaches the real work queues
 * (other cached test contexts may have listeners running on those).
 */
class OutboxRelayIT : IntegrationTestBase() {

    @Autowired lateinit var relay: OutboxRelay
    @Autowired lateinit var rabbit: RabbitTemplate
    @Autowired lateinit var rabbitAdmin: RabbitAdmin
    @Value("\${pharmacy.outbox.max-attempts:10}") var maxAttempts: Int = 0

    private val okKey = "test.ok.${UUID.randomUUID()}"
    private val poisonKey = "test.poison.${UUID.randomUUID()}"
    private lateinit var probe: AnonymousQueue

    private data class OutboxRow(
        val published: Boolean,
        val attempts: Int,
        val lastError: String?,
        val parked: Boolean,
        val waiting: Boolean,
    )

    @BeforeEach
    fun queues() {
        rabbitAdmin.initialize()
        val exchange = TopicExchange(Messaging.EXCHANGE)

        probe = AnonymousQueue()
        rabbitAdmin.declareQueue(probe)
        rabbitAdmin.declareBinding(BindingBuilder.bind(probe).to(exchange).with(okKey))

        // A queue that refuses every message: the broker answers the publisher with a nack.
        val poison = Queue(
            "test.poison-${UUID.randomUUID()}", false, false, true,
            mapOf("x-max-length" to 0, "x-overflow" to "reject-publish"),
        )
        rabbitAdmin.declareQueue(poison)
        rabbitAdmin.declareBinding(BindingBuilder.bind(poison).to(exchange).with(poisonKey))
    }

    private fun insert(routingKey: String, attempts: Int = 0): Long =
        jdbc.sql("insert into outbox (routing_key, payload, attempts) values (:key, :payload, :attempts) returning id")
            .param("key", routingKey)
            .param("payload", """{"key":"$routingKey"}""")
            .param("attempts", attempts)
            .query(Long::class.javaObjectType).single()

    private fun row(id: Long): OutboxRow =
        jdbc.sql(
            """
            select published_at is not null as published, attempts, last_error,
                   failed_at is not null as parked, next_attempt_at > now() as waiting
            from outbox where id = :id
            """,
        ).param("id", id).query { rs, _ ->
            OutboxRow(rs.getBoolean("published"), rs.getInt("attempts"), rs.getString("last_error"), rs.getBoolean("parked"), rs.getBoolean("waiting"))
        }.single()

    @Test
    fun `one refused event does not hold back the others`() {
        val first = insert(okKey)
        val poison = insert(poisonKey)
        val last = insert(okKey)

        relay.publishPending()

        assertTrue(row(first).published)
        assertTrue(row(last).published)
        assertNotNull(rabbit.receive(probe.name, 5_000), "first event delivered")
        assertNotNull(rabbit.receive(probe.name, 5_000), "event behind the refused one delivered too")

        val refused = row(poison)
        assertFalse(refused.published)
        assertEquals(1, refused.attempts)
        assertTrue(refused.lastError!!.startsWith("rejected by broker"), refused.lastError)
        assertTrue(refused.waiting, "waits for its backoff instead of being retried on the next tick")
        assertFalse(refused.parked)
    }

    @Test
    fun `event no queue is bound for is not marked as published`() {
        val id = insert("test.nowhere.${UUID.randomUUID()}")

        relay.publishPending()

        val unroutable = row(id)
        assertFalse(unroutable.published, "without mandatory the broker would ack it and drop it silently")
        assertEquals(1, unroutable.attempts)
        assertTrue(unroutable.lastError!!.startsWith("unroutable"), unroutable.lastError)
    }

    @Test
    fun `refused event waits for its backoff before the next attempt`() {
        val id = insert(poisonKey)

        relay.publishPending()
        relay.publishPending() // same instant: next_attempt_at is still in the future

        assertEquals(1, row(id).attempts)
    }

    @Test
    fun `after the last attempt the event is parked and no longer picked up`() {
        val id = insert(poisonKey, attempts = maxAttempts - 1)

        relay.publishPending()
        val parked = row(id)
        assertTrue(parked.parked)
        assertEquals(maxAttempts, parked.attempts)

        relay.publishPending()
        assertEquals(maxAttempts, row(id).attempts, "parked events are left for a human")
    }

    @Test
    fun `published events are not sent again`() {
        val id = insert(okKey)

        relay.publishPending()
        relay.publishPending()

        assertTrue(row(id).published)
        assertNotNull(rabbit.receive(probe.name, 5_000))
        assertNull(rabbit.receive(probe.name, 500), "sent exactly once")
    }
}
