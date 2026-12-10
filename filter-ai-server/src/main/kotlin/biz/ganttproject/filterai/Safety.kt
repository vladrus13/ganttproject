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

const val MAX_CONDITION_LENGTH = 4000

val FORBIDDEN_WORDS = listOf(
  "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "DROP", "ALTER", "CREATE",
  "TRUNCATE", "GRANT", "REVOKE", "CALL", "EXECUTE", "RUNSCRIPT", "SCRIPT",
  "SHUTDOWN", "BACKUP", "SET", "FILE_READ", "FILE_WRITE", "CSVREAD",
  "CSVWRITE", "LINK_SCHEMA", "LOAD_EXTENSION",
)

private val FORBIDDEN_RE = Regex(
  "(?<![A-Za-z0-9_])(?:" + FORBIDDEN_WORDS.joinToString("|") + ")(?![A-Za-z0-9_])",
  RegexOption.IGNORE_CASE,
)

/**
 * Returns the reason why a generated condition is rejected, or null if it is acceptable.
 *
 * Words inside string literals still count (e.g. `name LIKE '%select%'` is rejected). This is acceptable for v1.
 */
fun checkCondition(where: String): String? = when {
  where.isBlank() -> "empty condition"
  where.length > MAX_CONDITION_LENGTH -> "condition too long"
  ';' in where -> "semicolon not allowed"
  "--" in where || "/*" in where || "*/" in where -> "comments not allowed"
  else -> FORBIDDEN_RE.find(where)?.let { "forbidden keyword: ${it.value.uppercase()}" }
}
