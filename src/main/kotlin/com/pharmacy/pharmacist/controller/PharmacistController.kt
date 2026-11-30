package com.pharmacy.pharmacist.controller

import com.pharmacy.common.ApiPaths
import com.pharmacy.order.model.OrderStatus
import com.pharmacy.order.service.OrderService
import com.pharmacy.pharmacist.dto.RejectRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("${ApiPaths.V1}/pharmacist/orders/{id}")
class PharmacistController(private val orders: OrderService) {

    @PostMapping("/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun approve(@PathVariable id: UUID) {
        orders.staffAction(id, OrderStatus.APPROVED)
    }

    @PostMapping("/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reject(@PathVariable id: UUID, @RequestBody(required = false) body: RejectRequest?) {
        orders.staffAction(id, OrderStatus.REJECTED, body?.reason?.takeIf { it.isNotBlank() })
    }

    /** The pharmacist calls out the ticket number and hands the bag over. */
    @PostMapping("/handover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun handOver(@PathVariable id: UUID) {
        orders.staffAction(id, OrderStatus.COLLECTED)
    }
}
