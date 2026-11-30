package com.pharmacy.common

import com.pharmacy.order.model.InvalidTransitionException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

class NotFoundException(message: String) : RuntimeException(message)

data class ApiError(val error: String)

@RestControllerAdvice
class ApiErrors {

    @ExceptionHandler(NotFoundException::class)
    fun notFound(e: NotFoundException) = respond(HttpStatus.NOT_FOUND, e.message)

    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(e: IllegalArgumentException) = respond(HttpStatus.BAD_REQUEST, e.message)

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun invalid(e: MethodArgumentNotValidException) =
        respond(HttpStatus.BAD_REQUEST, e.bindingResult.fieldErrors.joinToString { "${it.field}: ${it.defaultMessage}" })

    @ExceptionHandler(InvalidTransitionException::class)
    fun conflict(e: InvalidTransitionException) = respond(HttpStatus.CONFLICT, e.message)

    private fun respond(status: HttpStatus, message: String?) =
        ResponseEntity.status(status).body(ApiError(message ?: status.reasonPhrase))
}
