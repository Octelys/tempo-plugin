package com.octelys.plugins.tempo.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A worklog already sent to Tempo, kept so later time in the same stretch of work updates it. */
data class SubmittedWorklog(
    val issueKey: String,
    val date: LocalDate,
    val startTime: LocalTime,
    val tempoWorklogId: Long,
    val rawSeconds: Long,
    /** The time logged in Tempo after rounding; 0 for records made before it was kept. */
    val loggedSeconds: Long = 0,
    /** First tracked instant of the stretch; 0 for records made before stretches were kept. */
    val firstStartMillis: Long = 0,
    /** Last tracked instant of the stretch; 0 when unknown, and such a record is never continued. */
    val lastEndMillis: Long = 0,
)

/** One worklog to create (when [existingWorklogId] is `null`) or update in Tempo. */
data class PlannedWorklog(
    val issueKey: String,
    val date: LocalDate,
    val startTime: LocalTime,
    /** Untrimmed tracked time, including what earlier submissions already logged. */
    val totalRawSeconds: Long,
    /** The part of [totalRawSeconds] coming from [sessions], outside busy spans. */
    val pendingSeconds: Long,
    /** The time to log in Tempo after rounding. */
    val roundedSeconds: Long,
    val existingWorklogId: Long?,
    val sessions: List<WorkSession>,
    /** Tracked span of the whole stretch, earlier submissions included. */
    val firstStartMillis: Long = sessions.minOfOrNull { it.startMillis } ?: 0,
    val lastEndMillis: Long = sessions.maxOfOrNull { it.endMillis } ?: 0,
)

data class WorklogPlan(
    val worklogs: List<PlannedWorklog>,
    /** Sessions too short to ever be logged; safe to drop. */
    val discarded: List<WorkSession>,
)

/**
 * Turns pending sessions into one worklog per stretch of work on an issue, so the worklogs in Tempo
 * follow the day as it went. A stretch ends when another issue is worked on, or after a gap longer
 * than [plan]'s `mergeGapMillis`, such as lunch. A shorter pause on the same issue is part of the
 * stretch and is logged with it. Later time in the same stretch updates the worklog already sent
 * for it rather than adding a new one.
 *
 * Rounding goes to the nearest increment. Today's stretch still in progress stays pending while it
 * rounds to zero, since more time may follow. A finished stretch, or one on a past day, rounds up
 * to one increment, unless less than a minute was tracked; then it is discarded.
 *
 * A new worklog starts on the rounding grid, a multiple of the increment since midnight (see
 * [startTimeOf]); with whole increments as its duration, it ends on the grid too.
 *
 * Tracked time inside a [BusySpan] is not counted, and a new worklog avoids starting inside one, so
 * time already logged in Tempo, such as a meeting, is not logged twice.
 */
object WorklogPlanner {
    private const val SECONDS_PER_MINUTE = 60L

    private class Stretch(val issueKey: String, val date: LocalDate, val existing: SubmittedWorklog?, var lastEndMillis: Long) {
        val sessions = mutableListOf<WorkSession>()

        /** Pauses inside the stretch, logged as part of it. */
        val bridges = mutableListOf<WorkSession>()
    }

