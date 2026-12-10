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

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Everything the service takes from outside; tests replace the provider engine, settings and log output. */
class FilterAiConfig(
  val settings: () -> Settings = { Settings.fromEnv() },
  val providerEngine: HttpClientEngine? = null,
  val log: (String) -> Unit = { line -> System.out.println(line); System.out.flush() },
)

fun main() {
  val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
  embeddedServer(CIO, port = port, host = "0.0.0.0") { filterAiModule() }.start(wait = true)
}

fun Application.filterAiModule(config: FilterAiConfig = FilterAiConfig()) {
  val httpClient = (config.providerEngine?.let { HttpClient(it) { install(HttpTimeout) } }
    ?: HttpClient(ClientCIO) { install(HttpTimeout) })
  monitor.subscribe(ApplicationStopped) { httpClient.close() }
  val apiKeys = ApiKeys()

  routing {
    get("/healthz") {
      call.respondJson(HttpStatusCode.OK, buildJsonObject { put("status", "ok") })
    }
    post("/v1/filter/generate") {
      handleGenerate(call, config, apiKeys, httpClient)
    }
  }
}

private suspend fun handleGenerate(call: ApplicationCall, config: FilterAiConfig, apiKeys: ApiKeys, httpClient: HttpClient) {
  val started = System.nanoTime()
  val settings = config.settings()
  val fields = linkedMapOf<String, JsonElement>("model" to JsonPrimitive(settings.model))

  suspend fun finish(status: HttpStatusCode, code: String?, message: String = "", where: String? = null) {
    fields["status"] = JsonPrimitive(status.value)
    fields["latency_ms"] = JsonPrimitive((System.nanoTime() - started) / 1_000_000)
    if (code != null) fields["error"] = JsonPrimitive(code)
    if (where != null) fields["where"] = JsonPrimitive(where)
    logEvent(config, if (status.value < 400) "info" else "warning", "filter_generate", fields)
    if (code != null) {
      call.respondJson(status, buildJsonObject { put("error", code); put("message", message) })
    } else {
      call.respondJson(status, buildJsonObject { put("where", where) })
    }
  }

  val token = bearerToken(call.request.headers[HttpHeaders.Authorization])
  val client = if (token.isNotEmpty()) apiKeys.authenticate(settings.apiKeysFile, token) else null
  fields["client"] = JsonPrimitive(client)
  if (client == null) return finish(HttpStatusCode.Unauthorized, "unauthorized", "missing or unknown API key")

  val req = try {
    parseGenerateRequest(call.receiveText())
  } catch (e: BadRequest) {
    return finish(HttpStatusCode.BadRequest, "bad_request", e.message ?: "invalid request body")
  }
  fields["query"] = JsonPrimitive(req.query)
  fields["columns"] = JsonPrimitive(req.columns.size)

  if (settings.openRouterApiKey.isEmpty()) {
    return finish(HttpStatusCode.BadGateway, "provider_error", "provider is not configured")
  }
  val result = try {
    generateWhere(httpClient, settings, req)
  } catch (e: ProviderTimeout) {
    return finish(HttpStatusCode.GatewayTimeout, "provider_timeout", "the model provider timed out")
  } catch (e: ProviderError) {
    return finish(HttpStatusCode.BadGateway, "provider_error", e.message ?: "provider error")
  }

  if (result.usage.isNotEmpty()) fields["usage"] = result.usage
  val reason = checkCondition(result.where)
  if (reason != null) {
    fields["rejected_where"] = JsonPrimitive(result.where.take(MAX_CONDITION_LENGTH))
    return finish(
      HttpStatusCode.UnprocessableEntity, "generation_failed", "could not produce a usable condition ($reason)"
    )
  }
  finish(HttpStatusCode.OK, null, where = result.where)
}

private fun bearerToken(header: String?): String {
  if (header == null) return ""
  val scheme = header.substringBefore(' ')
  val token = header.substringAfter(' ', "")
  return if (scheme.equals("bearer", ignoreCase = true)) token.trim() else ""
}

/** Writes one JSON line per event; it never contains API keys. */
private fun logEvent(config: FilterAiConfig, level: String, event: String, fields: Map<String, JsonElement>) {
  val record = buildMap<String, JsonElement> {
    put("timestamp", JsonPrimitive(Instant.now().toString()))
    put("level", JsonPrimitive(level))
    put("event", JsonPrimitive(event))
    putAll(fields)
  }
  config.log(JsonObject(record).toString())
}

private suspend fun ApplicationCall.respondJson(status: HttpStatusCode, body: JsonObject) =
  respondText(body.toString(), ContentType.Application.Json, status)
