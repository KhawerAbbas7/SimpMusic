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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomPlaybackApiConfigTest {
    @Test
    fun headersParseAsJsonObject() {
        assertTrue(parseCustomPlaybackHeaders("  ")!!.isEmpty())
        val headers = parseCustomPlaybackHeaders("""{"Authorization":"Bearer abc","X-Key":"123"}""")
        assertNotNull(headers)
        assertEquals("Bearer abc", headers["Authorization"])
        assertEquals("123", headers["X-Key"])
    }

    @Test
    fun malformedHeadersAreRejected() {
        assertNull(parseCustomPlaybackHeaders("not json"))
        assertNull(parseCustomPlaybackHeaders("""["a"]"""))
        assertNull(parseCustomPlaybackHeaders("""{"Authorization":123}"""))
        assertNull(parseCustomPlaybackHeaders("""{"Bad Header":"value"}"""))
        assertNull(parseCustomPlaybackHeaders("""{"X-Test":"line\nbreak"}"""))
    }

    @Test
    fun endpointFormatValidation() {
        assertTrue(isValidCustomPlaybackEndpoint("https://example.com/hook"))
        assertTrue(isValidCustomPlaybackEndpoint("http://192.168.1.5:8080/playback"))
        assertFalse(isValidCustomPlaybackEndpoint(""))
        assertFalse(isValidCustomPlaybackEndpoint("ftp://example.com"))
        assertFalse(isValidCustomPlaybackEndpoint("example.com/hook"))
        assertFalse(isValidCustomPlaybackEndpoint("https://"))
        assertFalse(isValidCustomPlaybackEndpoint("https://example.com/a b"))
    }

    @Test
    fun intervalIsClamped() {
        assertEquals(
            CustomPlaybackApiConfig.MIN_UPDATE_INTERVAL_SECONDS,
            CustomPlaybackApiConfig(updateIntervalSeconds = 0).sanitized().updateIntervalSeconds,
        )
        assertEquals(
            CustomPlaybackApiConfig.MAX_UPDATE_INTERVAL_SECONDS,
            CustomPlaybackApiConfig(updateIntervalSeconds = 999_999).sanitized().updateIntervalSeconds,
        )
    }

    @Test
    fun configRoundTripsThroughStorageString() {
        val config =
            CustomPlaybackApiConfig(
                enabled = true,
                endpoint = "https://example.com/hook",
                method = CustomPlaybackHttpMethod.PUT,
                updateIntervalSeconds = 12,
                headersJson = """{"Authorization":"Bearer token"}""",
                fields = CustomPlaybackFieldSelection(trackTitle = false, source = false),
                omitNullFields = true,
            )
        val decoded = decodeCustomPlaybackApiConfig(encodeCustomPlaybackApiConfig(config))
        assertEquals(config, decoded)
        assertEquals(CustomPlaybackApiConfig(), decodeCustomPlaybackApiConfig("not json"))
        assertEquals(CustomPlaybackApiConfig(), decodeCustomPlaybackApiConfig(null))
    }
}
