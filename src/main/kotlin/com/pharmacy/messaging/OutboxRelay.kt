package com.pharmacy.messaging

import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.core.RabbitOperations
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Publishes pending outbox rows to RabbitMQ and marks them as sent only after the broker confirmed them.
 * If RabbitMQ is down, rows simply wait and go out once it's back: delivery is at-least-once,
 * consumers are idempotent.
 */
@Component
class OutboxRelay(
    private val jdbc: JdbcClient,
    private val rabbit: RabbitTemplate,
    private val tx: TransactionTemplate,
    @Value("\${pharmacy.outbox.relay-enabled:true}") private val relayEnabled: Boolean,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private data class Row(val id: Long, val routingKey: String, val payload: String)

    private val rowMapper = RowMapper { rs, _ -> Row(rs.getLong("id"), rs.getString("routing_key"), rs.getString("payload")) }

    @Scheduled(fixedDelayString = "\${pharmacy.outbox.poll-interval-ms:500}")
    fun scheduledPublish() {
        if (relayEnabled) publishPending()
    }

    /** Public so tests can trigger one relay cycle deterministically. */
    fun publishPending() {
        try {
            tx.executeWithoutResult {
                val batch = jdbc.sql(
                    "select id, routing_key, payload from outbox where published_at is null order by id limit 100 for update skip locked",
                ).query(rowMapper).list()
                if (batch.isEmpty()) return@executeWithoutResult

                rabbit.invoke(
                    RabbitOperations.OperationsCallback<Boolean> { ops ->
                        batch.forEach { ops.send(Messaging.EXCHANGE, it.routingKey, toMessage(it)) }
                        ops.waitForConfirmsOrDie(5_000)
                        true
                    },
                )

                jdbc.sql("update outbox set published_at = now() where id in (:ids)")
                    .param("ids", batch.map { it.id })
                    .update()
            }
        } catch (e: Exception) {
            log.warn("Outbox publish failed, will retry: {}", e.message)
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
}
