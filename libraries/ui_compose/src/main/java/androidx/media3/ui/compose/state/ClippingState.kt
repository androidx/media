/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.media3.ui.compose.state

import androidx.annotation.IntRange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import kotlinx.coroutines.awaitCancellation

/**
 * Remembers the value of [ClippingState] created based on the passed [Player] and launches a
 * coroutine to listen to [Player] changes. If the [Player] instance changes between compositions, a
 * new value is produced and remembered.
 *
 * @param player The [Player] to observe and clip, or `null`.
 * @return A [ClippingState] instance holding the current observed clipping state.
 * @see ClippingState
 */
@UnstableApi
@Composable
fun rememberClippingState(player: Player?): ClippingState {
  val clippingState = remember(player) { ClippingState(player) }
  LaunchedEffect(player) { clippingState.observe() }
  return clippingState
}

/**
 * A state holder that observes the effective clipping window of a [Player]'s current media item as
 * Compose state and forwards clipping updates to the [Player].
 *
 * Following unidirectional data flow, [updateClippingRange] and [clearClipping] only dispatch
 * [Player.replaceMediaItem] to the underlying [Player] and never modify local state directly.
 * [startPositionMs], [endPositionMs], [originalDurationMs], and [isClipped] are derived exclusively
 * from the player's current [Timeline], so clipping updates that are unsupported or ignored by the
 * player are not masked.
 *
 * Clipping positions are truncated to milliseconds and [isClipped] is derived from them, so
 * [startPositionMs] is `0` if the clip starts within the first millisecond, and [endPositionMs] is
 * [C.TIME_END_OF_SOURCE] if the clip end truncates to [originalDurationMs]. Positions are relative
 * to the start of the current media item's period. If the unclipped window of the media item
 * doesn't start at the start of its period, this offset is included in [startPositionMs] and the
 * media item is reported as clipped, while [updateClippingRange] positions are relative to the
 * start of the unclipped window.
 *
 * For in-place clipping updates on `ExoPlayer`, configure `DefaultMediaSourceFactory` with
 * `DefaultMediaSourceFactory.setAlwaysWrapInClippingMediaSource(true)` and
 * `DefaultMediaSourceFactory.setEnableClippingInMediaPeriod(true)`.
 *
 * @param player The [Player] to observe and clip, or `null`.
 * @property isEnabled Whether [updateClippingRange] can clip the current media item: the [Player]
 *   is non-null, advertises [Player.COMMAND_GET_CURRENT_MEDIA_ITEM], [Player.COMMAND_GET_TIMELINE],
 *   and [Player.COMMAND_CHANGE_MEDIA_ITEMS], is not playing an ad, and its current media item is a
 *   seekable, non-live, single-period item with a known duration that isn't a placeholder.
 * @property originalDurationMs The duration of the current media item in milliseconds before any
 *   clipping of its start or end, or [C.TIME_UNSET] if it's unknown, there is no current media
 *   item, an ad is playing, or the current media item is live or has multiple periods.
 * @property startPositionMs The effective clip start position in the original media in
 *   milliseconds, or `0` if the current media item isn't clipped at the start or its clipping is
 *   unknown.
 * @property endPositionMs The effective clip end position in the original media in milliseconds, or
 *   [C.TIME_END_OF_SOURCE] if the current media item isn't clipped at the end or its clipping is
 *   unknown.
 * @property isClipped Whether the effective window of the current media item is clipped at the
 *   start or end.
 */
@Stable
@UnstableApi
class ClippingState(private val player: Player?) {

  var isEnabled: Boolean by mutableStateOf(false)
    private set

  var originalDurationMs: Long by mutableLongStateOf(C.TIME_UNSET)
    private set

  var startPositionMs: Long by mutableLongStateOf(0L)
    private set

  var endPositionMs: Long by mutableLongStateOf(C.TIME_END_OF_SOURCE)
    private set

  var isClipped: Boolean by mutableStateOf(false)
    private set

  private val window = Timeline.Window()
  private val period = Timeline.Period()

  private val playerStateObserver: PlayerStateObserver? =
    player?.observeState(
      Player.EVENT_TIMELINE_CHANGED,
      Player.EVENT_MEDIA_ITEM_TRANSITION,
      Player.EVENT_POSITION_DISCONTINUITY,
      Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
    ) {
      updateState(it)
    }

  /**
   * Replaces the current media item on the [Player] with a copy clipped to `[startPositionMs,
   * endPositionMs]`, or with [MediaItem.ClippingConfiguration.UNSET] when the range covers the
   * entire media. Other properties of the current media item's [MediaItem.ClippingConfiguration]
   * are reset to their defaults.
   *
   * An [endPositionMs] at or past [originalDurationMs] is normalized to [C.TIME_END_OF_SOURCE] so
   * sub-millisecond tails are not clipped.
   *
   * This method does not mutate local state; observed properties update when the [Player] emits a
   * refreshed [Timeline]. Does nothing if the [Player]'s current media item can't be clipped (see
   * [isEnabled]) or already has the resulting [MediaItem.ClippingConfiguration].
   *
   * @param startPositionMs The start position in milliseconds.
   * @param endPositionMs The end position in milliseconds, or [C.TIME_END_OF_SOURCE] to avoid
   *   clipping the end.
   * @throws IllegalArgumentException If [startPositionMs] is negative, or if [endPositionMs] is
   *   less than [startPositionMs] and not [C.TIME_END_OF_SOURCE].
   */
  fun updateClippingRange(
    @IntRange(from = 0) startPositionMs: Long = 0L,
    endPositionMs: Long = C.TIME_END_OF_SOURCE,
  ) {
    require(startPositionMs >= 0L) { "startPositionMs must be non-negative: $startPositionMs" }
    require(endPositionMs == C.TIME_END_OF_SOURCE || endPositionMs >= startPositionMs) {
      "endPositionMs ($endPositionMs) must be >= startPositionMs ($startPositionMs)"
    }
    val player = player ?: return
    val originalDurationUs = loadCurrentWindowAndPeriod(player)
    if (originalDurationUs == C.TIME_UNSET || !canClipLoadedWindow(player)) {
      return
    }
    val normalizedEndPositionMs =
      if (
        endPositionMs == C.TIME_END_OF_SOURCE || endPositionMs >= Util.usToMs(originalDurationUs)
      ) {
        C.TIME_END_OF_SOURCE
      } else {
        endPositionMs
      }
    val clippingConfiguration =
      if (startPositionMs == 0L && normalizedEndPositionMs == C.TIME_END_OF_SOURCE) {
        MediaItem.ClippingConfiguration.UNSET
      } else {
        MediaItem.ClippingConfiguration.Builder()
          .setStartPositionMs(startPositionMs)
          .setEndPositionMs(normalizedEndPositionMs)
          .build()
      }
    updateClippingConfiguration(player, clippingConfiguration)
  }

