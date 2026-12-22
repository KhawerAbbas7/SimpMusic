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

import kotlinx.coroutines.flow.Flow

/** Result of a manual connection test from Settings. [message] never contains credentials. */
data class CustomPlaybackApiTestResult(
    val success: Boolean,
    val statusCode: Int? = null,
    val message: String? = null,
)

interface CustomPlaybackApiRepository {
    /** Custom Playback API settings, read as one snapshot so a send never mixes two configurations. */
    val config: Flow<CustomPlaybackApiConfig>

    /** Atomically updates the stored configuration. */
    suspend fun updateConfig(transform: (CustomPlaybackApiConfig) -> CustomPlaybackApiConfig)

    suspend fun testConnection(config: CustomPlaybackApiConfig): CustomPlaybackApiTestResult
}
