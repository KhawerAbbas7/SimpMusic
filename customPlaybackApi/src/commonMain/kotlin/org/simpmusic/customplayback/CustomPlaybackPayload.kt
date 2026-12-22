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

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.round
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

const val SIMPMUSIC_SOURCE_NAME = "SimpMusic"

data class CustomPlaybackTrackData(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val trackId: String? = null,
)

data class CustomPlaybackPlaybackData(
    val state: String? = null,
    val positionMs: Long? = null,
    val speed: Float? = null,
)

data class CustomPlaybackDeviceData(
    val platform: String? = null,
    val appVersion: String? = null,
    val appId: String? = null,
)

data class CustomPlaybackPayloadData(
    val event: String,
    val track: CustomPlaybackTrackData? = null,
    val playback: CustomPlaybackPlaybackData? = null,
    val source: String? = SIMPMUSIC_SOURCE_NAME,
    val device: CustomPlaybackDeviceData? = null,
)

/**
 * Builds the JSON body sent to the user's endpoint. Only fields ticked in [config] are considered;
 * when [CustomPlaybackApiConfig.omitNullFields] is true, unavailable values are left out instead of
 * being written as JSON null.
 */
fun buildCustomPlaybackPayload(
    config: CustomPlaybackApiConfig,
    data: CustomPlaybackPayloadData,
    timestamp: String = currentUtcTimestamp(),
): JsonObject {
    val fields = config.fields
    val omitNull = config.omitNullFields
    return buildJsonObject {
        put("event", data.event)
        put("timestamp", timestamp)

        val track = data.track
        val trackJson =
            buildJsonObject {
                if (fields.trackTitle) putNullableString("title", track?.title, omitNull)
                if (fields.trackArtist) putNullableString("artist", track?.artist, omitNull)
                if (fields.trackAlbum) putNullableString("album", track?.album, omitNull)
                if (fields.artworkUrl) putNullableString("artwork_url", track?.artworkUrl, omitNull)
                if (fields.duration) putNullableLong("duration", track?.durationMs?.takeIf { it > 0 }, omitNull)
                if (fields.trackId) putNullableString("track_id", track?.trackId, omitNull)
            }
        if (trackJson.isNotEmpty()) put("track", trackJson)

        val playback = data.playback
        val durationMs = track?.durationMs?.takeIf { it > 0 }
        val positionMs = playback?.positionMs?.takeIf { it >= 0 }
        val progress =
            if (durationMs != null && positionMs != null) {
                round((positionMs.toDouble() / durationMs.toDouble()) * 10_000.0) / 100.0
            } else {
                null
            }
        val playbackJson =
            buildJsonObject {
                if (fields.playbackState) putNullableString("state", playback?.state, omitNull)
                if (fields.position) putNullableLong("position", positionMs, omitNull)
                if (fields.progress) putNullableDouble("progress", progress, omitNull)
                if (fields.playbackSpeed) {
                    putNullableDouble(
                        "speed",
                        playback?.speed?.toDouble()?.takeIf { it.isFinite() && it > 0.0 },
                        omitNull,
                    )
                }
            }
        if (playbackJson.isNotEmpty()) put("playback", playbackJson)

        if (fields.source) putNullableString("source", data.source, omitNull)

        if (fields.deviceInfo) {
            val device = data.device
            val deviceJson =
                buildJsonObject {
                    putNullableString("platform", device?.platform, omitNull)
                    putNullableString("app_version", device?.appVersion, omitNull)
                    putNullableString("app_id", device?.appId, omitNull)
                }
            if (deviceJson.isNotEmpty()) put("device", deviceJson)
        }
    }
}

/** Body for the Settings "Test connection" button. Kept small and harmless for webhook receivers. */
fun buildCustomPlaybackTestPayload(
    config: CustomPlaybackApiConfig,
    timestamp: String = currentUtcTimestamp(),
): JsonObject =
    buildJsonObject {
        put("event", "test")
        put("timestamp", timestamp)
        if (config.fields.source) put("source", SIMPMUSIC_SOURCE_NAME)
    }

@OptIn(ExperimentalTime::class)
private fun currentUtcTimestamp(): String {
    val raw = Clock.System.now().toString()
    val dot = raw.indexOf('.')
    return if (dot >= 0) raw.substring(0, dot) + "Z" else raw
}

private fun JsonObjectBuilder.putNullableString(
    key: String,
    value: String?,
    omitNull: Boolean,
) {
    val normalized = value?.takeIf { it.isNotBlank() }
    if (normalized == null) {
        if (!omitNull) put(key, JsonNull)
    } else {
        put(key, normalized)
    }
}

private fun JsonObjectBuilder.putNullableLong(
    key: String,
    value: Long?,
    omitNull: Boolean,
) {
    if (value == null) {
        if (!omitNull) put(key, JsonNull)
    } else {
        put(key, value)
    }
}

private fun JsonObjectBuilder.putNullableDouble(
    key: String,
    value: Double?,
    omitNull: Boolean,
) {
    if (value == null) {
        if (!omitNull) put(key, JsonNull)
    } else {
        put(key, value)
    }
}
