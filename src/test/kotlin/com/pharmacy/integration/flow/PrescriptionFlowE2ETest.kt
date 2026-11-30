package com.pharmacy.integration.flow

import com.fasterxml.jackson.databind.ObjectMapper
import com.github.database.rider.core.api.dataset.DataSet
import com.pharmacy.config.E2ETestBase
import com.pharmacy.inventory.repository.InventoryRepository
import com.pharmacy.order.model.OrderStatus
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.util.UUID

/**
 * The full prescription-to-patient cycle through HTTP, the outbox, RabbitMQ and the consumers,
 * exactly as it runs in production.
 */
class PrescriptionFlowE2ETest : E2ETestBase() {

    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var inventory: InventoryRepository

    private fun checkIn(name: String, vararg items: Pair<String, Int>): UUID {
        val body = mapper.writeValueAsString(
            mapOf("patientName" to name, "items" to items.map { mapOf("medicationId" to it.first, "quantity" to it.second) }),
        )
        val result = mockMvc.post("/api/v1/orders") {
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isCreated() } }.andReturn()
        return UUID.fromString(mapper.readTree(result.response.contentAsString)["id"].asText())
    }

    private fun patientState(id: UUID): String {
        val result = mockMvc.get("/api/v1/orders/$id").andExpect { status { isOk() } }.andReturn()
        return mapper.readTree(result.response.contentAsString)["state"].asText()
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `prescription goes all the way from check-in to the patient's hands`() {
        val id = checkIn("Anna Smith", "ibuprofen" to 2, "amoxicillin" to 1)

        awaitStatus(id, OrderStatus.AWAITING_PHARMACIST) // inventory reserved, routed to pharmacist
        assertEquals(18, inventory.available("ibuprofen"))

        mockMvc.post("/api/v1/pharmacist/orders/$id/approve").andExpect { status { isNoContent() } }
        awaitStatus(id, OrderStatus.AWAITING_PACKAGING) // routed to packaging

        mockMvc.post("/api/v1/packaging/orders/$id/packed").andExpect { status { isNoContent() } }
        assertEquals("READY", patientState(id))

        mockMvc.post("/api/v1/pharmacist/orders/$id/handover").andExpect { status { isNoContent() } }
        assertEquals("DONE", patientState(id))
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `out of stock reaches the patient as 'come to the counter'`() {
        val id = checkIn("Bob Jones", "atorvastatin" to 5)

        awaitStatus(id, OrderStatus.OUT_OF_STOCK)
        assertEquals("ACTION_NEEDED", patientState(id))
        assertEquals(1, inventory.available("atorvastatin"))
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `rejected prescription returns its stock to the shelf`() {
        val id = checkIn("Carl White", "amoxicillin" to 3)
        awaitStatus(id, OrderStatus.AWAITING_PHARMACIST)
        assertEquals(7, inventory.available("amoxicillin"))

        mockMvc.post("/api/v1/pharmacist/orders/$id/reject").andExpect { status { isNoContent() } }

        await().atMost(Duration.ofSeconds(20)).untilAsserted {
            assertEquals(10, inventory.available("amoxicillin"))
        }
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `two patients, one box left - exactly one gets it`() {
        val anna = checkIn("Anna Smith", "atorvastatin" to 1)
        val bob = checkIn("Bob Jones", "atorvastatin" to 1)

        await().atMost(Duration.ofSeconds(20)).untilAsserted {
            val statuses = setOf(orders.find(anna)!!.status, orders.find(bob)!!.status)
            assertEquals(setOf(OrderStatus.AWAITING_PHARMACIST, OrderStatus.OUT_OF_STOCK), statuses)
        }
        assertEquals(0, inventory.available("atorvastatin"))
    }
}
