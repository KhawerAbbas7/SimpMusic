/*
 * SimpMusic - https://github.com/maxrave-dev/SimpMusic
 * Copyright (C) 2023-present maxrave-dev and contributors
 *
 * Licensed under the GNU General Public License v3.0 with additional terms
 * under section 7 (see the LICENSE file). In short:
 * - Do not use this code in closed-source or non-GPL software. Any software
 *   that includes it and is distributed must be released, with its full
 *   source code, under the GPL v3.
 * - Keep this notice intact and show "Based on SimpMusic by maxrave-dev"
 *   in the app's About or Credits screen.
 * - Give modified versions a different name, application ID and icon, and do
 *   not use the SimpMusic name or logo.
 * - Do not use this code to train, fine-tune or evaluate AI models.
 *
 * Violations will be reported, including DMCA takedown notices to the
 * hosting service or app store.
 */

package org.simpmusic.customplayback

import com.maxrave.ktorext.getEngine
import com.maxrave.ktorext.lanHttpEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.content.TextContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "CustomPlaybackApi"

data class CustomPlaybackApiResult(
    val success: Boolean,
    val statusCode: Int? = null,
    /** Safe summary, never includes headers or credentials. */
    val message: String? = null,
)

// Credentials usually ride in the user's custom headers, so neither client follows a redirect:
// a server must not be able to forward an Authorization header to another host.
private val client by lazy { customPlaybackClient(getEngine()) }
private val lanClient by lazy { customPlaybackClient(lanHttpEngine()) }

private fun customPlaybackClient(factory: HttpClientEngineFactory<HttpClientEngineConfig>): HttpClient =
    HttpClient(factory) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 15_000
            socketTimeoutMillis = 15_000
        }
    }

/** Plain http uses the LAN engine (iOS needs CIO for it); https uses the shared engine. */
private fun clientFor(endpoint: String): HttpClient =
    if (endpoint.trim().startsWith("http://", ignoreCase = true)) lanClient else client

private fun parseEndpoint(input: String): Url? {
    val trimmed = input.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
    val url = runCatching { Url(trimmed) }.getOrNull() ?: return null
    if (url.host.isBlank()) return null
    val scheme = url.protocol.name.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (!trimmed.startsWith("$scheme://", ignoreCase = true)) return null
    return url
}

/** Sends one playback payload. Failures are returned, never thrown (except cancellation). */
suspend fun sendCustomPlaybackPayload(
    config: CustomPlaybackApiConfig,
    payload: JsonObject,
): CustomPlaybackApiResult = execute(config, payload.toString())

/** Sends a small test event to verify the endpoint, method, reachability and response status. */
suspend fun testCustomPlaybackConnection(config: CustomPlaybackApiConfig): CustomPlaybackApiResult {
    val payload = buildCustomPlaybackTestPayload(config)
    return execute(config, payload.toString())
}

private suspend fun execute(
    config: CustomPlaybackApiConfig,
    payload: String,
): CustomPlaybackApiResult {
    val endpoint = config.endpoint.trim()
    parseEndpoint(endpoint) ?: return CustomPlaybackApiResult(false, null, "Invalid endpoint")
    val headers = parseCustomPlaybackHeaders(config.headersJson)
        ?: return CustomPlaybackApiResult(false, null, "Invalid headers")
    return try {
        val response: HttpResponse =
            clientFor(endpoint).request(endpoint) {
                method =
                    if (config.method == CustomPlaybackHttpMethod.PUT) {
                        HttpMethod.Put
                    } else {
                        HttpMethod.Post
                    }
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                headers.forEach { (name, value) ->
                    if (!name.equals(HttpHeaders.ContentType, ignoreCase = true)) {
                        header(name, value)
                    }
                }
                setBody(TextContent(payload, ContentType.Application.Json))
            }
        // Drain/close the response body so the connection can be reused; body contents are ignored.
        runCatching { response.bodyAsText() }
        val status = response.status
        CustomPlaybackApiResult(
            success = status.isSuccess(),
            statusCode = status.value,
            message = "HTTP ${status.value}",
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only the exception type is logged/returned: request URLs and headers may carry secrets.
        Logger.w(TAG, "Request failed (${e::class.simpleName})")
        CustomPlaybackApiResult(false, null, "Network error (${e::class.simpleName ?: "unknown"})")
    }
}
