package com.pharmacy.inventory.controller

import com.pharmacy.common.ApiPaths
import com.pharmacy.inventory.dto.MedicationStockResponse
import com.pharmacy.inventory.dto.toStockResponse
import com.pharmacy.inventory.service.InventoryService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("${ApiPaths.V1}/inventory")
class InventoryController(private val inventory: InventoryService) {

    @GetMapping
    fun all(): List<MedicationStockResponse> = inventory.catalog().map { it.toStockResponse() }

    @PostMapping("/{id}/restock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun restock(@PathVariable id: String, @RequestParam(defaultValue = "20") quantity: Int) {
        inventory.restock(id, quantity)
    }
}
