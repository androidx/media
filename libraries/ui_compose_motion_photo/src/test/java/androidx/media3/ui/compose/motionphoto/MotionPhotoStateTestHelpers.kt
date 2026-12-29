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

@file:OptIn(ExperimentalTestApi::class)

package androidx.media3.ui.compose.motionphoto

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.test.utils.FakePlayer
import com.google.errorprone.annotations.CanIgnoreReturnValue
import kotlinx.coroutines.CompletableDeferred

internal val testMediaItem: MediaItem = MediaItem.fromUri("file:///motion_photo.jpg")

@CanIgnoreReturnValue
internal fun ComposeUiTest.setContentWithMotionPhotoState(
  player: Player?,
  mediaItem: MediaItem = testMediaItem,
  initialShowMotion: Boolean = false,
  initialConfig: MotionPhotoConfig = MotionPhotoConfig.DEFAULT,
): MotionPhotoState {
  lateinit var state: MotionPhotoState
  setContent {
    state =
      rememberMotionPhotoState(
        player = player,
        mediaItem = mediaItem,
        initialShowMotion = initialShowMotion,
        initialConfig = initialConfig,
      )
  }
  return state
}

/**
 * Sets content with `initialShowMotion = true` and renders the first frame so motion playback is
 * active (assumes [player] prepares synchronously, e.g. `bufferingDelayMs = 0`).
 */
internal fun ComposeUiTest.setContentWithPlayingMotionPhotoState(
  player: FakePlayer,
  mediaItem: MediaItem = testMediaItem,
  initialConfig: MotionPhotoConfig = MotionPhotoConfig.DEFAULT,
): MotionPhotoState {
  val state =
    setContentWithMotionPhotoState(
      player = player,
      mediaItem = mediaItem,
      initialShowMotion = true,
      initialConfig = initialConfig,
    )
  player.renderFirstFrame(true)
  runOnIdle { check(player.playWhenReady) }
  return state
}

internal fun playbackError(message: String): PlaybackException =
  PlaybackException(message, /* cause= */ null, PlaybackException.ERROR_CODE_UNSPECIFIED)

internal fun createSeekableFakePlayer(
  durationMs: Long = 1_000L,
  mediaItem: MediaItem = testMediaItem,
  tracks: Tracks = Tracks.EMPTY,
  bufferingDelayMs: Long = 0L,
  isSeekable: Boolean = true,
  throwWhenCommandUnavailable: Boolean = false,
): FakePlayer =
  createMotionPhotoFakePlayer(
    mediaItem = mediaItem,
    durationMs = durationMs,
    tracks = tracks,
    bufferingDelayMs = bufferingDelayMs,
    isSeekable = isSeekable,
    throwWhenCommandUnavailable = throwWhenCommandUnavailable,
  )

/**
 * Renders the first frame on [player] and lets the crossfade from the still photo complete, after
 * which motion playback starts.
 */
internal fun ComposeUiTest.renderFirstFrameAndCompleteTransition(
  player: FakePlayer,
  transitionDurationMs: Long = MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS,
) {
  player.renderFirstFrame(true)
  runOnIdle { mainClock.advanceTimeBy(transitionDurationMs) }
}

/**
 * Completes [overlay] (simulating [MotionPhoto] finishing its crossfade or leaving composition) and
 * waits for [MotionPhotoState] to run reconciliation.
 */
internal fun ComposeUiTest.completePhotoCrossfade(overlay: CompletableDeferred<Unit>) {
  overlay.complete(Unit)
  waitForIdle()
}

/**
 * Returns a list that records the new position in milliseconds whenever [player] reports a seek
 * discontinuity.
 */
internal fun recordSeekPositionsMs(player: Player): List<Long> {
  val seekPositionsMs = mutableListOf<Long>()
  player.addListener(
    object : Player.Listener {
      override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: @Player.DiscontinuityReason Int,
      ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
          seekPositionsMs.add(newPosition.positionMs)
        }
      }
    }
  )
  return seekPositionsMs
}
