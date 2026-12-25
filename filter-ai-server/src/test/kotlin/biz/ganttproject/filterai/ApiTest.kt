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
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val URL = "/v1/filter/generate"
private const val GOOD_KEY = "test-key-123"
private const val PROVIDER_KEY = "or-secret"

private typealias Handler = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

/** One test environment: a key file, a mocked OpenRouter and captured log lines. */
private class Fixture {
  val keysFile: Path = createTempDirectory("filter-ai").resolve("keys.json").also {
    it.writeText("""{"desktop": "$GOOD_KEY"}""")
  }
  val requests = mutableListOf<HttpRequestData>()
  val logLines = mutableListOf<String>()
  var handler: Handler = { error("no provider handler") }
  var timeoutMillis = 30_000L
  var ratePerMinute = 100
  var ratePerDay = 1000
  var now = 1_000_000_000L

  val config = FilterAiConfig(
    settings = {
      Settings(
        PROVIDER_KEY, "test/model", "http://openrouter.test/api/v1", timeoutMillis, keysFile.toString(),
        ratePerMinute, ratePerDay,
      )
    },
    providerEngine = MockEngine { request ->
      requests.add(request)
      handler(request)
    },
    log = { logLines.add(it) },
    clock = { now },
  )

  fun reply(content: String, usage: JsonObject? = null) {
    val body = buildJsonObject {
      put("choices", buildJsonArray {
        add(buildJsonObject { put("message", buildJsonObject { put("content", content) }) })
      })
      if (usage != null) put("usage", usage)
    }
    handler = { respondJson(body.toString()) }
  }

  fun whereReply(where: String) = reply(buildJsonObject { put("where", where) }.toString())
}

