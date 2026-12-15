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

import androidx.media3.common.C
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig.Boundary
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.testing.EqualsTester
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Unit tests for [resolvePlaybackRange] and [ResolvedPlaybackRange]. */
@RunWith(AndroidJUnit4::class)
class ResolvedPlaybackRangeTest {

  @Test
  fun resolvePlaybackRange_defaultConfig_returnsFullVideo() {
    val range =
      resolvePlaybackRange(
        config = MotionPhotoConfig.DEFAULT,
        videoDurationUs = C.TIME_UNSET,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = false,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_playToPhotoWithTimestamp_appliesEndTolerance() {
    val range =
      resolvePlaybackRange(
        config = MotionPhotoConfig.PLAY_TO_PHOTO,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 400_000L,
          clippingEndPositionUs = 400_000L + PHOTO_FRAME_TIMESTAMP_TOLERANCE_US,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_playToPhotoUnknownTracks_returnsEmptyWithoutFallback() {
    val range =
      resolvePlaybackRange(
        config = MotionPhotoConfig.PLAY_TO_PHOTO,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = false,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_playToPhotoMissingMetadataKnownTracks_fallsBackToEndOfVideo() {
    val range =
      resolvePlaybackRange(
        config = MotionPhotoConfig.PLAY_TO_PHOTO,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = true,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_startBeforeVideoStart_clampsToZero() {
    val config = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.minusMs(500L))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 200_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_startAtOrBeyondDuration_returnsEmpty() {
    val config = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(1_000L))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_endAtOrBeforeStart_returnsEmpty() {
    val config =
      MotionPhotoConfig(
        rangeStart = Boundary.START_OF_VIDEO.plusMs(500L),
        rangeEnd = Boundary.START_OF_VIDEO.plusMs(500L),
      )

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_nonZeroStartWithoutDuration_returnsEmpty() {
    val config = MotionPhotoConfig(rangeStart = Boundary.START_OF_VIDEO.plusMs(100L))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = C.TIME_UNSET,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_overflowingPositiveStartOffset_returnsEmpty() {
    val config = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.plusMs(Long.MAX_VALUE))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_loopFromPhotoFrameInsideRange_returnsRelativeOffset() {
    val config =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        rangeStart = Boundary.START_OF_VIDEO.plusMs(100L),
        rangeEnd = Boundary.START_OF_VIDEO.plusMs(900L),
      )

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 900_000L,
          clippingEndPositionUs = 900_000L,
          startSeekPositionMs = 300L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_loopFromPhotoFrameWithPlayToPhoto_returnsZeroOffset() {
    val config =
      MotionPhotoConfig.PLAY_TO_PHOTO.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 400_000L,
          clippingEndPositionUs = 400_000L + PHOTO_FRAME_TIMESTAMP_TOLERANCE_US,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_loopFromPhotoFrameBeyondDuration_returnsZeroOffset() {
    val config = MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 300_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_photoFrameFallbackWithPositiveOffsetEnd_clampsToEndOfSource() {
    val config =
      MotionPhotoConfig(
        rangeStart = Boundary.PHOTO_FRAME.minusMs(300L),
        rangeEnd = Boundary.PHOTO_FRAME.plusMs(300L),
      )

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 700_000L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = true,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_photoFrameEndWithNonZeroOffset_doesNotApplyTolerance() {
    val config = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(100L))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 500_000L,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_loopFromPhotoFrameStartingAtPhotoFrame_returnsZeroOffset() {
    val config =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        rangeStart = Boundary.PHOTO_FRAME,
      )

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 400_000L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_extremeNegativeEndOffset_avoidsSentinelCollision() {
    val config = MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(Long.MIN_VALUE))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 0L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_photoFrameStartFallbackToEnd_returnsEmptyWithFallbackFlag() {
    val config = MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME)

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = true))
  }

  @Test
  fun resolvePlaybackRange_playToPhotoAtZeroTimestamp_returnsEmptyWithoutTolerance() {
    val range =
      resolvePlaybackRange(
        config = MotionPhotoConfig.PLAY_TO_PHOTO,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 0L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_negativeEndOfVideoOffset_resolvesBeforeDuration() {
    val config = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(200L))

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 800_000L,
          clippingEndPositionUs = 800_000L,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_photoFrameTimestampMsSet_overridesMetadata() {
    val config =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        rangeEnd = Boundary.PHOTO_FRAME.plusMs(100L),
        photoFrameTimestampMs = 650L,
      )

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 750_000L,
          clippingEndPositionUs = 750_000L,
          startSeekPositionMs = 650L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_photoFrameTimestampMsWithoutMetadata_suppressesFallback() {
    val config = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 450L)

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = C.TIME_UNSET,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = 450_000L,
          clippingEndPositionUs = 450_000L + PHOTO_FRAME_TIMESTAMP_TOLERANCE_US,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvePlaybackRange_photoFrameTimestampMsZero_returnsEmptyForPlayToPhoto() {
    val config = MotionPhotoConfig.PLAY_TO_PHOTO.copy(photoFrameTimestampMs = 0L)

    val range =
      resolvePlaybackRange(
        config = config,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(range).isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
  }

  @Test
  fun resolvePlaybackRange_photoFrameTimestampMsAtDuration_returnsEmptyStartAndZeroSeek() {
    val startAtPhotoConfig =
      MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME, photoFrameTimestampMs = 1_000L)
    val loopFromPhotoConfig =
      MotionPhotoConfig(
        loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
        photoFrameTimestampMs = 1_000L,
      )

    val startAtPhotoRange =
      resolvePlaybackRange(
        config = startAtPhotoConfig,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )
    val loopFromPhotoRange =
      resolvePlaybackRange(
        config = loopFromPhotoConfig,
        videoDurationUs = 1_000_000L,
        photoPresentationTimestampUs = 400_000L,
        areTracksKnownOrUnavailable = true,
      )

    assertThat(startAtPhotoRange)
      .isEqualTo(ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false))
    assertThat(loopFromPhotoRange)
      .isEqualTo(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 0L,
          endPositionUs = C.TIME_END_OF_SOURCE,
          clippingEndPositionUs = C.TIME_END_OF_SOURCE,
          startSeekPositionMs = 0L,
          didFallbackToEndOfVideo = false,
        )
      )
  }

  @Test
  fun resolvedPlaybackRange_equalsAndHashCode_useAllProperties() {
    val baseNonEmpty =
      ResolvedPlaybackRange.NonEmpty(
        startPositionUs = 100_000L,
        endPositionUs = 500_000L,
        clippingEndPositionUs = 501_000L,
        startSeekPositionMs = 200L,
        didFallbackToEndOfVideo = false,
      )

    EqualsTester()
      .addEqualityGroup(
        ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false),
        ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = false),
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = true),
        ResolvedPlaybackRange.Empty(didFallbackToEndOfVideo = true),
      )
      .addEqualityGroup(
        baseNonEmpty,
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 501_000L,
          startSeekPositionMs = 200L,
          didFallbackToEndOfVideo = false,
        ),
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 200_000L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 501_000L,
          startSeekPositionMs = 200L,
          didFallbackToEndOfVideo = false,
        )
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 600_000L,
          clippingEndPositionUs = 501_000L,
          startSeekPositionMs = 200L,
          didFallbackToEndOfVideo = false,
        )
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 502_000L,
          startSeekPositionMs = 200L,
          didFallbackToEndOfVideo = false,
        )
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 501_000L,
          startSeekPositionMs = 300L,
          didFallbackToEndOfVideo = false,
        )
      )
      .addEqualityGroup(
        ResolvedPlaybackRange.NonEmpty(
          startPositionUs = 100_000L,
          endPositionUs = 500_000L,
          clippingEndPositionUs = 501_000L,
          startSeekPositionMs = 200L,
          didFallbackToEndOfVideo = true,
        )
      )
      .testEquals()
  }
}
