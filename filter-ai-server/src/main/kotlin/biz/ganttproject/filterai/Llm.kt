/*
 * Copyright 2025 BarD Software s.r.o., Dmitry Barashev.
 *
 * This file is part of GanttProject, an opensource project management tool.
 *
 * GanttProject is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 * GanttProject is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.
 */
package biz.ganttproject.filterai

import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ProviderError(message: String) : Exception(message)
class ProviderTimeout(message: String) : Exception(message)

class LlmResult(val where: String, val usage: JsonObject)

/**
 * Meaning of the standard GanttProject task columns. The client sends only names and types for them, while custom
 * columns come with user-given titles; without these descriptions the model prefers a custom column whose title
 * happens to match the request (e.g. a text column titled "Progress") over the real built-in one.
 */
val BUILTIN_COLUMNS = mapOf(
  "num" to "task ID shown in the table",
  "name" to "task name",
  "color" to "task bar color",
  "shape" to "task bar fill pattern",
  "is_critical" to "task is on the critical path",
  "is_milestone" to "task is a milestone",
  "is_project_task" to "task is a project (summary) task",
  "start_date" to "task start date",
  "end_date" to "task end date",
  "duration" to "task duration in working days",
  "completion" to "task progress (percent complete), 0 to 100",
  "earliest_start_date" to "earliest start date constraint",
  "priority" to "task priority as a string: '3' lowest, '0' low, '1' normal, '2' high, '4' highest",
  "web_link" to "web link attached to the task",
  "cost_manual_value" to "manually entered task cost",
  "is_cost_calculated" to "task cost is calculated from resources",
  "notes" to "task notes",
  "cost" to "task cost",
)

fun buildSystemPrompt(req: GenerateRequest): String {
  val columns = req.columns.joinToString("\n") { c ->
    val builtin = BUILTIN_COLUMNS[c.name.lowercase()]
    val meaning = when {
      !c.title.isNullOrEmpty() -> " -- custom column, user-defined title \"${c.title}\""
      builtin != null -> " -- built-in: $builtin"
      else -> ""
    }
    "- ${c.name} (${c.type})$meaning"
  }
  val locale = if (!req.locale.isNullOrEmpty()) "The user writes in locale '${req.locale}'. " else ""
  return "You translate natural-language task filters into an SQL condition for the " +
    "H2 database (H2 SQL dialect).\n" +
    "The data is a single table named ${req.table}, one row per project task. " +
    "Available columns:\n" +
    "$columns\n\n" +
    "Rules:\n" +
    "- Use only the columns listed above. Reference every column by its name; " +
    "for custom columns a title only explains the meaning, never use it as an identifier.\n" +
    "- Standard task attributes (progress, dates, duration, cost, priority, milestone, " +
    "critical path, name, notes) always come from the built-in columns, even when a custom " +
    "column has a similar title. Use a custom column only when the request clearly refers " +
    "to that column by its title or to data that no built-in column holds.\n" +
    "- Do not CAST a text column to compare it as a number or date unless the request " +
    "explicitly refers to that custom column.\n" +
    "- Dates are SQL DATE; use CURRENT_DATE for today and H2 date functions " +
    "such as DATEADD or DATEDIFF when needed.\n" +
    "- Boolean columns are BOOLEAN (use TRUE/FALSE).\n" +
    "- Use case-insensitive matching (LOWER(col) LIKE ...) for text searches.\n" +
    "- Output ONLY the condition that goes after WHERE: no SELECT, no WHERE keyword, " +
    "no semicolon, no comments, no subqueries, no explanations.\n" +
    locale +
    "Respond with a JSON object of the form {\"where\": \"<condition>\"} and nothing else."
}

private val FENCE_RE = Regex("^```[A-Za-z]*\\s*\\n?(.*?)\\n?```$", RegexOption.DOT_MATCHES_ALL)
private val WHERE_RE = Regex("^\\s*WHERE\\b\\s*", RegexOption.IGNORE_CASE)

private fun unfence(text: String): String = FENCE_RE.matchEntire(text)?.groupValues?.get(1)?.trim() ?: text

fun cleanCondition(text: String): String =
  unfence(text.trim()).replaceFirst(WHERE_RE, "").trimEnd(' ', '\t', '\r', '\n', ';').trim()

/** Pulls the condition out of the model message: a JSON object is expected, raw SQL is tolerated. */
fun extractWhere(content: String): String {
  val text = unfence(content.trim())
  val data = try {
    Json.parseToJsonElement(text)
  } catch (e: Exception) {
    return cleanCondition(text)
  }
  return when (data) {
    is JsonObject -> data["where"]?.stringOrNull()?.let(::cleanCondition) ?: ""
    is JsonPrimitive -> data.stringOrNull()?.let(::cleanCondition) ?: ""
    else -> ""
  }
}

suspend fun generateWhere(client: HttpClient, settings: Settings, req: GenerateRequest): LlmResult {
  val payload = buildJsonObject {
    put("model", settings.model)
    put("temperature", 0)
    put("response_format", buildJsonObject { put("type", "json_object") })
    put("messages", buildJsonArray {
      add(buildJsonObject { put("role", "system"); put("content", buildSystemPrompt(req)) })
      add(buildJsonObject { put("role", "user"); put("content", req.query) })
    })
  }
  val response = try {
    client.post("${settings.baseUrl}/chat/completions") {
      timeout { requestTimeoutMillis = settings.timeoutMillis }
      header(HttpHeaders.Authorization, "Bearer ${settings.openRouterApiKey}")
      setBody(TextContent(payload.toString(), ContentType.Application.Json))
    }
  } catch (e: HttpRequestTimeoutException) {
    throw ProviderTimeout("OpenRouter request timed out")
  } catch (e: ConnectTimeoutException) {
    throw ProviderTimeout("OpenRouter request timed out")
  } catch (e: SocketTimeoutException) {
    throw ProviderTimeout("OpenRouter request timed out")
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    throw ProviderError("OpenRouter request failed: ${e::class.simpleName}")
  }
  if (response.status != HttpStatusCode.OK) {
    throw ProviderError("OpenRouter returned HTTP ${response.status.value}")
  }
  val data = try {
    Json.parseToJsonElement(response.bodyAsText()) as? JsonObject
  } catch (e: Exception) {
    null
  }
  val choices = data?.get("choices") as? JsonArray
  val message = (choices?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
  val content = message?.get("content")?.stringOrNull() ?: throw ProviderError("unexpected OpenRouter payload")
  return LlmResult(extractWhere(content), data["usage"] as? JsonObject ?: JsonObject(emptyMap()))
}
