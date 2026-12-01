package com.octelys.plugins.tempo.scenarios

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalTime

/**
 * Jira Cloud and Tempo on one local port, holding just enough state for scenarios: Jira issues and
 * the worklogs in Tempo. Jira answers under `/rest/api/3`, Tempo under [tempoApiUrl].
 */
class FakeAtlassian : AutoCloseable {

    data class Worklog(
        val id: Long,
        val issueId: Long,
        val startDate: LocalDate,
        val startTime: LocalTime,
        val timeSpentSeconds: Long,
        val description: String,
    )

    private data class Issue(val id: Long, val key: String, val summary: String)

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val issues = mutableMapOf<String, Issue>()
    private val worklogs = linkedMapOf<Long, Worklog>()
    private var nextWorklogId = 1000L

    /** When set, Tempo answers every worklog write with HTTP 400 and this message. */
    @Volatile
    var rejectWritesWith: String? = null

    val siteUrl: String get() = "http://127.0.0.1:${server.address.port}"
    val tempoApiUrl: String get() = "$siteUrl/tempo"

    init {
        server.createContext("/") { exchange ->
            try {
                route(exchange)
            } catch (e: Exception) {
                respond(exchange, 500, JsonObject().apply { addProperty("message", e.toString()) })
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    @Synchronized
    fun addIssue(key: String, summary: String) {
        issues[key] = Issue(id = 10_000L + issues.size, key = key, summary = summary)
    }

    @Synchronized
    fun issueKeyOf(issueId: Long): String? = issues.values.firstOrNull { it.id == issueId }?.key

    /** Adds a worklog made outside the plugin, such as a meeting logged by hand. */
    @Synchronized
    fun addWorklog(startDate: LocalDate, startTime: LocalTime, timeSpentSeconds: Long, description: String): Worklog {
        val worklog = Worklog(nextWorklogId++, issueId = 1, startDate, startTime, timeSpentSeconds, description)
        worklogs[worklog.id] = worklog
        return worklog
    }

    /** Deletes the worklogs on [issueKey], as someone would in Tempo. */
    @Synchronized
    fun deleteWorklogsOf(issueKey: String) {
        val issueId = issues.getValue(issueKey).id
        worklogs.values.removeAll { it.issueId == issueId }
    }

    @Synchronized
    fun worklogs(): List<Worklog> = worklogs.values.sortedWith(compareBy({ it.startDate }, { it.startTime }))

    override fun close() = server.stop(0)

    @Synchronized
    private fun route(exchange: HttpExchange) {
        val path = exchange.requestURI.rawPath
        val method = exchange.requestMethod
        when {
            path == "/rest/api/3/myself" && method == "GET" ->
                respond(exchange, 200, JsonObject().apply {
                    addProperty("accountId", ACCOUNT_ID)
                    addProperty("displayName", "Scenario User")
                })

            path.startsWith("/rest/api/3/issue/") && method == "GET" -> {
                val keyOrId = URLDecoder.decode(path.removePrefix("/rest/api/3/issue/"), StandardCharsets.UTF_8)
                val issue = issues[keyOrId] ?: issues.values.firstOrNull { it.id.toString() == keyOrId }
                if (issue == null) {
                    respond(exchange, 404, JsonObject().apply { add("errorMessages", JsonArray().apply { add("Issue does not exist") }) })
                } else {
                    respond(exchange, 200, JsonObject().apply {
                        addProperty("id", issue.id.toString())
                        addProperty("key", issue.key)
                        add("fields", JsonObject().apply { addProperty("summary", issue.summary) })
                    })
                }
            }

            path.startsWith("/tempo/") && exchange.requestHeaders.getFirst("Authorization") != "Bearer $TEMPO_TOKEN" ->
                respond(exchange, 401, JsonObject().apply { addProperty("message", "Unauthorized") })

            path == "/tempo/worklogs/user/$ACCOUNT_ID" && method == "GET" -> {
                val query = queryOf(exchange)
                val from = LocalDate.parse(query.getValue("from"))
                val to = LocalDate.parse(query.getValue("to"))
                val results = JsonArray()
                worklogs.values.filter { it.startDate in from..to }.forEach { results.add(toJson(it)) }
                respond(exchange, 200, JsonObject().apply {
                    add("results", results)
                    add("metadata", JsonObject().apply { addProperty("count", results.size()) })
                })
            }

            path == "/tempo/worklogs" && method == "POST" -> write(exchange, id = null)

            path.startsWith("/tempo/worklogs/") && method == "PUT" -> {
                val id = path.removePrefix("/tempo/worklogs/").toLong()
                if (id !in worklogs) {
                    respond(exchange, 404, JsonObject().apply { addProperty("message", "Worklog not found") })
                } else {
                    write(exchange, id)
                }
            }

            else -> respond(exchange, 404, JsonObject().apply { addProperty("message", "No route for $method $path") })
        }
    }

    private fun write(exchange: HttpExchange, id: Long?) {
        rejectWritesWith?.let { message ->
            respond(exchange, 400, JsonObject().apply { add("errors", JsonArray().apply { add(JsonObject().apply { addProperty("message", message) }) }) })
            return
        }
        val body = JsonParser.parseString(exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8)).asJsonObject
        val worklog = Worklog(
            id = id ?: nextWorklogId++,
            issueId = body.get("issueId").asLong,
            startDate = LocalDate.parse(body.get("startDate").asString),
            startTime = LocalTime.parse(body.get("startTime").asString),
            timeSpentSeconds = body.get("timeSpentSeconds").asLong,
            description = body.get("description").asString,
        )
        worklogs[worklog.id] = worklog
        respond(exchange, 200, toJson(worklog))
    }

    private fun toJson(worklog: Worklog) = JsonObject().apply {
        addProperty("tempoWorklogId", worklog.id)
        addProperty("startDate", worklog.startDate.toString())
        addProperty("startTime", worklog.startTime.toString())
        addProperty("timeSpentSeconds", worklog.timeSpentSeconds)
        addProperty("description", worklog.description)
        add("issue", JsonObject().apply { addProperty("id", worklog.issueId) })
    }

    private fun queryOf(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { pair ->
            val (name, value) = pair.split('=', limit = 2)
            name to URLDecoder.decode(value, StandardCharsets.UTF_8)
        }

    private fun respond(exchange: HttpExchange, status: Int, body: JsonObject) {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    companion object {
        const val ACCOUNT_ID = "scenario-account"
        const val TEMPO_TOKEN = "scenario-tempo-token"
        const val JIRA_TOKEN = "scenario-jira-token"
    }
}
