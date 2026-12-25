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
package biz.ganttproject.ganttview.ai

import biz.ganttproject.customproperty.CustomPropertyClass
import kotlinx.serialization.json.*
import net.sourceforge.ganttproject.TestSetupHelper
import okhttp3.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

class FilterGenerationClientTest {
  private class Fake(val status: Int = 200, val body: String = """{"where": "completion < 100"}""", val failure: IOException? = null) {
    var request: Request? = null
    var requestBody: String? = null

    fun client(): FilterGenerationClient = FilterGenerationClient(
      OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        request = req
        requestBody = okio.Buffer().also { req.body()!!.writeTo(it) }.readUtf8()
        failure?.let { throw it }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("msg")
          .body(ResponseBody.create(MediaType.parse("application/json"), body)).build()
      }.build()
    )
  }

  private val columns = listOf(
    FilterColumn("completion", "integer"),
    FilterColumn("tpc0", "varchar", "Department")
  )

  @Test
  fun `request has the agreed shape`() {
    val fake = Fake()
    val where = fake.client().generate("https://example.org/", "secret", "not done", columns, "en")
    assertEquals("completion < 100", where)

    val req = fake.request!!
    assertEquals("POST", req.method())
    assertEquals("https://example.org/v1/filter/generate", req.url().toString())
    assertEquals("Bearer secret", req.header("Authorization"))
    assertTrue(req.body()!!.contentType().toString().startsWith("application/json"))

    val json = Json.parseToJsonElement(fake.requestBody!!).jsonObject
    assertEquals("not done", json["query"]!!.jsonPrimitive.content)
    assertEquals("h2", json["dialect"]!!.jsonPrimitive.content)
    assertEquals("Task", json["table"]!!.jsonPrimitive.content)
    assertEquals("en", json["locale"]!!.jsonPrimitive.content)
    val cols = json["columns"]!!.jsonArray.map { it.jsonObject }
    assertEquals(2, cols.size)
    assertEquals("completion", cols[0]["name"]!!.jsonPrimitive.content)
    assertEquals("integer", cols[0]["type"]!!.jsonPrimitive.content)
    assertEquals(JsonNull, cols[0]["title"])
    assertEquals("tpc0", cols[1]["name"]!!.jsonPrimitive.content)
    assertEquals("Department", cols[1]["title"]!!.jsonPrimitive.content)
  }

  @Test
  fun `server url slashes and spaces are tolerated`() {
    assertEquals("https://example.org:8080/v1/filter/generate",
      FilterGenerationClient.buildEndpointUrl("  https://example.org:8080// ").toString())
  }

  @Test
  fun `invalid server url`() {
    listOf("", "   ", "not a url", "ftp://example.org").forEach {
      val ex = assertThrows<FilterGenerationException>(it) { FilterGenerationClient.buildEndpointUrl(it) }
      assertEquals(FilterGenerationError.INVALID_URL, ex.error)
    }
  }

  @Test
  fun `custom column titles come from the custom property definitions`() {
    val manager = TestSetupHelper.newTaskManagerBuilder().build().customPropertyManager
    val def = manager.createDefinition(CustomPropertyClass.TEXT, "Department")
    val cols = FilterColumns.build(manager)
    val custom = cols.single { it.name == def.id }
    assertEquals("Department", custom.title)
    assertEquals("varchar", custom.type)
    // Built-in columns have no title and the technical uid is not exposed.
    assertTrue(cols.none { it.name == "uid" })
    val completion = cols.single { it.name == "completion" }
    assertEquals("integer", completion.type)
    assertNull(completion.title)
    assertEquals("date", cols.single { it.name == "start_date" }.type)
    assertEquals("boolean", cols.single { it.name == "is_milestone" }.type)
    assertEquals("numeric", cols.single { it.name == "cost" }.type)
    assertEquals("varchar", cols.single { it.name == "name" }.type)
  }

  @Test
  fun `successful response`() {
    assertEquals("a = 1", FilterGenerationClient.parseResponse(200, """{"where":" a = 1 "}"""))
  }

  @Test
  fun `malformed successful responses`() {
    listOf(null, "", "not json", "[]", "{}", """{"where": ""}""", """{"where": 5}""", """{"where": null}""").forEach {
      val ex = assertThrows<FilterGenerationException>(it ?: "null") { FilterGenerationClient.parseResponse(200, it) }
      assertEquals(FilterGenerationError.BAD_RESPONSE, ex.error)
    }
  }

  @Test
  fun `error statuses`() {
    val expected = mapOf(
      400 to FilterGenerationError.BAD_REQUEST,
      401 to FilterGenerationError.UNAUTHORIZED,
      422 to FilterGenerationError.GENERATION_FAILED,
      429 to FilterGenerationError.RATE_LIMITED,
      502 to FilterGenerationError.PROVIDER_ERROR,
      504 to FilterGenerationError.PROVIDER_TIMEOUT,
      500 to FilterGenerationError.UNKNOWN,
      404 to FilterGenerationError.UNKNOWN,
    )
    expected.forEach { (status, error) ->
      val ex = assertThrows<FilterGenerationException>("$status") {
        FilterGenerationClient.parseResponse(status, """{"error": "some_code", "message": "Details $status"}""")
      }
      assertEquals(error, ex.error)
      assertEquals(status, ex.httpStatus)
      assertEquals("Details $status", ex.details)
    }
  }

  @Test
  fun `error status with unparsable body`() {
    val ex = assertThrows<FilterGenerationException> { FilterGenerationClient.parseResponse(502, "<html>Bad gateway</html>") }
    assertEquals(FilterGenerationError.PROVIDER_ERROR, ex.error)
    assertEquals("", ex.details)
    val ex2 = assertThrows<FilterGenerationException> { FilterGenerationClient.parseResponse(503, null) }
    assertEquals(FilterGenerationError.UNKNOWN, ex2.error)
  }

  @Test
  fun `error response through the client`() {
    val fake = Fake(status = 401, body = """{"error":"unauthorized","message":"Bad key"}""")
    val ex = assertThrows<FilterGenerationException> { fake.client().generate("https://example.org", "k", "q", columns, "en") }
    assertEquals(FilterGenerationError.UNAUTHORIZED, ex.error)
    assertEquals("Bad key", ex.details)
  }

  @Test
  fun `network failure`() {
    val fake = Fake(failure = IOException("connection refused"))
    val ex = assertThrows<FilterGenerationException> { fake.client().generate("https://example.org", "k", "q", columns, "en") }
    assertEquals(FilterGenerationError.NETWORK, ex.error)
    assertEquals("connection refused", ex.details)
  }

  @Test
  fun `unsafe result is rejected`() {
    val fake = Fake(body = """{"where": "completion < 100; DROP TABLE Task"}""")
    val ex = assertThrows<FilterGenerationException> { fake.client().generate("https://example.org", "k", "q", columns, "en") }
    assertEquals(FilterGenerationError.UNSAFE, ex.error)
  }
}

