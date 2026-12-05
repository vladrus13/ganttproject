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

import biz.ganttproject.app.ErrorPane
import biz.ganttproject.app.Localizer
import biz.ganttproject.customproperty.CustomPropertyManager
import biz.ganttproject.app.getCurrentLocale
import javafx.application.Platform
import javafx.beans.binding.Bindings
import javafx.beans.property.SimpleBooleanProperty
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.control.TextField
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import java.util.concurrent.Executors

/**
 * The UI for generating a filter expression from its natural language description.
 *
 * The pane is hidden when the feature is disabled in the settings or the filter can't be edited. When it is enabled but the service URL or the API key is empty, the pane
 * shows a hint pointing to the settings instead of the controls. The request runs in a background thread.
 *
 * @param currentItem returns an identity of the filter which is being edited. If it changes while a request is
 * running, the result is discarded, so that we don't put it into a wrong filter.
 * @param onGenerated is called in the JavaFX thread with the generated SQL condition.
 */
internal class FilterAiPane(
  private val i18n: Localizer,
  private val customPropertyManager: CustomPropertyManager,
  private val currentItem: () -> Any?,
  private val onGenerated: (String) -> Unit,
  private val client: FilterGenerationClient = FilterGenerationClient()
) {
  private val queryField = TextField().also {
    it.promptText = i18n.formatText("ai.queryPrompt")
    HBox.setHgrow(it, Priority.ALWAYS)
  }
  private val generateButton = Button(i18n.formatText("ai.generate")).also {
    it.isDefaultButton = false
  }
  private val hintLabel = Label(i18n.formatText("ai.notConfigured")).also {
    it.isWrapText = true
  }
  private val statusPane = ErrorPane()
  private val isRunning = SimpleBooleanProperty(false)
  private val isEditable = SimpleBooleanProperty(false)
  private val controlsRow = HBox(5.0, queryField, generateButton).also {
    it.alignment = Pos.CENTER_LEFT
  }
  private val executor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "filter-ai-generation").also { it.isDaemon = true }
  }

  val node: Node = VBox(5.0,
    Label(i18n.formatText("ai.queryLabel")),
    controlsRow,
    hintLabel,
    statusPane.fxNode
  ).also {
    // Same horizontal padding as the visibility toggle above the property sheet.
    it.padding = Insets(10.0, 10.0, 10.0, 10.0)
    it.styleClass.add("filter-ai-pane")
  }

  init {
    val canGenerate = isEditable.and(isRunning.not())
    queryField.disableProperty().bind(isEditable.not().or(isRunning))
    generateButton.disableProperty().bind(
      canGenerate.not().or(Bindings.createBooleanBinding({ queryField.text.isNullOrBlank() }, queryField.textProperty()))
    )
    generateButton.textProperty().bind(
      Bindings.`when`(isRunning).then(i18n.formatText("ai.generating")).otherwise(i18n.formatText("ai.generate"))
    )
    queryField.setOnAction { if (!generateButton.isDisable) onGenerate() }
    generateButton.setOnAction { onGenerate() }
    refresh(false)
  }

  /**
   * Updates the visibility according to the current settings and the edited filter.
   * @param isEditable false if there is no filter being edited or it is a built-in one.
   */
  fun refresh(isEditable: Boolean) {
    this.isEditable.value = isEditable
    val enabled = FilterAiOptions.isEnabled
    val isConfigured = FilterAiOptions.isConfigured
    // Built-in filters are read-only, so there is nothing to generate for them.
    val shown = enabled && isEditable
    node.isVisible = shown
    node.isManaged = shown
    controlsRow.isVisible = isConfigured
    controlsRow.isManaged = isConfigured
    hintLabel.isVisible = !isConfigured
    hintLabel.isManaged = !isConfigured
    statusPane.onError(null)
  }

  private fun onGenerate() {
    val query = queryField.text?.trim().orEmpty()
    if (query.isEmpty() || isRunning.value) return
    // Everything which touches the UI model is read here, in the JavaFX thread.
    val serverUrl = FilterAiOptions.serverUrl.value.orEmpty()
    val apiKey = FilterAiOptions.apiKey.value.orEmpty()
    val columns = FilterColumns.build(customPropertyManager)
    val locale = getCurrentLocale().language.ifBlank { "en" }
    val startedFor = currentItem()

    isRunning.value = true
    statusPane.onError(null)
    executor.execute {
      val result = runCatching { client.generate(serverUrl, apiKey, query, columns, locale) }
      Platform.runLater {
        isRunning.value = false
        if (currentItem() !== startedFor) return@runLater
        result.onSuccess { onGenerated(it) }.onFailure { statusPane.onError(formatError(it)) }
      }
    }
  }

  private fun formatError(ex: Throwable): String =
    if (ex is FilterGenerationException) {
      val args = if (ex.error == FilterGenerationError.UNKNOWN) {
        arrayOf<Any>((ex.httpStatus ?: "").toString(), ex.details)
      } else {
        arrayOf<Any>(ex.details)
      }
      i18n.formatText("ai.error.${ex.error.code}", *args)
    } else {
      i18n.formatText("ai.error.network", ex.message ?: ex.javaClass.simpleName)
    }
}
