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

import biz.ganttproject.customproperty.CustomPropertyManager
import biz.ganttproject.storage.db.Tables
import net.sourceforge.ganttproject.storage.asSqlType
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Describes a column of the Task table for the generation service.
 */
data class FilterColumn(val name: String, val type: String, val title: String? = null)

/**
 * Failure kinds. The code is the error code of the service where there is one.
 */
enum class FilterGenerationError(val code: String) {
  BAD_REQUEST("bad_request"),
  UNAUTHORIZED("unauthorized"),
  GENERATION_FAILED("generation_failed"),
  PROVIDER_ERROR("provider_error"),
  PROVIDER_TIMEOUT("provider_timeout"),
  RATE_LIMITED("rate_limited"),
  NETWORK("network"),
  BAD_RESPONSE("bad_response"),
  UNSAFE("unsafe"),
  INVALID_URL("invalid_url"),
  UNKNOWN("unknown")
}

class FilterGenerationException(
  val error: FilterGenerationError,
  /** Message sent by the service or the technical details. May be empty. */
  val details: String = "",
  val httpStatus: Int? = null,
  cause: Throwable? = null
) : Exception("${error.code}: $details", cause)

/**
 * Calls the remote service which converts a natural language description of a filter into an SQL condition.
 * The call is blocking and must not be made in the UI thread.
 *
 * @param httpClient is injectable, so that tests can plug in a client with a fake network interceptor.
 */
class FilterGenerationClient(private val httpClient: OkHttpClient = createDefaultHttpClient()) {

  fun generate(
    serverUrl: String, apiKey: String, query: String, columns: List<FilterColumn>, locale: String
  ): String {
    val url = buildEndpointUrl(serverUrl)
    val request = Request.Builder()
      .url(url)
      .header("Authorization", "Bearer $apiKey")
      .post(RequestBody.create(JSON_MEDIA_TYPE, buildRequestJson(query, columns, locale)))
      .build()
    val where = try {
      httpClient.newCall(request).execute().use { response ->
        parseResponse(response.code(), response.body()?.string())
      }
    } catch (ex: IOException) {
      throw FilterGenerationException(FilterGenerationError.NETWORK, ex.message ?: ex.javaClass.simpleName, cause = ex)
    }
    FilterSqlSafety.findProblem(where)?.let {
      throw FilterGenerationException(FilterGenerationError.UNSAFE, it)
    }
    return where
  }

  companion object {
    private val JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8")
    const val ENDPOINT_PATH = "/v1/filter/generate"

    fun createDefaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(40, TimeUnit.SECONDS)
      .writeTimeout(40, TimeUnit.SECONDS)
      .callTimeout(40, TimeUnit.SECONDS)
      .build()

    fun buildEndpointUrl(serverUrl: String): HttpUrl {
      val trimmed = serverUrl.trim().trimEnd('/')
      val url = HttpUrl.parse(trimmed + ENDPOINT_PATH)
      if (url == null || trimmed.isEmpty()) {
        throw FilterGenerationException(FilterGenerationError.INVALID_URL, serverUrl)
      }
      return url
    }

    fun buildRequestJson(query: String, columns: List<FilterColumn>, locale: String): String =
      buildJsonObject {
        put("query", query)
        put("dialect", "h2")
        put("table", "Task")
        putJsonArray("columns") {
          columns.forEach { col ->
            addJsonObject {
              put("name", col.name)
              put("type", col.type)
              put("title", col.title)
            }
          }
        }
        put("locale", locale)
      }.toString()

    /**
     * Converts the HTTP status and body into the SQL condition or throws FilterGenerationException.
     */
    fun parseResponse(status: Int, body: String?): String {
      val json = try {
        body?.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) as? JsonObject }
      } catch (ex: Exception) {
        null
      }
      if (status == 200) {
        val where = json?.get("where")?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.content
        if (where.isNullOrBlank()) {
          throw FilterGenerationException(FilterGenerationError.BAD_RESPONSE, "no condition in the response", status)
        }
        return where.trim()
      }
      val serverMessage = json?.get("message")?.let { it as? JsonPrimitive }?.contentOrNull ?: ""
      val serverCode = json?.get("error")?.let { it as? JsonPrimitive }?.contentOrNull
      val error = when (status) {
        400 -> FilterGenerationError.BAD_REQUEST
        401 -> FilterGenerationError.UNAUTHORIZED
        422 -> FilterGenerationError.GENERATION_FAILED
        429 -> FilterGenerationError.RATE_LIMITED
        502 -> FilterGenerationError.PROVIDER_ERROR
        504 -> FilterGenerationError.PROVIDER_TIMEOUT
        else -> FilterGenerationError.UNKNOWN
      }
      val details = serverMessage.ifBlank { if (error == FilterGenerationError.UNKNOWN) serverCode ?: "" else "" }
      throw FilterGenerationException(error, details, status)
    }
  }
}

/**
 * Builds the list of the Task table columns for the generation service.
 * The built-in columns come from the jOOQ model of the table, which is generated from the same SQL script that creates
 * the table, so the list can't go out of sync with the schema. The custom columns are added to the table at run time and
 * are not in the model, so they are taken from the custom property definitions.
 */
object FilterColumns {
  fun build(customPropertyManager: CustomPropertyManager): List<FilterColumn> {
    val builtIn = Tables.TASK.fields().filter { it.name != "uid" }.map {
      FilterColumn(it.name, normalizeSqlType(it.dataType.typeName))
    }
    val custom = customPropertyManager.definitions.map {
      FilterColumn(it.id, it.propertyClass.asSqlType(), it.name)
    }
    return builtIn + custom
  }

  internal fun normalizeSqlType(typeName: String): String = when (val t = typeName.lowercase()) {
    "decimal" -> "numeric"
    else -> t
  }
}
