/*
 * Copyright 2025 The Android Open Source Project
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
import androidx.collection.LongList
import androidx.collection.emptyLongList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation

/**
 * Remember the value of [ProgressStateWithTickCount] created based on the passed [Player] and
 * launch a coroutine to listen to [Player's][Player] changes. If the [Player] instance changes
 * between compositions, produce and remember a new value.
 *
 * [ProgressStateWithTickCount] is a state holder optimised for updates according to the discrete
 * number of ticks that make up the full progress. Non-textual UI components are limited in how much
 * progress they can show by their screen representation, such as the number of pixels. In this
 * case, it is more important to track progress in ticks/steps that correspond to a visible "jump"
 * rather than a particular real time or media time frequency. Make sure to tune the
 * [totalTickCount] value for the shape of the composable that is consuming this state. This will
 * help you keep the recomposition count low, since the updates will be triggered at the frequency
 * that matches the needs of the UI.
 *
 * @param player The player whose progress to observe.
 * @param totalTickCount If strictly greater than 0, specifies the amounts of discrete values,
 *   evenly distributed across the whole duration of the current media item. If 0,
 *   [ProgressStateWithTickCount.currentPositionProgress] and
 *   [ProgressStateWithTickCount.bufferedPositionProgress] will remain 0 until this value becomes
 *   positive. Must not be negative.
 * @param scope Coroutine scope whose context is used to launch the progress update job. When scoped
 *   to some UI element, the scope of the Composable will ensure the job is cancelled when the
 *   element is disposed.
 * @return The remembered [ProgressStateWithTickCount] instance.
 */
@UnstableApi
@Composable
fun rememberProgressStateWithTickCount(
  player: Player?,
  @IntRange(from = 0) totalTickCount: Int = 0,
  scope: CoroutineScope = rememberCoroutineScope(),
): ProgressStateWithTickCount {
  val progressState = remember(player) { ProgressStateWithTickCount(player, totalTickCount, scope) }
  LaunchedEffect(player) { progressState.observe() }
  LaunchedEffect(totalTickCount) { progressState.updateTotalTickCount(totalTickCount) }
  return progressState
}

/**
 * State that aims to hold accurate progress information (position, bufferedPosition, duration) that
 * is required for a UI component representing a non-textual progress indicator, e.g. circular or
 * linear. Such components are limited in how much progress they can show by their screen
 * representation, such as the number of pixels. In this case, it is more important to track
 * progress that can correspond to a visual jump rather than a particular media clock frequency.
 *
 * In most cases, this will be created via [rememberProgressStateWithTickCount].
 *
 * @param player The player whose progress to observe.
 * @param totalTickCount If strictly greater than 0, specifies the amounts of discrete values,
 *   evenly distributed across the whole duration of the current media item. If 0,
 *   [currentPositionProgress] and [bufferedPositionProgress] will remain 0 until this value becomes
 *   positive. Must not be negative.
 * @param scope Coroutine scope whose context is used to launch the progress update job. When scoped
 *   to some UI element, the scope of the Composable will ensure the job is cancelled when the
 *   element is disposed.
 * @property[currentPositionProgress] The progress of the current content of the Player as
 *   represented by [Player.getCurrentPosition]. The values range from 0.0 (represents no progress)
 *   and 1.0 (represents full progress and reaching [Player.getDuration]). Values outside of this
 *   range are coerced into the range. Values are rounded to the nearest multiple of
 *   1/totalTickCount. For live streams with a sliding window, the position is relative to a
 *   smoothly advancing window start, so that it does not jump whenever the live window is updated.
 * @property[bufferedPositionProgress] An estimate of the progress in the current content or ad up
 *   to which data is buffered as represented by [Player.getBufferedPosition]. The values range from
 *   0.0 (represents no progress) and 1.0 (represents full progress and reaching
 *   [Player.getDuration]). Values outside of this range are coerced into the range. Values are
 *   rounded to the nearest multiple of 1/totalTickCount. Smoothed for live streams in the same way
 *   as [currentPositionProgress].
 * @property[durationMs] The duration of the current content or ad in milliseconds, matches
 *   [Player.getDuration].
 * @property[originalDurationMs] The duration of the current media item in milliseconds before any
 *   clipping of its start or end. Equal to [durationMs] if the media item isn't clipped, its
 *   original duration isn't known, it has multiple periods, or an ad is playing.
 * @property[isLive] Whether the currently playing item is a live stream. Always `false` while an ad
 *   is playing.
 * @property[liveOffsetMs] The offset of the current playback position from the live edge in
 *   milliseconds, or [C.TIME_UNSET] if the current media item isn't live or the offset is unknown.
 * @property[targetLiveOffsetMs] The target live offset in milliseconds if configured. Otherwise,
 *   the offset of the default position, measured in the same way as [liveOffsetMs] if the window
 *   start time is known, or from the end of the window if not. [C.TIME_UNSET] if unknown or not a
 *   live stream.
 * @property[seekToDefaultPositionEnabled] Whether seeking to the default position is enabled, i.e.,
 *   [Player.COMMAND_SEEK_TO_DEFAULT_POSITION] is available.
 * @property[unplayedAdGroupPositionsMs] The positions in milliseconds of the ad groups in the
 *   current media item that still have ads to play, in ascending order, for example to show markers
 *   on a progress bar where ads will play. Empty if the current media item has no such ad groups or
 *   its duration is unknown, while an ad is playing (because [durationMs] is then the duration of
 *   the ad) and for live streams.
 * @property[playedAdGroupPositionsMs] The positions in milliseconds of the ad groups in the current
 *   media item whose ads have all been played, skipped or failed, in ascending order. Empty in the
 *   same cases as [unplayedAdGroupPositionsMs].
 */
