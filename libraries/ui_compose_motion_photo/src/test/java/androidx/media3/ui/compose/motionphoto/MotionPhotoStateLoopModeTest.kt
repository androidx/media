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
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.createTestTracks
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig.Boundary
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** Loop mode and photo-frame loop start tests for [MotionPhotoState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MotionPhotoStateLoopModeTest {

  @Test
  fun rememberMotionPhotoState_withLoopConfig_setsRepeatModeOne() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state =
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig.LOOP,
      )

    assertThat(state.config).isEqualTo(MotionPhotoConfig.LOOP)
    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
  }

  @Test
  fun rememberMotionPhotoState_withLoopConfigWithoutSetRepeatModeCommand_emulatesLoopOnEnded() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      player.removeCommands(Player.COMMAND_SET_REPEAT_MODE)
      val state =
        setContentWithPlayingMotionPhotoState(player, initialConfig = MotionPhotoConfig.LOOP)
      player.setPosition(300L)

      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.currentPosition).isEqualTo(0L)
        assertThat(player.playWhenReady).isTrue()
      }

      // When seeking to default position is also unavailable, falls back to showing the photo.
      player.removeCommands(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }

      // When COMMAND_SET_REPEAT_MODE becomes available later, repeatMode is synced.
      player.addCommands(Player.COMMAND_SET_REPEAT_MODE)

      runOnIdle { assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE) }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerAttachedFromNullWithLoopConfig_setsRepeatModeOne() =
    runComposeUiTest {
      var currentPlayer by mutableStateOf<Player?>(null)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = currentPlayer,
            mediaItem = testMediaItem,
            initialConfig = MotionPhotoConfig.LOOP,
          )
      }
      assertThat(state.config).isEqualTo(MotionPhotoConfig.LOOP)

      val newPlayer = FakePlayer(bufferingDelayMs = 0)
      currentPlayer = newPlayer

      runOnIdle { assertThat(newPlayer.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE) }
    }

  @Test
  fun config_toggledBetweenDefaultAndLoop_updatesConfigAndPlayerRepeatMode() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
    assertThat(state.config).isEqualTo(MotionPhotoConfig.DEFAULT)
    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_OFF)

    state.config = MotionPhotoConfig.LOOP

    assertThat(state.config).isEqualTo(MotionPhotoConfig.LOOP)
    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
    assertThat(player.playWhenReady).isTrue()

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_OFF)

    assertThat(state.config).isEqualTo(MotionPhotoConfig.DEFAULT)
    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_OFF)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun config_whenLoopEnabledAfterMotionEnded_restartsMotion() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPosition(300L)
    player.setPlaybackState(Player.STATE_ENDED)
    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

    state.config = MotionPhotoConfig.LOOP

    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
    assertThat(player.currentPosition).isEqualTo(0L)
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun config_whenLoopAndEndBoundaryUpdatedAfterMotionEnded_restartsFromStartPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO.plusMs(500L)),
        )
      mainClock.autoAdvance = false
      player.setPosition(400L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      player.setPlaybackState(Player.STATE_ENDED)
      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.currentPosition).isEqualTo(400L)
      }

      state.config = MotionPhotoConfig.LOOP

      assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(C.TIME_END_OF_SOURCE)
      assertThat(player.currentPosition).isEqualTo(0L)
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFrame_startsFromPhotoFrameAndLoops() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )

      assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
      assertThat(player.currentPosition).isEqualTo(400L)
    }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFrameClippedRange_startsRelativeToRangeStart() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
            rangeEnd = Boundary.PHOTO_FRAME.plusMs(1L),
          ),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs)
        .isEqualTo(100_000L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(401_000L)
      assertThat(player.currentPosition).isEqualTo(300L)
    }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFramePlayToPhoto_startsFromRangeStart() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      player.setPosition(250L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig.PLAY_TO_PHOTO.copy(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME
          ),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(401_000L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFrameOutsideRange_startsFromRangeStart() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      player.setPosition(250L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            rangeStart = Boundary.START_OF_VIDEO.plusMs(500L),
          ),
      )

      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFrameWithoutMetadata_startsFromRangeStart() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, tracks = createTestTracks())
      player.setPosition(250L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )

      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun rememberMotionPhotoState_whenPhotoFrameBecomesKnownWhilePreparing_seeksOnceToPhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = Tracks.EMPTY,
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      val seekPositionsMs = recordSeekPositionsMs(player)

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))

      runOnIdle {
        assertThat(seekPositionsMs).containsExactly(400L)
        assertThat(player.currentPosition).isEqualTo(400L)
      }
    }

  @Test
  fun rememberMotionPhotoState_whenTracksClearAfterPhotoFrameApplied_revertsOnlyWhenTracksResolve() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      val seekPositionsMs = recordSeekPositionsMs(player)

      player.setTracks(Tracks.EMPTY)
      val seeksWhileEmpty = runOnIdle { seekPositionsMs.toList() }
      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      runOnIdle {
        assertThat(seeksWhileEmpty).isEmpty()
        assertThat(player.currentPosition).isEqualTo(0L)
      }
    }

  @Test
  fun showStillPhoto_loopFromPhotoFrame_rewindsToPhotoFrameAfterTransition() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            transitionDurationMs = 200L,
          ),
      )
    renderFirstFrameAndCompleteTransition(player, transitionDurationMs = 200L)
    mainClock.autoAdvance = false
    player.setPosition(750L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)

    state.showStillPhoto()
    mainClock.advanceTimeBy(100L)
    val positionMidTransitionMs = player.currentPosition
    mainClock.advanceTimeBy(100L)

    assertThat(positionMidTransitionMs).isEqualTo(750L)
    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun rememberMotionPhotoState_loopFromPhotoFrameWithLoopEmulation_wrapsToStartOfRange() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      player.removeCommands(Player.COMMAND_SET_REPEAT_MODE)
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      renderFirstFrameAndCompleteTransition(player)
      player.setPosition(900L)

      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
    }

  @Test
  fun rememberMotionPhotoState_whenSeekInCurrentItemBecomesAvailableLater_seeksToPhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          isSeekable = false,
          throwWhenCommandUnavailable = true,
        )
      player.setPosition(250L)
      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      val positionBeforeSeekCommandMs = player.currentPosition

      player.addCommands(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

      runOnIdle {
        assertThat(positionBeforeSeekCommandMs).isEqualTo(0L)
        assertThat(player.currentPosition).isEqualTo(400L)
      }
    }

  @Test
  fun rememberMotionPhotoState_withPreloadedPlayerAndResume_preservesPositionDespitePhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      player.prepare()
      player.setPosition(250L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
          ),
      )

      assertThat(player.currentPosition).isEqualTo(250L)
    }

  @Test
  fun rememberMotionPhotoState_prepopulatedIdlePlayerWithResume_seeksToPhotoFrame() =
    runComposeUiTest {
      val itemWithId = testMediaItem.buildUpon().setMediaId("motion_photo").build()
      val fakePlayer = FakePlayer(bufferingDelayMs = 10_000L)
      val player = asSeekablePlayer(fakePlayer)
      fakePlayer.setMediaItem(itemWithId)

      setContentWithMotionPhotoState(
        player = player,
        mediaItem = itemWithId,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
            rangeEnd = Boundary.START_OF_VIDEO.plusMs(800L),
          ),
      )
      fakePlayer.setOriginalDuration("motion_photo", 1_000L)
      fakePlayer.setTracks(
        createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
      )

      runOnIdle { assertThat(fakePlayer.currentPosition).isEqualTo(400L) }
    }

  @Test
  fun config_rangeStartChangedWhileStoppedWithResume_seeksToPhotoFrameOnPrepare() =
    runComposeUiTest {
      val itemWithId = testMediaItem.buildUpon().setMediaId("motion_photo").build()
      val fakePlayer = FakePlayer(bufferingDelayMs = 0)
      val player = asSeekablePlayer(fakePlayer)
      val state =
        setContentWithMotionPhotoState(
          player = player,
          mediaItem = itemWithId,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
              resumeVideoFromPreviousPosition = true,
            ),
        )
      fakePlayer.setOriginalDuration("motion_photo", 1_000L)
      fakePlayer.setTracks(
        createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
      )
      runOnIdle { fakePlayer.renderFirstFrame(true) }
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }
      fakePlayer.stop()
      fakePlayer.setTracks(Tracks.EMPTY)

      runOnIdle {
        state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))
      }
      runOnIdle { fakePlayer.prepare() }
      fakePlayer.setTracks(
        createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
      )

      runOnIdle { assertThat(fakePlayer.currentPosition).isEqualTo(300L) }
    }

  @Test
  fun config_endBoundaryUpdatedBeforeFirstFrameWithLoopFromPhotoFrame_seeksToPhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player = player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig.PLAY_TO_PHOTO.copy(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME
            ),
        )

      state.config = state.config.copy(rangeEnd = MotionPhotoConfig.Boundary.END_OF_VIDEO)

      runOnIdle { assertThat(player.currentPosition).isEqualTo(400L) }
    }

  @Test
  fun config_exitPlayToPhotoWithoutChangeMediaItems_doesNotSeekToClipEnd() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        bufferingDelayMs = 10_000L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig.PLAY_TO_PHOTO.copy(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME
          ),
      )
    player.removeCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)

    state.config = state.config.copy(rangeEnd = MotionPhotoConfig.Boundary.END_OF_VIDEO)

    runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
  }

  @Test
  fun config_exitTemporaryEmptyRangeAfterAdvancing_rewindsToPhotoFrame() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
    renderFirstFrameAndCompleteTransition(player)
    player.setPosition(750L)

    state.config = state.config.copy(rangeEnd = MotionPhotoConfig.Boundary.START_OF_VIDEO)
    runOnIdle {
      state.config = state.config.copy(rangeEnd = MotionPhotoConfig.Boundary.END_OF_VIDEO)
    }

    runOnIdle { assertThat(player.currentPosition).isEqualTo(400L) }
  }

  @Test
  fun rememberMotionPhotoState_whenMetadataRemovedAfterPhotoFrameApplied_revertsToStartOfRange() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )

      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
    }

  @Test
  fun rememberMotionPhotoState_revertWithoutSeekToDefaultCommand_retriesWhenCommandAvailable() =
    runComposeUiTest {
      val fakePlayer =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      var canSeekToDefault = true
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun isCommandAvailable(command: @Player.Command Int): Boolean =
            if (command == Player.COMMAND_SEEK_TO_DEFAULT_POSITION) {
              canSeekToDefault && super.isCommandAvailable(command)
            } else {
              super.isCommandAvailable(command)
            }
        }
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      canSeekToDefault = false
      fakePlayer.removeCommands(Player.COMMAND_SET_VOLUME)
      fakePlayer.setTracks(createTestTracks(selectedVideoTrackIndex = 0))
      val positionBeforeCommandMs = runOnIdle { fakePlayer.currentPosition }

      canSeekToDefault = true
      fakePlayer.addCommands(Player.COMMAND_SET_VOLUME)

      runOnIdle {
        assertThat(positionBeforeCommandMs).isEqualTo(400L)
        assertThat(fakePlayer.currentPosition).isEqualTo(0L)
      }
    }

  @Test
  fun rememberMotionPhotoState_stoppedAndPrepared_rewindsToExpectedStart() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
    renderFirstFrameAndCompleteTransition(player)
    player.setPosition(800L)

    player.stop()
    player.setTracks(Tracks.EMPTY)
    runOnIdle { player.prepare() }
    player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))
    val positionAfterPhotoFramePrepareMs = runOnIdle { player.currentPosition }
    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START)
    player.setPosition(800L)
    player.stop()
    runOnIdle { player.prepare() }

    runOnIdle {
      assertThat(positionAfterPhotoFramePrepareMs).isEqualTo(400L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }
  }

  @Test
  fun rememberMotionPhotoState_firstFrameBeforePhotoFrameSeekReady_holdsPhotoAndCrossfade() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = Tracks.EMPTY,
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player = player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
              transitionDurationMs = 200L,
            ),
        )
      mainClock.autoAdvance = false

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))
      player.renderFirstFrame(true)
      val isPhotoVisibleWhileBuffering = runOnIdle { state.visualState.isPhotoVisible }
      val playWhenReadyWhileBuffering = player.playWhenReady
      player.setPlaybackState(Player.STATE_READY)
      val isPhotoVisibleOnReady = runOnIdle { state.visualState.isPhotoVisible }
      val playWhenReadyBeforeCrossfade = player.playWhenReady
      mainClock.advanceTimeBy(200L)

      assertThat(isPhotoVisibleWhileBuffering).isTrue()
      assertThat(playWhenReadyWhileBuffering).isFalse()
      assertThat(isPhotoVisibleOnReady).isFalse()
      assertThat(playWhenReadyBeforeCrossfade).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun playMotion_afterFirstFrameRenderedAndPhotoFrameSeekBuffering_keepsPhotoUntilReady() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = Tracks.EMPTY,
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player = player,
          initialShowMotion = false,
          initialConfig =
            MotionPhotoConfig(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
              transitionDurationMs = 0L,
            ),
        )
      player.setPlaybackState(Player.STATE_READY)
      player.renderFirstFrame(true)

      runOnIdle {
        player.setTracks(
          createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
        )
      }
      runOnIdle { state.playMotion() }
      val isPhotoVisibleWhileBuffering = runOnIdle { state.visualState.isPhotoVisible }
      val playWhenReadyWhileBuffering = player.playWhenReady
      player.setPlaybackState(Player.STATE_READY)

      runOnIdle {
        assertThat(isPhotoVisibleWhileBuffering).isTrue()
        assertThat(playWhenReadyWhileBuffering).isFalse()
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun config_loopModeToggledWhileShowingPhoto_seeksBetweenPhotoFrameAndStart() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
      )

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
    val positionWhenEnabledMs = runOnIdle { player.currentPosition }
    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START)

    runOnIdle {
      assertThat(positionWhenEnabledMs).isEqualTo(400L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }
  }

  @Test
  fun config_loopModeFromPhotoFrameBeforeFirstFrame_seeksToPhotoFrame() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        bufferingDelayMs = 10_000L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
      )

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    runOnIdle { assertThat(player.currentPosition).isEqualTo(400L) }
  }

  @Test
  fun config_loopModeFromPhotoFrameAfterFirstFrame_doesNotInterruptMotion() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
      )
    renderFirstFrameAndCompleteTransition(player)
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    runOnIdle {
      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }
  }

  @Test
  fun config_loopFromPhotoFrameDuringPhotoCrossfade_rewindsAfterTransition() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            transitionDurationMs = 200L,
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START,
          ),
      )
    renderFirstFrameAndCompleteTransition(player, transitionDurationMs = 200L)
    mainClock.autoAdvance = false
    player.setPosition(750L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()
    mainClock.advanceTimeBy(100L)

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
    val positionMidTransitionMs = runOnIdle { player.currentPosition }
    mainClock.advanceTimeBy(100L)

    assertThat(positionMidTransitionMs).isEqualTo(750L)
    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun showStillPhoto_metadataDuringCrossfadeWithResume_seeksAfterCrossfade() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        bufferingDelayMs = 100L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
          ),
      )
    player.renderFirstFrame(true)
    runOnIdle { state.showStillPhoto() }
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val seekPositionsMs = recordSeekPositionsMs(player)

    player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L))

    runOnIdle { assertThat(seekPositionsMs).isEmpty() }

    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

    assertThat(seekPositionsMs).containsExactly(600L)
  }

  @Test
  fun playMotion_duringCrossfadeAfterPhotoFrameChangeWithResume_keepsPosition() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        bufferingDelayMs = 100L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
          ),
      )
    player.renderFirstFrame(true)
    runOnIdle { state.showStillPhoto() }
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)
    player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L))

    runOnIdle { state.playMotion() }
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun config_boundariesAndLoopModeUpdatedTogether_seeksOnceToPhotoFrame() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
      )
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config =
      state.config.copy(
        rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
      )

    runOnIdle {
      assertThat(seekPositionsMs).containsExactly(300L)
      assertThat(player.currentPosition).isEqualTo(300L)
    }
  }

  @Test
  fun config_loopModeFromPhotoFrameAfterEndedAndRewound_seeksToPhotoFrame() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_OFF, transitionDurationMs = 0L),
      )
    renderFirstFrameAndCompleteTransition(player, transitionDurationMs = 0L)
    player.setPlaybackState(Player.STATE_ENDED)

    runOnIdle {
      state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
    }

    runOnIdle {
      assertThat(player.currentPosition).isEqualTo(400L)
      assertThat(player.playWhenReady).isTrue()
    }
  }

  @Test
  fun config_loopModeChangedDuringCrossfade_doesNotSeekMidCrossfade() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state = setContentWithMotionPhotoState(player)
    player.renderFirstFrame(true)
    runOnIdle { mainClock.autoAdvance = false }
    state.playMotion()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun config_loopModeChangedWhilePausedMidVideoWithResume_preservesPosition() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    player.setPosition(700L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    state.showStillPhoto()
    val listener = mock(Player.Listener::class.java)
    runOnIdle { player.addListener(listener) }

    state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    runOnIdle {
      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
      assertThat(player.currentPosition).isEqualTo(700L)
    }
  }

  @Test
  fun config_loopModeChangedAfterCancellingInitialCrossfadeWithResume_seeksToPhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )
      mainClock.autoAdvance = false
      player.renderFirstFrame(true)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2) }
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      state.config = state.config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.currentPosition).isEqualTo(400L)
    }

  @Test
  fun config_switchingFromPhotoFrameLoopToPlayToPhotoWhileBuffering_holdsPhotoUntilReady() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
              transitionDurationMs = 0L,
            ),
        )
      player.setPlaybackState(Player.STATE_READY)
      player.renderFirstFrame(true)
      runOnIdle { state.showStillPhoto() }
      runOnIdle { player.setPlaybackState(Player.STATE_READY) }
      runOnIdle { assertThat(player.currentPosition).isEqualTo(400L) }

      state.config = MotionPhotoConfig.PLAY_TO_PHOTO.copy(transitionDurationMs = 0L)
      state.playMotion()
      val isPhotoVisibleWhileBuffering = runOnIdle { state.visualState.isPhotoVisible }
      val playWhenReadyWhileBuffering = player.playWhenReady
      player.setPlaybackState(Player.STATE_READY)

      runOnIdle {
        assertThat(isPhotoVisibleWhileBuffering).isTrue()
        assertThat(playWhenReadyWhileBuffering).isFalse()
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun config_loopingDisabledWhileEnded_marksMotionEndedAndShowsPhoto() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(durationMs = 1_000L).apply {
        repeatMode = Player.REPEAT_MODE_ONE
        removeCommands(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
        setPlaybackState(Player.STATE_ENDED)
      }
    val state =
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig.LOOP.copy(transitionDurationMs = 0L),
      )
    assertThat(player.playbackState).isEqualTo(Player.STATE_ENDED)
    assertThat(player.playWhenReady).isTrue()

    state.config = MotionPhotoConfig.DEFAULT.copy(transitionDurationMs = 0L)

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }
  }

  private fun asSeekablePlayer(fakePlayer: FakePlayer): Player =
    object : ForwardingPlayer(fakePlayer) {
      override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands()
          .buildUpon()
          .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
          .build()

      override fun isCommandAvailable(command: @Player.Command Int): Boolean =
        command == Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM || super.isCommandAvailable(command)

      override fun seekTo(positionMs: Long) {
        fakePlayer.setPosition(positionMs)
      }
    }
}
