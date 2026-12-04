package com.pharmacy.messaging

import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Publishes pending outbox rows to RabbitMQ and marks each one as sent only after the broker confirmed **that** message.
 *
 * The outcome is decided per message, never per batch:
 * - **ack, routed** → `published_at` is set;
 * - **nack** (broker refused it) or **returned** (`mandatory`: no queue matched the routing key) → the row records the
 *   error and waits with exponential backoff; after `max-attempts` it is parked (`failed_at`) and needs a human;
 * - **no answer** (timeout, broker unreachable) → the row is left untouched and tried again on the next tick,
 *   without counting an attempt: an outage must not park healthy events.
 *
 * So one bad event can't block the ones behind it, and an acked event is never re-sent because a neighbour failed.
 * Delivery stays at-least-once (a crash after the ack but before the commit re-sends); consumers are idempotent.
 */
@Component
class OutboxRelay(
    private val jdbc: JdbcClient,
    private val rabbit: RabbitTemplate,
    private val tx: TransactionTemplate,
    @Value("\${pharmacy.outbox.relay-enabled:true}") private val relayEnabled: Boolean,
    @Value("\${pharmacy.outbox.max-attempts:10}") private val maxAttempts: Int,
    @Value("\${pharmacy.outbox.confirm-timeout-ms:5000}") private val confirmTimeoutMs: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private data class Row(val id: Long, val routingKey: String, val payload: String, val attempts: Int)

    private val rowMapper = RowMapper { rs, _ ->
        Row(rs.getLong("id"), rs.getString("routing_key"), rs.getString("payload"), rs.getInt("attempts"))
    }

    @Scheduled(fixedDelayString = "\${pharmacy.outbox.poll-interval-ms:500}")
    fun scheduledPublish() {
        if (relayEnabled) publishPending()
    }

    /** Public so tests can trigger one relay cycle deterministically. */
    fun publishPending() {
        try {
            tx.executeWithoutResult { publishBatch() }
        } catch (e: Exception) {
            // Broker problems are handled per row inside the batch; this is the database failing.
            log.warn("Outbox relay cycle failed, will retry: {}", e.message)
        }
    }

    private fun publishBatch() {
        val batch = jdbc.sql(
            """
            select id, routing_key, payload, attempts from outbox
            where published_at is null and failed_at is null and next_attempt_at <= now()
            order by id limit 100
            for update skip locked
            """,
        ).query(rowMapper).list()
        if (batch.isEmpty()) return

        // Send everything first, then collect the confirms: one round trip for the whole batch.
        val sent = batch.map { it to send(it) }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(confirmTimeoutMs)

        val published = mutableListOf<Long>()
        sent.forEach { (row, correlation) ->
            when (val outcome = outcomeOf(correlation, deadline)) {
                Outcome.Published -> published += row.id
                is Outcome.Refused -> recordRefusal(row, outcome.reason)
                is Outcome.Unknown -> log.warn("Outbox event {} not confirmed ({}), will retry", row.id, outcome.reason)
            }
        }

        if (published.isNotEmpty()) {
            jdbc.sql("update outbox set published_at = now() where id in (:ids)")
                .param("ids", published)
                .update()
        }
    }

    private fun send(row: Row): CorrelationData {
        val correlation = CorrelationData(row.id.toString())
        try {
            rabbit.send(Messaging.EXCHANGE, row.routingKey, toMessage(row), correlation)
        } catch (e: Exception) {
            correlation.future.completeExceptionally(e)
        }
        return correlation
    }

    private sealed interface Outcome {
        data object Published : Outcome
        /** The broker answered and said no: counts as an attempt. */
        data class Refused(val reason: String) : Outcome
        /** No answer (timeout, connection error): not the event's fault, retried without counting an attempt. */
        data class Unknown(val reason: String) : Outcome
    }

    private fun outcomeOf(correlation: CorrelationData, deadline: Long): Outcome = try {
        val waitNanos = (deadline - System.nanoTime()).coerceAtLeast(0)
        val confirm = correlation.future.get(waitNanos, TimeUnit.NANOSECONDS)
        // With `mandatory`, an unroutable message is returned *before* its (positive!) confirm arrives.
        val returned = correlation.returned
        when {
            returned != null -> Outcome.Refused("unroutable: no queue bound for '${returned.routingKey}' (${returned.replyText})")
            !confirm.isAck -> Outcome.Refused("rejected by broker: ${confirm.reason ?: "nack"}")
            else -> Outcome.Published
        }
    } catch (e: TimeoutException) {
        Outcome.Unknown("no confirm within $confirmTimeoutMs ms")
    } catch (e: Exception) {
        Outcome.Unknown(e.cause?.message ?: e.message ?: e.javaClass.simpleName)
    }

    private fun recordRefusal(row: Row, reason: String) {
        val attempts = row.attempts + 1
        if (attempts >= maxAttempts) {
            jdbc.sql("update outbox set attempts = :attempts, last_error = :error, failed_at = now() where id = :id")
                .param("attempts", attempts).param("error", reason).param("id", row.id)
                .update()
            log.error(
                "Outbox event {} ({}) parked after {} attempts: {}. Fix the cause, then set failed_at = null to resend.",
                row.id, row.routingKey, attempts, reason,
            )
        } else {
            val delay = backoffSeconds(attempts)
            jdbc.sql(
                """
                update outbox set attempts = :attempts, last_error = :error,
                                  next_attempt_at = now() + :delay * interval '1 second'
                where id = :id
                """,
            )
                .param("attempts", attempts).param("error", reason).param("delay", delay).param("id", row.id)
                .update()
            log.warn("Outbox event {} ({}) refused, attempt {}, next try in {} s: {}", row.id, row.routingKey, attempts, delay, reason)
        }
    }

    private fun toMessage(row: Row): Message {
        val props = MessageProperties().apply {
            contentType = MessageProperties.CONTENT_TYPE_JSON
            messageId = row.id.toString()
            deliveryMode = MessageDeliveryMode.PERSISTENT
        }
        return Message(row.payload.toByteArray(), props)
    }

    companion object {
        /** 2, 4, 8 … seconds, capped at 5 minutes. */
        fun backoffSeconds(attempts: Int): Int = (1 shl attempts.coerceIn(1, 9)).coerceAtMost(300)
    }
}
