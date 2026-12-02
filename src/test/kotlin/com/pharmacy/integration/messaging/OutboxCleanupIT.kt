package com.pharmacy.integration.messaging

import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.messaging.OutboxCleanup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class OutboxCleanupIT : IntegrationTestBase() {

    @Autowired lateinit var cleanup: OutboxCleanup

    private fun insert(key: String, publishedAt: String?, failed: Boolean = false) {
        jdbc.sql(
            """
            insert into outbox (routing_key, payload, published_at, failed_at)
            values (:key, '{}', ${publishedAt ?: "null"}, ${if (failed) "now() - interval '30 days'" else "null"})
            """,
        ).param("key", key).update()
    }

    private fun remainingKeys(): List<String> =
        jdbc.sql("select routing_key from outbox order by id").query(String::class.java).list()

    @Test
    fun `deletes only events published longer ago than the retention`() {
        insert("old.published", "now() - interval '8 days'")
        insert("recent.published", "now() - interval '1 hour'")
        insert("pending", null)
        insert("parked", null, failed = true)

        val deleted = cleanup.deletePublished()

        assertEquals(1, deleted)
        assertEquals(listOf("recent.published", "pending", "parked"), remainingKeys())
    }
}
