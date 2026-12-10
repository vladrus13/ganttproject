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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val MAX_QUERY_LENGTH = 2000
const val MAX_COLUMNS = 500

data class Column(val name: String, val type: String, val title: String?)

data class GenerateRequest(
  val query: String,
  val dialect: String,
  val table: String,
  val columns: List<Column>,
  val locale: String?,
)

/** The request body does not match the API; [message] names the field and the problem. */
class BadRequest(message: String) : Exception(message)

/** Parses and validates a request body. The query is trimmed; other strings are kept as sent. */
fun parseGenerateRequest(body: String): GenerateRequest {
  val root = try {
    Json.parseToJsonElement(body)
  } catch (e: Exception) {
    throw BadRequest("invalid JSON")
  }
  if (root !is JsonObject) throw BadRequest("request body must be a JSON object")

  val query = root.requiredString("query").trim()
  if (query.isEmpty()) throw BadRequest("query: must not be empty")
  if (query.length > MAX_QUERY_LENGTH) throw BadRequest("query: must be at most $MAX_QUERY_LENGTH characters")

  val dialect = root.requiredString("dialect")
  if (dialect != "h2") throw BadRequest("dialect: only 'h2' is supported")

  val table = root.requiredString("table")
  if (table.isEmpty()) throw BadRequest("table: must not be empty")

  val columnsElement = root["columns"] ?: throw BadRequest("columns: field required")
  if (columnsElement !is JsonArray) throw BadRequest("columns: must be a list")
  if (columnsElement.isEmpty()) throw BadRequest("columns: must contain at least 1 item")
  if (columnsElement.size > MAX_COLUMNS) throw BadRequest("columns: must contain at most $MAX_COLUMNS items")
  val columns = columnsElement.mapIndexed { i, element ->
    if (element !is JsonObject) throw BadRequest("columns.$i: must be an object")
    val name = element.requiredString("name", "columns.$i.")
    val type = element.requiredString("type", "columns.$i.")
    if (name.isEmpty()) throw BadRequest("columns.$i.name: must not be empty")
    if (type.isEmpty()) throw BadRequest("columns.$i.type: must not be empty")
    Column(name, type, element.optionalString("title", "columns.$i."))
  }

  return GenerateRequest(query, dialect, table, columns, root.optionalString("locale"))
}

private fun JsonObject.requiredString(field: String, prefix: String = ""): String =
  when (val value = this[field]) {
    null, JsonNull -> throw BadRequest("$prefix$field: field required")
    else -> value.stringOrNull() ?: throw BadRequest("$prefix$field: must be a string")
  }

private fun JsonObject.optionalString(field: String, prefix: String = ""): String? =
  when (val value = this[field]) {
    null, JsonNull -> null
    else -> value.stringOrNull() ?: throw BadRequest("$prefix$field: must be a string")
  }

internal fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
