package com.pharmacy.messaging

import com.fasterxml.jackson.databind.ObjectMapper
import com.pharmacy.order.model.OrderStatus
import org.springframework.amqp.core.AnonymousQueue
import org.springframework.amqp.core.Binding
import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.Declarable
import org.springframework.amqp.core.Declarables
import org.springframework.amqp.core.FanoutExchange
import org.springframework.amqp.core.QueueBuilder
import org.springframework.amqp.core.TopicExchange
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter
import org.springframework.amqp.support.converter.MessageConverter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The `messaging` package is plumbing only - it knows nothing about pharmacies:
 *
 * - [RabbitTopology]: declares exchanges, queues and bindings in RabbitMQ on startup.
 * - [Outbox]: business code calls `enqueue` inside its own transaction to record "this happened".
 * - [OutboxRelay]: background job that moves those records from PostgreSQL to RabbitMQ.
 *
 * Who reacts to an event (the @RabbitListener classes) lives in the business modules:
 * inventory, pharmacist, packaging and order.
 */
object Messaging {
    const val EXCHANGE = "pharmacy"
    const val DEAD_LETTER_EXCHANGE = "pharmacy.dlx"
    const val DEAD_LETTER_QUEUE = "pharmacy.dead-letters"
}

/** One durable work queue per backend step. Each listens to the status that triggers it. */
object Queues {
    const val INVENTORY_RESERVE = "inventory.reserve"
    const val PHARMACIST_REVIEW = "pharmacist.review"
    const val PACKAGING = "packaging"
    const val INVENTORY_RELEASE = "inventory.release"
}

@Configuration
class RabbitTopology {

    @Bean
    fun messageConverter(mapper: ObjectMapper): MessageConverter = Jackson2JsonMessageConverter(mapper)

    @Bean
    fun topology(): Declarables {
        val exchange = TopicExchange(Messaging.EXCHANGE, true, false)
        val deadLetterExchange = FanoutExchange(Messaging.DEAD_LETTER_EXCHANGE, true, false)
        val deadLetterQueue = QueueBuilder.durable(Messaging.DEAD_LETTER_QUEUE).build()

        val declarables = mutableListOf<Declarable>(
            exchange,
            deadLetterExchange,
            deadLetterQueue,
            BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange),
        )

        val triggers = listOf(
            Queues.INVENTORY_RESERVE to OrderStatus.RECEIVED,
            Queues.PHARMACIST_REVIEW to OrderStatus.STOCK_RESERVED,
            Queues.PACKAGING to OrderStatus.APPROVED,
            Queues.INVENTORY_RELEASE to OrderStatus.REJECTED,
        )
        triggers.forEach { (queueName, status) ->
            val queue = QueueBuilder.durable(queueName).deadLetterExchange(Messaging.DEAD_LETTER_EXCHANGE).build()
            declarables += queue
            declarables += BindingBuilder.bind(queue).to(exchange).with(status.routingKey)
        }
        return Declarables(declarables)
    }

    /** Per-instance queue (exclusive, auto-delete) that feeds live updates to this instance's browsers. */
    @Bean
    fun statusUpdatesQueue(): AnonymousQueue = AnonymousQueue()

    @Bean
    fun statusUpdatesBinding(statusUpdatesQueue: AnonymousQueue): Binding =
        BindingBuilder.bind(statusUpdatesQueue).to(TopicExchange(Messaging.EXCHANGE)).with("order.#")
}
