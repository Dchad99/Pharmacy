package com.pharmacy.inventory.dto

import com.pharmacy.inventory.model.Medication

// HTTP contract of the inventory module.

data class MedicationStockResponse(val id: String, val name: String, val category: String, val available: Int)

fun Medication.toStockResponse() = MedicationStockResponse(id, name, category, available)
