package com.pharmacy.integration.controller

import com.github.database.rider.core.api.dataset.DataSet
import com.github.database.rider.core.api.dataset.ExpectedDataSet
import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.config.assertSqlCount
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Patient-facing API: check-in, tracking, waiting-room board. */
class OrderControllerIT : IntegrationTestBase() {

    private fun checkIn(body: String) = mockMvc.post("/api/v1/orders") {
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    // ---- check in ----

    @Test
    @DataSet("datasets/medications.yml")
    fun `lists medications for the check-in form`() {
        mockMvc.get("/api/v1/medications").andExpect {
            status { isOk() }
            content { json(response("success/medications.json")) }
        }
        assertSqlCount(select = 1)
    }

    @Test
    @DataSet("datasets/medications.yml")
    @ExpectedDataSet("expected/order-submitted.yml", orderBy = ["ticket", "medication_id"])
    fun `patient checks in and gets a ticket - order, items and outbox event are written together`() {
        checkIn(
            """{"patientName": "Anna Smith", "items": [
                {"medicationId": "ibuprofen", "quantity": 2},
                {"medicationId": "amoxicillin", "quantity": 1}]}""",
        ).andExpect {
            status { isCreated() }
            content { json(response("success/order-submitted.json")) }
            jsonPath("$.id") { exists() }
        }
        // known medications, ticket number, read back | order, 2 items, outbox event
        assertSqlCount(select = 3, insert = 4)
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `quantity above 10 is rejected before touching the database`() {
        checkIn("""{"patientName": "Anna Smith", "items": [{"medicationId": "ibuprofen", "quantity": 11}]}""")
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error") { value(containsString("items[0].quantity")) }
            }
        assertSqlCount()
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `empty prescription is rejected`() {
        checkIn("""{"patientName": "Anna Smith", "items": []}""")
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error") { value(containsString("items")) }
            }
        assertSqlCount()
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `blank name is rejected`() {
        checkIn("""{"patientName": " ", "items": [{"medicationId": "ibuprofen", "quantity": 1}]}""")
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error") { value(containsString("patientName")) }
            }
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `unknown medication is rejected and nothing is stored`() {
        checkIn("""{"patientName": "Anna Smith", "items": [{"medicationId": "aspirin", "quantity": 1}]}""")
            .andExpect {
                status { isBadRequest() }
                content { json(response("errors/unknown-medication.json")) }
            }
        assertSqlCount(select = 1)
        assertEquals(0, count("orders"))
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `the same medication twice is rejected`() {
        checkIn(
            """{"patientName": "Anna Smith", "items": [
                {"medicationId": "ibuprofen", "quantity": 1},
                {"medicationId": "ibuprofen", "quantity": 2}]}""",
        ).andExpect {
            status { isBadRequest() }
            content { json(response("errors/duplicate-medication.json")) }
        }
        assertSqlCount()
    }

    // ---- tracking ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `patient sees a plain-language step and how many people are ahead`() {
        mockMvc.get("/api/v1/orders/22222222-2222-2222-2222-222222222222").andExpect {
            status { isOk() }
            content { json(response("success/patient-view-preparing.json")) }
        }
        // order, its items, queue position
        assertSqlCount(select = 3)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `ready order tells the patient where to go`() {
        mockMvc.get("/api/v1/orders/33333333-3333-3333-3333-333333333333").andExpect {
            status { isOk() }
            content { json(response("success/patient-view-ready.json")) }
        }
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-needs-attention.yml")
    fun `technical failure is shown as a calm delay on the step where it got stuck`() {
        mockMvc.get("/api/v1/orders/$ORDER_ID").andExpect {
            status { isOk() }
            content { json(response("success/patient-view-delayed.json")) }
            jsonPath("$.message") { value(org.hamcrest.Matchers.not(containsString("packaging"))) }
        }
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `unknown ticket returns 404`() {
        mockMvc.get("/api/v1/orders/99999999-9999-9999-9999-999999999999").andExpect {
            status { isNotFound() }
            content { json(response("errors/order-not-found.json")) }
        }
        assertSqlCount(select = 1)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `board shows only ticket numbers - preparing and ready`() {
        mockMvc.get("/api/v1/board").andExpect {
            status { isOk() }
            content { json(response("success/board.json"), strict = true) }
        }
        assertSqlCount(select = 1)
    }
}
