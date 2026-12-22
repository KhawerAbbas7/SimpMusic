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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

enum class CustomPlaybackHttpMethod {
    POST,
    PUT,
}

enum class CustomPlaybackField {
    TRACK_TITLE,
    TRACK_ARTIST,
    TRACK_ALBUM,
    ARTWORK_URL,
    DURATION,
    POSITION,
    PROGRESS,
    PLAYBACK_STATE,
    PLAYBACK_SPEED,
    TRACK_ID,
    SOURCE,
    DEVICE_INFO,
}

data class CustomPlaybackFieldSelection(
    val trackTitle: Boolean = true,
    val trackArtist: Boolean = true,
    val trackAlbum: Boolean = true,
    val artworkUrl: Boolean = true,
    val duration: Boolean = true,
    val position: Boolean = true,
    val progress: Boolean = true,
    val playbackState: Boolean = true,
    val playbackSpeed: Boolean = true,
    val trackId: Boolean = true,
    val source: Boolean = true,
    val deviceInfo: Boolean = true,
) {
    fun isEnabled(field: CustomPlaybackField): Boolean =
        when (field) {
            CustomPlaybackField.TRACK_TITLE -> trackTitle
            CustomPlaybackField.TRACK_ARTIST -> trackArtist
            CustomPlaybackField.TRACK_ALBUM -> trackAlbum
            CustomPlaybackField.ARTWORK_URL -> artworkUrl
            CustomPlaybackField.DURATION -> duration
            CustomPlaybackField.POSITION -> position
            CustomPlaybackField.PROGRESS -> progress
            CustomPlaybackField.PLAYBACK_STATE -> playbackState
            CustomPlaybackField.PLAYBACK_SPEED -> playbackSpeed
            CustomPlaybackField.TRACK_ID -> trackId
            CustomPlaybackField.SOURCE -> source
            CustomPlaybackField.DEVICE_INFO -> deviceInfo
        }

    fun withField(
        field: CustomPlaybackField,
        enabled: Boolean,
    ): CustomPlaybackFieldSelection =
        when (field) {
            CustomPlaybackField.TRACK_TITLE -> copy(trackTitle = enabled)
            CustomPlaybackField.TRACK_ARTIST -> copy(trackArtist = enabled)
            CustomPlaybackField.TRACK_ALBUM -> copy(trackAlbum = enabled)
            CustomPlaybackField.ARTWORK_URL -> copy(artworkUrl = enabled)
            CustomPlaybackField.DURATION -> copy(duration = enabled)
            CustomPlaybackField.POSITION -> copy(position = enabled)
            CustomPlaybackField.PROGRESS -> copy(progress = enabled)
            CustomPlaybackField.PLAYBACK_STATE -> copy(playbackState = enabled)
            CustomPlaybackField.PLAYBACK_SPEED -> copy(playbackSpeed = enabled)
            CustomPlaybackField.TRACK_ID -> copy(trackId = enabled)
            CustomPlaybackField.SOURCE -> copy(source = enabled)
            CustomPlaybackField.DEVICE_INFO -> copy(deviceInfo = enabled)
        }
}

data class CustomPlaybackApiConfig(
    val enabled: Boolean = false,
    val endpoint: String = "",
    val method: CustomPlaybackHttpMethod = CustomPlaybackHttpMethod.POST,
    val updateIntervalSeconds: Int = DEFAULT_UPDATE_INTERVAL_SECONDS,
    /** JSON object, e.g. `{"Authorization":"Bearer …"}`. Never logged. */
    val headersJson: String = "",
    val fields: CustomPlaybackFieldSelection = CustomPlaybackFieldSelection(),
    val omitNullFields: Boolean = false,
) {
    fun sanitized(): CustomPlaybackApiConfig =
        copy(
            updateIntervalSeconds = updateIntervalSeconds.coerceIn(MIN_UPDATE_INTERVAL_SECONDS, MAX_UPDATE_INTERVAL_SECONDS),
        )

    companion object {
        const val MIN_UPDATE_INTERVAL_SECONDS = 1
        const val MAX_UPDATE_INTERVAL_SECONDS = 3600
        const val DEFAULT_UPDATE_INTERVAL_SECONDS = 5
    }
}

