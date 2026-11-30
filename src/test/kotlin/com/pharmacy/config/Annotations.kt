package com.pharmacy.config

import com.pharmacy.PharmacyApplication
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.annotation.Transactional

/**
 * Synchronous integration test: real PostgreSQL, every test rolled back.
 *
 * The background machinery is switched off so each test is deterministic:
 * - the outbox relay doesn't publish on its own (tests call `OutboxRelay.publishPending()` when they need it),
 * - RabbitMQ listeners don't start (tests call listener methods directly with an `OrderEvent`).
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Transactional
@SpringBootTest(
    classes = [PharmacyApplication::class],
    properties = [
        "pharmacy.outbox.relay-enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "logging.level.net.ttddyy.dsproxy.listener=DEBUG",
    ],
)
annotation class IT

/**
 * End-to-end test: the whole app runs as in production (relay, listeners, retries) against real
 * PostgreSQL and RabbitMQ. Not transactional - work happens on other threads, so tests wait with Awaitility.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest(
    classes = [PharmacyApplication::class],
    properties = [
        "pharmacy.outbox.poll-interval-ms=100",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms",
    ],
)
annotation class E2E
