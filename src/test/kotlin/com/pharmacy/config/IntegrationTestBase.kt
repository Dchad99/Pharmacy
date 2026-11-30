package com.pharmacy.config

import com.github.database.rider.core.api.configuration.DBUnit
import com.github.database.rider.core.api.configuration.Orthography
import com.github.database.rider.junit5.api.DBRider
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import java.util.UUID

/**
 * Base for synchronous integration tests (see [IT]).
 *
 * Order of extensions matters and is: Spring (opens the test transaction) -> clean database -> DBRider seeds
 * datasets inside the transaction (cacheConnection = false makes it use the transaction's connection) ->
 * SQL counters reset -> test -> DBRider checks @ExpectedDataSet -> rollback.
 */
@IT
@ExtendWith(CleanDatabaseExtension::class)
@DBRider
@DBUnit(caseInsensitiveStrategy = Orthography.LOWERCASE, cacheConnection = false)
@Import(TestConfigToCountSqlQueries::class)
@AutoConfigureMockMvc
abstract class IntegrationTestBase : ContainersBase() {

    @Autowired
    protected lateinit var mockMvc: MockMvc

    @Autowired
    protected lateinit var jdbc: JdbcClient

    protected fun response(relativePath: String): String =
        ClassPathResource(JSON_RESPONSE_PATH + relativePath).getContentAsString(Charsets.UTF_8)

    protected fun available(medicationId: String): Int =
        jdbc.sql("select available from medications where id = :id").param("id", medicationId)
            .query(Int::class.javaObjectType).single()

    protected fun count(table: String): Int =
        jdbc.sql("select count(*) from $table").query(Long::class.javaObjectType).single().toInt()

    companion object {
        private const val JSON_RESPONSE_PATH = "response/"

        /**
         * Static so it can carry @JvmField: kotlin-spring makes this class (and its members) open because of the
         * @Transactional inside @IT, and @JvmField is not allowed on open properties. JUnit needs a non-private field.
         */
        @JvmField
        @RegisterExtension
        val resetSqlCounters = ResetSqlCountersExtension()

        /** The order used by single-order datasets (datasets/order-*.yml). */
        val ORDER_ID: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    }
}