  /**
   * Clears clipping on the current media item by applying [MediaItem.ClippingConfiguration.UNSET].
   *
   * Unlike [updateClippingRange], this doesn't depend on [isEnabled], so clipping can also be
   * cleared while the current media item is preparing or from a media item that can't be clipped.
   * Does nothing if [player] is `null`, doesn't advertise [Player.COMMAND_GET_CURRENT_MEDIA_ITEM],
   * [Player.COMMAND_GET_TIMELINE], and [Player.COMMAND_CHANGE_MEDIA_ITEMS], or if the current media
   * item's [MediaItem.ClippingConfiguration] is already [MediaItem.ClippingConfiguration.UNSET].
   */
  fun clearClipping() {
    val player = player ?: return
    if (
      !player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) ||
        !player.isCommandAvailable(Player.COMMAND_GET_TIMELINE) ||
        !player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)
    ) {
      return
    }
    updateClippingConfiguration(player, MediaItem.ClippingConfiguration.UNSET)
  }

  /**
   * Subscribes to updates from [Player.Events] to keep clipping state synchronized with the
   * [Player]'s [Timeline].
   *
   * @return Nothing This function never returns normally. It will either continue indefinitely or
   *   terminate due to an exception or cancellation, also when the player is `null`.
   */
  suspend fun observe(): Nothing = (playerStateObserver ?: awaitCancellation()).observe()

  private fun updateState(player: Player) {
    val originalDurationUs = loadCurrentWindowAndPeriod(player)
    var newStartPositionMs = 0L
    var newEndPositionMs = C.TIME_END_OF_SOURCE
    if (
      originalDurationUs != C.TIME_UNSET &&
        window.durationUs != C.TIME_UNSET &&
        window.positionInFirstPeriodUs >= 0L
    ) {
      val windowStartUs = window.positionInFirstPeriodUs
      newStartPositionMs = Util.usToMs(windowStartUs)
      val windowEndMs = Util.usToMs(windowStartUs + window.durationUs)
      if (windowEndMs < Util.usToMs(originalDurationUs)) {
        newEndPositionMs = windowEndMs
      }
    }

    isEnabled = originalDurationUs != C.TIME_UNSET && canClipLoadedWindow(player)
    originalDurationMs = Util.usToMs(originalDurationUs)
    startPositionMs = newStartPositionMs
    endPositionMs = newEndPositionMs
    isClipped = newStartPositionMs > 0L || newEndPositionMs != C.TIME_END_OF_SOURCE
  }

  /**
   * Loads the window and period of the [player]'s current media item into [window] and [period].
   *
   * @return The duration of the current media item in microseconds before any clipping, or
   *   [C.TIME_UNSET] if it's unknown, there is no current media item, an ad is playing, or the
   *   current media item is live or has multiple periods.
   */
  private fun loadCurrentWindowAndPeriod(player: Player): Long {
    if (
      !player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) ||
        !player.isCommandAvailable(Player.COMMAND_GET_TIMELINE) ||
        player.isPlayingAd
    ) {
      return C.TIME_UNSET
    }
    val timeline = player.currentTimeline
    if (timeline.isEmpty) {
      return C.TIME_UNSET
    }
    timeline.getWindow(player.currentMediaItemIndex, window)
    if (window.firstPeriodIndex != window.lastPeriodIndex || window.isLive) {
      return C.TIME_UNSET
    }
    timeline.getPeriod(window.firstPeriodIndex, period)
    return if (period.originalDurationUs != C.TIME_UNSET) {
      period.originalDurationUs
    } else {
      period.durationUs
    }
  }

  /**
   * Returns whether [Player.replaceMediaItem] can clip the media item loaded by
   * [loadCurrentWindowAndPeriod].
   */
  private fun canClipLoadedWindow(player: Player): Boolean =
    player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) &&
      window.isSeekable &&
      !window.isPlaceholder &&
      window.durationUs != C.TIME_UNSET

  private fun updateClippingConfiguration(
    player: Player,
    clippingConfiguration: MediaItem.ClippingConfiguration,
  ) {
    val currentMediaItem = player.currentMediaItem ?: return
    if (currentMediaItem.clippingConfiguration == clippingConfiguration) {
      return
    }
    player.replaceMediaItem(
      player.currentMediaItemIndex,
      currentMediaItem.buildUpon().setClippingConfiguration(clippingConfiguration).build(),
    )
  }
}
