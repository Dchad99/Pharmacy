package com.pharmacy.unit.messaging

import com.pharmacy.messaging.DelayedRetryRecoverer
import com.pharmacy.messaging.Messaging
import com.pharmacy.messaging.Queues
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.core.RabbitTemplate

class DelayedRetryRecovererTest {

    private val rabbit = mockk<RabbitTemplate>(relaxed = true)
    private val recoverer = DelayedRetryRecoverer(rabbit, maxAttempts = 3, retryDelayMs = 5000)
    private val failure = IllegalStateException("packaging failed")

    private fun message(queue: String, retries: Int? = null) = Message(
        "{}".toByteArray(),
        MessageProperties().apply {
            consumerQueue = queue
            retries?.let { setHeader(DelayedRetryRecoverer.RETRY_HEADER, it) }
        },
    )

    @Test
    fun `first failure goes to the retry queue of that step and is acked`() {
        val sent = slot<Message>()

        recoverer.recover(message(Queues.PACKAGING), failure)

        verify { rabbit.send(Messaging.RETRY_EXCHANGE, "packaging.retry-5000ms", capture(sent)) }
        assertEquals(1, sent.captured.messageProperties.getHeader<Int>(DelayedRetryRecoverer.RETRY_HEADER))
    }

    @Test
    fun `second failure is retried once more`() {
        val sent = slot<Message>()

        recoverer.recover(message(Queues.PACKAGING, retries = 1), failure)

        verify { rabbit.send(Messaging.RETRY_EXCHANGE, "packaging.retry-5000ms", capture(sent)) }
        assertEquals(2, sent.captured.messageProperties.getHeader<Int>(DelayedRetryRecoverer.RETRY_HEADER))
    }

    @Test
    fun `last failure of a work queue is rejected so its DLX dead-letters it`() {
        assertThrows<AmqpRejectAndDontRequeueException> {
            recoverer.recover(message(Queues.PACKAGING, retries = 2), failure)
        }
        verify(exactly = 0) { rabbit.send(any<String>(), any<String>(), any<Message>()) }
    }

    @Test
    fun `dead letter that keeps failing is parked, not dropped`() {
        recoverer.recover(message(Messaging.DEAD_LETTER_QUEUE, retries = 2), failure)

        verify { rabbit.send("", Messaging.PARKED_QUEUE, any<Message>()) }
    }

    @Test
    fun `failure on the live-updates queue is not retried`() {
        assertThrows<AmqpRejectAndDontRequeueException> {
            recoverer.recover(message("spring.gen-abc"), failure)
        }
        verify(exactly = 0) { rabbit.send(any<String>(), any<String>(), any<Message>()) }
    }
}
