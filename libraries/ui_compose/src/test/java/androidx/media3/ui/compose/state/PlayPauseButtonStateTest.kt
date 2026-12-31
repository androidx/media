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

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance
import androidx.media3.ui.compose.testutils.createReadyPlayerWithTwoItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** Unit test for [PlayPauseButtonState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PlayPauseButtonStateTest {

  @Test
  fun playerIsBuffering_pausePlayer_playIconShowing() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.playbackState = Player.STATE_BUFFERING
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(player = player) }

    assertThat(state.showPlay).isFalse()

    player.pause()
    waitForIdle()

    assertThat(state.showPlay).isTrue()
  }

  @Test
  fun playerIsIdling_preparePlayer_pauseIconShowing() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.playbackState = Player.STATE_IDLE
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(player = player) }

    assertThat(state.showPlay).isTrue()

    player.prepare()
    waitForIdle()

    assertThat(state.showPlay).isFalse()
  }

  @Test
  fun playbackSuppressedAndResumed_playIconShowingOnlyWhileSuppressed() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(player = player) }

    runOnIdle { assertThat(state.showPlay).isFalse() }

    player.setPlaybackSuppressionReason(
      Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
    )

    runOnIdle { assertThat(state.showPlay).isTrue() }

    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE)

    runOnIdle { assertThat(state.showPlay).isFalse() }
  }

  @Test
  fun noMediaToPlay_buttonStateIsDisabled() {
    val player = FakePlayer()
    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun noPlayPauseCommand_buttonStateIsDisabled() {
    val player = createReadyPlayerWithTwoItems()
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun stateEnded_noSeekToDefaultCommand_buttonStateIsEnabled() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_ENDED,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )
    // We can't seek, but we can still call player.play()
    player.removeCommands(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)

    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun stateEnded_noPlayPauseOrPrepareCommand_buttonStateIsEnabled() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_ENDED,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    player.removeCommands(Player.COMMAND_PREPARE)

    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isTrue() // clicking will player.seekToDefault
  }

  @Test
  fun stateIdle_noPrepareCommand_buttonStateIsEnabled() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_IDLE,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )
    // We can't prepare, but we can still call player.play()
    player.removeCommands(Player.COMMAND_PREPARE)

    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun stateIdle_noPlayPauseOrSeekToDefaultCommand_buttonStateIsEnabled() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_IDLE,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    player.removeCommands(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)

    val state = PlayPauseButtonState(player)

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun onClick_whenCommandNotAvailable_isNoOp() {
    val player = createReadyPlayerWithTwoItems()
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    val state = PlayPauseButtonState(spyPlayer)
    check(!state.isEnabled)

    state.onClick()

    verify(spyPlayer, never()).play()
    verify(spyPlayer, never()).pause()
  }

  @Test
  fun onClick_stateBecomesDisabled_isNoOp() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(spyPlayer) }

    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    waitForIdle()
    state.onClick()

    verify(spyPlayer, never()).play()
    verify(spyPlayer, never()).pause()
  }

  @Test
  fun onClick_justAfterCommandRemovedWhileStillEnabled_isNoOp() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    val spyPlayer = mock(Player::class.java, delegatesTo<Player>(player))
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(spyPlayer) }

    // Simulate command becoming disabled without yet receiving the event callback
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)
    check(state.isEnabled)
    state.onClick()

    verify(spyPlayer, never()).play()
    verify(spyPlayer, never()).pause()
  }

  @Test
  fun addPlayPauseCommandToPlayer_buttonStateTogglesFromDisabledToEnabled() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)

    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(player = player) }

    assertThat(state.isEnabled).isFalse()

    player.addCommands(Player.COMMAND_PLAY_PAUSE)
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
  }

  @Test
  fun playerInReadyState_buttonClicked_playerPaused() {
    val player = createReadyPlayerWithTwoItems()
    val state = PlayPauseButtonState(player)

    assertThat(state.showPlay).isFalse()
    assertThat(player.playWhenReady).isTrue()

    state.onClick() // Player pauses

    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun playerInEndedState_buttonClicked_playerPlaysFromBeginning() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_ENDED,
        playlist = listOf(MediaItemData.Builder("SingleItem").setDurationUs(456).build()),
      )
    player.setPosition(456)
    val state = PlayPauseButtonState(player)

    assertThat(state.showPlay).isTrue()

    state.onClick() // Player seeks to default position and plays

    // The position is masked immediately
    assertThat(player.contentPosition).isEqualTo(0)

    advance(player).untilState(Player.STATE_READY)
    // The player starts playing when the buffering from the seek is complete
    assertThat(player.isPlaying).isTrue()
  }

  @Test
  fun playerInIdleState_buttonClicked_playerBuffersButDoesntPlay() {
    val player = createReadyPlayerWithTwoItems()
    player.playbackState = Player.STATE_IDLE
    val state = PlayPauseButtonState(player)

    assertThat(state.showPlay).isTrue() // Player not prepared, Play icon

    state.onClick() // Player prepares and goes into buffering

    assertThat(player.playWhenReady).isTrue()
    assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
    assertThat(player.isPlaying).isFalse()
  }

  @Test
  fun playerIsScheduledToPlayBeforeEventListenerRegisters_observeGetsTheLatestValues_uiIconInSync() =
    runComposeUiTest {
      val player = createReadyPlayerWithTwoItems()
      player.playbackState = Player.STATE_BUFFERING

      lateinit var state: PlayPauseButtonState
      setContent {
        // Schedule LaunchedEffect to update player state before PlayPauseButtonState is created.
        // This update could end up being executed *before* PlayPauseButtonState schedules the start
        // of event listening and we don't want to lose it.
        LaunchedEffect(player) { player.play() }
        state = rememberPlayPauseButtonState(player = player)
      }

      // UI catches up with the fact that player.play() happened because observe() started by
      // getting
      // the most recent values
      assertThat(state.showPlay).isFalse()
    }

  @Test
  fun nullPlayer_buttonStateIsDisabled() = runComposeUiTest {
    lateinit var state: PlayPauseButtonState
    setContent { state = rememberPlayPauseButtonState(player = null) }

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun nullPlayer_onClick_isNoOp() {
    val state = PlayPauseButtonState(player = null)

    assertThat(state.isEnabled).isFalse()
    state.onClick()
  }

  @Test
  fun playerBecomesNullRoundTrip_buttonStateBecomesDisabledAndEnabled() = runComposeUiTest {
    val player = createReadyPlayerWithTwoItems()

    lateinit var state: PlayPauseButtonState
    lateinit var isPlayerNull: MutableState<Boolean>
    setContent {
      isPlayerNull = remember { mutableStateOf(false) }
      state = rememberPlayPauseButtonState(player = if (isPlayerNull.value) null else player)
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
  fun showBuffering_playerIsBuffering_isTrue() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_ALWAYS)

    assertThat(state.showBuffering).isTrue()
    assertThat(state.showReplay).isFalse()
  }

  @Test
  fun showReplay_playerIsEndedWithReplayOption_isTrue() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_ENDED,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_REPLAY_ON_ENDED)

    assertThat(state.showReplay).isTrue()
    assertThat(state.showRetry).isFalse()
    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun showRetry_playerHasErrorWithRetryOption_isTrue() {
    val player = FakePlayer(playlist = listOf(MediaItemData.Builder("item").build()))
    player.setPlayerError(PlaybackException(null, null, PlaybackException.ERROR_CODE_UNSPECIFIED))

    val state = PlayPauseButtonState(player, displayMode = SHOW_RETRY_ON_ERROR)

    assertThat(state.showRetry).isTrue()
    assertThat(state.showReplay).isFalse()
    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun showBuffering_modeAlwaysAndPlayerBuffering_isTrue() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_ALWAYS)

    assertThat(state.showBuffering).isTrue()
  }

  @Test
  fun showBuffering_modeNeverAndPlayerBuffering_isFalse() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = 0)

    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun showBuffering_modeWhenPlayingAndPlaying_isTrue() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_WHEN_PLAYING)

    assertThat(state.showPlay).isFalse()
    assertThat(state.showBuffering).isTrue()
  }

  @Test
  fun showBuffering_modeWhenPlayingAndPaused_isFalse() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playWhenReady = false,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_WHEN_PLAYING)

    assertThat(state.showPlay).isTrue()
    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun showBuffering_modeWhenPlayingAndSuppressed_togglesOnSuppressionChange() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )
    lateinit var state: PlayPauseButtonState
    setContent {
      state =
        rememberPlayPauseButtonState(player = player, displayMode = SHOW_BUFFERING_WHEN_PLAYING)
    }

    runOnIdle {
      assertThat(state.showPlay).isFalse()
      assertThat(state.showBuffering).isTrue()
    }

    player.setPlaybackSuppressionReason(
      Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
    )

    runOnIdle {
      assertThat(state.showPlay).isTrue()
      assertThat(state.showBuffering).isFalse()
    }

    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE)

    runOnIdle {
      assertThat(state.showPlay).isFalse()
      assertThat(state.showBuffering).isTrue()
    }
  }

  @Test
  fun showBuffering_modeAlwaysAndPlayerReady_isFalse() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_ALWAYS)

    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun showBuffering_modeWhenPlayingAndPlayerReady_isFalse() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("item").build()),
      )

    val state = PlayPauseButtonState(player, displayMode = SHOW_BUFFERING_WHEN_PLAYING)

    assertThat(state.showBuffering).isFalse()
  }

  @Test
  fun observe_nullPlayer_suspendsUntilCancelled() = runTest {
    val state = PlayPauseButtonState(player = null)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }
}
