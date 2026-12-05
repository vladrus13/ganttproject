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

/**
 * Checks the SQL condition returned by the generation service before it gets into the filter expression field.
 * The condition is executed against the local project database, so we don't trust the service blindly.
 */
object FilterSqlSafety {
  private val FORBIDDEN_FRAGMENTS = listOf(";", "--", "/*")
  private val FORBIDDEN_WORDS = listOf(
    "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "DROP", "ALTER", "CREATE", "TRUNCATE", "GRANT", "REVOKE",
    "CALL", "EXECUTE", "RUNSCRIPT", "SCRIPT", "SHUTDOWN", "BACKUP", "SET", "FILE_READ", "FILE_WRITE", "CSVREAD",
    "CSVWRITE", "LINK_SCHEMA", "LOAD_EXTENSION"
  )
  private val FORBIDDEN_WORDS_REGEX = Regex("\\b(${FORBIDDEN_WORDS.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

  /**
   * Returns null if the condition looks safe, otherwise the description of the first problem found.
   */
  fun findProblem(condition: String): String? {
    if (condition.isBlank()) return "empty condition"
    FORBIDDEN_FRAGMENTS.firstOrNull { condition.contains(it) }?.let { return "contains '$it'" }
    FORBIDDEN_WORDS_REGEX.find(condition)?.let { return "contains the word ${it.value.uppercase()}" }
    return null
  }
}
