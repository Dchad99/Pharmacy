package com.pharmacy.messaging

import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.amqp.rabbit.retry.MessageRecoverer
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * What happens when a listener throws. Spring calls it after the first failure
 * (`spring.rabbitmq.listener.simple.retry.max-attempts: 1`, so no retry sleeps on the consumer thread).
 *
 * - **Retryable queue, attempts left** → a copy goes to the retry queue of that queue (TTL = delay), the original is
 *   acked, and when the TTL expires RabbitMQ dead-letters the copy back into the work queue. The consumer thread is
 *   free in the meantime.
 * - **Work queue, no attempts left** → rejected, so the queue's own DLX moves it to `pharmacy.dead-letters`
 *   (→ `DeadLetterListener` → `NEEDS_ATTENTION`), exactly as before.
 * - **The dead-letter queue itself, no attempts left** → parked in `pharmacy.parked`, which nobody consumes:
 *   a failure while handling a failure is kept for a human instead of being dropped.
 * - **Anything else** (the per-instance live-updates queue) → dropped: a missed screen refresh is harmless
 *   and the next event or the browser's poll repairs it.
 *
 * Re-publishing and acking are two steps: a crash in between duplicates the message, which consumers tolerate.
 */
@Component
class DelayedRetryRecoverer(
    private val rabbit: RabbitTemplate,
    @Value("\${pharmacy.messaging.max-attempts:3}") private val maxAttempts: Int,
    @Value("\${pharmacy.messaging.retry-delay-ms:5000}") private val retryDelayMs: Long,
) : MessageRecoverer {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun recover(message: Message, cause: Throwable) {
        val queue = message.messageProperties.consumerQueue
        val reason = rootMessage(cause)

        if (queue !in Queues.RETRYABLE) {
            log.warn("Message from {} failed ({}), dropped", queue, reason)
            throw AmqpRejectAndDontRequeueException("Not retried: $reason", cause)
        }

        val failures = retriesSoFar(message) + 1
        if (failures < maxAttempts) {
            message.messageProperties.setHeader(RETRY_HEADER, failures)
            rabbit.send(Messaging.RETRY_EXCHANGE, RabbitTopology.retryQueueName(queue, retryDelayMs), message)
            log.warn("Message from {} failed (attempt {} of {}), retry in {} ms: {}", queue, failures, maxAttempts, retryDelayMs, reason)
            return // acked: the copy in the retry queue takes over
        }

        if (queue == Messaging.DEAD_LETTER_QUEUE) {
            rabbit.send("", Messaging.PARKED_QUEUE, message)
            log.error("Dead letter could not be handled after {} attempts, parked in {}: {}", failures, Messaging.PARKED_QUEUE, reason)
            return
        }

        log.error("Message from {} failed {} times, dead-lettering: {}", queue, failures, reason)
        throw AmqpRejectAndDontRequeueException("Retries exhausted: $reason", cause)
    }

    private fun retriesSoFar(message: Message): Int =
        (message.messageProperties.getHeader<Any?>(RETRY_HEADER) as? Number)?.toInt() ?: 0

    private fun rootMessage(cause: Throwable): String {
        var root = cause
        while (root.cause != null && root.cause !== root) root = root.cause!!
        return root.message ?: root.javaClass.simpleName
    }

    companion object {
        const val RETRY_HEADER = "x-pharmacy-retries"
    }
}
