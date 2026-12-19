package com.comestones.mastercardview

import java.time.Instant
import java.time.ZoneId

private val BEIJING = ZoneId.of("Asia/Shanghai")
private val HOURS = intArrayOf(8, 18, 22)

// Slot zero is before 08:00. A late wake-up consumes only the most recent slot.
class CheckSchedule(now: Instant = Instant.now()) {
    private val local = now.atZone(BEIJING)
    val day = local.toLocalDate().toEpochDay().toInt()
    val slot = HOURS.count { it <= local.hour }

    private fun published(rates: Rates) =
        rates.quotes.isNotEmpty() && rates.quotes.lastKey() >= day

    fun due(rates: Rates): Boolean {
        if (published(rates)) return false
        if (rates.checkedDay == 0) return true // Initial load, even before 08:00.
        return slot > 0 && (rates.checkedDay != day || rates.checkedSlot < slot)
    }

    fun nextMillis(rates: Rates): Long {
        val used = if (rates.checkedDay == day) maxOf(slot, rates.checkedSlot) else slot
        val date = local.toLocalDate()
        val next = if (published(rates) || used == HOURS.size) {
            date.plusDays(1).atTime(HOURS[0], 0)
        } else {
            date.atTime(HOURS[used], 0)
        }
        return next.atZone(BEIJING).toInstant().toEpochMilli()
    }
}
