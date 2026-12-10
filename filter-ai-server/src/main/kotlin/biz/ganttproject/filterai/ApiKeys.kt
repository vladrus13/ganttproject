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
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Client API keys read from a JSON object file `{"client name": "key", ...}`.
 *
 * The file is stat-ed on every lookup and re-read when its modification time changes, so keys mounted from a
 * Kubernetes Secret can be rotated without a restart. The stat follows symlinks, which is how Secret updates
 * are swapped in.
 */
class ApiKeys {
  private data class Cached(val path: String, val mtime: Long, val keys: Map<String, String>)

  @Volatile
  private var cached: Cached? = null

  fun keys(path: String): Map<String, String> {
    val mtime = try {
      Files.getLastModifiedTime(Path.of(path)).to(TimeUnit.NANOSECONDS)
    } catch (e: Exception) {
      return emptyMap()
    }
    synchronized(this) {
      val current = cached
      if (current != null && current.path == path && current.mtime == mtime) return current.keys
      val keys = try {
        load(path)
      } catch (e: Exception) {
        LOG.error("failed to read API keys file")
        return if (current?.path == path) current.keys else emptyMap()
      }
      cached = Cached(path, mtime, keys)
      return keys
    }
  }

  /** Returns the client name for a valid key, else null. Every key is compared in constant time. */
  fun authenticate(path: String, presented: String): String? {
    val presentedBytes = presented.toByteArray()
    var found: String? = null
    for ((name, key) in keys(path)) {
      if (MessageDigest.isEqual(key.toByteArray(), presentedBytes)) found = name
    }
    return found
  }

  private fun load(path: String): Map<String, String> {
    val data = Json.parseToJsonElement(Files.readString(Path.of(path)))
    require(data is JsonObject) { "keys file must be a JSON object" }
    return data.mapNotNull { (name, value) ->
      val key = value.stringOrNull()
      if (key.isNullOrEmpty()) null else name to key
    }.toMap()
  }

  companion object {
    private val LOG = LoggerFactory.getLogger(ApiKeys::class.java)
  }
}