@Stable
@UnstableApi
class ProgressStateWithTickCount(
  private val player: Player?,
  @IntRange(from = 0) private var totalTickCount: Int = 0,
  scope: CoroutineScope,
) {
  var currentPositionProgress by mutableFloatStateOf(0f)
    private set

  var bufferedPositionProgress by mutableFloatStateOf(0f)
    private set

  var durationMs by mutableLongStateOf(C.TIME_UNSET)
    private set

  var originalDurationMs by mutableLongStateOf(C.TIME_UNSET)
    private set

  var isLive: Boolean by mutableStateOf(false)
    private set

  var liveOffsetMs by mutableLongStateOf(C.TIME_UNSET)
    private set

  var targetLiveOffsetMs by mutableLongStateOf(C.TIME_UNSET)
    private set

  /**
   * Whether the user is allowed to change the progress of the player, for example by dragging or
   * tapping a slider on the UI side or programmatically calling [updateCurrentPositionProgress].
   *
   * This value is derived from the underlying [Player] state. It will be `true` only if
   * [Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM] is available and the duration of the current media
   * item is known and strictly positive.
   */
  var changingProgressEnabled by mutableStateOf(false)
    private set

  var seekToDefaultPositionEnabled: Boolean by mutableStateOf(false)
    private set

  var unplayedAdGroupPositionsMs: LongList by mutableStateOf(emptyLongList())
    private set

  var playedAdGroupPositionsMs: LongList by mutableStateOf(emptyLongList())
    private set

  private val window = Timeline.Window()
  private val period = Timeline.Period()
  private var adGroupPositionsTimeline: Timeline? = null
  private var adGroupPositionsMediaItemIndex = C.INDEX_UNSET

  private val updateJob = player?.let {
    ProgressStateJob(
      player = it,
      scope = scope,
      nextMediaTickMsSupplier = { nextMediaWakeUpPositionMs(player = it) },
      shouldScheduleTask = {
        isReadyOrBuffering(player = it) &&
          canCalculateTicks(totalTickCount, getDurationMsOrDefault(player = it))
      },
      scheduledTask = { updateProgress(player = it) },
    )
  }

  /**
   * Dynamically set [totalTickCount] to another value with the change taking effect immediately,
   * leading to a change of position progress polling interval.
   */
  fun updateTotalTickCount(newTotalTickCount: Int) {
    if (totalTickCount != newTotalTickCount) {
      totalTickCount = newTotalTickCount
      updateJob?.cancelPendingUpdatesAndMaybeRelaunch()
    }
  }

  /**
   * Moves the player to a position represented by [progress] which is a value between 0..1,
   * effectively updating [currentPositionProgress].
   *
   * This method does nothing if [Player.duration] is unknown or unset or if
   * [Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM] is not available.
   */
  fun updateCurrentPositionProgress(progress: Float) {
    val player = player ?: return
    if (durationMs > 0L && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
      player.seekTo((progress * durationMs).toLong())
    }
  }

  /** Converts a progress value (0.0 to 1.0) to a position in the current media in milliseconds. */
  fun progressToPosition(progress: Float): Long =
    if (durationMs > 0) (progress * durationMs).toLong() else 0L

  /**
   * Seeks to the default position associated with the current media item. For live streams, this
   * will typically be the live edge.
   *
   * This method does nothing if [Player.COMMAND_SEEK_TO_DEFAULT_POSITION] is not available.
   */
  fun seekToDefaultPosition() {
    val player = player ?: return
    if (player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
      player.seekToDefaultPosition()
    }
  }

  init {
    require(totalTickCount >= 0)
    player?.let { updateProgress(it) }
  }

  /**
   * Subscribes to updates from [Player.Events] to track changes of progress-related information in
   * an asynchronous way.
   *
   * @return Nothing This function never returns normally. It will either continue indefinitely or
   *   terminate due to an exception or cancellation, also when the player is `null`.
   */
  suspend fun observe(): Nothing = (updateJob ?: awaitCancellation()).observeProgress()

  private fun nextMediaWakeUpPositionMs(player: Player): Long {
    check(totalTickCount != 0)
    check(durationMs > 0)
    val currentPositionTick =
      getPositionTick(getCurrentPositionMsOrDefault(player), durationMs, totalTickCount)
    val nextTickIndex = currentPositionTick + 1
    val midInterval = durationMs / (2 * totalTickCount)
    return (nextTickIndex * durationMs) / totalTickCount - midInterval
  }

  private fun updateProgress(player: Player) {
    // Only use locals in the calculations and never read the state back, because the first update
    // runs during composition (from remember) where state reads would subscribe the caller to
    // unnecessary recompositions.
    val currentIsLive =
      player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
        player.isCurrentMediaItemLive &&
        !player.isPlayingAd
    val currentDurationMs = getDurationMsOrDefault(player)
    val newPositionMs: Long
    val newBufferedPositionMs: Long
    if (currentIsLive) {
      val currentWindow = getWindowOrNull(player, window)
      newPositionMs =
        updateJob?.getSmoothedLivePositionMs(currentWindow, currentDurationMs)
          ?: getCurrentPositionMsOrDefault(player)
      newBufferedPositionMs =
        updateJob?.getSmoothedLiveBufferedPositionMs(currentWindow, currentDurationMs)
          ?: getBufferedPositionMsOrDefault(player)
      liveOffsetMs = player.currentLiveOffset
      targetLiveOffsetMs = getTargetLiveOffsetMsOrDefault(currentWindow)
    } else {
      newPositionMs = getCurrentPositionMsOrDefault(player)
      newBufferedPositionMs = getBufferedPositionMsOrDefault(player)
      liveOffsetMs = C.TIME_UNSET
      targetLiveOffsetMs = C.TIME_UNSET
    }

    isLive = currentIsLive
    currentPositionProgress = positionToProgress(newPositionMs, currentDurationMs, totalTickCount)
    bufferedPositionProgress =
      positionToProgress(newBufferedPositionMs, currentDurationMs, totalTickCount)
    changingProgressEnabled =
      player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && currentDurationMs > 0
    seekToDefaultPositionEnabled =
      player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
    durationMs = currentDurationMs
    originalDurationMs = getOriginalDurationMsOrDefault(player, window, period)
    updateAdGroupPositions(player, currentIsLive)
  }

  private fun updateAdGroupPositions(player: Player, isLive: Boolean) {
    val canReadAdGroups =
      !isLive &&
        player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
        player.isCommandAvailable(Player.COMMAND_GET_TIMELINE) &&
        !player.isPlayingAd
    val timeline = if (canReadAdGroups) player.currentTimeline.takeUnless { it.isEmpty } else null
    val mediaItemIndex = if (timeline != null) player.currentMediaItemIndex else C.INDEX_UNSET
    // Timelines are immutable, so only recalculate the positions when the timeline or the current
    // media item changes, rather than on every progress update.
    if (timeline === adGroupPositionsTimeline && mediaItemIndex == adGroupPositionsMediaItemIndex) {
      return
    }
    val positions =
      if (timeline != null) {
        getAdGroupPositions(timeline, mediaItemIndex, window, period)
      } else {
        AdGroupPositions.EMPTY
      }
    adGroupPositionsTimeline = timeline
    adGroupPositionsMediaItemIndex = mediaItemIndex
    unplayedAdGroupPositionsMs = positions.unplayedPositionsMs
    playedAdGroupPositionsMs = positions.playedPositionsMs
  }

  private fun getPositionTick(position: Long, duration: Long, totalTickCount: Int): Int {
    // 1. accounting for player position estimation jitter with 10ms correction/990ms rounding
    // 2. rounding from half an interval (unlike the stopwatch nature of ProgressStateWithInterval
    // where rounding only happened at the tick plus jitter). Round up the pixel half way through.
    val midInterval = duration / (2 * totalTickCount)
    return ((position + POSITION_CORRECTION_OFFSET_MS + midInterval) * totalTickCount / duration)
      .toInt()
      .coerceIn(0, totalTickCount)
  }

  private fun positionToProgress(positionMs: Long, durationMs: Long, totalTickCount: Int): Float {
    if (!canCalculateTicks(totalTickCount, durationMs)) {
      return 0f
    }
    val tickIndex = getPositionTick(positionMs, durationMs, totalTickCount)
    return tickIndex.toFloat() / totalTickCount
  }

  private fun canCalculateTicks(totalTickCount: Int, durationMs: Long): Boolean =
    totalTickCount != 0 && durationMs > 0L
}

private const val POSITION_CORRECTION_OFFSET_MS = 10
