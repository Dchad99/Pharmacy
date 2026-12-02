package com.pharmacy.unit.messaging

import com.pharmacy.messaging.OutboxRelay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OutboxRelayBackoffTest {

    @Test
    fun `backoff doubles and is capped at five minutes`() {
        assertEquals(listOf(2, 4, 8, 16, 32, 64, 128, 256, 300, 300), (1..10).map { OutboxRelay.backoffSeconds(it) })
    }
}
