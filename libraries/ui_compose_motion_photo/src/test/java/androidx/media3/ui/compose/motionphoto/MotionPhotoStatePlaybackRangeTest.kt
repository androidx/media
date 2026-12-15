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
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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

/** Playback range, clipping boundary, and photo-frame metadata tests for [MotionPhotoState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MotionPhotoStatePlaybackRangeTest {

  @Test
  fun rememberMotionPhotoState_withStartBoundaryStartOfVideoAndOffset_setsClippingStartPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(200L)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(200L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs)
        .isEqualTo(200_000L)
    }

  @Test
  fun rememberMotionPhotoState_withStartBoundaryEndOfVideoAndNegativeOffset_setsClippingRelativeToDuration() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.END_OF_VIDEO.minusMs(300L)),
        )

      // Before duration is known, the unclipped item is prepared for metadata resolution while
      // keeping the photo visible and playback paused.
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.playWhenReady).isFalse()
      assertThat(state.visualState.isPhotoVisible).isTrue()

      player.setOriginalDuration(player.currentTimeline.getWindow(0, Timeline.Window()).uid, 1_000L)
      runOnIdle { player.renderFirstFrame(true) }

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(700L)
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }

      // An offset that reaches before the start of the video is clamped to it.
      state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO.minusMs(1_500L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
      assertThat(player.playWhenReady).isTrue()

      // A start at the end of the video leaves nothing to play: playback pauses and the photo is
      // shown without cancelling the motion request or mutating the clipped item on the player.
      state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO)

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      // Restoring a valid offset resumes playback in place after the crossfade from the still photo
      // completes, without resetting the first-frame gate.
      state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO.minusMs(300L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(700L)
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isFalse()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenStartBoundaryUpdated_updatesClippedMediaItemInPlaceAndRestartsFromStartPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(200L)),
        )
      val clippedItemUid = player.currentTimeline.getWindow(0, Timeline.Window()).uid
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(200L)
      assertThat(state.visualState.isPhotoVisible).isFalse()
      player.setPosition(300L)

      state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO.minusMs(350L))

      // The clipped item is updated in place and playback restarts from the new start position
      // without resetting the first-frame gate.
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(650L)
      assertThat(player.currentTimeline.getWindow(0, Timeline.Window()).uid)
        .isEqualTo(clippedItemUid)
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isTrue()
      assertThat(state.visualState.isPhotoVisible).isFalse()

      // Without COMMAND_CHANGE_MEDIA_ITEMS, in-place clipping updates are skipped until the
      // command becomes available.
      player.removeCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)
      state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO.minusMs(200L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(650L)

      player.addCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(800L)
      }

      // An offset equal to the video duration leaves an empty playback range.
      state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(1_000L))

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun config_withClippedMediaItem_ignoresClippedDurationAndUsesOriginalDuration() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(600L)),
        )
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(600L)

      // A prepared clipped item reports the clipped window length (400ms) as its duration and the
      // duration of the whole video as the original duration of its period.
      val uid = player.currentTimeline.getWindow(0, Timeline.Window()).uid
      player.setDuration(uid, 400L)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(600L)
        assertThat(player.playWhenReady).isTrue()
      }

      player.setOriginalDuration(uid, 1_200L)
      runOnIdle {
        state.config = state.config.copy(rangeStart = Boundary.END_OF_VIDEO.minusMs(300L))
      }

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(900L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerAlreadyHoldsClippedMediaItem_adoptsClippingWithoutSettingItemAgain() =
    runComposeUiTest {
      // A player handed over across a configuration change already plays the clipped item.
      val player =
        createSeekableFakePlayer(
          durationMs = 800L,
          mediaItem =
            testMediaItem
              .buildUpon()
              .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(200L).build()
              )
              .build(),
        )
      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)
      player.pause()
      player.setPosition(300L)
      val clippedItemUid = player.currentTimeline.getWindow(0, Timeline.Window()).uid

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            resumeVideoFromPreviousPosition = true,
            rangeStart = Boundary.START_OF_VIDEO.plusMs(200L),
          ),
      )

      assertThat(player.currentTimeline.getWindow(0, Timeline.Window()).uid)
        .isEqualTo(clippedItemUid)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(200L)
      assertThat(player.currentPosition).isEqualTo(300L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryStartOfVideoAndOffset_setsClippingEndPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO.plusMs(400L)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(400L)
    }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryEndOfVideoAndNegativeOffset_setsClippingRelativeToDuration() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO.plusMs(400L)),
        )
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(400L)

      // Switching to Boundary.END_OF_VIDEO while duration is still unknown keeps the photo visible
      // and pauses playback until the original duration is reported.
      state.config = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(300L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(400L)
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.playWhenReady).isFalse()
      assertThat(state.visualState.isPhotoVisible).isTrue()

      player.setOriginalDuration(player.currentTimeline.getWindow(0, Timeline.Window()).uid, 1_000L)
      runOnIdle { player.renderFirstFrame(true) }

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }

      // When the original duration becomes unknown again (e.g. C.TIME_UNSET), playback pauses and
      // the photo is shown again rather than keeping the previously cached duration.
      player.setOriginalDuration(
        player.currentTimeline.getWindow(0, Timeline.Window()).uid,
        C.TIME_UNSET,
      )

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }
    }

  @Test
  fun config_whenEndUpdated_replacesClippedMediaItemKeepingPosition() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
      )
    val clippedItemUid = player.currentTimeline.getWindow(0, Timeline.Window()).uid
    player.setPosition(250L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs)
      .isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.visualState.isPhotoVisible).isFalse()

    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

    // The start position is unchanged, so the clipped item is updated in place keeping the
    // current playback position and without resetting the first-frame gate.
    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
    assertThat(player.currentTimeline.getWindow(0, Timeline.Window()).uid).isEqualTo(clippedItemUid)
    assertThat(player.currentPosition).isEqualTo(250L)
    assertThat(player.playWhenReady).isTrue()
    assertThat(state.visualState.isPhotoVisible).isFalse()

    // An end boundary beyond the video duration is passed through and clamped by the player.
    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(1_500L))

    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(1_500L)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun config_whenEndBoundaryUpdatedToBeforeCurrentPosition_restartsFromStartPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
        )
      player.setPosition(800L)

      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

      // The current position lies beyond the new range, so playback restarts from its start.
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenEndBoundaryUpdatedToCurrentPosition_restartsFromStartPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
        )
      // Paused so that the position does not advance before the config change is applied.
      player.pause()
      player.setPosition(500L)

      // The new range [100ms, 600ms] is exactly as long as the current position.
      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun config_whenEndBoundaryUpdatedToJustAfterCurrentPosition_keepsPosition() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
      )
    // Paused so that the position does not advance before the config change is applied.
    player.pause()
    player.setPosition(499L)

    // The new range [100ms, 600ms] is 1ms longer than the current position.
    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
    assertThat(player.currentPosition).isEqualTo(499L)
  }

  @Test
  fun config_whenStartAndEndBoundaryUpdated_restartsFromNewStartPosition() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
      )
    player.setPosition(250L)

    state.config =
      state.config.copy(
        rangeStart = Boundary.START_OF_VIDEO.plusMs(200L),
        rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L),
      )

    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(200L)
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
    assertThat(player.currentPosition).isEqualTo(0L)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun config_whenEndBoundaryUpdatedWhileShowingPhotoWithResumeFromPreviousPosition_keepsPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig =
            MotionPhotoConfig(
              resumeVideoFromPreviousPosition = true,
              rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
            ),
        )
      state.showStillPhoto()
      player.setPosition(300L)
      assertThat(player.playWhenReady).isFalse()

      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
      assertThat(player.currentPosition).isEqualTo(300L)
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun config_whenEndBoundaryUpdatedDuringPhotoCrossfade_defersRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state = setContentWithPlayingMotionPhotoState(player)
    mainClock.autoAdvance = false
    player.setPosition(300L)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
    assertThat(seekPositionsMs).isEmpty()

    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

    assertThat(seekPositionsMs).containsExactly(0L)
  }

  @Test
  fun config_whenStartBoundaryUpdatedDuringPhotoCrossfade_defersRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state = setContentWithPlayingMotionPhotoState(player)
    mainClock.autoAdvance = false
    player.setPosition(300L)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
    assertThat(seekPositionsMs).isEmpty()

    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

    assertThat(seekPositionsMs).containsExactly(0L)
  }

  @Test
  fun config_whenEndBoundaryMovedBeforePositionDuringPhotoCrossfade_defersRewind() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(200L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(200L)
      assertThat(seekPositionsMs).isEmpty()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun config_whenResumeEnabledAfterStartChangeDuringPhotoCrossfade_stillRewinds() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))
      state.config = state.config.copy(resumeVideoFromPreviousPosition = true)

      assertThat(seekPositionsMs).isEmpty()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun config_whenStartBoundaryAndResumeUpdatedDuringPhotoCrossfade_defersRewind() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config =
        state.config.copy(
          rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
          resumeVideoFromPreviousPosition = true,
        )

      assertThat(seekPositionsMs).isEmpty()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun config_whenEndBoundaryAndResumeUpdatedDuringPhotoCrossfade_cancelsRewind() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      state.config =
        state.config.copy(
          rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L),
          resumeVideoFromPreviousPosition = true,
        )

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }

  @Test
  fun config_whenEndMovedBeforePositionAndResumeEnabledDuringPhotoCrossfade_stillRewinds() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config =
        state.config.copy(
          rangeEnd = Boundary.START_OF_VIDEO.plusMs(200L),
          resumeVideoFromPreviousPosition = true,
        )

      assertThat(seekPositionsMs).isEmpty()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun config_startChangedWithResumeDuringPhotoCrossfade_defersRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    player.setPosition(300L)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

    assertThat(seekPositionsMs).isEmpty()

    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

    assertThat(seekPositionsMs).containsExactly(0L)
  }

  @Test
  fun config_endMovedBeforePositionWithResumeDuringPhotoCrossfade_defersRewind() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(200L))

      assertThat(seekPositionsMs).isEmpty()

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS * 3 / 4)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun playMotion_afterStartChangeWithResumeDuringPhotoCrossfade_rewinds() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    player.setPosition(300L)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 4)
    val seekPositionsMs = recordSeekPositionsMs(player)
    state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

    state.playMotion()

    assertThat(seekPositionsMs).containsExactly(0L)

    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    assertThat(seekPositionsMs).containsExactly(0L)
  }

  @Test
  fun rememberMotionPhotoState_whenPlayerAlreadyHoldsMediaItemAndEndBoundaryChangesWithResumeFalse_rewindsToDefaultPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      player.pause()
      player.setPosition(300L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            resumeVideoFromPreviousPosition = false,
            rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L),
          ),
      )

      assertThat(player.currentTimeline.getWindow(0, Timeline.Window()).uid)
        .isEqualTo(MOTION_PHOTO_WINDOW_UID)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun config_whenEndBoundaryUpdatedWhileShowingPhoto_keepsPlayWhenReadyFalse() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state = setContentWithMotionPhotoState(player)
    assertThat(player.playWhenReady).isFalse()

    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L))

    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(600L)
    assertThat(player.playWhenReady).isFalse()
    assertThat(state.visualState.isPhotoVisible).isTrue()
  }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryBeyondUnknownDuration_setsClippedMediaItemOnce() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO.plusMs(1_500L)),
      )
      val initialClippedItem = checkNotNull(player.currentMediaItem)
      assertThat(initialClippedItem.clippingConfiguration.endPositionMs).isEqualTo(1_500L)

      // Learning the duration does not update the clipped item again.
      player.setOriginalDuration(player.currentTimeline.getWindow(0, Timeline.Window()).uid, 1_000L)

      runOnIdle {
        assertThat(player.currentMediaItem).isSameInstanceAs(initialClippedItem)
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun toggle_whilePlaybackRangeEmpty_cancelsMotionRequest() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            rangeStart = Boundary.START_OF_VIDEO.plusMs(500L),
            rangeEnd = Boundary.START_OF_VIDEO.plusMs(500L),
          ),
      )
    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()

    state.toggle()

    // Making the range valid afterward does not start playback because toggle() cancelled the
    // motion request.
    state.config = MotionPhotoConfig.DEFAULT

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryLessThanOrEqualToStartBoundary_keepsPhotoVisibleAndPauses() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              rangeStart = Boundary.START_OF_VIDEO.plusMs(500L),
              rangeEnd = Boundary.START_OF_VIDEO.plusMs(500L),
            ),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      // An end before the start leaves nothing to play either.
      state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(600L))

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      // Changing only rangeEnd from Boundary.START_OF_VIDEO to Boundary.END_OF_VIDEO makes the
      // range valid and resumes playback.
      state.config = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO)
      assertThat(player.playWhenReady).isFalse()

      state.config = state.config.copy(rangeEnd = Boundary.END_OF_VIDEO)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withStartBoundaryPhotoFrameAndMetadata_setsClippingToMetadataTimestampAndOffset() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.minusMs(50L)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(350L)
    }

  @Test
  fun rememberMotionPhotoState_withStartBoundaryPhotoFrameAtOrBeyondVideoDuration_keepsPhotoVisibleAndPauses() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 1_000_000L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      // A photo frame beyond the video duration also leaves nothing to play.
      player.setTracks(
        createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 1_200_000L)
      )

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }
    }

  @Test
  fun rememberMotionPhotoState_withPhotoFrameFallbackAndOffsetsAroundPhotoFrame_playsEndOfVideo() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            rangeStart = Boundary.PHOTO_FRAME.minusMs(300L),
            rangeEnd = Boundary.PHOTO_FRAME.plusMs(300L),
          ),
      )

      // The still photo is treated as the last frame of the video, so the range around it becomes
      // the last 300ms of the video, with the end clamped to it.
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(700L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs)
        .isEqualTo(C.TIME_END_OF_SOURCE)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withPlayToPhotoPresetAndPhotoFrameAtStartOfVideo_keepsPhotoVisibleAndPauses() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 0L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerBecomesReadyWithoutReportingTracks_fallsBackToEndOfVideo() =
    runComposeUiTest {
      // The player is still buffering the item when the state binds and never reports any tracks.
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
        )

      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

      runOnIdle {
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
        assertThat(player.playWhenReady).isTrue()
      }

      player.renderFirstFrame(true)
      runOnIdle { assertThat(state.visualState.isPhotoVisible).isFalse() }

      // Rebuffering after tracks were already treated as known keeps the fallback clipping and
      // continues playing without showing the still photo again.
      player.setPlaybackState(Player.STATE_BUFFERING)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
        assertThat(player.playWhenReady).isTrue()
        assertThat(state.visualState.isPhotoVisible).isFalse()
      }
    }

  @Test
  fun rememberMotionPhotoState_whenTracksNoLongerCarryMotionPhotoMetadata_doesNotKeepStalePhotoFrame() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
        )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(401_000L)
      assertThat(state.visualState.isPhotoVisible).isFalse()

      // Populated tracks without the metadata treat the still photo as the last frame of the video
      // again, so the end boundary is updated in place to the end of the video.
      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      runOnIdle {
        assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }

      // Restoring the metadata resumes playback, then removing COMMAND_GET_TRACKS resets the
      // cached timestamp rather than keeping the stale photo frame.
      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))
      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(401_000L)
      }

      player.removeCommands(Player.COMMAND_GET_TRACKS)

      runOnIdle {
        assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun rememberMotionPhotoState_withPlayToPhotoPresetAndMetadata_setsClippingEndToPhotoFrameInUs() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_666L),
        )

      setContentWithMotionPhotoState(
        player = player,
        mediaItem = testMediaItem,
        initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs).isEqualTo(0L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(601_666L)
    }

  @Test
  fun rememberMotionPhotoState_withStartBoundaryPhotoFrameWithoutMetadata_leavesNothingToPlay() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME),
        )

      // The still photo is treated as the last frame of the video, so a start at or after it leaves
      // nothing to play: the unclipped item stays on the player with the photo visible and playback
      // paused, without cancelling the motion request.
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      state.config = state.config.copy(rangeStart = Boundary.PHOTO_FRAME.plusMs(100L))

      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      // A negative offset resolves relative to Boundary.END_OF_VIDEO rather than staying unset.
      state.config = state.config.copy(rangeStart = Boundary.PHOTO_FRAME.minusMs(200L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(800L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withBoundaryPhotoFrameAndUnsetMetadataTimestamp_fallsBackToEndOfVideo() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = C.TIME_UNSET),
        )

      setContentWithMotionPhotoState(
        player = player,
        initialConfig =
          MotionPhotoConfig(
            rangeStart = Boundary.PHOTO_FRAME.minusMs(400L),
            rangeEnd = Boundary.PHOTO_FRAME.minusMs(100L),
          ),
      )

      // Both boundaries resolve relative to the end of the video, without the photo frame
      // tolerance.
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(600L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)
    }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryPhotoFrameWithoutGetTracksCommandAndUnknownDuration_fallsBackToEndOfVideoOnceDurationIsKnown() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 100L)
      player.removeCommands(Player.COMMAND_GET_TRACKS)

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
        )

      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      player.setOriginalDuration(player.currentTimeline.getWindow(0, Timeline.Window()).uid, 1_000L)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
        assertThat(player.playWhenReady).isFalse()
      }

      renderFirstFrameAndCompleteTransition(player)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withPlayToPhotoPreset_showsPhotoWhenPlaybackEnds() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
        )
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(401_000L)
      assertThat(state.visualState.isPhotoVisible).isFalse()

      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }
    }

  @Test
  fun rememberMotionPhotoState_whenTracksChangeWithMotionPhotoMetadata_updatesClippingConfiguration() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )

      setContentWithMotionPhotoState(
        player = player,
        mediaItem = testMediaItem,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME),
      )
      // Tracks without MotionPhotoMetadata treat the still photo as the last frame of the video, so
      // a start at the photo frame leaves nothing to play and the unclipped item on the player.
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 320_000L))

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(320L)
      }
    }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryPhotoFrameAndDurationKnownBeforeTracks_playsToEndOfVideoOnceTracksAreKnown() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      val setClippingEndPositionsUs = recordSetClippingEndPositionsUs(player)

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
        )

      // The photo frame stays unresolved until the tracks of the item are known, so the unclipped
      // item stays on the player with the photo visible and playback paused.
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(setClippingEndPositionsUs).isEmpty()
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      // Tracks without MotionPhotoMetadata fall back to the end of the video, so the unclipped item
      // plays as it is without being set again, once its first frame has rendered underneath the
      // photo and the crossfade has completed.
      runOnIdle {
        assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
        assertThat(setClippingEndPositionsUs).isEmpty()
        assertThat(player.playWhenReady).isFalse()
      }
      renderFirstFrameAndCompleteTransition(player)
      assertThat(player.playWhenReady).isTrue()

      // The tracks reported again do not set the item either.
      player.setTracks(createTestTracks(selectedVideoTrackIndex = 1))

      runOnIdle {
        assertThat(setClippingEndPositionsUs).isEmpty()
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun rememberMotionPhotoState_withEndBoundaryPhotoFrameAndMetadataKnownAfterDuration_appliesPhotoFrameWithoutFallbackItem() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      val setClippingEndPositionsUs = recordSetClippingEndPositionsUs(player)

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(100L)),
      )
      assertThat(setClippingEndPositionsUs).isEmpty()

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 320_000L))

      runOnIdle {
        assertThat(setClippingEndPositionsUs).containsExactly(220_000L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(220_000L)
      }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerAlreadyReadyWithoutTracks_fallsBackToEndOfVideoImmediately() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 0L)
      player.prepare()

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenUnpreparedPlayerBecomesReadySynchronouslyDuringBind_fallsBackToEndOfVideoImmediately() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 0L)

      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
      )

      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerAlreadyEndedWithoutTracks_fallsBackToEndOfVideoImmediately() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      player.setPlaybackState(Player.STATE_ENDED)

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerEndsWithoutReportingTracks_fallsBackToEndOfVideo() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
      )
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)

      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
      }
    }

  @Test
  fun rememberMotionPhotoState_whenFreshPlayerBecomesReadySynchronouslyDuringBindWithoutDuration_fallsBackOnceDurationIsKnown() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(300L)),
        )

      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      player.setOriginalDuration(player.currentTimeline.getWindow(0, Timeline.Window()).uid, 1_000L)

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(700L)
        assertThat(player.playWhenReady).isTrue()
      }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerStopsWithEmptyTracks_doesNotFallBackBeforeRePreparing() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          bufferingDelayMs = 100L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      val setClippingEndPositionsUs = recordSetClippingEndPositionsUs(player)

      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(100L)),
      )
      assertThat(setClippingEndPositionsUs).containsExactly(300_000L)

      // Stop and re-prepare into STATE_BUFFERING, then clear tracks via EVENT_TRACKS_CHANGED
      // while buffering (matching ExoPlayer's lifecycle).
      player.stop()
      runOnIdle { player.prepare() }
      runOnIdle { player.setTracks(Tracks.EMPTY) }

      runOnIdle {
        assertThat(setClippingEndPositionsUs).containsExactly(300_000L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(300_000L)
      }

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))

      runOnIdle {
        assertThat(setClippingEndPositionsUs).containsExactly(300_000L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(300_000L)
      }
    }

  @Test
  fun rememberMotionPhotoState_whenTracklessPlayerStopsAndRePrepares_resetsKnownTracksInIdle() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(100L)),
        )
      ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)
        assertThat(player.playWhenReady).isTrue()
      }

      player.stop()
      runOnIdle { player.prepare() }
      player.renderFirstFrame(true)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      // Transitioning through STATE_IDLE with empty tracks reset hasKnownTracks, so playback waits
      // even after a first frame rather than keeping the stale fallback state.
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      player.setTracks(createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L))

      runOnIdle {
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(300_000L)
        assertThat(player.playWhenReady).isFalse()
      }

      renderFirstFrameAndCompleteTransition(player)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerReplacedWithBufferingPlayer_doesNotCarryOverHasKnownTracks() =
    runComposeUiTest {
      val firstPlayer =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )
      val secondPlayer = createSeekableFakePlayer(durationMs = 1_000L, bufferingDelayMs = 100L)
      var currentPlayer by mutableStateOf(firstPlayer)

      setContent {
        val unused =
          rememberMotionPhotoState(
            player = currentPlayer,
            mediaItem = testMediaItem,
            initialShowMotion = true,
            initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.minusMs(100L)),
          )
      }
      assertThat(firstPlayer.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)

      secondPlayer.prepare()
      currentPlayer = secondPlayer

      // Replacing with an already-buffering player must reset hasKnownTracks so secondPlayer stays
      // unclipped and paused until its own tracks are reported.
      runOnIdle {
        assertThat(secondPlayer.currentMediaItem).isEqualTo(testMediaItem)
        assertThat(secondPlayer.playWhenReady).isFalse()
      }

      secondPlayer.setTracks(
        createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
      )

      runOnIdle {
        assertThat(secondPlayer.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(300_000L)
        assertThat(secondPlayer.playWhenReady).isFalse()
      }

      renderFirstFrameAndCompleteTransition(secondPlayer)

      assertThat(secondPlayer.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withStartAndEndBoundaryAtSamePhotoFrame_keepsPhotoVisibleAndPauses() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME, rangeEnd = Boundary.PHOTO_FRAME),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_withPhotoFrameEndAndNonZeroOffset_doesNotApplyPhotoFrameTolerance() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(500L)),
        )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(900_000L)

      state.config = state.config.copy(rangeEnd = Boundary.PHOTO_FRAME.minusMs(1L))

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(399_000L)
    }

  @Test
  fun rememberMotionPhotoState_withPhotoFrameStartOffsetOneMsBeforeEnd_clipsRangeWithTolerance() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        )
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            rangeStart = Boundary.PHOTO_FRAME.minusMs(1L),
            rangeEnd = Boundary.PHOTO_FRAME,
          ),
      )

      // The range [399ms, 400ms] is not empty, and the tolerance is applied to the end position.
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs)
        .isEqualTo(399_000L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(401_000L)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenEndBoundaryUpdatedToPhotoFrameAtCurrentPosition_restartsFromStartOfRange() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L),
        )
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
        )
      // 500ms into the [100ms, 1000ms] range is 600ms in the video, right at the photo frame.
      player.setPosition(500L)

      state.config = state.config.copy(rangeEnd = Boundary.PHOTO_FRAME)

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(601_000L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun rememberMotionPhotoState_withPreloadedReadyPlayerAndUpdatedClipping_seeksOnce() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      player.prepare()
      val seekPositionsMs = recordSeekPositionsMs(player)

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
      )

      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
    }

  @Test
  fun rememberMotionPhotoState_withPreloadedIdlePlayerAndUpdatedClipping_seeksOnce() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val seekPositionsMs = recordSeekPositionsMs(player)

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L)),
      )

      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
    }

  @Test
  fun rememberMotionPhotoState_withEmptyPlayerWhenSynchronousPreparePopulatesMetadata_doesNotSeek() =
    runComposeUiTest {
      val fakePlayer = FakePlayer(bufferingDelayMs = 10_000L)
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun prepare() {
            super.prepare()
            val windowUid = fakePlayer.currentTimeline.getWindow(0, Timeline.Window()).uid
            fakePlayer.setOriginalDuration(windowUid, 1_000L)
            fakePlayer.setTracks(
              createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
            )
          }
        }
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      setContentWithMotionPhotoState(player, initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO)

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
      assertThat(fakePlayer.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(401_000L)
    }

  @Test
  fun rememberMotionPhotoState_withPreloadedPlayerWhenSynchronousPreparePopulatesMetadata_seeksOnce() =
    runComposeUiTest {
      val fakePlayer =
        createSeekableFakePlayer(durationMs = C.TIME_UNSET, bufferingDelayMs = 10_000L).apply {
          setPosition(400L)
        }
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun prepare() {
            super.prepare()
            fakePlayer.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)
            fakePlayer.setTracks(
              createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
            )
          }
        }
      val seekPositionsMs = recordSeekPositionsMs(player)

      setContentWithMotionPhotoState(player, initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO)

      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(fakePlayer.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(401_000L)
    }

  @Test
  fun rememberMotionPhotoState_whenSynchronousPrepareClearsErrorAndPopulatesDuration_holdsPlayWhenReady() =
    runComposeUiTest {
      val fakePlayer =
        createSeekableFakePlayer(
          durationMs = C.TIME_UNSET,
          mediaItem = MediaItem.fromUri("file:///other_photo.jpg"),
          bufferingDelayMs = 10_000L,
        )
      fakePlayer.prepare()
      fakePlayer.setPlayerError(playbackError("Stale error"))
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun prepare() {
            super.prepare()
            val windowUid = fakePlayer.currentTimeline.getWindow(0, Timeline.Window()).uid
            fakePlayer.setOriginalDuration(windowUid, 1_000L)
            fakePlayer.setTracks(createTestTracks(selectedVideoTrackIndex = 0))
          }
        }
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L)),
      )

      verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())
    }

  @Test
  fun rememberMotionPhotoState_whenSynchronousPrepareUpdatesClippingAfterInitialReplace_seeksOnce() =
    runComposeUiTest {
      val initiallyClippedItem =
        testMediaItem
          .buildUpon()
          .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(100L).build()
          )
          .build()
      val fakePlayer =
        createSeekableFakePlayer(
          durationMs = 800L,
          mediaItem = initiallyClippedItem,
          bufferingDelayMs = 10_000L,
        )
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun prepare() {
            super.prepare()
            fakePlayer.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)
          }
        }
      val seekPositionsMs = recordSeekPositionsMs(player)

      setContentWithMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L)),
      )

      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(fakePlayer.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
      assertThat(fakePlayer.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)
    }

  @Test
  fun rememberMotionPhotoState_whenDurationClearsEmptyRangeWhileShowingPhoto_doesNotSeek() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = C.TIME_UNSET, bufferingDelayMs = 10_000L)
      setContentWithMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L)),
      )
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)

      runOnIdle {
        verify(listener, never())
          .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)
      }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayToPhotoFallsBackWithoutMetadataWhileShowingPhoto_doesNotSeek() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = Tracks.EMPTY,
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(player, initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO)
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

      runOnIdle {
        verify(listener, never())
          .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
      }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayToPhotoFallsBackAfterFirstFrameWhileShowingPhoto_doesNotSeek() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = Tracks.EMPTY,
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(player, initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO)
      player.renderFirstFrame(true)
      val listener = mock(Player.Listener::class.java)
      runOnIdle { player.addListener(listener) }

      player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS) }

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }

  @Test
  fun rememberMotionPhotoState_whenEmptyRangeClearsAtEndedDuringPhotoCrossfade_seeksOnce() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
          bufferingDelayMs = 10_000L,
        )
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L),
              transitionDurationMs = MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS,
            ),
        )
      renderFirstFrameAndCompleteTransition(player)
      mainClock.autoAdvance = false
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)
      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, C.TIME_UNSET)
      player.setPlaybackState(Player.STATE_ENDED)
      val seekPositionsMs = runOnIdle { recordSeekPositionsMs(player) }

      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)

      runOnIdle { assertThat(seekPositionsMs).isEmpty() }

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)

      assertThat(seekPositionsMs).containsExactly(0L)
    }

  @Test
  fun rememberMotionPhotoState_whenEmptyRangeClearsAtEndedWhileShowingPhoto_seeksOnce() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
          bufferingDelayMs = 10_000L,
        )
      setContentWithMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L)),
      )
      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, C.TIME_UNSET)
      player.setPosition(400L)
      player.setPlaybackState(Player.STATE_ENDED)
      val seekPositionsMs = runOnIdle { recordSeekPositionsMs(player) }

      player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)

      assertThat(runOnIdle { seekPositionsMs.toList() }).containsExactly(0L)
    }

  @Test
  fun playMotion_afterStopAwayFromStart_preparesAndSeeksOnceToStart() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTestTracks(selectedVideoTrackIndex = 0),
      )
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPosition(400L)
    player.stop()
    val seekPositionsMs = runOnIdle { recordSeekPositionsMs(player) }

    state.playMotion()

    runOnIdle {
      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    }
  }

  @Test
  fun playMotion_afterStopAwayFromStartWithResumeTrue_preparesWithoutSeeking() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTestTracks(selectedVideoTrackIndex = 0),
      )
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    player.setPosition(400L)
    player.stop()
    val listener = mock(Player.Listener::class.java)
    runOnIdle { player.addListener(listener) }

    state.playMotion()

    runOnIdle {
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }
  }

  @Test
  fun playMotion_afterShowStillPhotoWithoutSeekCommand_seeksToStart() = runComposeUiTest {
    val fakePlayer =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTestTracks(selectedVideoTrackIndex = 0),
      )
    var isSeekCommandAvailable = true
    val player =
      object : ForwardingPlayer(fakePlayer) {
        override fun isCommandAvailable(command: @Player.Command Int): Boolean =
          if (command == Player.COMMAND_SEEK_TO_DEFAULT_POSITION) {
            isSeekCommandAvailable
          } else {
            super.isCommandAvailable(command)
          }
      }
    val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
    renderFirstFrameAndCompleteTransition(fakePlayer)
    fakePlayer.setPosition(400L)
    isSeekCommandAvailable = false
    mainClock.autoAdvance = false
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
    isSeekCommandAvailable = true
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.playMotion()

    assertThat(runOnIdle { seekPositionsMs.toList() }).containsExactly(0L)
  }

  @Test
  fun config_whenEmptyRangeClearsWhileStoppedAwayFromStart_preparesAndSeeksOnce() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )
      val state = setContentWithPlayingMotionPhotoState(player)
      player.setPosition(400L)
      player.stop()
      runOnIdle { state.config = MotionPhotoConfig(rangeStart = Boundary.END_OF_VIDEO) }
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config = MotionPhotoConfig.DEFAULT

      runOnIdle {
        assertThat(seekPositionsMs).containsExactly(0L)
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      }
    }

  @Test
  fun config_whenEmptyRangeClearsWhileStoppedShowingPhoto_doesNotSeek() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTestTracks(selectedVideoTrackIndex = 0),
      )
    val state = setContentWithMotionPhotoState(player)
    player.stop()
    runOnIdle { state.config = MotionPhotoConfig(rangeStart = Boundary.END_OF_VIDEO) }
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.config = MotionPhotoConfig.DEFAULT

    runOnIdle {
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }
  }

  @Test
  fun config_whenEmptyRangeClearsWithStartChangeWhileStoppedAwayFromStart_preparesAndSeeksOnce() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTestTracks(selectedVideoTrackIndex = 0),
        )
      val state = setContentWithPlayingMotionPhotoState(player)
      player.setPosition(400L)
      player.stop()
      runOnIdle { state.config = MotionPhotoConfig(rangeStart = Boundary.END_OF_VIDEO) }
      val seekPositionsMs = recordSeekPositionsMs(player)

      state.config = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

      runOnIdle {
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
        assertThat(seekPositionsMs).containsExactly(0L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(100L)
      }
    }

  @Test
  fun config_whenBoundaryChangesAndResumeDisabledWhileShowingPhoto_seeksOnce() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    val state =
      setContentWithMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config =
      state.config.copy(
        rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L),
        resumeVideoFromPreviousPosition = false,
      )

    runOnIdle {
      assertThat(seekPositionsMs).containsExactly(0L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionMs).isEqualTo(900L)
    }
  }

  @Test
  fun rememberMotionPhotoState_withOverflowingPositiveStartOffset_leavesNothingToPlay() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 500_000L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.plusMs(Long.MAX_VALUE)),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_withTimeUnsetStartOffset_clampsToVideoStart() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 0L),
      )

    setContentWithMotionPhotoState(
      player,
      initialShowMotion = true,
      initialConfig = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.plusMs(C.TIME_UNSET)),
    )

    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(0L)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun rememberMotionPhotoState_withOverflowingPositiveEndOffset_clipsWithoutOverflow() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 500_000L),
        )

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(Long.MAX_VALUE)),
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(Long.MAX_VALUE)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withMaxPhotoPresentationTimestampEnd_clipsWithoutOverflow() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks =
            createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = Long.MAX_VALUE),
        )

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
      )

      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(Long.MAX_VALUE)
      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withMinValueEndOffsetAtZeroPhotoFrame_leavesNothingToPlay() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 0L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(Long.MIN_VALUE)),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_withTimeUnsetEndOffsetAtZeroPhotoFrame_leavesNothingToPlay() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 0L),
        )

      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(C.TIME_UNSET)),
        )

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_negativeStartOfVideoOffset_clampsToZeroWithoutDuration() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = C.TIME_UNSET)

      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.minusMs(500L)),
      )

      val clipping = player.currentMediaItem!!.clippingConfiguration
      assertThat(clipping.startPositionUs).isEqualTo(0L)
      assertThat(clipping.endPositionUs).isEqualTo(C.TIME_END_OF_SOURCE)
    }

  @Test
  fun rememberMotionPhotoState_positiveEndOfVideoOffset_clampsToEndOfSource() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = C.TIME_UNSET)

    setContentWithMotionPhotoState(
      player,
      initialShowMotion = true,
      initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.plusMs(500L)),
    )

    val clipping = player.currentMediaItem!!.clippingConfiguration
    assertThat(clipping.startPositionUs).isEqualTo(0L)
    assertThat(clipping.endPositionUs).isEqualTo(C.TIME_END_OF_SOURCE)
  }

  @Test
  fun rememberMotionPhotoState_positiveEndOfVideoStart_leavesNothingToPlay() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)

    val state =
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeStart = Boundary.END_OF_VIDEO.plusMs(500L)),
      )

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun rememberMotionPhotoState_negativeStartOfVideoEnd_leavesNothingToPlay() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)

    val state =
      setContentWithMotionPhotoState(
        player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(rangeEnd = Boundary.START_OF_VIDEO.minusMs(500L)),
      )

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun config_resumeDisabledWithEndUpdateBeforeFirstFrame_seeksToStart() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L),
        bufferingDelayMs = 10_000L,
      )
    player.prepare()
    player.setPosition(250L)
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )

    state.config =
      state.config.copy(resumeVideoFromPreviousPosition = false, rangeEnd = Boundary.PHOTO_FRAME)

    runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
  }

  @Test
  fun config_resumeDisabledBeforeFirstFrameWithEmptyRange_rewinds() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = C.TIME_UNSET,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    player.prepare()
    player.setPosition(250L)
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            resumeVideoFromPreviousPosition = true,
            rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L),
          ),
      )

    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)
    val positionWhileRangeEmptyMs = runOnIdle { player.currentPosition }
    player.setOriginalDuration(MOTION_PHOTO_WINDOW_UID, 1_000L)

    runOnIdle {
      assertThat(positionWhileRangeEmptyMs).isEqualTo(0L)
      assertThat(player.currentPosition).isEqualTo(0L)
    }
  }

  @Test
  fun config_resumeDisabledAfterFirstFrameWithEmptyRange_rewinds() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    renderFirstFrameAndCompleteTransition(player)
    mainClock.autoAdvance = false
    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO)
    runOnIdle { player.setPosition(250L) }

    state.config =
      state.config.copy(
        resumeVideoFromPreviousPosition = false,
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
      )
    val positionWhileRangeEmptyMs = runOnIdle { player.currentPosition }
    state.config = state.config.copy(rangeEnd = Boundary.END_OF_VIDEO.minusMs(100L))

    runOnIdle {
      assertThat(positionWhileRangeEmptyMs).isEqualTo(0L)
      assertThat(player.currentPosition).isEqualTo(400L)
    }
  }

  @Test
  fun config_resumeDisabledAndRangeRestoredAfterFirstFrame_rewinds() = runComposeUiTest {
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
          MotionPhotoConfig(resumeVideoFromPreviousPosition = true, transitionDurationMs = 0L),
      )
    renderFirstFrameAndCompleteTransition(player, transitionDurationMs = 0L)
    mainClock.autoAdvance = false
    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO)
    runOnIdle { player.setPosition(250L) }

    state.config =
      state.config.copy(resumeVideoFromPreviousPosition = false, rangeEnd = Boundary.END_OF_VIDEO)

    runOnIdle {
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isTrue()
    }
  }

  @Test
  fun config_resumeDisabledAndRangeEmptiedAfterFirstFrame_rewinds() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    renderFirstFrameAndCompleteTransition(player)
    mainClock.autoAdvance = false
    player.setPosition(250L)

    state.config =
      state.config.copy(resumeVideoFromPreviousPosition = false, rangeEnd = Boundary.START_OF_VIDEO)

    runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
  }

  @Test
  fun rememberMotionPhotoState_preloadedIdleAtZeroWithSynchronousPrepare_doesNotSeek() =
    runComposeUiTest {
      val fakePlayer =
        createSeekableFakePlayer(durationMs = C.TIME_UNSET, bufferingDelayMs = 10_000L)
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun prepare() {
            super.prepare()
            fakePlayer.setOriginalDuration("motion_photo", 1_000L)
            fakePlayer.setTracks(
              createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L)
            )
          }
        }
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      setContentWithMotionPhotoState(player, initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO)

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
      assertThat(fakePlayer.currentMediaItem?.clippingConfiguration?.endPositionUs)
        .isEqualTo(401_000L)
    }

  @Test
  fun rememberMotionPhotoState_customPhotoFrameTimestamp_overridesMetadata() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 650L),
      )
    val endPositionUs = player.currentMediaItem?.clippingConfiguration?.endPositionUs

    state.config =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        photoFrameTimestampMs = 650L,
      )

    runOnIdle {
      assertThat(endPositionUs).isEqualTo(651_000L)
      assertThat(player.currentPosition).isEqualTo(650L)
    }
  }

  @Test
  fun config_photoFrameTimestampUpdated_updatesClippingAndStartPosition() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 500_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            rangeEnd = Boundary.PHOTO_FRAME.plusMs(100L),
            photoFrameTimestampMs = 300L,
          ),
      )
    val initialEndPositionUs = player.currentMediaItem?.clippingConfiguration?.endPositionUs
    val initialPositionMs = player.currentPosition

    state.config = state.config.copy(photoFrameTimestampMs = 700L)
    val updatedEndPositionUs = runOnIdle {
      player.currentMediaItem?.clippingConfiguration?.endPositionUs
    }
    val updatedPositionMs = player.currentPosition

    state.config = state.config.copy(photoFrameTimestampMs = C.TIME_UNSET)

    runOnIdle {
      assertThat(initialEndPositionUs).isEqualTo(400_000L)
      assertThat(initialPositionMs).isEqualTo(300L)
      assertThat(updatedEndPositionUs).isEqualTo(800_000L)
      assertThat(updatedPositionMs).isEqualTo(700L)
      assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(600_000L)
      assertThat(player.currentPosition).isEqualTo(500L)
    }
  }

  @Test
  fun config_photoFrameTimestampUpdatedWithoutClippingChange_updatesStartPosition() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 500_000L),
        )
      val state =
        setContentWithMotionPhotoState(
          player = player,
          initialConfig =
            MotionPhotoConfig(
              loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
              photoFrameTimestampMs = 300L,
            ),
        )
      val initialPositionMs = player.currentPosition

      state.config = state.config.copy(photoFrameTimestampMs = 700L)
      val updatedPositionMs = runOnIdle { player.currentPosition }

      state.config = state.config.copy(photoFrameTimestampMs = C.TIME_UNSET)

      runOnIdle {
        assertThat(initialPositionMs).isEqualTo(300L)
        assertThat(updatedPositionMs).isEqualTo(700L)
        assertThat(player.currentPosition).isEqualTo(500L)
      }
    }

  @Test
  fun rememberMotionPhotoState_zeroPhotoFrameTimestamp_overridesMetadata() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 0L),
      )
    player.renderFirstFrame(true)
    val isPhotoVisibleForPlayToPhoto = runOnIdle { state.visualState.isPhotoVisible }
    val playWhenReadyForPlayToPhoto = player.playWhenReady

    state.config =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        photoFrameTimestampMs = 0L,
      )

    runOnIdle {
      assertThat(isPhotoVisibleForPlayToPhoto).isTrue()
      assertThat(playWhenReadyForPlayToPhoto).isFalse()
      assertThat(player.currentPosition).isEqualTo(0L)
    }
  }

  @Test
  fun config_photoFrameTimestampUpdatedBeforeTracksKnown_seeksImmediately() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = Tracks.EMPTY,
        bufferingDelayMs = 10_000L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
            photoFrameTimestampMs = 300L,
          ),
      )
    val initialPositionMs = player.currentPosition

    state.config = state.config.copy(photoFrameTimestampMs = 700L)

    runOnIdle {
      assertThat(initialPositionMs).isEqualTo(300L)
      assertThat(player.currentPosition).isEqualTo(700L)
    }
  }

  @Test
  fun rememberMotionPhotoState_photoFrameTimestampWithoutMetadata_suppressesFallback() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L, tracks = createTestTracks())
      val state =
        setContentWithMotionPhotoState(
          player = player,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 450L),
        )
      val endWithCustomMs = player.currentMediaItem?.clippingConfiguration?.endPositionUs

      state.config =
        MotionPhotoConfig(
          loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
          photoFrameTimestampMs = 450L,
        )
      val positionWithCustomMs = runOnIdle { player.currentPosition }

      state.config =
        MotionPhotoConfig.PLAY_TO_PHOTO.copy(
          loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
          photoFrameTimestampMs = C.TIME_UNSET,
        )

      runOnIdle {
        assertThat(endWithCustomMs).isEqualTo(451_000L)
        assertThat(positionWithCustomMs).isEqualTo(450L)
        assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
          .isEqualTo(C.TIME_END_OF_SOURCE)
        assertThat(player.currentPosition).isEqualTo(0L)
      }
    }

  @Test
  fun config_rangeEndExpandedToEndOfVideoWhilePlayingFromStart_preservesPosition() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialShowMotion = true,
          initialConfig =
            MotionPhotoConfig(
              rangeEnd = Boundary.END_OF_VIDEO.minusMs(300L),
              transitionDurationMs = 0L,
            ),
        )
      renderFirstFrameAndCompleteTransition(player, transitionDurationMs = 0L)
      mainClock.autoAdvance = false
      player.setPosition(250L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)

      state.config = state.config.copy(rangeEnd = Boundary.END_OF_VIDEO)

      runOnIdle { assertThat(player.currentPosition).isEqualTo(250L) }
    }

  @Test
  fun config_startBoundaryChangedWhileIdleWithResumeFollowedByConfigUpdate_rewindsOnPlayMotion() =
    runComposeUiTest {
      val player = createSeekableFakePlayer(durationMs = 1_000L)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )
      player.setPosition(250L)
      player.stop()

      runOnIdle {
        state.config = state.config.copy(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))
      }
      runOnIdle { state.config = state.config.copy(transitionDurationMs = 50L) }
      runOnIdle { state.playMotion() }

      runOnIdle { assertThat(player.currentPosition).isEqualTo(0L) }
    }

  @Test
  fun config_whenRangeStaysEmptyAfterMotionPlayed_doesNotSeekAgain() = runComposeUiTest {
    val player = createSeekableFakePlayer(tracks = createTestTracks(selectedVideoTrackIndex = 0))
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPosition(400L)
    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO)
    waitForIdle()
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(transitionDurationMs = 0L)
    waitForIdle()

    assertThat(seekPositionsMs).isEmpty()
  }

  @Test
  fun config_whenRangeEmptiesWhileShowingPhotoAfterMotionPlayed_doesNotSeek() = runComposeUiTest {
    val player = createSeekableFakePlayer(tracks = createTestTracks(selectedVideoTrackIndex = 0))
    val state = setContentWithPlayingMotionPhotoState(player)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO)
    waitForIdle()

    assertThat(seekPositionsMs).isEmpty()
  }

  @Test
  fun config_whenRangeEmptiesBeforeFirstFrame_doesNotSeek() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        tracks = createTestTracks(selectedVideoTrackIndex = 0),
        bufferingDelayMs = 10_000L,
      )
    val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(rangeEnd = Boundary.START_OF_VIDEO)
    waitForIdle()

    assertThat(seekPositionsMs).isEmpty()
  }

  @Test
  fun rememberMotionPhotoState_withoutGetCurrentMediaItemCommand_setsMediaItemOnce() =
    runComposeUiTest {
      val fakePlayer = FakePlayer(bufferingDelayMs = 0)
      fakePlayer.removeCommands(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
      var setMediaItemCalls = 0
      val player =
        object : ForwardingPlayer(fakePlayer) {
          override fun setMediaItem(mediaItem: MediaItem) {
            setMediaItemCalls++
            super.setMediaItem(mediaItem)
          }
        }

      setContentWithMotionPhotoState(player)

      assertThat(setMediaItemCalls).isEqualTo(1)
    }

  /**
   * Returns a list that records the clipping end position whenever [player]'s current media item
   * changes.
   */
  private fun recordSetClippingEndPositionsUs(player: FakePlayer): List<Long?> {
    val endPositionsUs = mutableListOf<Long?>()
    var previousMediaItem = player.currentMediaItem
    player.addListener(
      object : Player.Listener {
        override fun onTimelineChanged(
          timeline: Timeline,
          reason: @Player.TimelineChangeReason Int,
        ) {
          val currentMediaItem = player.currentMediaItem
          if (currentMediaItem !== previousMediaItem) {
            previousMediaItem = currentMediaItem
            endPositionsUs.add(currentMediaItem?.clippingConfiguration?.endPositionUs)
          }
        }
      }
    )
    return endPositionsUs
  }
}
