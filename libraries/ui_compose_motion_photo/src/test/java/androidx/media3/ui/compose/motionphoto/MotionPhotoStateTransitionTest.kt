/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.media3.ui.compose.motionphoto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.createTestTracks
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig.Boundary
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.shadows.ShadowLooper

/**
 * Transition, first-frame hold, deferred play, and photo crossfade tests for [MotionPhotoState].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MotionPhotoStateTransitionTest {

  @Test
  fun showStillPhoto_withoutPhotoOverlay_rewindsImmediately() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPosition(300L)

    state.showStillPhoto()

    assertThat(player.playWhenReady).isFalse()
    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun showStillPhoto_afterPhotoOverlayBecomesOpaque_rewindsImmediately() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    val overlay = state.registerNonOpaqueOverlay()
    completePhotoCrossfade(overlay)
    player.setPosition(300L)

    state.showStillPhoto()

    assertThat(player.playWhenReady).isFalse()
    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun showStillPhoto_withMultiplePhotoOverlays_rewindsWhenAllBecomeOpaque() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    val firstOverlay = state.registerNonOpaqueOverlay()
    val secondOverlay = state.registerNonOpaqueOverlay()
    mainClock.autoAdvance = false
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()

    completePhotoCrossfade(firstOverlay)

    assertThat(player.currentPosition).isEqualTo(300L)

    completePhotoCrossfade(secondOverlay)

    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun showStillPhoto_withZeroTransitionDuration_rewindsImmediately() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(transitionDurationMs = 0L),
      )
    state.registerNonOpaqueOverlay()
    mainClock.autoAdvance = false
    player.setPosition(300L)

    state.showStillPhoto()

    assertThat(player.playWhenReady).isFalse()
    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun playMotion_beforePhotoBecomesOpaque_rewindsAndCancelsPhotoCrossfade() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    val overlay = state.registerNonOpaqueOverlay()
    mainClock.autoAdvance = false
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()
    assertThat(player.currentPosition).isEqualTo(300L)

    // Re-triggering motion before the fade-in completes rewinds immediately and cancels the pending
    // photo crossfade.
    state.playMotion()

    assertThat(player.currentPosition).isEqualTo(0L)
    assertThat(player.playWhenReady).isFalse()
    assertThat(state.visualState.isPhotoVisible).isFalse()

    // Reporting opacity afterward verifies the cancelled photo crossfade does not rewind the newly
    // started playback back to 0ms.
    player.setPosition(120L)
    completePhotoCrossfade(overlay)
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    assertThat(player.playWhenReady).isTrue()
    assertThat(player.currentPosition).isEqualTo(120L)
  }

  @Test
  fun config_unrelatedPropertyDuringPhotoCrossfade_waitsForPhotoOpacity() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    val overlay = state.registerNonOpaqueOverlay()
    mainClock.autoAdvance = false
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START)

    assertThat(player.currentPosition).isEqualTo(300L)

    completePhotoCrossfade(overlay)

    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun config_transitionDurationZeroedMidCrossfade_waitsForPhotoOpacity() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    val overlay = state.registerNonOpaqueOverlay()
    mainClock.autoAdvance = false
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()

    state.config = state.config.copy(transitionDurationMs = 0L)

    // The crossfade that is already running is driven by the overlay, so the rewind is neither
    // pulled forward (where it would show through the half-faded photo) nor lost.
    assertThat(player.currentPosition).isEqualTo(300L)

    completePhotoCrossfade(overlay)

    assertThat(player.currentPosition).isEqualTo(0L)
  }

  @Test
  fun config_whenResumeVideoFromPreviousPositionEnabledDuringPhotoCrossfade_cancelsRewind() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithPlayingMotionPhotoState(player)
      val overlay = state.registerNonOpaqueOverlay()
      mainClock.autoAdvance = false
      player.setPosition(300L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.showStillPhoto()

      state.config = state.config.copy(resumeVideoFromPreviousPosition = true)
      completePhotoCrossfade(overlay)

      assertThat(player.currentPosition).isEqualTo(300L)

      state.playMotion()
      assertThat(player.playWhenReady).isFalse()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.currentPosition).isEqualTo(300L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_playerReplacedDuringPhotoCrossfade_doesNotRewindPreviousPlayer() =
    runComposeUiTest {
      val firstPlayer = FakePlayer(bufferingDelayMs = 0)
      val secondPlayer = FakePlayer(bufferingDelayMs = 0)
      var currentPlayer by mutableStateOf<Player>(firstPlayer)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = currentPlayer,
            mediaItem = testMediaItem,
            initialShowMotion = true,
          )
      }
      firstPlayer.renderFirstFrame(true)
      val overlay = state.registerNonOpaqueOverlay()
      runOnIdle { mainClock.autoAdvance = false }
      firstPlayer.setPosition(300L)
      firstPlayer.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.showStillPhoto()

      currentPlayer = secondPlayer
      runOnIdle { mainClock.advanceTimeUntil { state.player === secondPlayer } }
      completePhotoCrossfade(overlay)

      assertThat(firstPlayer.currentPosition).isEqualTo(300L)
    }

  @Test
  fun rememberMotionPhotoState_mediaItemChangedDuringPhotoCrossfade_doesNotRewindNewMediaItem() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val secondMediaItem = MediaItem.fromUri("file:///second_motion_photo.jpg")
      var currentItem by mutableStateOf(testMediaItem)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = player,
            mediaItem = currentItem,
            initialShowMotion = true,
          )
      }
      player.renderFirstFrame(true)
      val previousState = state
      val overlay = previousState.registerNonOpaqueOverlay()
      runOnIdle { mainClock.autoAdvance = false }
      player.setPosition(300L)
      previousState.showStillPhoto()

      // A new state binds the same player and starts playing the new item mid-crossfade.
      currentItem = secondMediaItem
      runOnIdle { mainClock.advanceTimeUntil { player.currentMediaItem == secondMediaItem } }
      assertThat(player.playWhenReady).isTrue()
      player.setPosition(120L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      completePhotoCrossfade(overlay)

      // The previous state's pending rewind must not seek the new item.
      assertThat(player.currentPosition).isEqualTo(120L)
    }

  @Test
  fun playMotion_withZeroTransitionDuration_unpausesImmediatelyEvenAfterFirstFrameRendered() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(transitionDurationMs = 0L),
        )
      player.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }

      state.playMotion()

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun showStillPhoto_beforeDeferredPlayElapses_cancelsPendingPlay() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithMotionPhotoState(player)
    player.renderFirstFrame(true)
    runOnIdle { mainClock.autoAdvance = false }

    state.playMotion()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    assertThat(player.playWhenReady).isFalse()

    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun config_whenBoundaryUpdatedDuringDeferredPlay_updatesClippingInPlaceWithoutRestartingDelay() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithMotionPhotoState(player)
      player.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }

      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)
      assertThat(player.playWhenReady).isFalse()

      // Updating the clipping in place keeps the rendered frame and the ongoing crossfade, so the
      // transition delay completes after the remaining half instead of restarting.
      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isFalse()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenTransitionDurationSetToZeroDuringDeferredPlay_completesOriginalDelayBeforePlaying() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithMotionPhotoState(player)
      player.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)

      state.config = state.config.copy(transitionDurationMs = 0L)
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)

      // The crossfade that is already running keeps its original duration, so play stays deferred
      // until the remaining delay completes.
      assertThat(player.playWhenReady).isFalse()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withInitialShowMotionTrueWhilePreparing_unpausesAfterFirstFrameAndCrossfade() =
    runComposeUiTest {
      // The player buffers for a while when prepared, as ExoPlayer does.
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      mainClock.autoAdvance = false

      // Playback is held back while the first frame of the range is still being prepared.
      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(player.playWhenReady).isFalse()
      assertThat(state.visualState.isPhotoVisible).isTrue()

      // The first frame starts the crossfade, and playback starts once it has completed.
      player.renderFirstFrame(true)
      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isFalse()
      }
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerBecomesReadyWithoutRenderingFirstFrame_unpausesImmediately() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      assertThat(player.playWhenReady).isFalse()

      // A player that becomes ready without having rendered a frame (for example because its
      // surface was replaced while paused) only renders once it plays.
      ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

      runOnIdle {
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
        assertThat(player.playWhenReady).isTrue()
        assertThat(state.visualState.isPhotoVisible).isTrue()
      }

      // Once playback produces that first frame, the photo crossfades out without re-pausing.
      mainClock.autoAdvance = false
      player.renderFirstFrame(true)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun showStillPhoto_whilePlaybackIsPendingFirstFrame_staysPausedAfterFirstFrame() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      assertThat(player.playWhenReady).isFalse()

      state.showStillPhoto()
      renderFirstFrameAndCompleteTransition(player)

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun config_whenBoundaryBecomesEmptyDuringDeferredPlay_cancelsPendingPlay() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state = setContentWithMotionPhotoState(player)
    player.renderFirstFrame(true)
    runOnIdle { mainClock.autoAdvance = false }

    state.playMotion()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    assertThat(player.playWhenReady).isFalse()

    state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO)
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    assertThat(player.playWhenReady).isFalse()
    assertThat(state.visualState.isPhotoVisible).isTrue()
  }

  @Test
  fun rememberMotionPhotoState_whenPlayerReplacedDuringDeferredPlay_doesNotUnpausePreviousPlayer() =
    runComposeUiTest {
      val firstPlayer = FakePlayer(bufferingDelayMs = 0)
      val secondPlayer = FakePlayer(bufferingDelayMs = 0)
      var currentPlayer by mutableStateOf<Player>(firstPlayer)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = currentPlayer,
            mediaItem = testMediaItem,
            initialShowMotion = false,
          )
      }
      firstPlayer.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      assertThat(firstPlayer.playWhenReady).isFalse()

      currentPlayer = secondPlayer
      runOnIdle { mainClock.advanceTimeUntil { state.player === secondPlayer } }
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(firstPlayer.playWhenReady).isFalse()
    }

  @Test
  fun player_swappedWhileRangeEmpty_doesNotPrepareNextPlayerOnConfigChangeBeforeBind() =
    runComposeUiTest {
      val firstPlayer = createSeekableFakePlayer(durationMs = 1_000L)
      val secondPlayer = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithMotionPhotoState(
          player = firstPlayer,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 0L),
        )
      assertThat(state.visualState.isPhotoVisible).isTrue()

      state.player = secondPlayer
      state.config = MotionPhotoConfig.DEFAULT

      assertThat(secondPlayer.playbackState).isEqualTo(Player.STATE_IDLE)
    }

  @Test
  fun rememberMotionPhotoState_whenMediaItemChangesDuringDeferredPlay_doesNotUnpauseNewMediaItem() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val secondMediaItem = MediaItem.fromUri("file:///second_motion_photo.jpg")
      var currentItem by mutableStateOf(testMediaItem)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = player,
            mediaItem = currentItem,
            initialShowMotion = false,
          )
      }
      player.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      assertThat(player.playWhenReady).isFalse()

      // A new state binds the same player with initialShowMotion = false mid-delay.
      currentItem = secondMediaItem
      runOnIdle { mainClock.advanceTimeUntil { player.currentMediaItem == secondMediaItem } }
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun playMotion_whenPlayPauseCommandRemovedDuringDeferredPlay_keepsPlayWhenReadyFalseWithoutThrowing() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0, throwWhenCommandUnavailable = true)
      val state = setContentWithMotionPhotoState(player)
      player.renderFirstFrame(true)
      runOnIdle { mainClock.autoAdvance = false }
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      assertThat(player.playWhenReady).isFalse()

      player.removeCommands(Player.COMMAND_PLAY_PAUSE)
      // No waitForIdle(): the crossfade ends before the commands-changed callback is delivered,
      // so the deferred play's own command check is what keeps it from calling setPlayWhenReady().
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_withInitialShowMotionTrueOnIdleBufferingPlayer_neverSetsPlayWhenReadyBeforeFirstFrame() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 100L)
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)

      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())

      renderFirstFrameAndCompleteTransition(player)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerStopsDuringDeferredPlay_cancelsPendingPlayAndHoldsUntilRePreparedFirstFrame() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 1_000L)
      val state = setContentWithMotionPhotoState(player)
      player.renderFirstFrame(true)
      val listener = mock(Player.Listener::class.java)
      runOnIdle { player.addListener(listener) }
      mainClock.autoAdvance = false
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)

      player.stop()
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      assertThat(player.playbackState).isEqualTo(Player.STATE_IDLE)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())

      player.prepare()
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())

      player.renderFirstFrame(true)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())
      }

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenTracksBecomeEmptyDuringDeferredPlay_cancelsPendingPlayAndHoldsUntilNextFirstFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          bufferingDelayMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )
      val state = setContentWithMotionPhotoState(player)
      player.renderFirstFrame(true)
      val listener = mock(Player.Listener::class.java)
      runOnIdle { player.addListener(listener) }
      mainClock.autoAdvance = false
      state.playMotion()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)

      player.setTracks(Tracks.EMPTY)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      assertThat(state.visualState.isPhotoVisible).isTrue()
      verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())

      renderFirstFrameAndCompleteTransition(player)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenMotionAvailabilityTogglesDuringPendingFirstFrame_updatesPlayWhenReadyAndRestoresHold() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 1_000L)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(player.playWhenReady).isFalse()

      player.setTracks(createTestTracks(selectedVideoTrackIndex = null))

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isTrue()
      }

      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }

      renderFirstFrameAndCompleteTransition(player)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenSetMediaItemCommandBecomesAvailableWithInitialShowMotionTrue_holdsUntilNextFirstFrame() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 1_000L)
      player.setMediaItem(MediaItem.fromUri("file:///other_motion_photo.jpg"))
      player.prepare()
      player.removeCommands(Player.COMMAND_SET_MEDIA_ITEM)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      renderFirstFrameAndCompleteTransition(player)
      assertThat(player.playWhenReady).isTrue()
      mainClock.autoAdvance = false

      player.addCommands(Player.COMMAND_SET_MEDIA_ITEM)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(player.playWhenReady).isFalse()
      assertThat(state.visualState.isPhotoVisible).isTrue()

      renderFirstFrameAndCompleteTransition(player)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenTransitionDurationUpdated_updatesVisualStateTransitionDuration() =
    runComposeUiTest {
      val state =
        setContentWithMotionPhotoState(
          player = null,
          initialConfig = MotionPhotoConfig(transitionDurationMs = 450L),
        )
      assertThat(state.visualState.transitionDurationMs).isEqualTo(450L)

      state.config = state.config.copy(transitionDurationMs = 100L)

      assertThat(state.visualState.transitionDurationMs).isEqualTo(100L)
    }

  @Test
  fun rememberMotionPhotoState_stateReadyAndRenderedFirstFrameInSameBatch_preservesCrossfade() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 10_000L)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      mainClock.autoAdvance = false

      player.setPlaybackState(Player.STATE_READY)
      player.renderFirstFrame(true)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2) }
      val playWhenReadyMidCrossfade = player.playWhenReady
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(playWhenReadyMidCrossfade).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_resumeOffDuringPhotoCrossfadeAfterClippingChange_waitsForCrossfadeBeforeSeeking() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(transitionDurationMs = 200L),
        )
      val overlay = state.registerNonOpaqueOverlay()
      mainClock.autoAdvance = false
      player.setPosition(500L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.showStillPhoto()

      state.config =
        state.config.copy(
          resumeVideoFromPreviousPosition = true,
          rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
        )
      runOnIdle { state.config = state.config.copy(resumeVideoFromPreviousPosition = false) }
      val positionMidCrossfadeMs = runOnIdle { player.currentPosition }
      completePhotoCrossfade(overlay)

      assertThat(positionMidCrossfadeMs).isEqualTo(500L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun showStillPhoto_withPendingClippingRewindAndResumeEnabledMidCrossfade_rewindsAfterCrossfade() =
    runComposeUiTest {
      val fakePlayer = createSeekableFakePlayer(durationMs = 1_000L)
      var allowSeekToDefaultPosition = false
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun isCommandAvailable(command: @Player.Command Int): Boolean =
            if (command == Player.COMMAND_SEEK_TO_DEFAULT_POSITION) {
              allowSeekToDefaultPosition
            } else {
              super.isCommandAvailable(command)
            }
        }
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(transitionDurationMs = 200L),
        )
      renderFirstFrameAndCompleteTransition(fakePlayer, transitionDurationMs = 200L)
      val overlay = state.registerNonOpaqueOverlay()
      mainClock.autoAdvance = false
      fakePlayer.setPosition(500L)
      fakePlayer.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

      runOnIdle { state.showStillPhoto() }
      allowSeekToDefaultPosition = true
      state.config = state.config.copy(resumeVideoFromPreviousPosition = true)
      val positionMidCrossfadeMs = runOnIdle { fakePlayer.currentPosition }
      completePhotoCrossfade(overlay)

      assertThat(positionMidCrossfadeMs).isEqualTo(500L)
      assertThat(fakePlayer.currentPosition).isEqualTo(0L)
    }

  @Test
  fun config_resumeEnabledWhileIdleWithPendingRewind_preservesPositionOnPlayMotion() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig =
            MotionPhotoConfig(resumeVideoFromPreviousPosition = false, transitionDurationMs = 0L),
        )
      mainClock.autoAdvance = false
      player.setPosition(250L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      player.stop()

      runOnIdle { state.config = state.config.copy(resumeVideoFromPreviousPosition = true) }
      runOnIdle { state.playMotion() }

      runOnIdle { assertThat(player.currentPosition).isEqualTo(250L) }
    }

  @Test
  fun config_whenResumeDisabledDuringPhotoCrossfade_defersRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    val overlay = state.registerNonOpaqueOverlay()
    player.setPosition(300L)
    state.showStillPhoto()
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)

    assertThat(seekPositionsMs).isEmpty()

    completePhotoCrossfade(overlay)

    assertThat(seekPositionsMs).containsExactly(0L)
  }

  @Test
  fun config_resumeToggledOffAndOnDuringPhotoCrossfade_doesNotRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    val overlay = state.registerNonOpaqueOverlay()
    player.setPosition(300L)
    state.showStillPhoto()
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)
    state.config = state.config.copy(resumeVideoFromPreviousPosition = true)

    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))

    completePhotoCrossfade(overlay)

    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
  }

  @Test
  fun playMotion_resumeDisabledAfterResumingFromCrossfade_doesNotRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    state.registerNonOpaqueOverlay()
    player.setPosition(300L)
    state.showStillPhoto()
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.playMotion()
    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)
    player.renderFirstFrame(true)
    runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
  }
}
