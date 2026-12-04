package com.pharmacy.messaging

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Keeps the outbox from growing forever: deletes events that were published more than `retention-days` ago.
 * Pending and parked rows are never touched. Deletes in chunks, each in its own short transaction,
 * so the relay is never blocked for long. Safe to run on several instances at once (a delete is idempotent).
 */
@Component
class OutboxCleanup(
    private val jdbc: JdbcClient,
    @Value("\${pharmacy.outbox.retention-days:7}") private val retentionDays: Int,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${pharmacy.outbox.cleanup-cron:0 30 3 * * *}")
    fun scheduledCleanup() {
        val deleted = deletePublished()
        if (deleted > 0) log.info("Outbox cleanup: deleted {} events published more than {} days ago", deleted, retentionDays)
    }

    /** Public so tests can run it directly. Returns how many rows were deleted. */
    fun deletePublished(): Int {
        var total = 0
        do {
            val deleted = jdbc.sql(
                """
                delete from outbox where id in (
                    select id from outbox
                    where published_at < now() - :days * interval '1 day'
                    order by id limit :chunk
                )
                """,
            )
                .param("days", retentionDays)
                .param("chunk", CHUNK)
                .update()
            total += deleted
        } while (deleted == CHUNK)
        return total
    }

    companion object {
        const val CHUNK = 5_000
    }
}
