package com.pharmacy.config

import net.ttddyy.dsproxy.QueryCountHolder
import net.ttddyy.dsproxy.listener.logging.SLF4JLogLevel
import net.ttddyy.dsproxy.support.ProxyDataSource
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import javax.sql.DataSource

/**
 * Wraps the application's DataSource in a datasource-proxy that counts (and logs at DEBUG) every SQL statement.
 * Wrapping the existing bean keeps Spring Boot's own pool configuration instead of building a second one.
 *
 * A plain BeanPostProcessor registered via @Import (no @Bean in a companion object: Spring would register
 * a @JvmStatic companion @Bean twice, once from the class and once from the nested Companion class).
 */
class TestConfigToCountSqlQueries : BeanPostProcessor {
    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is DataSource && bean !is ProxyDataSource && bean !is TransactionAwareDataSourceProxy) {
            // Transaction-aware on the outside: code that calls dataSource.getConnection() directly
            // (DBRider seeding and @ExpectedDataSet) gets the connection of the test transaction,
            // so it sees the test's uncommitted changes and its seed data is rolled back with it.
            TransactionAwareDataSourceProxy(
                ProxyDataSourceBuilder.create(bean)
                    .name("test")
                    .countQuery()
                    .logQueryBySlf4j(SLF4JLogLevel.DEBUG)
                    .build(),
            )
        } else {
            bean
        }
}

/**
 * Resets the counters right before the test body runs, i.e. after DBRider has seeded its datasets,
 * so only the statements issued by the code under test are counted.
 * Registered as a field (@RegisterExtension) so it runs after the class-level DBRider extension.
 */
class ResetSqlCountersExtension : BeforeTestExecutionCallback {
    override fun beforeTestExecution(context: ExtensionContext) {
        QueryCountHolder.clear()
    }
}

/** Asserts how many statements of each kind the code under test executed on this thread. */
fun assertSqlCount(select: Int = 0, insert: Int = 0, update: Int = 0, delete: Int = 0) {
    val count = QueryCountHolder.getGrandTotal()
    assertAll(
        "SQL statements",
        { assertEquals(select.toLong(), count.select, "SELECT count") },
        { assertEquals(insert.toLong(), count.insert, "INSERT count") },
        { assertEquals(update.toLong(), count.update, "UPDATE count") },
        { assertEquals(delete.toLong(), count.delete, "DELETE count") },
    )
}
