package com.pharmacy.order.dto

import com.pharmacy.order.model.OrderStatus
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

// HTTP contract of the order module.

data class PrescriptionItemRequest(
    @field:NotBlank val medicationId: String,
    @field:Min(1) @field:Max(10) val quantity: Int,
)

data class SubmitOrderRequest(
    @field:NotBlank @field:Size(max = 100) val patientName: String,
    @field:NotEmpty @field:Size(max = 10) @field:Valid val items: List<PrescriptionItemRequest>,
)

data class SubmitOrderResponse(val id: UUID, val ticket: String)

data class MedicationOptionResponse(val id: String, val name: String, val category: String, val inStock: Boolean)

data class StaffOrderResponse(
    val id: UUID,
    val ticket: String,
    val patientName: String,
    val status: OrderStatus,
    val previousStatus: OrderStatus?,
    val note: String?,
    val items: List<String>,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** What the patient sees: internal statuses folded into 4 steps with plain-language copy. */
data class PatientViewResponse(
    val id: UUID,
    val ticket: String,
    val firstName: String,
    val step: Int,
    val totalSteps: Int,
    val state: State,
    val title: String,
    val message: String,
    val aheadOfYou: Int?,
    val items: List<String>,
    val updatedAt: Instant,
) {
    enum class State { IN_PROGRESS, READY, DONE, ACTION_NEEDED, DELAYED }
}

data class BoardResponse(val preparing: List<String>, val ready: List<String>)
