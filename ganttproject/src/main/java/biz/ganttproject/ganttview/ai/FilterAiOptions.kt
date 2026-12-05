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

import biz.ganttproject.core.option.DefaultBooleanOption
import biz.ganttproject.core.option.DefaultStringOption
import biz.ganttproject.core.option.GPOptionGroup

/**
 * Persistent application options of the natural-language filter generation feature.
 * The option group is shown on the "Application UI" settings page and is saved together with the other
 * application options.
 */
object FilterAiOptions {
  val enabled = DefaultBooleanOption("enabled", false)
  val serverUrl = DefaultStringOption("serverUrl", "")
  val apiKey = DefaultStringOption("apiKey", "").also { it.isScreened = true }

  val optionGroup: GPOptionGroup = GPOptionGroup("filterAi", enabled, serverUrl, apiKey)

  val isEnabled: Boolean get() = enabled.isChecked
  /** True when both the service URL and the API key are set. */
  val isConfigured: Boolean get() = !serverUrl.value.isNullOrBlank() && !apiKey.value.isNullOrBlank()
}
