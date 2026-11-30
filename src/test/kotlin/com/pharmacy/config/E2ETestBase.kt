package com.pharmacy.config

import com.github.database.rider.core.api.configuration.DBUnit
import com.github.database.rider.core.api.configuration.Orthography
import com.github.database.rider.junit5.api.DBRider
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.repository.OrderRepository
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import java.time.Duration
import java.util.UUID

/** Base for end-to-end tests (see [E2E]). */
@E2E
@ExtendWith(CleanDatabaseExtension::class)
@DBRider
@DBUnit(caseInsensitiveStrategy = Orthography.LOWERCASE, cacheConnection = false)
@AutoConfigureMockMvc
abstract class E2ETestBase : ContainersBase() {

    @Autowired
    protected lateinit var mockMvc: MockMvc

    @Autowired
    protected lateinit var orders: OrderRepository

    protected fun awaitStatus(orderId: UUID, expected: OrderStatus) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted {
            assertEquals(expected, orders.find(orderId)?.status)
        }
    }
}
