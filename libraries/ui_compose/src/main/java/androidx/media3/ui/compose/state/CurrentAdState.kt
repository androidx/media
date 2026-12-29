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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.awaitCancellation

/**
 * Remembers the value of [CurrentAdState] created based on the passed [Player] and launches a
 * coroutine to listen to [Player's][Player] changes. If the [Player] instance changes between
 * compositions, produces and remembers a new value.
 *
 * @param player The [Player] whose current ad playback state to observe.
 * @return The remembered [CurrentAdState] instance.
 */
@UnstableApi
@Composable
fun rememberCurrentAdState(player: Player?): CurrentAdState {
  val currentAdState = remember(player) { CurrentAdState(player) }
  LaunchedEffect(currentAdState) { currentAdState.observe() }
  return currentAdState
}

/**
 * State holder that observes a [Player] and exposes reactive metadata for the currently playing ad,
 * including whether an ad is playing, its position within the current ad group, and any
 * [AdPlaybackState.SkipInfo] carried in the timeline.
 *
 * When no ad is playing (or when [Player.COMMAND_GET_CURRENT_MEDIA_ITEM] is unavailable), all
 * properties reset to their default unset values.
 *
 * For ticking ad playback progress (such as countdown text or an ad progress bar), compose
 * [rememberProgressStateWithTickInterval] or [rememberProgressStateWithTickCount] inside an `if
 * (currentAdState.isPlayingAd)` block so polling matches the UI element's granularity and runs only
 * while an ad is active.
 *
 * In most cases, this will be created via [rememberCurrentAdState].
 *
 * @param player The [Player] whose current ad playback state to observe.
 */
@Stable
@UnstableApi
class CurrentAdState(player: Player?) {
  /** Whether the player is currently playing an ad. */
  var isPlayingAd: Boolean by mutableStateOf(false)
    private set

  /** The index of the ad group currently being played, or [C.INDEX_UNSET] if no ad is playing. */
  var adGroupIndex: Int by mutableIntStateOf(C.INDEX_UNSET)
    private set

  /**
   * The zero-based index of the current ad within its ad group, or [C.INDEX_UNSET] if no ad is
   * playing.
   */
  var adIndexInAdGroup: Int by mutableIntStateOf(C.INDEX_UNSET)
    private set

  /**
   * The total number of ads in the current ad group, or [C.LENGTH_UNSET] if no ad is playing,
   * [Player.COMMAND_GET_TIMELINE] is unavailable, or the count is unknown.
   */
  var adCountInAdGroup: Int by mutableIntStateOf(C.LENGTH_UNSET)
    private set

  /**
   * The [AdPlaybackState.SkipInfo] for the current ad from the timeline's [AdPlaybackState] (note
   * that its skip offset and duration fields are in microseconds), or `null` if no ad is playing,
   * [Player.COMMAND_GET_TIMELINE] is unavailable, or the ad has no skip information.
   */
  var skipInfo: AdPlaybackState.SkipInfo? by mutableStateOf(null)
    private set

  private val scratchPeriod = Timeline.Period()

  private val playerStateObserver: PlayerStateObserver? =
    player?.observeState(
      Player.EVENT_POSITION_DISCONTINUITY,
      Player.EVENT_MEDIA_ITEM_TRANSITION,
      Player.EVENT_TIMELINE_CHANGED,
      Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
      stateUpdater = ::updateAdState,
    )

  /**
   * Subscribes to updates from [Player.Events] to update the current ad state.
   *
   * This method listens to the following events:
   * * [Player.EVENT_POSITION_DISCONTINUITY]
   * * [Player.EVENT_MEDIA_ITEM_TRANSITION]
   * * [Player.EVENT_TIMELINE_CHANGED]
   * * [Player.EVENT_AVAILABLE_COMMANDS_CHANGED]
   *
   * @return Nothing This function never returns normally. It will either continue indefinitely or
   *   terminate due to an exception or cancellation, also when the player is `null`.
   */
  suspend fun observe(): Nothing = (playerStateObserver ?: awaitCancellation()).observe()

  private fun updateAdState(player: Player) {
    // Only use locals in calculations and never read the state back, because the first update runs
    // during composition (from remember) where state reads would subscribe the caller to
    // unnecessary recompositions.
    val playingAd =
      player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) && player.isPlayingAd
    if (!playingAd) {
      isPlayingAd = false
      adGroupIndex = C.INDEX_UNSET
      adIndexInAdGroup = C.INDEX_UNSET
      adCountInAdGroup = C.LENGTH_UNSET
      skipInfo = null
      return
    }

    val groupIndex = player.currentAdGroupIndex
    val indexInGroup = player.currentAdIndexInAdGroup
    var countInGroup = C.LENGTH_UNSET
    var currentSkipInfo: AdPlaybackState.SkipInfo? = null
    if (player.isCommandAvailable(Player.COMMAND_GET_TIMELINE)) {
      val timeline = player.currentTimeline
      if (!timeline.isEmpty) {
        timeline.getPeriod(player.currentPeriodIndex, scratchPeriod)
        if (groupIndex in 0 until scratchPeriod.adGroupCount) {
          val adGroup = scratchPeriod.adPlaybackState.getAdGroup(groupIndex)
          countInGroup = adGroup.count
          if (indexInGroup in adGroup.skipInfos.indices) {
            currentSkipInfo = adGroup.skipInfos[indexInGroup]
          }
        }
      }
    }

    isPlayingAd = true
    adGroupIndex = groupIndex
    adIndexInAdGroup = indexInGroup
    adCountInAdGroup = countInGroup
    skipInfo = currentSkipInfo
  }
}