private fun MockRequestHandleScope.respondJson(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
  respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

private fun validBody(): JsonObject = buildJsonObject {
  put("query", "overdue tasks")
  put("dialect", "h2")
  put("table", "Task")
  put("columns", buildJsonArray {
    add(buildJsonObject { put("name", "completion"); put("type", "integer"); put("title", JsonNull) })
    add(buildJsonObject { put("name", "tpc0"); put("type", "varchar"); put("title", "Department") })
  })
  put("locale", "en")
}

private suspend fun HttpClient.generate(body: String, key: String? = GOOD_KEY): HttpResponse = post(URL) {
  if (key != null) header(HttpHeaders.Authorization, "Bearer $key")
  setBody(TextContent(body, ContentType.Application.Json))
}

private fun HttpResponse.json(body: String): JsonObject = Json.parseToJsonElement(body).jsonObject

private fun withService(block: suspend HttpClient.(Fixture) -> Unit) {
  val fixture = Fixture()
  testApplication {
    application { filterAiModule(fixture.config) }
    client.block(fixture)
  }
}

private fun JsonObject.with(transform: MutableMap<String, JsonElement>.() -> Unit): JsonObject =
  JsonObject(toMutableMap().apply(transform))

class ApiTest {
  @Test
  fun healthz() = withService {
    val r = get("/healthz")
    assertEquals(HttpStatusCode.OK, r.status)
    assertEquals("""{"status":"ok"}""", r.bodyAsText())
  }

  @Test
  fun authMissing() = withService {
    val r = generate(validBody().toString(), key = null)
    assertEquals(HttpStatusCode.Unauthorized, r.status)
    assertEquals("unauthorized", r.json(r.bodyAsText())["error"]!!.jsonPrimitive.content)
  }

  @Test
  fun authWrong() = withService {
    val r = generate(validBody().toString(), key = "nope")
    assertEquals(HttpStatusCode.Unauthorized, r.status)
    assertEquals(setOf("error", "message"), r.json(r.bodyAsText()).keys)
  }

  @Test
  fun authRightAndHappyPath() = withService { f ->
    f.whereReply("completion < 100 AND end_date < CURRENT_DATE")
    val r = generate(validBody().toString())
    assertEquals(HttpStatusCode.OK, r.status)
    assertEquals("""{"where":"completion < 100 AND end_date < CURRENT_DATE"}""", r.bodyAsText())

    val sentRequest = f.requests.single()
    assertEquals("http://openrouter.test/api/v1/chat/completions", sentRequest.url.toString())
    assertEquals("Bearer $PROVIDER_KEY", sentRequest.headers[HttpHeaders.Authorization])
    val sent = Json.parseToJsonElement((sentRequest.body as TextContent).text).jsonObject
    assertEquals(0, sent["temperature"]!!.jsonPrimitive.content.toInt())
    val messages = sent["messages"]!!.jsonArray
    val system = messages[0].jsonObject["content"]!!.jsonPrimitive.content
    assertTrue("tpc0" in system && "Department" in system)
    assertEquals("overdue tasks", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
  }

  @Test
  fun keyFileReload() = withService { f ->
    f.whereReply("completion = 0")
    assertEquals(HttpStatusCode.Unauthorized, generate(validBody().toString(), key = "second-key").status)
    f.keysFile.writeText("""{"desktop": "$GOOD_KEY", "other": "second-key"}""")
    val mtime = Files.getLastModifiedTime(f.keysFile).toMillis()
    Files.setLastModifiedTime(f.keysFile, FileTime.fromMillis(mtime + 5_000))
    assertEquals(HttpStatusCode.OK, generate(validBody().toString(), key = "second-key").status)
  }

  @Test
  fun validationShape() = withService {
    val firstColumnWithoutType = buildJsonArray {
      add(buildJsonObject { put("name", "completion") })
    }
    val invalidBodies = listOf(
      validBody().with { put("query", JsonPrimitive("   ")) },
      validBody().with { put("dialect", JsonPrimitive("postgres")) },
      validBody().with { put("columns", JsonArray(emptyList())) },
      validBody().with { put("query", JsonPrimitive("x".repeat(2001))) },
      validBody().with { put("columns", firstColumnWithoutType) },
      validBody().with { remove("table") },
    ).map { it.toString() } + "not json"
    for (body in invalidBodies) {
      val r = generate(body)
      assertEquals(HttpStatusCode.BadRequest, r.status, body)
      val json = r.json(r.bodyAsText())
      assertEquals("bad_request", json["error"]!!.jsonPrimitive.content)
      assertTrue("message" in json)
    }
  }

  @Test
  fun outputCleaning() = withService { f ->
    for ((raw, expected) in listOf(
      "```json\n{\"where\": \"completion = 100\"}\n```" to "completion = 100",
      "{\"where\": \"WHERE completion = 100;  \"}" to "completion = 100",
      "```sql\nWHERE completion = 100;\n```" to "completion = 100",
      "where completion = 100" to "completion = 100",
    )) {
      f.reply(raw)
      val r = generate(validBody().toString())
      assertEquals(HttpStatusCode.OK, r.status, raw)
      assertEquals(expected, r.json(r.bodyAsText())["where"]!!.jsonPrimitive.content)
    }
  }

  @Test
  fun safetyRejections() = withService { f ->
    for (bad in listOf(
      "completion = 1; DROP TABLE Task",
      "completion = 1 -- x",
      "completion = 1 /* x */",
      "id IN (SELECT id FROM Task)",
      "name = CSVREAD('x')",
      "x".repeat(4001),
      "",
      "   ",
    )) {
      f.whereReply(bad)
      val r = generate(validBody().toString())
      assertEquals(HttpStatusCode.UnprocessableEntity, r.status, bad)
      assertEquals("generation_failed", r.json(r.bodyAsText())["error"]!!.jsonPrimitive.content)
    }
  }

  @Test
  fun safetyWholeWordOnly() = withService { f ->
    f.whereReply("name LIKE '%offset%' AND completion = 1")
    assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status)
  }

  @Test
  fun providerHttpError() = withService { f ->
    f.handler = { respondJson("""{"error": "boom"}""", HttpStatusCode.InternalServerError) }
    val r = generate(validBody().toString())
    assertEquals(HttpStatusCode.BadGateway, r.status)
    assertEquals("provider_error", r.json(r.bodyAsText())["error"]!!.jsonPrimitive.content)
  }

  @Test
  fun providerBadPayload() = withService { f ->
    f.handler = { respondJson("""{"nothing": 1}""") }
    assertEquals(HttpStatusCode.BadGateway, generate(validBody().toString()).status)
  }

  @Test
  fun providerTimeout() = withService { f ->
    f.timeoutMillis = 200
    f.handler = { delay(5_000); respondJson("{}") }
    val r = generate(validBody().toString())
    assertEquals(HttpStatusCode.GatewayTimeout, r.status)
    assertEquals("provider_timeout", r.json(r.bodyAsText())["error"]!!.jsonPrimitive.content)
  }

  @Test
  fun logHasNoSecrets() = withService { f ->
    f.reply("""{"where": "completion = 1"}""", usage = buildJsonObject { put("total_tokens", 5) })
    generate(validBody().toString())
    val line = Json.parseToJsonElement(f.logLines.last()).jsonObject
    assertEquals("desktop", line["client"]!!.jsonPrimitive.content)
    assertEquals(200, line["status"]!!.jsonPrimitive.content.toInt())
    assertEquals(2, line["columns"]!!.jsonPrimitive.content.toInt())
    assertEquals("""{"total_tokens":5}""", line["usage"].toString())
    val all = f.logLines.joinToString("\n")
    assertFalse(GOOD_KEY in all || PROVIDER_KEY in all)
  }

  @Test
  fun promptDescribesBuiltinColumnsAndPrefersThem() {
    val prompt = buildSystemPrompt(
      GenerateRequest(
        query = "tasks with progress over 60 percent",
        dialect = "h2",
        table = "Task",
        columns = listOf(Column("completion", "integer", null), Column("tpc1", "varchar", "Progress")),
        locale = null,
      )
    )
    assertTrue("completion (integer) -- built-in: task progress" in prompt)
    assertTrue("tpc1 (varchar) -- custom column, user-defined title \"Progress\"" in prompt)
    assertTrue("always come from the built-in columns" in prompt)
  }

  @Test
  fun rateLimitPerMinute() = withService { f ->
    f.ratePerMinute = 2
    f.whereReply("completion = 1")
    repeat(2) { assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status) }

    f.now += 20_000
    val refused = generate(validBody().toString())
    assertEquals(HttpStatusCode.TooManyRequests, refused.status)
    assertEquals("40", refused.headers[HttpHeaders.RetryAfter])
    val json = refused.json(refused.bodyAsText())
    assertEquals("rate_limited", json["error"]!!.jsonPrimitive.content)
    assertEquals("limit of 2 requests per minute reached, retry in 40 s", json["message"]!!.jsonPrimitive.content)
    assertEquals(2, f.requests.size, "a refused request must not reach the provider")
    val line = Json.parseToJsonElement(f.logLines.last()).jsonObject
    assertEquals(429, line["status"]!!.jsonPrimitive.content.toInt())
    assertEquals("minute", line["rate_limit"]!!.jsonPrimitive.content)

    f.now += 40_000
    assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status)
  }

  @Test
  fun rateLimitPerDay() = withService { f ->
    f.ratePerDay = 3
    f.whereReply("completion = 1")
    repeat(3) {
      assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status)
      f.now += 2 * 60_000
    }
    val refused = generate(validBody().toString())
    assertEquals(HttpStatusCode.TooManyRequests, refused.status)
    assertTrue("per day" in refused.json(refused.bodyAsText())["message"]!!.jsonPrimitive.content)

    f.now += DAY_MILLIS - 6 * 60_000 + 1
    assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status)
  }

  @Test
  fun rateLimitIsPerClientAndIgnoresInvalidRequests() = withService { f ->
    f.ratePerMinute = 1
    f.keysFile.writeText("""{"desktop": "$GOOD_KEY", "other": "second-key"}""")
    f.whereReply("completion = 1")
    assertEquals(HttpStatusCode.BadRequest, generate("not json").status)
    assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status)
    assertEquals(HttpStatusCode.TooManyRequests, generate(validBody().toString()).status)
    assertEquals(HttpStatusCode.OK, generate(validBody().toString(), key = "second-key").status)
  }

  @Test
  fun zeroSwitchesLimitsOff() = withService { f ->
    f.ratePerMinute = 0
    f.ratePerDay = 0
    f.whereReply("completion = 1")
    repeat(20) { assertEquals(HttpStatusCode.OK, generate(validBody().toString()).status) }
  }
}
