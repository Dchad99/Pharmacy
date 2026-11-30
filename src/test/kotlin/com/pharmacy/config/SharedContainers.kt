package com.pharmacy.config

import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.RabbitMQContainer
import org.testcontainers.lifecycle.Startables

/** Kotlin-friendly self type for the generic Testcontainers class. */
class PharmacyPostgres : PostgreSQLContainer<PharmacyPostgres>("postgres:16-alpine")

/**
 * One PostgreSQL and one RabbitMQ for the whole test run (and across runs when
 * `testcontainers.reuse.enable=true` is set in ~/.testcontainers.properties).
 */
object SharedContainers {
    val postgres: PharmacyPostgres = PharmacyPostgres().withReuse(true)
    val rabbit: RabbitMQContainer = RabbitMQContainer("rabbitmq:3.13-management-alpine").withReuse(true)

    init {
        Startables.deepStart(postgres, rabbit).join()
    }
}

/**
 * Points Spring at the shared containers. Schema is created by the app's own Flyway on context start,
 * exactly like in production; on a reused container Flyway sees its history and does nothing.
 */
abstract class ContainersBase {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun containerProperties(registry: DynamicPropertyRegistry) {
            val postgres = SharedContainers.postgres
            val rabbit = SharedContainers.rabbit
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("spring.rabbitmq.host") { rabbit.host }
            registry.add("spring.rabbitmq.port") { rabbit.amqpPort }
            registry.add("spring.rabbitmq.username") { rabbit.adminUsername }
            registry.add("spring.rabbitmq.password") { rabbit.adminPassword }
        }
    }
}
