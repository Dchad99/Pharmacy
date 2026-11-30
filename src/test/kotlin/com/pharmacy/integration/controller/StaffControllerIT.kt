package com.pharmacy.integration.controller

import com.github.database.rider.core.api.dataset.DataSet
import com.github.database.rider.core.api.dataset.ExpectedDataSet
import com.pharmacy.config.IntegrationTestBase
import com.pharmacy.config.assertSqlCount
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Pharmacist, packager and inventory endpoints. */
class StaffControllerIT : IntegrationTestBase() {

    private val anna = "11111111-1111-1111-1111-111111111111" // AWAITING_PHARMACIST in waiting-room.yml
    private val bob = "22222222-2222-2222-2222-222222222222" // AWAITING_PACKAGING
    private val carl = "33333333-3333-3333-3333-333333333333" // READY_FOR_PICKUP

    private fun statusOf(orderId: String): String =
        jdbc.sql("select status from orders where id = cast(:id as uuid)").param("id", orderId)
            .query(String::class.java).single()

    // ---- work lists ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `staff see open orders oldest first, without long-closed ones`() {
        mockMvc.get("/api/v1/staff/orders").andExpect {
            status { isOk() }
            content { json(response("success/staff-orders.json")) }
        }
        // orders + all their items in one query (no N+1)
        assertSqlCount(select = 2)
    }

    // ---- pharmacist ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    @ExpectedDataSet("expected/approved.yml", orderBy = ["ticket"])
    fun `approve moves only that order and announces it`() {
        mockMvc.post("/api/v1/pharmacist/orders/$anna/approve").andExpect { status { isNoContent() } }
        // lock order | status change | outbox event
        assertSqlCount(select = 1, update = 1, insert = 1)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `reject stores the reason for staff`() {
        mockMvc.post("/api/v1/pharmacist/orders/$anna/reject") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"reason": "Interaction with current medication"}"""
        }.andExpect { status { isNoContent() } }

        assertSqlCount(select = 1, update = 1, insert = 1)
        assertEquals("REJECTED", statusOf(anna))
        assertEquals(
            "Interaction with current medication",
            jdbc.sql("select note from orders where id = cast(:id as uuid)").param("id", anna)
                .query(String::class.java).single(),
        )
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `hand over closes the order`() {
        mockMvc.post("/api/v1/pharmacist/orders/$carl/handover").andExpect { status { isNoContent() } }
        assertEquals("COLLECTED", statusOf(carl))
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `unknown order returns 404`() {
        mockMvc.post("/api/v1/pharmacist/orders/99999999-9999-9999-9999-999999999999/approve")
            .andExpect {
                status { isNotFound() }
                content { json(response("errors/order-not-found.json")) }
            }
    }

    // ---- packaging ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `packed makes the order ready for pickup`() {
        mockMvc.post("/api/v1/packaging/orders/$bob/packed").andExpect { status { isNoContent() } }
        assertSqlCount(select = 1, update = 1, insert = 1)
        assertEquals("READY_FOR_PICKUP", statusOf(bob))
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `cannot pack an order the pharmacist hasn't approved - 409, nothing written`() {
        mockMvc.post("/api/v1/packaging/orders/$anna/packed").andExpect {
            status { isConflict() }
            content { json(response("errors/packed-before-approval.json")) }
        }
        assertSqlCount(select = 1)
        assertEquals("AWAITING_PHARMACIST", statusOf(anna))
    }

    // ---- needs attention ----

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-needs-attention.yml")
    @ExpectedDataSet("expected/retried.yml")
    fun `retry restores the previous status and re-emits its event`() {
        mockMvc.post("/api/v1/staff/orders/$ORDER_ID/retry").andExpect { status { isNoContent() } }
        assertSqlCount(select = 1, update = 1, insert = 1)
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-needs-attention.yml")
    fun `a failed order can't be pushed forward by hand`() {
        mockMvc.post("/api/v1/pharmacist/orders/$ORDER_ID/approve").andExpect {
            status { isConflict() }
            content { json(response("errors/approve-needs-attention.json")) }
        }
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/order-needs-attention.yml")
    fun `a failed order can be rejected`() {
        mockMvc.post("/api/v1/pharmacist/orders/$ORDER_ID/reject").andExpect { status { isNoContent() } }
        assertEquals("REJECTED", statusOf(ORDER_ID.toString()))
    }

    @Test
    @DataSet("datasets/medications.yml", "datasets/waiting-room.yml")
    fun `retry is refused when nothing failed`() {
        mockMvc.post("/api/v1/staff/orders/$anna/retry").andExpect { status { isConflict() } }
        assertEquals("AWAITING_PHARMACIST", statusOf(anna))
    }

    // ---- inventory ----

    @Test
    @DataSet("datasets/medications.yml")
    fun `restock adds boxes to the shelf`() {
        mockMvc.post("/api/v1/inventory/ibuprofen/restock?quantity=5").andExpect { status { isNoContent() } }
        assertSqlCount(update = 1)
        assertEquals(25, available("ibuprofen"))
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `restock of an unknown medication returns 404`() {
        mockMvc.post("/api/v1/inventory/aspirin/restock").andExpect {
            status { isNotFound() }
            content { json(response("errors/unknown-medication-restock.json")) }
        }
    }

    @Test
    @DataSet("datasets/medications.yml")
    fun `restock quantity is validated`() {
        mockMvc.post("/api/v1/inventory/ibuprofen/restock?quantity=0").andExpect { status { isBadRequest() } }
        assertEquals(20, available("ibuprofen"))
    }
}