/**
 * Parses the stored custom headers JSON into a header map. Blank means no extra headers; malformed
 * JSON, non-string values and line breaks return null. No value is ever logged.
 */
fun parseCustomPlaybackHeaders(raw: String): Map<String, String>? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyMap()
    val element = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return null
    val headers = linkedMapOf<String, String>()
    for ((key, value) in element) {
        if (key.isBlank() || key.any { it.isWhitespace() || it == ':' }) return null
        if (value !is JsonPrimitive || !value.isString) return null
        val headerValue = value.content
        if (headerValue.indexOfAny(charArrayOf('\r', '\n')) >= 0) return null
        headers[key] = headerValue
    }
    return headers
}

/** Lightweight format check for the settings dialog; the HTTP client validates the host too. */
fun isValidCustomPlaybackEndpoint(input: String): Boolean {
    val trimmed = input.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val lower = trimmed.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    val authority = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    return authority.isNotBlank()
}

/** Serializes the whole configuration into one DataStore string so reads and writes stay atomic. */
fun encodeCustomPlaybackApiConfig(config: CustomPlaybackApiConfig): String =
    buildJsonObject {
        put("enabled", config.enabled)
        put("endpoint", config.endpoint)
        put("method", config.method.name)
        put("updateIntervalSeconds", config.updateIntervalSeconds)
        put("headersJson", config.headersJson)
        put("omitNullFields", config.omitNullFields)
        put("trackTitle", config.fields.trackTitle)
        put("trackArtist", config.fields.trackArtist)
        put("trackAlbum", config.fields.trackAlbum)
        put("artworkUrl", config.fields.artworkUrl)
        put("duration", config.fields.duration)
        put("position", config.fields.position)
        put("progress", config.fields.progress)
        put("playbackState", config.fields.playbackState)
        put("playbackSpeed", config.fields.playbackSpeed)
        put("trackId", config.fields.trackId)
        put("source", config.fields.source)
        put("deviceInfo", config.fields.deviceInfo)
    }.toString()

/** Decodes a stored configuration; missing or malformed values fall back to safe defaults. */
fun decodeCustomPlaybackApiConfig(raw: String?): CustomPlaybackApiConfig {
    if (raw.isNullOrBlank()) return CustomPlaybackApiConfig()
    val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return CustomPlaybackApiConfig()
    fun bool(key: String, default: Boolean): Boolean =
        (obj[key] as? JsonPrimitive)?.booleanOrNull ?: default
    fun str(key: String, default: String): String =
        (obj[key] as? JsonPrimitive)?.contentOrNull ?: default
    return CustomPlaybackApiConfig(
        enabled = bool("enabled", false),
        endpoint = str("endpoint", ""),
        method =
            if (str("method", CustomPlaybackHttpMethod.POST.name) == CustomPlaybackHttpMethod.PUT.name) {
                CustomPlaybackHttpMethod.PUT
            } else {
                CustomPlaybackHttpMethod.POST
            },
        updateIntervalSeconds =
            ((obj["updateIntervalSeconds"] as? JsonPrimitive)?.intOrNull
                ?: CustomPlaybackApiConfig.DEFAULT_UPDATE_INTERVAL_SECONDS)
                .coerceIn(
                    CustomPlaybackApiConfig.MIN_UPDATE_INTERVAL_SECONDS,
                    CustomPlaybackApiConfig.MAX_UPDATE_INTERVAL_SECONDS,
                ),
        headersJson = str("headersJson", ""),
        fields =
            CustomPlaybackFieldSelection(
                trackTitle = bool("trackTitle", true),
                trackArtist = bool("trackArtist", true),
                trackAlbum = bool("trackAlbum", true),
                artworkUrl = bool("artworkUrl", true),
                duration = bool("duration", true),
                position = bool("position", true),
                progress = bool("progress", true),
                playbackState = bool("playbackState", true),
                playbackSpeed = bool("playbackSpeed", true),
                trackId = bool("trackId", true),
                source = bool("source", true),
                deviceInfo = bool("deviceInfo", true),
            ),
        omitNullFields = bool("omitNullFields", false),
    )
}