class FilterSqlSafetyTest {
  @Test
  fun `ordinary conditions pass`() {
    listOf(
      "completion < 100",
      "completion < 100 AND end_date < CURRENT_DATE",
      "name LIKE '%report%' OR priority = '3'",
      "tpc0 IS NOT NULL AND is_milestone = false",
      "settings_flag = 1", // the word SET is only a part of the identifier
      "datediff('DAY', start_date, end_date) > 5",
    ).forEach { assertNull(FilterSqlSafety.findProblem(it), it) }
  }

  @Test
  fun `forbidden fragments`() {
    listOf("a = 1;", "a = 1 -- comment", "a = 1 /* x */").forEach { assertNotNull(FilterSqlSafety.findProblem(it), it) }
  }

  @Test
  fun `forbidden words are matched as whole words in any case`() {
    val words = listOf(
      "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "DROP", "ALTER", "CREATE", "TRUNCATE", "GRANT", "REVOKE",
      "CALL", "EXECUTE", "RUNSCRIPT", "SCRIPT", "SHUTDOWN", "BACKUP", "SET", "FILE_READ", "FILE_WRITE", "CSVREAD",
      "CSVWRITE", "LINK_SCHEMA", "LOAD_EXTENSION"
    )
    words.forEach { word ->
      assertNotNull(FilterSqlSafety.findProblem("a = 1 AND $word(x)"), word)
      assertNotNull(FilterSqlSafety.findProblem("a = 1 and ${word.lowercase()} x"), word)
      assertNotNull(FilterSqlSafety.findProblem("a IN (${word.lowercase().replaceFirstChar { it.uppercase() }} 1)"), word)
      assertNull(FilterSqlSafety.findProblem("a = 1 AND my${word}s > 0"), word)
    }
  }

  @Test
  fun `blank is rejected`() {
    assertNotNull(FilterSqlSafety.findProblem(""))
    assertNotNull(FilterSqlSafety.findProblem("  "))
  }
}
