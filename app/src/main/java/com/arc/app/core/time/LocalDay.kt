package com.arc.app.core.time

import java.time.LocalDate
import java.time.ZoneId

/** Local calendar days as epoch-day numbers; daily timers reset when this value changes. */
object LocalDay {
    fun today(): Long = LocalDate.now(ZoneId.systemDefault()).toEpochDay()
}
