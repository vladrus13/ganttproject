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

/** Service configuration taken from environment variables. */
data class Settings(
  val openRouterApiKey: String,
  val model: String,
  val baseUrl: String,
  val timeoutMillis: Long,
  val apiKeysFile: String,
  /** Requests per client in any 60 seconds; 0 switches the limit off. */
  val ratePerMinute: Int = 10,
  /** Requests per client in any 24 hours; 0 switches the limit off. */
  val ratePerDay: Int = 300,
) {
  companion object {
    fun fromEnv(env: Map<String, String> = System.getenv()): Settings = Settings(
      openRouterApiKey = env["OPENROUTER_API_KEY"].orEmpty(),
      model = env["OPENROUTER_MODEL"] ?: "deepseek/deepseek-v4.1-flash",
      baseUrl = (env["OPENROUTER_BASE_URL"] ?: "https://openrouter.ai/api/v1").trimEnd('/'),
      timeoutMillis = ((env["OPENROUTER_TIMEOUT_SECONDS"]?.toDoubleOrNull() ?: 30.0) * 1000).toLong(),
      apiKeysFile = env["API_KEYS_FILE"] ?: "/etc/filter-ai/keys/keys.json",
      ratePerMinute = env["RATE_LIMIT_PER_MINUTE"]?.toIntOrNull() ?: 10,
      ratePerDay = env["RATE_LIMIT_PER_DAY"]?.toIntOrNull() ?: 300,
    )
  }
}
