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

const val MINUTE_MILLIS = 60_000L
const val DAY_MILLIS = 24 * 60 * MINUTE_MILLIS

/** A request was refused: [window] is "minute" or "day", [retryAfterMillis] is when the next one will pass. */
data class RateLimitExceeded(val window: String, val limit: Int, val retryAfterMillis: Long)

/**
 * Per-client sliding-window limits: at most [Settings.ratePerMinute] requests in any 60 seconds and
 * [Settings.ratePerDay] in any 24 hours. A limit of 0 or less switches that window off.
 *
 * Counters live in memory, so they are reset when the process restarts. That is fine for a single replica;
 * several replicas would each count on their own.
 */
class RateLimiter(private val clock: () -> Long = System::currentTimeMillis) {
  // Times of the accepted requests of each client within the last day, oldest first.
  private val history = HashMap<String, ArrayDeque<Long>>()

  /** Records the request and returns null if it is within the limits, otherwise returns why it is refused. */
  @Synchronized
  fun tryAcquire(client: String, perMinute: Int, perDay: Int): RateLimitExceeded? {
    val now = clock()
    val times = history.getOrPut(client) { ArrayDeque() }
    val keep = if (perDay > 0) DAY_MILLIS else MINUTE_MILLIS
    while (times.isNotEmpty() && times.first() <= now - keep) times.removeFirst()

    if (perDay > 0 && times.size >= perDay) {
      return RateLimitExceeded("day", perDay, times[times.size - perDay] + DAY_MILLIS - now)
    }
    if (perMinute > 0) {
      val lastMinute = times.count { it > now - MINUTE_MILLIS }
      if (lastMinute >= perMinute) {
        return RateLimitExceeded("minute", perMinute, times[times.size - perMinute] + MINUTE_MILLIS - now)
      }
    }
    times.addLast(now)
    return null
  }
}
