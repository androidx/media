/*
 * Copyright 2024 The Android Open Source Project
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.awaitCancellation

/**
 * Remember the value of [PlaybackSpeedState] created based on the passed [Player] and launch a
 * coroutine to listen to [Player's][Player] changes. If the [Player] instance changes between
 * compositions, produce and remember a new value.
 */
@UnstableApi
@Composable
fun rememberPlaybackSpeedState(player: Player?): PlaybackSpeedState {
  val playbackSpeedState = remember(player) { PlaybackSpeedState(player) }
  LaunchedEffect(player) { playbackSpeedState.observe() }
  return playbackSpeedState
}

/**
 * State that holds all interactions to correctly deal with a UI component representing a playback
 * speed controller.
 *
 * In most cases, this will be created via [rememberPlaybackSpeedState].
 *
 * @param[player] [Player] object that operates as a state provider.
 * @property[isEnabled] true if [player] is not `null` and [Player.COMMAND_SET_SPEED_AND_PITCH] is
 *   available.
 * @property[playbackSpeed] determined by
 *   [Player.playbackParameters.speed][androidx.media3.common.PlaybackParameters.speed]. Defaults to
 *   `1f` if the [player] is `null`.
 */
@Stable
@UnstableApi
class PlaybackSpeedState(private val player: Player?) {
  var isEnabled by mutableStateOf(false)
    private set

  var playbackSpeed by mutableFloatStateOf(1f)
    private set

  private var isSpeedTemporarilyOverridden = false

  private var originalSpeedBeforeOverride by mutableFloatStateOf(C.RATE_UNSET)

  private val playerStateObserver: PlayerStateObserver? =
    player?.observeState(
      Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
      Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
    ) {
      isEnabled = player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
      playbackSpeed = player.playbackParameters.speed
    }

  /**
   * Updates the playback speed of the [Player] backing this state.
   *
   * This method does nothing if [Player.COMMAND_SET_SPEED_AND_PITCH] is not available.
   *
   * @see [Player.setPlaybackSpeed]
   * @see [Player.COMMAND_SET_SPEED_AND_PITCH]
   */
  fun updatePlaybackSpeed(speed: Float) {
    player?.let {
      if (it.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
        it.playbackParameters = it.playbackParameters.withSpeed(speed)
      }
    }
  }

  /**
   * Cycles to the next playback speed in [speedSelection].
   *
   * Selects the first speed in [speedSelection] strictly greater than the [Player]'s current
   * playback speed, or wraps around to the first speed in [speedSelection] if none is greater.
   *
   * This method does nothing if [speedSelection] is empty or [Player.COMMAND_SET_SPEED_AND_PITCH]
   * is not available.
   *
   * @param speedSelection The positive speeds (`> 0f`) to cycle through, in ascending order.
   * @see [updatePlaybackSpeed]
   * @see [Player.COMMAND_SET_SPEED_AND_PITCH]
   */
  fun cyclePlaybackSpeed(speedSelection: List<Float>) {
    val currentPlayer = player ?: return
    if (
      !currentPlayer.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH) ||
        speedSelection.isEmpty()
    ) {
      return
    }
    val currentSpeed = currentPlayer.playbackParameters.speed
    val nextSpeed = speedSelection.firstOrNull { it > currentSpeed } ?: speedSelection.first()
    currentPlayer.playbackParameters = currentPlayer.playbackParameters.withSpeed(nextSpeed)
  }

  /**
   * Starts a temporary speed override, i.e. fast-forward or slow motion.
   *
   * If there isn't an ongoing override, remembers the current speed to restore later.
   */
  fun temporarilyOverrideSpeedWith(speed: Float) {
    if (!isSpeedTemporarilyOverridden) {
      originalSpeedBeforeOverride = playbackSpeed
      isSpeedTemporarilyOverridden = true
    }
    updatePlaybackSpeed(speed)
  }

  /**
   * Restores the playback speed to the value it had before the first call to
   * [temporarilyOverrideSpeedWith].
   *
   * If the playback speed is changed while a temporary override is active, this method will still
   * restore the speed to the value that was current *before* the override began.
   */
  fun restoreOverriddenSpeed() {
    if (isSpeedTemporarilyOverridden) {
      isSpeedTemporarilyOverridden = false
      updatePlaybackSpeed(originalSpeedBeforeOverride)
    }
  }

  /**
   * Subscribes to updates from [Player.Events] and listens to
   * * [Player.EVENT_PLAYBACK_PARAMETERS_CHANGED] in order to determine the latest playback speed.
   * * [Player.EVENT_AVAILABLE_COMMANDS_CHANGED] in order to determine whether the UI element
   *   responsible for setting the playback speed should be enabled, i.e. respond to user input.
   *
   * @return Nothing This function never returns normally. It will either continue indefinitely or
   *   terminate due to an exception or cancellation, also when the player is `null`.
   */
  suspend fun observe(): Nothing = (playerStateObserver ?: awaitCancellation()).observe()
}
