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

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.test.utils.FakePlayer
import androidx.media3.ui.compose.testutils.createReadyPlayerWithTwoItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.Mockito.anyFloat
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify

/** Unit test for [PlaybackSpeedState]. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlaybackSpeedStateTest {

  @Test
  fun addSetSpeedAndPitchCommandToPlayer_stateTogglesFromDisabledToEnabled() = runComposeUiTest {
    val player = FakePlayer()
    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player = player) }

    assertThat(state.isEnabled).isFalse()

    player.addCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun removeSetSpeedAndPitchCommandToPlayer_stateTogglesFromEnabledToDisabled() = runComposeUiTest {
    val player = FakePlayer()
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player = player) }

    assertThat(state.isEnabled).isTrue()

    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    waitForIdle()

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun updatePlaybackSpeed_whenCommandNotAvailable_isNoOp() {
    val player = FakePlayer()
    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    val state = PlaybackSpeedState(spyPlayer)
    check(!state.isEnabled)
    reset(spyPlayer)

    state.updatePlaybackSpeed(1.5f)

    verify(spyPlayer, never()).setPlaybackSpeed(anyFloat())
  }

  @Test
  fun updatePlaybackSpeed_stateBecomesDisabled_isNoOp() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.setPlaybackSpeed(2f)
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(spyPlayer) }
    reset(spyPlayer)

    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    waitForIdle()

    state.updatePlaybackSpeed(1.5f)

    verify(spyPlayer, never()).setPlaybackSpeed(anyFloat())
  }

  @Test
  fun updatePlaybackSpeed_justAfterCommandRemovedWhileStillEnabled_isNoOp() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.setPlaybackSpeed(2f)
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(spyPlayer) }
    reset(spyPlayer)

    // Simulate command becoming disabled without yet receiving the event callback
    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)
    check(state.isEnabled)
    state.updatePlaybackSpeed(1.5f)

    verify(spyPlayer, never()).setPlaybackSpeed(anyFloat())
  }

  @Test
  fun playerPlaybackSpeedChanged_statePlaybackSpeedChanged() = runComposeUiTest {
    val player = FakePlayer()

    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player = player) }

    assertThat(state.playbackSpeed).isEqualTo(1f)

    player.playbackParameters = player.playbackParameters.withSpeed(1.5f)
    waitForIdle()

    assertThat(state.playbackSpeed).isEqualTo(1.5f)
  }

  @Test
  fun stateUpdatePlaybackSpeed_playerPlaybackSpeedChanged() {
    val player = FakePlayer()
    val state = PlaybackSpeedState(player)
    assertThat(state.playbackSpeed).isEqualTo(1f)

    state.updatePlaybackSpeed(2.7f)

    assertThat(player.playbackParameters.speed).isEqualTo(2.7f)
  }

  @Test
  fun cyclePlaybackSpeed_inSelection_cyclesAndWrapsAround() {
    val player = FakePlayer()
    player.playbackParameters = PlaybackParameters(1.0f, 0.8f)
    val state = PlaybackSpeedState(player)
    val speeds = listOf(0.5f, 1.0f, 2.0f)

    state.cyclePlaybackSpeed(speeds)
    assertThat(player.playbackParameters).isEqualTo(PlaybackParameters(2.0f, 0.8f))

    state.cyclePlaybackSpeed(speeds)
    assertThat(player.playbackParameters).isEqualTo(PlaybackParameters(0.5f, 0.8f))

    state.cyclePlaybackSpeed(speeds)
    assertThat(player.playbackParameters).isEqualTo(PlaybackParameters(1.0f, 0.8f))
  }

  @Test
  fun cyclePlaybackSpeed_notInSelection_selectsNextGreater() {
    val player = FakePlayer()
    player.setPlaybackSpeed(1.1f)
    val state = PlaybackSpeedState(player)

    state.cyclePlaybackSpeed(listOf(0.5f, 1.0f, 1.5f, 2.0f))

    assertThat(player.playbackParameters.speed).isEqualTo(1.5f)
  }

  @Test
  fun cyclePlaybackSpeed_greaterThanAll_wrapsToFirst() {
    val player = FakePlayer()
    player.setPlaybackSpeed(3.0f)
    val state = PlaybackSpeedState(player)

    state.cyclePlaybackSpeed(listOf(0.5f, 1.0f, 2.0f))

    assertThat(player.playbackParameters.speed).isEqualTo(0.5f)
  }

  @Test
  fun cyclePlaybackSpeed_emptySelection_isNoOp() {
    val player = FakePlayer()
    player.setPlaybackSpeed(1.25f)
    val state = PlaybackSpeedState(player)

    state.cyclePlaybackSpeed(emptyList())

    assertThat(player.playbackParameters.speed).isEqualTo(1.25f)
  }

  @Test
  fun cyclePlaybackSpeed_commandNotAvailable_isNoOp() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    val state = PlaybackSpeedState(player)
    player.removeCommands(Player.COMMAND_SET_SPEED_AND_PITCH)

    state.cyclePlaybackSpeed(listOf(0.5f, 1.0f, 2.0f))

    assertThat(player.playbackParameters.speed).isEqualTo(1.0f)
  }

  @Test
  fun cyclePlaybackSpeed_nullPlayer_isNoOp() {
    val state = PlaybackSpeedState(player = null)

    state.cyclePlaybackSpeed(listOf(0.5f, 1.0f, 2.0f))

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun playerIncreasesPlaybackSpeedBeforeEventListenerRegisters_observeGetsTheLatestValues_uiIconInSync() =
    runComposeUiTest {
      val player = FakePlayer()

      lateinit var state: PlaybackSpeedState
      setContent {
        // Schedule LaunchedEffect to update player state before PlaybackSpeedState is created.
        // This update could end up being executed *before* PlaybackSpeedState schedules the start
        // of event listening, and we don't want to lose it.
        LaunchedEffect(player) { player.setPlaybackSpeed(player.playbackParameters.speed + 1f) }
        state = rememberPlaybackSpeedState(player = player)
      }

      // UI syncs up with the fact that we increased playback speed
      assertThat(state.playbackSpeed).isEqualTo(2f)
    }

  @Test
  fun nullPlayer_buttonStateIsDisabled() = runComposeUiTest {
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player = null) }

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun nullPlayer_updatePlaybackSpeed_isNoOp() {
    val state = PlaybackSpeedState(player = null)

    assertThat(state.isEnabled).isFalse()
    state.updatePlaybackSpeed(1.5f)
  }

  @Test
  fun playerBecomesNullRoundTrip_buttonStateBecomesDisabledAndEnabled() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()

    lateinit var state: PlaybackSpeedState
    lateinit var isPlayerNull: MutableState<Boolean>
    setContent {
      isPlayerNull = remember { mutableStateOf(false) }
      state = rememberPlaybackSpeedState(player = if (isPlayerNull.value) null else player)
    }
    assertThat(state.isEnabled).isTrue()

    isPlayerNull.value = true
    waitForIdle()

    assertThat(state.isEnabled).isFalse()

    isPlayerNull.value = false
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun startFastForward_setsPlayerSpeedToFastForwardSpeed() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    val fastForwardSpeed = 2.0f

    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player) }

    state.temporarilyOverrideSpeedWith(fastForwardSpeed)
    waitForIdle()

    assertThat(player.playbackParameters.speed).isEqualTo(fastForwardSpeed)
    assertThat(state.playbackSpeed).isEqualTo(fastForwardSpeed)
  }

  @Test
  fun stopFastForward_restoresOriginalSpeed() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    val originalSpeed = 1.25f
    val fastForwardSpeed = 2.0f
    player.setPlaybackSpeed(originalSpeed)
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player) }

    state.temporarilyOverrideSpeedWith(fastForwardSpeed)
    waitForIdle()

    assertThat(state.playbackSpeed).isEqualTo(fastForwardSpeed)
    assertThat(player.playbackParameters.speed).isEqualTo(fastForwardSpeed)

    state.restoreOverriddenSpeed()
    waitForIdle()

    assertThat(player.playbackParameters.speed).isEqualTo(originalSpeed)
    assertThat(state.playbackSpeed).isEqualTo(originalSpeed)
  }

  @Test
  fun stopFastForward_afterMultipleStarts_restoresCorrectOriginalSpeed() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.setPlaybackSpeed(1.25f)
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player) }

    state.temporarilyOverrideSpeedWith(2.0f)
    waitForIdle()

    state.temporarilyOverrideSpeedWith(3.0f)
    waitForIdle()

    state.restoreOverriddenSpeed()
    waitForIdle()

    assertThat(player.playbackParameters.speed).isEqualTo(1.25f)
    assertThat(state.playbackSpeed).isEqualTo(1.25f)
  }

  @Test
  fun stopFastForward_afterExternalSpeedChange_restoresOriginalSpeed() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    val originalSpeed = 1.0f
    val fastForwardSpeed = 2.0f
    val externalSpeed = 1.5f
    player.setPlaybackSpeed(originalSpeed)

    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player) }

    // Start override (e.g. user holds down finger for 2x speed)
    state.temporarilyOverrideSpeedWith(fastForwardSpeed)
    waitForIdle()
    assertThat(player.playbackParameters.speed).isEqualTo(fastForwardSpeed)

    // External change happens while override is active (e.g. via MediaSession/Watch)
    player.setPlaybackSpeed(externalSpeed)
    waitForIdle()

    // The state holder observes the external change but remains in "override" mode
    assertThat(state.playbackSpeed).isEqualTo(externalSpeed)

    // Stop override (e.g. user releases finger)
    state.restoreOverriddenSpeed()
    waitForIdle()

    // The speed is restored to the original 1.0f, overwriting the external 1.5f change
    assertThat(player.playbackParameters.speed).isEqualTo(originalSpeed)
    assertThat(state.playbackSpeed).isEqualTo(originalSpeed)
  }

  @Test
  fun restoreOriginalSpeed_onItemWithSpeedRestriction_staysAtRestrictedSpeed() = runComposeUiTest {
    val player =
      object : ForwardingSimpleBasePlayer(createReadyPlayerWithTwoItems()) {
        override fun handleSetPlaybackParameters(
          playbackParameters: PlaybackParameters
        ): ListenableFuture<*> {
          // Enforce 1x speed for one of two the items
          val enforcedParameters =
            if (player.currentMediaItemIndex == 1) {
              playbackParameters.withSpeed(1.0f)
            } else {
              playbackParameters
            }
          return super.handleSetPlaybackParameters(enforcedParameters)
        }

        /** Simulates the player's internal drop to 1x (e.g. on item transition) */
        fun simulateInternalSpeedDrop() {
          player.setPlaybackSpeed(1.0f)
        }
      }

    // Initial speed is 1.5x on the unrestricted item
    player.setPlaybackSpeed(1.5f)
    lateinit var state: PlaybackSpeedState
    setContent { state = rememberPlaybackSpeedState(player) }

    // Start override (e.g., user long-presses for 2x)
    state.temporarilyOverrideSpeedWith(2.0f)
    waitForIdle()
    assertThat(player.playbackParameters.speed).isEqualTo(2.0f)

    // Transition to the restricted item and simulate the player's internal drop to 1x
    player.seekToNext()
    player.simulateInternalSpeedDrop()
    waitForIdle()

    // The UI state correctly observes the 1x speed drop from the player
    assertThat(state.playbackSpeed).isEqualTo(1.0f)

    // End override (e.g., user releases finger)
    state.restoreOverriddenSpeed()
    waitForIdle()

    // The state holder attempts to restore 1.5x, but the player enforces 1.0x.
    // This verifies that the player remains the source of truth for speed constraints.
    assertThat(player.playbackParameters.speed).isEqualTo(1.0f)
    assertThat(state.playbackSpeed).isEqualTo(1.0f)
  }

  @Test
  fun observe_nullPlayer_suspendsUntilCancelled() = runTest {
    val state = PlaybackSpeedState(player = null)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }
}