    fun plan(
        pending: List<WorkSession>,
        submitted: List<SubmittedWorklog>,
        roundingMinutes: Int,
        today: LocalDate,
        zone: ZoneId,
        busy: List<BusySpan> = emptyList(),
        mergeGapMillis: Long,
    ): WorklogPlan {
        val incrementSeconds = roundingMinutes.coerceAtLeast(1) * SECONDS_PER_MINUTE
        fun dateOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

        // Everything tracked, sent or not, to tell whether another issue was worked on in a gap.
        val continuable = submitted.filter { it.lastEndMillis > 0 }
        val tracked = continuable.map { WorkSession(it.issueKey, it.firstStartMillis, it.lastEndMillis) } + pending
        fun otherIssueBetween(issueKey: String, fromMillis: Long, toMillis: Long) =
            tracked.any { it.issueKey != issueKey && it.startMillis < toMillis && it.endMillis > fromMillis }

        // The latest stretch of each issue, seeded with the latest worklog already sent for it.
        val current = continuable.groupBy { it.issueKey }
            .mapValuesTo(HashMap()) { (key, records) ->
                val latest = records.maxBy { it.lastEndMillis }
                Stretch(key, latest.date, latest, latest.lastEndMillis)
            }
        val stretches = mutableListOf<Stretch>()

        pending.sortedBy { it.startMillis }.forEach { session ->
            val date = dateOf(session.startMillis)
            val previous = current[session.issueKey]
            val continues = previous != null && previous.date == date &&
                session.startMillis - previous.lastEndMillis <= mergeGapMillis &&
                !otherIssueBetween(session.issueKey, previous.lastEndMillis, session.startMillis)
            val stretch = if (continues) previous!! else Stretch(session.issueKey, date, null, session.endMillis).also {
                current[session.issueKey] = it
            }
            if (continues && session.startMillis > stretch.lastEndMillis) {
                stretch.bridges += WorkSession(session.issueKey, stretch.lastEndMillis, session.startMillis)
            }
            if (stretch.sessions.isEmpty()) stretches += stretch
            stretch.sessions += session
            stretch.lastEndMillis = maxOf(stretch.lastEndMillis, session.endMillis)
        }

        val latestEndMillis = tracked.maxOfOrNull { it.endMillis } ?: 0
        val worklogs = mutableListOf<PlannedWorklog>()
        val discarded = mutableListOf<WorkSession>()

        stretches.forEach { stretch ->
            val existing = stretch.existing
            val free = (stretch.sessions + stretch.bridges).flatMap { it.outside(busy) }
            val pendingSeconds = free.sumOf { it.lengthMillis } / 1000
            val totalRawSeconds = (existing?.rawSeconds ?: 0) + pendingSeconds
            val isPastDay = stretch.date.isBefore(today)
            val finished = isPastDay || stretch.lastEndMillis < latestEndMillis
            val rounded = round(totalRawSeconds, incrementSeconds, roundUp = finished)

            when {
                rounded > 0 -> worklogs += PlannedWorklog(
                    issueKey = stretch.issueKey,
                    date = stretch.date,
                    startTime = existing?.startTime ?: startTimeOf(free, zone, busy, roundingMinutes),
                    totalRawSeconds = totalRawSeconds,
                    pendingSeconds = pendingSeconds,
                    roundedSeconds = rounded,
                    existingWorklogId = existing?.tempoWorklogId,
                    sessions = stretch.sessions.toList(),
                    firstStartMillis = existing?.firstStartMillis ?: stretch.sessions.minOf { it.startMillis },
                    lastEndMillis = stretch.lastEndMillis,
                )
                finished -> discarded += stretch.sessions
                // Still in progress and under half an increment: leave it pending.
            }
        }

        return WorklogPlan(worklogs.sortedWith(compareBy({ it.date }, { it.startTime })), discarded)
    }

    internal fun round(rawSeconds: Long, incrementSeconds: Long, roundUp: Boolean): Long {
        val nearest = ((rawSeconds + incrementSeconds / 2) / incrementSeconds) * incrementSeconds
        if (nearest > 0) return nearest
        return if (roundUp && rawSeconds >= SECONDS_PER_MINUTE) incrementSeconds else 0
    }

    /**
     * The first free instant, rounded down to the grid of [stepMinutes] since midnight. When that
     * falls inside a busy span it rounds up instead; when neither is free on the same day it stays
     * rounded down, and [WorklogPlacement] moves the worklog to a free grid slot.
     */
    internal fun startTimeOf(free: List<LongRange>, zone: ZoneId, busy: List<BusySpan>, stepMinutes: Int): LocalTime {
        val step = stepMinutes.coerceAtLeast(1)
        val first = Instant.ofEpochMilli(free.minOf { it.first }).atZone(zone).truncatedTo(ChronoUnit.SECONDS)
        val floor = gridFloor(first.toLocalTime(), step)
        val floorAt = first.toLocalDate().atTime(floor).atZone(zone)
        val ceilAt = if (floorAt == first) floorAt else floorAt.plusMinutes(step.toLong())

        fun isBusy(millis: Long) = busy.any { millis >= it.startMillis && millis < it.endMillis }
        return listOf(floorAt, ceilAt)
            .firstOrNull { it.toLocalDate() == first.toLocalDate() && !isBusy(it.toInstant().toEpochMilli()) }
            ?.toLocalTime()
            ?: floor
    }

    /** [time] rounded down to a multiple of [stepMinutes] since midnight. */
    fun gridFloor(time: LocalTime, stepMinutes: Int): LocalTime {
        val minuteOfDay = time.hour * 60 + time.minute
        return LocalTime.MIDNIGHT.plusMinutes((minuteOfDay - minuteOfDay % stepMinutes.coerceAtLeast(1)).toLong())
    }
}
