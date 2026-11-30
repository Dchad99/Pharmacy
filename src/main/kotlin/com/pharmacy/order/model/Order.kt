package com.pharmacy.order.model

import java.time.Instant
import java.util.UUID

data class Order(
    val id: UUID,
    val ticket: String,
    val patientName: String,
    val status: OrderStatus,
    val previousStatus: OrderStatus?,
    val note: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class OrderItem(val medicationId: String, val medicationName: String, val quantity: Int)
