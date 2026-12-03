package com.octelys.plugins.tempo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class WorklogPlannerTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 11, 23)
    private val yesterday: LocalDate = today.minusDays(1)

    @Test
    fun `sessions on the same issue close together become one worklog`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "09:40"), session("ABC-1", today, "09:42", "10:02")),
            roundingMinutes = 1,
        )

        val worklog = plan.worklogs.single()
        assertEquals("ABC-1", worklog.issueKey)
        assertEquals(LocalTime.of(9, 0), worklog.startTime)
        assertEquals(62 * 60L, worklog.roundedSeconds)
        assertNull(worklog.existingWorklogId)
        assertEquals(2, worklog.sessions.size)
    }

    @Test
    fun `different issues and days get separate worklogs`() {
        val plan = plan(
            pending = listOf(
                session("ABC-1", today, "09:00", "09:30"),
                session("ABC-2", today, "10:00", "10:30"),
                session("ABC-1", yesterday, "09:00", "09:30"),
            ),
            roundingMinutes = 1,
        )

        assertEquals(
            listOf("ABC-1" to yesterday, "ABC-1" to today, "ABC-2" to today),
            plan.worklogs.map { it.issueKey to it.date },
        )
    }

    @Test
    fun `time continuing a submitted stretch updates its worklog`() {
        val submitted = sent("ABC-1", "08:30", "09:20", tempoWorklogId = 42)

        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:22", "09:47")),
            submitted = listOf(submitted),
            roundingMinutes = 15,
        )

        val worklog = plan.worklogs.single()
        assertEquals(42L, worklog.existingWorklogId)
        assertEquals(LocalTime.of(8, 30), worklog.startTime)
        assertEquals(77 * 60L, worklog.totalRawSeconds)
        assertEquals(75 * 60L, worklog.roundedSeconds)
        assertEquals(millis(today, "08:30"), worklog.firstStartMillis)
        assertEquals(millis(today, "09:47"), worklog.lastEndMillis)
    }

    @Test
    fun `a submission checkpoint does not split the stretch`() {
        val first = plan(pending = listOf(session("ABC-1", today, "09:00", "09:10")), roundingMinutes = 5).worklogs.single()
        val record = SubmittedWorklog(
            first.issueKey, first.date, first.startTime, tempoWorklogId = 7, rawSeconds = first.totalRawSeconds,
            loggedSeconds = first.roundedSeconds, firstStartMillis = first.firstStartMillis, lastEndMillis = first.lastEndMillis,
        )

        val second = plan(pending = listOf(session("ABC-1", today, "09:10", "09:20")), submitted = listOf(record), roundingMinutes = 5)

        assertEquals(7L, second.worklogs.single().existingWorklogId)
        assertEquals(20 * 60L, second.worklogs.single().roundedSeconds)
    }

    @Test
    fun `a break longer than the merge gap starts a new worklog`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "13:00", "13:30")),
            submitted = listOf(sent("ABC-1", "09:00", "09:30", tempoWorklogId = 42)),
            roundingMinutes = 5,
        )

        val worklog = plan.worklogs.single()
        assertNull(worklog.existingWorklogId)
        assertEquals(LocalTime.of(13, 0), worklog.startTime)
        assertEquals(30 * 60L, worklog.roundedSeconds)
    }

    @Test
    fun `morning and afternoon on the same issue are two worklogs`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "09:30"), session("ABC-1", today, "13:00", "13:30")),
            roundingMinutes = 5,
        )

        assertEquals(listOf(LocalTime.of(9, 0), LocalTime.of(13, 0)), plan.worklogs.map { it.startTime })
        assertEquals(listOf(30 * 60L, 30 * 60L), plan.worklogs.map { it.roundedSeconds })
    }

    @Test
    fun `a pause within the merge gap keeps one worklog and is logged`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "09:30"), session("ABC-1", today, "09:50", "10:00")),
            roundingMinutes = 5,
        )

        assertEquals(1, plan.worklogs.size)
        assertEquals(60 * 60L, plan.worklogs.single().roundedSeconds)
        assertEquals(2, plan.worklogs.single().sessions.size)
    }

    @Test
    fun `a pause is logged when continuing a submitted worklog`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:50", "10:00")),
            submitted = listOf(sent("ABC-1", "09:00", "09:30", tempoWorklogId = 42)),
            roundingMinutes = 5,
        )

        val worklog = plan.worklogs.single()
        assertEquals(42L, worklog.existingWorklogId)
        assertEquals(60 * 60L, worklog.roundedSeconds)
    }

    @Test
    fun `a pause is not logged when another issue was worked on during it`() {
        val plan = plan(
            pending = listOf(
                session("ABC-1", today, "09:00", "09:30"),
                session("ABC-2", today, "09:30", "09:50"),
                session("ABC-1", today, "09:50", "10:00"),
            ),
            roundingMinutes = 5,
        )

        assertEquals(
            listOf(30 * 60L, 20 * 60L, 10 * 60L),
            plan.worklogs.map { it.roundedSeconds },
        )
    }

    @Test
    fun `a meeting during a pause is not logged twice`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "09:30"), session("ABC-1", today, "10:00", "10:10")),
            roundingMinutes = 5,
            busy = listOf(busy(today, "09:30", "09:50")),
        )

        assertEquals(50 * 60L, plan.worklogs.single().roundedSeconds)
    }

    @Test
    fun `working on another issue in between splits the stretch`() {
        val plan = plan(
            pending = listOf(
                session("ABC-1", today, "09:00", "09:30"),
                session("ABC-2", today, "09:30", "09:45"),
                session("ABC-1", today, "09:45", "10:15"),
            ),
            roundingMinutes = 5,
        )

        assertEquals(
            listOf("ABC-1" to LocalTime.of(9, 0), "ABC-2" to LocalTime.of(9, 30), "ABC-1" to LocalTime.of(9, 45)),
            plan.worklogs.map { it.issueKey to it.startTime },
        )
    }

    @Test
    fun `another issue already sent in between also splits the stretch`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:33", "10:00")),
            submitted = listOf(sent("ABC-1", "09:00", "09:30", tempoWorklogId = 1), sent("ABC-2", "09:30", "09:33", tempoWorklogId = 2)),
            roundingMinutes = 5,
        )

        assertNull(plan.worklogs.single().existingWorklogId)
    }

    @Test
    fun `a record without its tracked span is never continued`() {
        val old = SubmittedWorklog("ABC-1", today, LocalTime.of(9, 0), tempoWorklogId = 42, rawSeconds = 1800)

        val plan = plan(pending = listOf(session("ABC-1", today, "09:30", "10:00")), submitted = listOf(old), roundingMinutes = 5)

        assertNull(plan.worklogs.single().existingWorklogId)
    }

    @Test
    fun `a finished stretch that rounds to zero is rounded up, the one in progress stays pending`() {
        val peek = session("ABC-2", today, "09:30", "09:31")
        val current = session("ABC-1", today, "09:31", "09:32")

        val plan = plan(pending = listOf(peek, current), roundingMinutes = 5)

        assertEquals(listOf("ABC-2"), plan.worklogs.map { it.issueKey })
        assertEquals(5 * 60L, plan.worklogs.single().roundedSeconds)
        assertTrue(plan.discarded.isEmpty())
    }

    @Test
    fun `a finished stretch under a minute is discarded`() {
        val tiny = WorkSession("ABC-2", millis(today, "09:30"), millis(today, "09:30") + 30_000)
        val current = session("ABC-1", today, "09:31", "09:32")

        val plan = plan(pending = listOf(tiny, current), roundingMinutes = 5)

        assertTrue(plan.worklogs.isEmpty())
        assertEquals(listOf(tiny), plan.discarded)
    }

    @Test
    fun `three short tasks become three worklogs`() {
        val plan = plan(
            pending = listOf(
                session("ABC-1", today, "09:00", "09:05"),
                session("ABC-2", today, "09:05", "09:10"),
                session("ABC-3", today, "09:10", "09:15"),
            ),
            roundingMinutes = 5,
        )

        assertEquals(listOf("ABC-1", "ABC-2", "ABC-3"), plan.worklogs.map { it.issueKey })
        assertTrue(plan.worklogs.all { it.roundedSeconds == 5 * 60L })
    }

    @Test
    fun `rounding goes to the nearest increment`() {
        val plan = plan(pending = listOf(session("ABC-1", today, "09:00", "09:23")), roundingMinutes = 15)

        assertEquals(30 * 60L, plan.worklogs.single().roundedSeconds)
    }

    @Test
    fun `today's time that rounds to zero stays pending`() {
        val plan = plan(pending = listOf(session("ABC-1", today, "09:00", "09:05")), roundingMinutes = 15)

        assertTrue(plan.worklogs.isEmpty())
        assertTrue(plan.discarded.isEmpty())
    }

    @Test
    fun `a past day's time that rounds to zero is rounded up to one increment`() {
        val plan = plan(pending = listOf(session("ABC-1", yesterday, "09:00", "09:05")), roundingMinutes = 15)

        assertEquals(15 * 60L, plan.worklogs.single().roundedSeconds)
    }

    @Test
    fun `a past day's time under a minute is discarded`() {
        val tiny = WorkSession("ABC-1", millis(yesterday, "09:00"), millis(yesterday, "09:00") + 30_000)

        val plan = plan(pending = listOf(tiny), roundingMinutes = 15)

        assertTrue(plan.worklogs.isEmpty())
        assertEquals(listOf(tiny), plan.discarded)
    }

    @Test
    fun `time during a meeting already in Tempo is left out`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:30", "11:00")),
            roundingMinutes = 1,
            busy = listOf(busy(today, "10:00", "10:15")),
        )

        val worklog = plan.worklogs.single()
        assertEquals(75 * 60L, worklog.roundedSeconds)
        assertEquals(75 * 60L, worklog.pendingSeconds)
        assertEquals(LocalTime.of(9, 30), worklog.startTime)
    }

    @Test
    fun `a new worklog starts after a meeting that covers the start of the session`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "10:00", "10:45")),
            roundingMinutes = 1,
            busy = listOf(busy(today, "09:45", "10:15")),
        )

        val worklog = plan.worklogs.single()
        assertEquals(LocalTime.of(10, 15), worklog.startTime)
        assertEquals(30 * 60L, worklog.roundedSeconds)
    }

    @Test
    fun `overlapping meetings are left out once`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "11:00")),
            roundingMinutes = 1,
            busy = listOf(busy(today, "09:30", "10:00"), busy(today, "09:45", "10:30")),
        )

        assertEquals(60 * 60L, plan.worklogs.single().roundedSeconds)
    }

    @Test
    fun `a past day's session entirely during a meeting is discarded`() {
        val covered = session("ABC-1", yesterday, "10:00", "10:15")

        val plan = plan(pending = listOf(covered), roundingMinutes = 15, busy = listOf(busy(yesterday, "10:00", "10:30")))

        assertTrue(plan.worklogs.isEmpty())
        assertEquals(listOf(covered), plan.discarded)
    }

    @Test
    fun `a new worklog starts on the grid before the first tracked time`() {
        val plan = plan(pending = listOf(session("ABC-1", today, "09:07:42", "09:40")), roundingMinutes = 15)

        assertEquals(LocalTime.of(9, 0), plan.worklogs.single().startTime)
    }

    @Test
    fun `a start already on the grid is kept`() {
        val plan = plan(pending = listOf(session("ABC-1", today, "09:15", "09:45")), roundingMinutes = 15)

        assertEquals(LocalTime.of(9, 15), plan.worklogs.single().startTime)
    }

    @Test
    fun `the grid follows the rounding increment`() {
        val plan = plan(pending = listOf(session("ABC-1", today, "09:07:42", "09:40")), roundingMinutes = 10)

        assertEquals(LocalTime.of(9, 0), plan.worklogs.single().startTime)
        assertEquals(30 * 60L, plan.worklogs.single().roundedSeconds)
    }

    @Test
    fun `a start right after a worklog from Jira snaps back to its end`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "10:09", "10:30")),
            roundingMinutes = 5,
            busy = listOf(busy(today, "10:00", "10:05")),
        )

        assertEquals(LocalTime.of(10, 5), plan.worklogs.single().startTime)
    }

    @Test
    fun `a start after a long break snaps back less than one block, not to the previous worklog`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "13:02", "13:30")),
            roundingMinutes = 5,
            busy = listOf(busy(today, "12:00", "12:30")),
        )

        assertEquals(LocalTime.of(13, 0), plan.worklogs.single().startTime)
    }

    @Test
    fun `a start that would round down into a meeting rounds up instead`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "10:00")),
            roundingMinutes = 15,
            busy = listOf(busy(today, "08:45", "09:07")),
        )

        assertEquals(LocalTime.of(9, 15), plan.worklogs.single().startTime)
    }

    @Test
    fun `a start with no free grid mark nearby stays on the grid`() {
        val plan = plan(
            pending = listOf(session("ABC-1", today, "09:00", "10:00")),
            roundingMinutes = 15,
            busy = listOf(busy(today, "08:45", "09:07"), busy(today, "09:08", "09:20")),
        )

        assertEquals(LocalTime.of(9, 0), plan.worklogs.single().startTime)
    }

    @Test
    fun `a start late in the day does not round up into the next day`() {
        val plan = plan(
            pending = listOf(session("ABC-1", yesterday, "23:50", "23:59:59")),
            roundingMinutes = 15,
            busy = listOf(busy(yesterday, "23:40", "23:57")),
        )

        assertEquals(LocalTime.of(23, 45), plan.worklogs.single().startTime)
    }

    @Test
    fun `an existing worklog keeps its start time`() {
        val submitted = sent("ABC-1", "08:33:12", "08:43:12", tempoWorklogId = 42)

        val plan = plan(pending = listOf(session("ABC-1", today, "08:45", "09:00")), submitted = listOf(submitted), roundingMinutes = 1)

        assertEquals(LocalTime.of(8, 33, 12), plan.worklogs.single().startTime)
    }

    @Test
    fun `the planned worklog keeps the original sessions so they can be removed from pending`() {
        val tracked = session("ABC-1", today, "09:30", "11:00")

        val plan = plan(pending = listOf(tracked), roundingMinutes = 1, busy = listOf(busy(today, "10:00", "10:15")))

        assertEquals(listOf(tracked), plan.worklogs.single().sessions)
    }

    private fun plan(
        pending: List<WorkSession>,
        submitted: List<SubmittedWorklog> = emptyList(),
        roundingMinutes: Int,
        busy: List<BusySpan> = emptyList(),
    ) = WorklogPlanner.plan(pending, submitted, roundingMinutes, today, zone, busy, mergeGapMillis = MERGE_GAP_MILLIS)

    /** A worklog sent today for the stretch tracked from [start] to [end]. */
    private fun sent(issueKey: String, start: String, end: String, tempoWorklogId: Long): SubmittedWorklog {
        val from = millis(today, start)
        val to = millis(today, end)
        val seconds = (to - from) / 1000
        return SubmittedWorklog(
            issueKey, today, LocalTime.parse(start), tempoWorklogId, rawSeconds = seconds, loggedSeconds = seconds,
            firstStartMillis = from, lastEndMillis = to,
        )
    }

    private companion object {
        const val MERGE_GAP_MILLIS = 30 * 60_000L
    }

    private fun busy(date: LocalDate, start: String, end: String) = BusySpan(millis(date, start), millis(date, end))

    private fun session(issueKey: String, date: LocalDate, start: String, end: String) =
        WorkSession(issueKey, millis(date, start), millis(date, end))

    private fun millis(date: LocalDate, time: String): Long =
        date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
}
