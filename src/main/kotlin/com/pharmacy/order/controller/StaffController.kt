package com.pharmacy.order.controller

import com.pharmacy.common.ApiPaths
import com.pharmacy.order.dto.StaffOrderResponse
import com.pharmacy.order.model.Order
import com.pharmacy.order.model.OrderItem
import com.pharmacy.order.repository.OrderRepository
import com.pharmacy.order.service.OrderService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Shared staff API: the work lists for every station, and retrying failed orders. */
@RestController
@RequestMapping("${ApiPaths.V1}/staff")
class StaffController(private val orders: OrderRepository, private val service: OrderService) {

    @GetMapping("/orders")
    fun orders(): List<StaffOrderResponse> {
        val open = orders.findForStaff()
        val items = orders.itemsFor(open.map { it.id })
        return open.map { order -> toView(order, items[order.id].orEmpty()) }
    }

    private fun toView(order: Order, items: List<OrderItem>) =
        StaffOrderResponse(
            id = order.id,
            ticket = order.ticket,
            patientName = order.patientName,
            status = order.status,
            previousStatus = order.previousStatus,
            note = order.note,
            items = items.map { "${it.medicationName} × ${it.quantity}" },
            createdAt = order.createdAt,
            updatedAt = order.updatedAt,
        )

    @PostMapping("/orders/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun retry(@PathVariable id: UUID) {
        service.retry(id)
    }
}
