package com.octelys.plugins.tempo.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Finds where a worklog goes in Tempo so it overlaps no other block there.
 *
 * A worklog is one block, from its start for its whole rounded duration, even when the tracked
 * time behind it was spread over the day. Starting it at the first tracked minute could therefore
 * run it into a meeting or another worklog.
 */
object WorklogPlacement {

    /**
     * The start of a block of [durationSeconds] on [date] that overlaps none of [taken] and ends by
     * [latestEndMillis], always on the grid of [stepMinutes] since midnight: [preferred] rounded down
     * to the grid when it fits, else the first fitting grid start after it, else the last fitting one
     * before it. `null` when the day has no such gap.
     *
     * [latestEndMillis] is normally now, so time is never logged in the future, even when the only
     * gap after a meeting is still to come.
     */
    fun place(
        date: LocalDate,
        preferred: LocalTime,
        durationSeconds: Long,
        taken: Collection<BusySpan>,
        zone: ZoneId,
        latestEndMillis: Long = Long.MAX_VALUE,
        stepMinutes: Int,
    ): LocalTime? {
        val durationMillis = durationSeconds.coerceAtLeast(0) * 1000
        fun fits(start: ZonedDateTime): Boolean {
            val from = start.toInstant().toEpochMilli()
            val to = from + durationMillis
            return to <= latestEndMillis && taken.none { it.startMillis < to && it.endMillis > from }
        }

        val onGrid = WorklogPlanner.gridFloor(preferred, stepMinutes)
        val wanted = date.atTime(onGrid).atZone(zone)
        if (fits(wanted)) return onGrid

        val free = generateSequence(date.atStartOfDay(zone)) { it.plusMinutes(stepMinutes.coerceAtLeast(1).toLong()) }
            .takeWhile { it.toLocalDate() == date }
            .filter(::fits)
            .toList()
        return (free.firstOrNull { it.isAfter(wanted) } ?: free.lastOrNull())?.toLocalTime()
    }
}
