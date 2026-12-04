package com.pharmacy.integration.messaging

import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.messaging.Messaging
import com.pharmacy.messaging.RabbitTopology
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.DirectExchange
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.core.Queue
import org.springframework.amqp.rabbit.core.RabbitAdmin
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * The broker side of delayed retries: a message sent to a retry queue comes back to its work queue
 * after the TTL, with nobody holding it in the meantime. Uses a private work queue, so the real
 * queues (and listeners of other cached test contexts) are not involved.
 */
class RetryQueueIT : IntegrationTestBase() {

    @Autowired lateinit var rabbit: RabbitTemplate
    @Autowired lateinit var rabbitAdmin: RabbitAdmin

    private val workQueue = "test.work-${UUID.randomUUID()}"
    private val delayMs = 300L

    @AfterEach
    fun deleteQueues() {
        rabbitAdmin.deleteQueue(workQueue)
        rabbitAdmin.deleteQueue(RabbitTopology.retryQueueName(workQueue, delayMs))
    }

    @Test
    fun `message waits in the retry queue for its delay, then returns to its work queue`() {
        rabbitAdmin.initialize() // the retry exchange from RabbitTopology
        rabbitAdmin.declareQueue(Queue(workQueue, false, false, false))
        val retryQueue = RabbitTopology.retryQueue(workQueue, delayMs)
        rabbitAdmin.declareQueue(retryQueue)
        rabbitAdmin.declareBinding(BindingBuilder.bind(retryQueue).to(DirectExchange(Messaging.RETRY_EXCHANGE)).with(retryQueue.name))

        rabbit.send(Messaging.RETRY_EXCHANGE, retryQueue.name, Message("retry me".toByteArray(), MessageProperties()))

        assertNull(rabbit.receive(workQueue, 50), "not back before the delay")
        val back = rabbit.receive(workQueue, 5_000)
        assertNotNull(back, "back in the work queue after the delay")
        assertEquals("retry me", String(back!!.body))
        val death = back.messageProperties.xDeathHeader!!.first()
        assertEquals(retryQueue.name, death["queue"])
        assertEquals("expired", death["reason"].toString())
    }
}
