package com.octelys.plugins.tempo.scenarios

import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.passwordSafe.impl.TestPasswordSafeImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.IdeaTestFixture
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.replaceService
import com.octelys.plugins.tempo.auth.ConfigurationMissingException
import com.octelys.plugins.tempo.core.WorkSession
import com.octelys.plugins.tempo.ledger.WorklogLedger
import com.octelys.plugins.tempo.settings.SubmissionMode
import com.octelys.plugins.tempo.settings.TempoAuthMethod
import com.octelys.plugins.tempo.settings.TempoCredentials
import com.octelys.plugins.tempo.settings.TempoSettings
import com.octelys.plugins.tempo.submission.WorklogSubmitter
import io.cucumber.java.After
import io.cucumber.java.Before
import io.cucumber.java.ParameterType
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Drives the plugin's application services inside a headless IDE, against [FakeAtlassian].
 *
 * Rider's light project fixture needs a .NET solution, so scenarios run on a bare (application
 * only) fixture: tracked time is put straight into the ledger rather than typed into a project.
 */
class SubmissionSteps {
    private lateinit var fixture: IdeaTestFixture
    private lateinit var disposable: com.intellij.openapi.Disposable
    private lateinit var atlassian: FakeAtlassian
    private lateinit var submitter: WorklogSubmitter
    private var today: LocalDate = LocalDate.of(2026, 12, 1)
    private var failures: List<String> = emptyList()

    @Before
    fun startIde() {
        fixture = IdeaTestFixtureFactory.getFixtureFactory().createBareFixture()
        fixture.setUp()
        disposable = Disposer.newDisposable("scenario")
        atlassian = FakeAtlassian()

        // Fresh services per scenario; the in-memory password safe keeps tokens off the real keychain.
        val app = ApplicationManager.getApplication()
        app.replaceService(PasswordSafe::class.java, TestPasswordSafeImpl(), disposable)
        app.replaceService(WorklogLedger::class.java, WorklogLedger(), disposable)
        app.replaceService(TempoSettings::class.java, TempoSettings(), disposable)
        submitter = WorklogSubmitter()
        app.replaceService(WorklogSubmitter::class.java, submitter, disposable)

        TempoSettings.getInstance().state.apply {
            jiraSiteUrl = atlassian.siteUrl
            jiraEmail = "scenario@example.invalid"
            tempoApiUrl = atlassian.tempoApiUrl
            tempoAuthMethod = TempoAuthMethod.API_TOKEN
            submissionMode = SubmissionMode.MANUAL
        }
        TempoCredentials.jiraApiToken = FakeAtlassian.JIRA_TOKEN
        TempoCredentials.tempoApiToken = FakeAtlassian.TEMPO_TOKEN
    }

    @After
    fun stopIde() {
        // The server's threads must be gone before the fixture checks for leaked threads.
        atlassian.close()
        Disposer.dispose(disposable)
        fixture.tearDown()
    }

    @ParameterType("\\d{2}:\\d{2}")
    fun time(text: String): LocalTime = LocalTime.parse(text)

    @ParameterType("\\d{4}-\\d{2}-\\d{2}")
    fun date(text: String): LocalDate = LocalDate.parse(text)

    @Given("worklogs are rounded to {int} minutes")
    fun worklogsAreRoundedTo(minutes: Int) {
        TempoSettings.getInstance().state.roundingMinutes = minutes
    }

    @Given("the Jira issue {string} is {string}")
    fun theJiraIssueIs(key: String, summary: String) = atlassian.addIssue(key, summary)

    @Given("it is {time} on {date}")
    fun itIs(time: LocalTime, date: LocalDate) {
        today = date
        submitter.clock = Clock.fixed(date.atTime(time).atZone(ZONE).toInstant(), ZONE)
    }

    @Given("the worklog description template is {string}")
    fun theWorklogDescriptionTemplateIs(template: String) {
        TempoSettings.getInstance().state.descriptionTemplate = template
    }

    @Given("pauses up to {int} minutes are merged")
    fun pausesUpToAreMerged(minutes: Int) {
        TempoSettings.getInstance().state.mergeGapMinutes = minutes
    }

    @Given("I worked on {string} from {time} to {time}")
    fun iWorkedOn(issueKey: String, from: LocalTime, to: LocalTime) = iWorkedOnDate(issueKey, from, to, today)

    @Given("I worked on {string} from {time} to {time} on {date}")
    fun iWorkedOnDate(issueKey: String, from: LocalTime, to: LocalTime, date: LocalDate) {
        val session = WorkSession(issueKey, millisOf(date, from), millisOf(date, to))
        WorklogLedger.getInstance().record(projectId = null, closed = session, open = null)
    }

    @Given("the {string} worklog is deleted in Tempo")
    fun theWorklogIsDeletedInTempo(issueKey: String) = atlassian.deleteWorklogsOf(issueKey)

    @Given("Tempo does not accept the API token")
    fun tempoDoesNotAcceptTheApiToken() {
        TempoCredentials.tempoApiToken = "revoked-token"
    }

    @Given("no Jira API token is set")
    fun noJiraApiTokenIsSet() {
        TempoCredentials.jiraApiToken = null
    }

    @Given("Tempo already has {string} at {time} for {int} minutes")
    fun tempoAlreadyHas(description: String, start: LocalTime, minutes: Int) {
        atlassian.addWorklog(today, start, minutes * 60L, description)
    }

    @Given("Tempo rejects new worklogs with {string}")
    fun tempoRejectsNewWorklogs(message: String) {
        atlassian.rejectWritesWith = message
    }

    @When("the pending time is submitted")
    fun thePendingTimeIsSubmitted() {
        // submit() turns a missing configuration into a "Configure…" notification; keep its message.
        failures = try {
            submitter.submitPending(EmptyProgressIndicator()).failures
        } catch (e: ConfigurationMissingException) {
            listOf(e.message.orEmpty())
        }
    }

    /** Compares only the columns the table lists; a table with a header only means Tempo has none. */
    @Then("Tempo has these worklogs:")
    fun tempoHasTheseWorklogs(expected: io.cucumber.datatable.DataTable) {
        val columns = expected.row(0)
        val actual = atlassian.worklogs().map { worklog ->
            mapOf(
                "date" to worklog.startDate.toString(),
                "issue" to (atlassian.issueKeyOf(worklog.issueId) ?: "-"),
                "start" to worklog.startTime.toString(),
                "minutes" to (worklog.timeSpentSeconds / 60).toString(),
                "description" to worklog.description,
            ).filterKeys { it in columns }
        }
        assertEquals(expected.asMaps(), actual)
    }

    @Then("the submission reports {string}")
    fun theSubmissionReports(message: String) {
        assertTrue("Expected a failure containing \"$message\", got $failures", failures.any { message in it })
    }

    @Then("the submission reports no failure")
    fun theSubmissionReportsNoFailure() = assertEquals(emptyList<String>(), failures)

    @Then("{int} minutes of tracked time are still pending")
    fun minutesAreStillPending(minutes: Int) {
        val pendingMillis = WorklogLedger.getInstance().pending().sumOf { it.durationMillis }
        assertEquals(minutes.toLong(), pendingMillis / 60_000)
    }

    private fun millisOf(date: LocalDate, time: LocalTime): Long = date.atTime(time).atZone(ZONE).toInstant().toEpochMilli()

    private companion object {
        val ZONE: ZoneId = ZoneOffset.UTC
    }
}
