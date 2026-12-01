package com.octelys.plugins.tempo.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Tracked time on one issue and day, all its worklogs together: what was sent to Tempo and what still waits to be sent. */
data class IssueDay(val issueKey: String, val date: LocalDate, val sentSeconds: Long, val pendingSeconds: Long)

/**
 * What the plugin tracked today, per issue. Earlier days are left out: their worklogs are done, and
 * time they never sent is discarded.
 *
 * Sessions count on the day they start, as in [WorklogPlanner], so a row matches the worklog its
 * time goes to.
 */
object DayOverview {

    /** [open] are the sessions still being tracked; their time so far counts as pending. */
    fun of(
        today: LocalDate,
        pending: List<WorkSession>,
        open: List<WorkSession>,
        submitted: List<SubmittedWorklog>,
        zone: ZoneId,
    ): List<IssueDay> {
        val waiting = (pending + open)
            .filter { Instant.ofEpochMilli(it.startMillis).atZone(zone).toLocalDate() == today }
            .groupBy { it.issueKey }
            .mapValues { (_, sessions) -> sessions.sumOf { it.durationMillis.coerceAtLeast(0) } / 1000 }
            .filterValues { it > 0 }
        val sent = submitted
            .filter { it.date == today }
            .groupBy { it.issueKey }
            .mapValues { (_, worklogs) -> worklogs.sumOf { it.loggedSeconds.takeIf { s -> s > 0 } ?: it.rawSeconds } }

        return (waiting.keys + sent.keys)
            .sorted()
            .map { key -> IssueDay(key, today, sent[key] ?: 0, waiting[key] ?: 0) }
    }
}
