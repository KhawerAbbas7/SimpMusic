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

import com.maxrave.common.AppIdentity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.logger.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val TAG = "CustomPlaybackApi"

/**
 * Turns the media player's existing state flows and progress updates into Custom Playback API
 * events and sends them off the playback thread. It replaces nothing in the player: every failure
 * is contained in the observer's own scope, and Discord Rich Presence and scrobbling still run as
 * before.
 *
 * Events are serialized through one consumer channel so throttling, de-duplication and
 * cancellation never race each other. Network requests run in child jobs which are cancelled when
 * the track changes, the feature is disabled, or the configuration changes.
 */
class CustomPlaybackApiObserver(
    private val mediaPlayerHandler: MediaPlayerHandler,
    private val repository: CustomPlaybackApiRepository,
    private val appIdentity: AppIdentity,
) {
    private sealed interface Event {
        data class ConfigChanged(val config: CustomPlaybackApiConfig) : Event

        data class TrackStarted(
            val track: CustomPlaybackTrackData,
            val trackKey: String,
            val positionMs: Long,
            val speed: Float,
            val isPlaying: Boolean,
            val replay: Boolean,
        ) : Event

        data class PlayingChanged(
            val isPlaying: Boolean,
            val positionMs: Long,
            val durationMs: Long,
            val speed: Float,
        ) : Event

        data class Progress(
            val positionMs: Long,
            val durationMs: Long,
            val speed: Float,
            val isPlaying: Boolean,
        ) : Event

        data object FlushPause : Event

        data class Completed(val positionMs: Long, val durationMs: Long, val speed: Float) : Event

        data class Stopped(val positionMs: Long, val durationMs: Long, val speed: Float) : Event
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val configReady = CompletableDeferred<Unit>()
    private val sendMutex = Mutex()

    // Read from player callbacks (progress ticks), written by the config collector.
    @Volatile
    private var currentConfig: CustomPlaybackApiConfig = CustomPlaybackApiConfig()

    @Volatile
    private var lastProgressOfferAtMs: Long = 0L

    @Volatile
    private var lastObservedPositionMs: Long = -1L

    @Volatile
    private var closed: Boolean = false

    // Consumer-only state.
    private var config: CustomPlaybackApiConfig = CustomPlaybackApiConfig()
    private var currentTrack: CustomPlaybackTrackData? = null
    private var currentTrackKey: String? = null
    private var playbackState: String = "stopped"
    private var lastPositionMs: Long = 0L
    private var lastSpeed: Float = 1f
    private var lastFingerprint: String? = null
    private var lastPositionSentAtMs: Long = 0L
    private var pauseAnnounced: Boolean = false
    private var pendingPauseJob: Job? = null
    private val activeSendJobs = mutableListOf<Job>()

    init {
        scope.launch {
            try {
                repository.config.collect { incoming ->
                    val sanitized = incoming.sanitized()
                    currentConfig = sanitized
                    events.trySend(Event.ConfigChanged(sanitized))
                    if (!configReady.isCompleted) configReady.complete(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Settings observer stopped (${e::class.simpleName})")
                if (!configReady.isCompleted) configReady.complete(Unit)
            }
        }
        scope.launch { consume() }
        scope.launch { observeNowPlaying() }
        scope.launch { observeControlState() }
        scope.launch { observeSimpleMediaState() }
    }

    private suspend fun observeNowPlaying() {
        mediaPlayerHandler.nowPlayingState
            .mapNotNull { it.songEntity }
            .distinctUntilChangedBy { it.videoId }
            .collect { song ->
                onTrackStarted(
                    song = song,
                    positionMs = currentPosition(),
                    speed = currentSpeed(),
                    isPlaying = isPlaying(),
                    replay = false,
                )
            }
    }

    private suspend fun observeControlState() {
        mediaPlayerHandler.controlState.collect { state ->
            onPlayingChanged(
                isPlaying = state.isPlaying,
                positionMs = currentPosition(),
                durationMs = currentDuration(),
                speed = currentSpeed(),
            )
        }
    }

    private suspend fun observeSimpleMediaState() {
        mediaPlayerHandler.simpleMediaState.collect { state ->
            when (state) {
                is SimpleMediaState.Initial ->
                    onStopped(currentPosition(), currentDuration(), currentSpeed())
                is SimpleMediaState.Ended ->
                    onCompleted(currentPosition(), currentDuration(), currentSpeed())
                is SimpleMediaState.Progress ->
                    onProgress(
                        positionMs = state.progress.coerceAtLeast(0L),
                        durationMs = currentDuration(),
                        isPlaying = isPlaying(),
                        speed = currentSpeed(),
                    )
                is SimpleMediaState.Ready,
                is SimpleMediaState.Loading,
                is SimpleMediaState.Buffering -> Unit
            }
        }
    }

    private fun currentPosition(): Long = runCatching { mediaPlayerHandler.player.currentPosition }.getOrDefault(0L)

    private fun currentDuration(): Long = runCatching { mediaPlayerHandler.player.duration }.getOrDefault(0L)

    private fun currentSpeed(): Float =
        runCatching { mediaPlayerHandler.player.playbackParameters.speed }.getOrDefault(1f).takeIf { it.isFinite() && it > 0f } ?: 1f

    private fun isPlaying(): Boolean =
        runCatching { mediaPlayerHandler.controlState.value.isPlaying || mediaPlayerHandler.player.isPlaying }.getOrDefault(false)

    /** Called when the player moves to a new media item. */
    private fun onTrackStarted(
        song: SongEntity,
        positionMs: Long = 0L,
        speed: Float = 1f,
        isPlaying: Boolean = true,
        replay: Boolean = false,
    ) {
        if (closed) return
        val track =
            CustomPlaybackTrackData(
                title = song.title,
                artist = song.artistName?.joinToString(", ")?.takeIf { it.isNotBlank() },
                album = song.albumName?.takeIf { it.isNotBlank() },
                artworkUrl = song.thumbnails?.takeIf { it.isNotBlank() },
                durationMs = song.durationSeconds.takeIf { it > 0 }?.toLong()?.times(1000L),
                trackId = song.videoId.takeIf { it.isNotBlank() },
            )
        events.trySend(
            Event.TrackStarted(
                track = track,
                trackKey = song.videoId,
                positionMs = positionMs.coerceAtLeast(0L),
                speed = speed,
                isPlaying = isPlaying,
                replay = replay,
            ),
        )
    }

    private fun onPlayingChanged(
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        if (closed) return
        events.trySend(Event.PlayingChanged(isPlaying, positionMs.coerceAtLeast(0L), durationMs, speed))
    }

    /**
     * Called from the existing player progress flow. The fast path only reads a few volatile fields
     * and allocates an event once per update interval, so the 50 ms UI tick stays cheap.
     */
    @OptIn(ExperimentalTime::class)
    private fun onProgress(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        speed: Float,
    ) {
        if (closed) return
        val snapshot = currentConfig
        if (!snapshot.enabled || snapshot.endpoint.isBlank()) return
        val now = nowMs()
        val intervalMs = snapshot.updateIntervalSeconds.coerceAtLeast(1) * 1000L
        val positionChanged = positionMs != lastObservedPositionMs
        lastObservedPositionMs = positionMs
        // Paused progress emissions only happen after a seek, so let those through immediately
        // while regular playing ticks stay throttled to the configured interval.
        if (isPlaying && now - lastProgressOfferAtMs < intervalMs) return
        if (!isPlaying && !positionChanged) return
        lastProgressOfferAtMs = now
        events.trySend(Event.Progress(positionMs.coerceAtLeast(0L), durationMs, speed, isPlaying))
    }

    private fun onCompleted(
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        if (closed) return
        events.trySend(Event.Completed(positionMs.coerceAtLeast(0L), durationMs, speed))
    }

    private fun onStopped(
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        if (closed) return
        events.trySend(Event.Stopped(positionMs.coerceAtLeast(0L), durationMs, speed))
    }

    fun close() {
        if (closed) return
        closed = true
        events.close()
        scope.cancel()
    }

    private suspend fun consume() {
        configReady.await()
        // Apply the initial stored configuration before any player events queued during startup.
        config = currentConfig
        for (event in events) {
            try {
                handleEvent(event)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Event handling failed (${e::class.simpleName})")
            }
        }
    }

    private suspend fun handleEvent(event: Event) {
        when (event) {
            is Event.ConfigChanged -> handleConfigChanged(event.config)
            is Event.TrackStarted -> handleTrackStarted(event)
            is Event.PlayingChanged -> handlePlayingChanged(event)
            is Event.Progress -> {
                updateTrackDuration(event.durationMs)
                lastPositionMs = event.positionMs
                lastSpeed = sanitizeSpeed(event.speed)
                if (playbackState == "completed" || playbackState == "stopped") {
                    if (!event.isPlaying) return
                    replayCurrentTrack(event.positionMs, event.speed)
                    return
                }
                sendPositionIfDue(event.positionMs, event.speed)
            }

            Event.FlushPause -> {
                if (playbackState == "paused" && currentTrack != null) {
                    if (sendEvent("pause", lastPositionMs, lastSpeed)) pauseAnnounced = true
                }
            }

            is Event.Completed -> {
                updateTrackDuration(event.durationMs)
                lastPositionMs = event.positionMs
                lastSpeed = sanitizeSpeed(event.speed)
                cancelPendingPause()
                if (currentTrack == null || playbackState == "completed") return
                playbackState = "completed"
                pauseAnnounced = false
                sendEvent("completion", event.positionMs, event.speed)
            }

            is Event.Stopped -> {
                updateTrackDuration(event.durationMs)
                lastPositionMs = event.positionMs
                lastSpeed = sanitizeSpeed(event.speed)
                cancelPendingPause()
                if (currentTrack == null) return
                if (playbackState == "stopped" || playbackState == "completed") return
                playbackState = "stopped"
                pauseAnnounced = false
                sendEvent("stop", event.positionMs, event.speed)
            }
        }
    }

    private fun handleConfigChanged(incoming: CustomPlaybackApiConfig) {
        val changed = config != incoming
        if (!changed) return
        config = incoming
        // A request started under the old configuration must not keep using it, and turning the
        // feature off has to stop both in-flight and queued requests right away.
        cancelActiveSends()
        cancelPendingPause()
        pauseAnnounced = false
        lastFingerprint = null
        lastPositionSentAtMs = 0L
    }

    private fun handleTrackStarted(event: Event.TrackStarted) {
        val previousKey = currentTrackKey
        val eventName =
            when {
                event.replay && previousKey == event.trackKey -> "track_start"
                previousKey == null -> "track_start"
                previousKey == event.trackKey &&
                    (playbackState == "stopped" || playbackState == "completed") -> "track_start"
                previousKey == event.trackKey -> return
                else -> "track_change"
            }
        // A pending request belongs to the track that just ended; it must not land after the new
        // track's event or hold the old track's event queue open.
        cancelActiveSends()
        cancelPendingPause()
        currentTrack = event.track
        currentTrackKey = event.trackKey
        playbackState = if (event.isPlaying) "playing" else "paused"
        pauseAnnounced = false
        lastPositionMs = event.positionMs
        lastSpeed = sanitizeSpeed(event.speed)
        lastFingerprint = null
        val now = nowMs()
        lastPositionSentAtMs = now
        lastProgressOfferAtMs = now
        sendEvent(eventName, event.positionMs, event.speed)
    }

    private fun handlePlayingChanged(event: Event.PlayingChanged) {
        updateTrackDuration(event.durationMs)
        lastPositionMs = event.positionMs
        lastSpeed = sanitizeSpeed(event.speed)
        if (event.isPlaying) {
            cancelPendingPause()
            val previous = playbackState
            playbackState = "playing"
            if (previous == "completed" || previous == "stopped") {
                replayCurrentTrack(event.positionMs, event.speed)
                return
            }
            if (previous == "paused" && pauseAnnounced && currentTrack != null) {
                sendEvent("resume", event.positionMs, event.speed)
            }
            pauseAnnounced = false
            return
        }
        if (currentTrack == null) return
        if (playbackState == "completed" || playbackState == "stopped" || playbackState == "paused") return
        playbackState = "paused"
        // ExoPlayer/AVPlayer announce the end of a track and the playing=false change in quick
        // succession. Waiting briefly lets completion (or a stop / next track) supersede the pause
        // instead of sending a pause that never really happened.
        cancelPendingPause()
        pendingPauseJob =
            scope.launch {
                delay(PAUSE_DEBOUNCE_MS)
                events.trySend(Event.FlushPause)
            }
    }

    private fun replayCurrentTrack(
        positionMs: Long,
        speed: Float,
    ) {
        val track = currentTrack ?: return
        val key = currentTrackKey ?: track.trackId.orEmpty()
        handleTrackStarted(
            Event.TrackStarted(
                track = track,
                trackKey = key,
                positionMs = positionMs.coerceAtLeast(0L),
                speed = speed,
                isPlaying = true,
                replay = true,
            ),
        )
    }

    private fun sendPositionIfDue(
        positionMs: Long,
        speed: Float,
    ) {
        val snapshot = config
        if (!snapshot.enabled || snapshot.endpoint.isBlank() || currentTrack == null) return
        val now = nowMs()
        val intervalMs = snapshot.updateIntervalSeconds.coerceAtLeast(1) * 1000L
        if (lastPositionSentAtMs != 0L && now - lastPositionSentAtMs < intervalMs) return
        lastPositionSentAtMs = now
        sendEvent("position_change", positionMs, speed)
    }

    private fun sendEvent(
        event: String,
        positionMs: Long?,
        speed: Float?,
    ): Boolean {
        val snapshot = config
        if (!snapshot.enabled || snapshot.endpoint.isBlank()) return false
        val isPositionChange = event == "position_change"
        activeSendJobs.removeAll { it.isCompleted }
        // Do not queue position updates behind a slow request; the next interval will try again.
        if (isPositionChange && activeSendJobs.any { it.isActive }) return false

        val track = currentTrack
        val data =
            CustomPlaybackPayloadData(
                event = event,
                track = track,
                playback =
                    CustomPlaybackPlaybackData(
                        state = playbackState,
                        positionMs = positionMs ?: lastPositionMs,
                        speed = (speed?.let(::sanitizeSpeed)) ?: lastSpeed,
                    ),
                source = SIMPMUSIC_SOURCE_NAME,
                device =
                    CustomPlaybackDeviceData(
                        platform = appIdentity.platform,
                        appVersion = appIdentity.versionName,
                        appId = appIdentity.applicationId,
                    ),
            )
        val payload = buildCustomPlaybackPayload(snapshot, data)
        val fingerprint = payload.filterKeys { it != "timestamp" }.toString()
        if (fingerprint == lastFingerprint) return false
        lastFingerprint = fingerprint

        val job =
            scope.launch {
                try {
                    sendMutex.withLock {
                        val result = sendCustomPlaybackPayload(snapshot, payload)
                        if (result.success) {
                            Logger.d(TAG, "Event '$event' delivered (${result.statusCode})")
                        } else {
                            // Safe result text only: never includes the endpoint query or headers.
                            Logger.w(TAG, "Event '$event' failed (${result.message})")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "Event '$event' failed (${e::class.simpleName})")
                }
            }
        activeSendJobs.add(job)
        return true
    }

    private fun updateTrackDuration(durationMs: Long) {
        if (durationMs <= 0) return
        val track = currentTrack ?: return
        val existing = track.durationMs
        if (existing == null || existing <= 0) {
            currentTrack = track.copy(durationMs = durationMs)
        }
    }

    private fun cancelPendingPause() {
        pendingPauseJob?.cancel()
        pendingPauseJob = null
    }

    private fun cancelActiveSends() {
        activeSendJobs.forEach { it.cancel() }
        activeSendJobs.clear()
    }

    private fun sanitizeSpeed(speed: Float): Float = speed.takeIf { it.isFinite() && it > 0f } ?: 1f

    @OptIn(ExperimentalTime::class)
    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    private companion object {
        const val PAUSE_DEBOUNCE_MS = 300L
    }
}
