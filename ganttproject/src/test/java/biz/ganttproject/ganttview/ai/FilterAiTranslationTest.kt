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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.text.MessageFormat
import java.util.Properties

class FilterAiTranslationTest {
  private val english = Properties().also { props ->
    val stream = javaClass.classLoader.getResourceAsStream("i18n.properties") ?: error("i18n.properties is not on the classpath")
    stream.reader(Charsets.UTF_8).use { props.load(it) }
  }

  @Test
  fun `filter generation texts are in the English translation`() {
    val keys = listOf(
      "optionGroup.filterAi.label",
      "option.filterAi.enabled.label",
      "option.filterAi.serverUrl.label",
      "option.filterAi.apiKey.label",
      "taskTable.filterDialog.ai.queryLabel",
      "taskTable.filterDialog.ai.queryPrompt",
      "taskTable.filterDialog.ai.generate",
      "taskTable.filterDialog.ai.generating",
      "taskTable.filterDialog.ai.notConfigured",
    ) + FilterGenerationError.entries.map { "taskTable.filterDialog.ai.error.${it.code}" }
    keys.forEach { key ->
      assertNotNull(english.getProperty(key), "missing key $key")
    }
    assertEquals(
      "The service returned an unexpected error (HTTP 500): boom",
      MessageFormat.format(english.getProperty("taskTable.filterDialog.ai.error.unknown"), "500", "boom")
    )
  }
}
