package com.pharmacy.messaging

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Transactional outbox: events are stored in the same DB transaction as the state change,
 * so we never end up with "status changed but event lost" or "event sent but status rolled back".
 */
@Component
class Outbox(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun enqueue(routingKey: String, payload: Any) {
        jdbc.sql("insert into outbox (routing_key, payload) values (:routingKey, :payload)")
            .param("routingKey", routingKey)
            .param("payload", mapper.writeValueAsString(payload))
            .update()
    }
}
