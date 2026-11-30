package com.pharmacy.inventory.model

/** Result of a reservation attempt: empty [shortages] means everything was reserved. */
data class ReservationResult(val shortages: List<String>) {
    val reserved: Boolean get() = shortages.isEmpty()
}
