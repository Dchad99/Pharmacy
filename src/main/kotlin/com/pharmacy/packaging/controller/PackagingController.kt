package com.pharmacy.packaging.controller

import com.pharmacy.common.ApiPaths
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("${ApiPaths.V1}/packaging/orders/{id}")
class PackagingController(private val orders: OrderService) {

    @PostMapping("/packed")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun packed(@PathVariable id: UUID) {
        orders.staffAction(id, OrderStatus.READY_FOR_PICKUP)
    }
}
