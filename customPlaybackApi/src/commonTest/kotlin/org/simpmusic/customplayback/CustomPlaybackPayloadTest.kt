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
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CustomPlaybackPayloadTest {
    private val track =
        CustomPlaybackTrackData(
            title = "Song Name",
            artist = "Artist Name",
            album = "Album Name",
            artworkUrl = "https://example.com/artwork.jpg",
            durationMs = 240_000L,
            trackId = "12345",
        )

    private val playback =
        CustomPlaybackPlaybackData(
            state = "playing",
            positionMs = 45_000L,
            speed = 1.0f,
        )

    @Test
    fun fullPayloadMatchesDocumentedShape() {
        val config = CustomPlaybackApiConfig(enabled = true, endpoint = "https://example.com/hook")
        val payload =
            buildCustomPlaybackPayload(
                config = config,
                data =
                    CustomPlaybackPayloadData(
                        event = "track_change",
                        track = track,
                        playback = playback,
                        source = SIMPMUSIC_SOURCE_NAME,
                        device = CustomPlaybackDeviceData("android", "1.0", "app.id"),
                    ),
                timestamp = "2026-12-23T01:00:00Z",
            )

        assertEquals("track_change", payload["event"]!!.jsonPrimitive.content)
        assertEquals("2026-12-23T01:00:00Z", payload["timestamp"]!!.jsonPrimitive.content)
        assertEquals("SimpMusic", payload["source"]!!.jsonPrimitive.content)

        val trackJson = payload["track"]!!.jsonObject
        assertEquals("Song Name", trackJson["title"]!!.jsonPrimitive.content)
        assertEquals("Artist Name", trackJson["artist"]!!.jsonPrimitive.content)
        assertEquals("Album Name", trackJson["album"]!!.jsonPrimitive.content)
        assertEquals("https://example.com/artwork.jpg", trackJson["artwork_url"]!!.jsonPrimitive.content)
        assertEquals(240_000L, trackJson["duration"]!!.jsonPrimitive.long)
        assertEquals("12345", trackJson["track_id"]!!.jsonPrimitive.content)

        val playbackJson = payload["playback"]!!.jsonObject
        assertEquals("playing", playbackJson["state"]!!.jsonPrimitive.content)
        assertEquals(45_000L, playbackJson["position"]!!.jsonPrimitive.long)
        assertEquals(18.75, playbackJson["progress"]!!.jsonPrimitive.double)
        assertEquals(1.0, playbackJson["speed"]!!.jsonPrimitive.double)

        val deviceJson = payload["device"]!!.jsonObject
        assertEquals("android", deviceJson["platform"]!!.jsonPrimitive.content)
    }

    @Test
    fun unselectedFieldsAreLeftOut() {
        val config = CustomPlaybackApiConfig(fields = CustomPlaybackApiConfig().fields.copy(trackArtist = false, progress = false))
        val payload =
            buildCustomPlaybackPayload(
                config = config,
                data = CustomPlaybackPayloadData(event = "track_change", track = track, playback = playback),
                timestamp = "2026-12-23T01:00:00Z",
            )
        assertFalse("artist" in payload["track"]!!.jsonObject)
        assertFalse("progress" in payload["playback"]!!.jsonObject)
        assertTrue("title" in payload["track"]!!.jsonObject)
    }

    @Test
    fun missingFieldsAreNullUnlessOmitted() {
        val sparseTrack = CustomPlaybackTrackData(title = "Only title")
        val data = CustomPlaybackPayloadData(event = "track_start", track = sparseTrack, playback = playback)
        val withNulls =
            buildCustomPlaybackPayload(
                config = CustomPlaybackApiConfig(omitNullFields = false),
                data = data,
                timestamp = "2026-12-23T01:00:00Z",
            )
        assertEquals(JsonNull, withNulls["track"]!!.jsonObject["album"])
        assertEquals(JsonNull, withNulls["playback"]!!.jsonObject["progress"])

        val omitted =
            buildCustomPlaybackPayload(
                config = CustomPlaybackApiConfig(omitNullFields = true),
                data = data,
                timestamp = "2026-12-23T01:00:00Z",
            )
        assertFalse("album" in omitted["track"]!!.jsonObject)
        assertFalse("progress" in omitted["playback"]!!.jsonObject)
    }

    @Test
    fun testPayloadCarriesTestEvent() {
        val payload =
            buildCustomPlaybackTestPayload(
                config = CustomPlaybackApiConfig(fields = CustomPlaybackApiConfig().fields.copy(source = false)),
                timestamp = "2026-12-23T01:00:00Z",
            )
        assertEquals("test", payload["event"]!!.jsonPrimitive.content)
        assertFalse("source" in payload)
    }
}
