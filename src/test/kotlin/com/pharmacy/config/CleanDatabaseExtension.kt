package com.pharmacy.config

import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import org.springframework.test.context.junit.jupiter.SpringExtension
import javax.sql.DataSource

/**
 * Starts every test from an empty database: removes the migration's demo data, anything left by
 * end-to-end tests (which commit) or by a previous run on a reused container, and restarts the
 * ticket sequence so ticket numbers are predictable (A-001, A-002 …).
 *
 * Runs on its own auto-commit connection and must be declared before @DBRider so it runs before seeding.
 */
class CleanDatabaseExtension : BeforeEachCallback {
    override fun beforeEach(context: ExtensionContext) {
        val bean = SpringExtension.getApplicationContext(context).getBean(DataSource::class.java)
        // Bypass the transaction-aware wrapper (TestConfigToCountSqlQueries): the cleanup must commit on its own,
        // not run inside the test transaction and hold a table lock until the rollback.
        val dataSource = (bean as? TransactionAwareDataSourceProxy)?.targetDataSource ?: bean
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    truncate table outbox, stock_reservations, order_items, orders, medications restart identity cascade;
                    alter sequence ticket_seq restart with 1;
                    """.trimIndent(),
                )
            }
        }
    }
}
