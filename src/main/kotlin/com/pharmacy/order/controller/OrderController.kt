package com.pharmacy.order.controller

import com.pharmacy.common.ApiPaths
import com.pharmacy.common.NotFoundException
import com.pharmacy.inventory.service.InventoryService
import com.pharmacy.order.dto.BoardResponse
import com.pharmacy.order.dto.MedicationOptionResponse
import com.pharmacy.order.dto.PatientViewResponse
import com.pharmacy.order.dto.SubmitOrderRequest
import com.pharmacy.order.dto.SubmitOrderResponse
import com.pharmacy.order.service.OrderService
import com.pharmacy.order.service.PatientViews
import com.pharmacy.order.service.StatusBroadcaster
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.UUID

/** Patient-facing API. */
@RestController
@RequestMapping(ApiPaths.V1)
class OrderController(
    private val service: OrderService,
    private val views: PatientViews,
    private val broadcaster: StatusBroadcaster,
    private val inventory: InventoryService,
) {
    @GetMapping("/medications")
    fun medications(): List<MedicationOptionResponse> =
        inventory.catalog().map { MedicationOptionResponse(it.id, it.name, it.category, it.available > 0) }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    fun submit(@Valid @RequestBody request: SubmitOrderRequest): SubmitOrderResponse {
        val order = service.submit(request.patientName, request.items.map { it.medicationId to it.quantity })
        return SubmitOrderResponse(order.id, order.ticket)
    }

    @GetMapping("/orders/{id}")
    fun get(@PathVariable id: UUID): PatientViewResponse =
        views.forOrder(id) ?: throw NotFoundException("Order $id not found")

    @GetMapping("/orders/{id}/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(@PathVariable id: UUID): SseEmitter = broadcaster.subscribeOrder(id, get(id))

    @GetMapping("/board")
    fun board(): BoardResponse = views.board()

    @GetMapping("/board/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun boardStream(): SseEmitter = broadcaster.subscribeBoard(views.board())
}
