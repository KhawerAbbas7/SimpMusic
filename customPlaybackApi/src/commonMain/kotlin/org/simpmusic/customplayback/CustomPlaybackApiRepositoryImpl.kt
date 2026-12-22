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

import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val CUSTOM_PLAYBACK_API_CONFIG_KEY = "custom_playback_api_config"

class CustomPlaybackApiRepositoryImpl(
    private val dataStoreManager: DataStoreManager,
) : CustomPlaybackApiRepository {
    private val updateMutex = Mutex()

    override val config: Flow<CustomPlaybackApiConfig> =
        dataStoreManager.getString(CUSTOM_PLAYBACK_API_CONFIG_KEY).map { raw ->
            decodeCustomPlaybackApiConfig(raw).sanitized()
        }

    override suspend fun updateConfig(transform: (CustomPlaybackApiConfig) -> CustomPlaybackApiConfig) {
        updateMutex.withLock {
            val current = decodeCustomPlaybackApiConfig(dataStoreManager.getString(CUSTOM_PLAYBACK_API_CONFIG_KEY).first())
            val updated = transform(current).sanitized()
            dataStoreManager.putString(CUSTOM_PLAYBACK_API_CONFIG_KEY, encodeCustomPlaybackApiConfig(updated))
        }
    }

    override suspend fun testConnection(config: CustomPlaybackApiConfig): CustomPlaybackApiTestResult =
        testCustomPlaybackConnection(config).let {
            CustomPlaybackApiTestResult(
                success = it.success,
                statusCode = it.statusCode,
                message = it.message,
            )
        }
}
