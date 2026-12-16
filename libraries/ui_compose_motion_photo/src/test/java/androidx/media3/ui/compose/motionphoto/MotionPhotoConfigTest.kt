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

import android.annotation.SuppressLint
import androidx.media3.common.C
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig.Boundary
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.testing.EqualsTester
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Unit tests for [MotionPhotoConfig], [Boundary], and [MotionPhotoState.VisualState]. */
@RunWith(AndroidJUnit4::class)
class MotionPhotoConfigTest {

  @Test
  fun motionPhotoConfig_withInvalidLoopMode_throwsIllegalArgumentException() {
    assertThrows(IllegalArgumentException::class.java) { MotionPhotoConfig(loopMode = -1) }
    assertThrows(IllegalArgumentException::class.java) { MotionPhotoConfig(loopMode = 3) }
  }

  @Test
  @SuppressLint("Range")
  fun motionPhotoConfig_withNegativeTransitionDuration_throwsIllegalArgumentException() {
    assertThrows(IllegalArgumentException::class.java) {
      MotionPhotoConfig(transitionDurationMs = -1L)
    }
  }

  @Test
  fun motionPhotoConfig_invalidPhotoFrameTimestamp_throwsIllegalArgumentException() {
    assertThrows(IllegalArgumentException::class.java) {
      MotionPhotoConfig(photoFrameTimestampMs = -1L)
    }
    assertThrows(IllegalArgumentException::class.java) {
      MotionPhotoConfig(photoFrameTimestampMs = C.TIME_END_OF_SOURCE)
    }
  }

  @Test
  fun boundary_presets_haveSelfAsOriginAndZeroOffset() {
    assertThat(Boundary.START_OF_VIDEO.origin).isEqualTo(Boundary.START_OF_VIDEO)
    assertThat(Boundary.START_OF_VIDEO.offsetMs).isEqualTo(0L)
    assertThat(Boundary.PHOTO_FRAME.origin).isEqualTo(Boundary.PHOTO_FRAME)
    assertThat(Boundary.PHOTO_FRAME.offsetMs).isEqualTo(0L)
    assertThat(Boundary.END_OF_VIDEO.origin).isEqualTo(Boundary.END_OF_VIDEO)
    assertThat(Boundary.END_OF_VIDEO.offsetMs).isEqualTo(0L)
  }

  @Test
  fun plusMs_keepsOriginAndShiftsOffset() {
    val boundary = Boundary.START_OF_VIDEO.plusMs(500L).minusMs(200L)

    assertThat(boundary.origin).isEqualTo(Boundary.START_OF_VIDEO)
    assertThat(boundary.offsetMs).isEqualTo(300L)
  }

  @Test
  fun minusMs_matchesPlusMsWithNegatedDuration() {
    val photoFrame = Boundary.PHOTO_FRAME

    assertThat(photoFrame.minusMs(250L)).isEqualTo(photoFrame.plusMs(-250L))
    assertThat(photoFrame.minusMs(-250L)).isEqualTo(photoFrame.plusMs(250L))
  }

  @Test
  fun plusMsAndMinusMs_zeroDuration_equalsOriginal() {
    val boundary = Boundary.PHOTO_FRAME.minusMs(250L)

    assertThat(boundary.plusMs(0L)).isEqualTo(boundary)
    assertThat(boundary.minusMs(0L)).isEqualTo(boundary)
  }

  @Test
  fun boundary_equalsAndHashCode_followValueSemantics() {
    EqualsTester()
      .addEqualityGroup(Boundary.START_OF_VIDEO, Boundary.START_OF_VIDEO.plusMs(100L).minusMs(100L))
      .addEqualityGroup(Boundary.PHOTO_FRAME, Boundary.PHOTO_FRAME.plusMs(100L).minusMs(100L))
      .addEqualityGroup(Boundary.END_OF_VIDEO, Boundary.END_OF_VIDEO.plusMs(100L).minusMs(100L))
      .addEqualityGroup(
        Boundary.END_OF_VIDEO.minusMs(250L),
        Boundary.END_OF_VIDEO.minusMs(250L),
        Boundary.END_OF_VIDEO.plusMs(-250L),
      )
      .addEqualityGroup(Boundary.PHOTO_FRAME.minusMs(250L), Boundary.PHOTO_FRAME.minusMs(250L))
      .addEqualityGroup(Boundary.PHOTO_FRAME.minusMs(100L), Boundary.PHOTO_FRAME.minusMs(100L))
      .addEqualityGroup(Boundary.PHOTO_FRAME.plusMs(250L), Boundary.PHOTO_FRAME.plusMs(250L))
      .addEqualityGroup(Boundary.START_OF_VIDEO.plusMs(250L), Boundary.START_OF_VIDEO.plusMs(250L))
      .testEquals()
  }

  @Test
  fun motionPhotoConfig_presets_haveExpectedProperties() {
    val defaultConfig = MotionPhotoConfig.DEFAULT

    assertThat(defaultConfig.loopMode).isEqualTo(MotionPhotoConfig.LOOP_MODE_OFF)
    assertThat(defaultConfig.transitionDurationMs).isEqualTo(200L)
    assertThat(defaultConfig.resumeVideoFromPreviousPosition).isFalse()
    assertThat(defaultConfig.rangeStart).isEqualTo(Boundary.START_OF_VIDEO)
    assertThat(defaultConfig.rangeEnd).isEqualTo(Boundary.END_OF_VIDEO)
    assertThat(defaultConfig.photoFrameTimestampMs).isEqualTo(C.TIME_UNSET)
    assertThat(MotionPhotoConfig.LOOP)
      .isEqualTo(defaultConfig.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START))
    assertThat(MotionPhotoConfig.PLAY_TO_PHOTO)
      .isEqualTo(defaultConfig.copy(rangeEnd = Boundary.PHOTO_FRAME))
  }

  @Test
  fun motionPhotoConfig_copy_updatesSpecifiedProperties() {
    val customConfig =
      MotionPhotoConfig.LOOP.copy(
        transitionDurationMs = 350L,
        resumeVideoFromPreviousPosition = true,
        rangeStart = Boundary.PHOTO_FRAME.minusMs(250L),
        rangeEnd = Boundary.START_OF_VIDEO.plusMs(600L),
        photoFrameTimestampMs = 420L,
      )

    assertThat(customConfig.loopMode).isEqualTo(MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START)
    assertThat(customConfig.transitionDurationMs).isEqualTo(350L)
    assertThat(customConfig.resumeVideoFromPreviousPosition).isTrue()
    assertThat(customConfig.rangeStart).isEqualTo(Boundary.PHOTO_FRAME.minusMs(250L))
    assertThat(customConfig.rangeEnd).isEqualTo(Boundary.START_OF_VIDEO.plusMs(600L))
    assertThat(customConfig.photoFrameTimestampMs).isEqualTo(420L)

    val photoFrameLoopConfig =
      customConfig.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)

    assertThat(photoFrameLoopConfig.loopMode)
      .isEqualTo(MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME)
    assertThat(photoFrameLoopConfig.transitionDurationMs).isEqualTo(350L)
    assertThat(photoFrameLoopConfig.resumeVideoFromPreviousPosition).isTrue()
    assertThat(photoFrameLoopConfig.rangeStart).isEqualTo(Boundary.PHOTO_FRAME.minusMs(250L))
    assertThat(photoFrameLoopConfig.rangeEnd).isEqualTo(Boundary.START_OF_VIDEO.plusMs(600L))
    assertThat(photoFrameLoopConfig.photoFrameTimestampMs).isEqualTo(420L)
  }

  @Test
  fun motionPhotoConfig_equalsAndHashCode_useAllProperties() {
    val config = MotionPhotoConfig.DEFAULT

    EqualsTester()
      .addEqualityGroup(config, MotionPhotoConfig())
      .addEqualityGroup(
        config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
        MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START),
      )
      .addEqualityGroup(
        config.copy(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
        MotionPhotoConfig(loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME),
      )
      .addEqualityGroup(
        config.copy(resumeVideoFromPreviousPosition = true),
        MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
      .addEqualityGroup(
        config.copy(transitionDurationMs = 350L),
        MotionPhotoConfig(transitionDurationMs = 350L),
      )
      .addEqualityGroup(
        config.copy(rangeStart = Boundary.PHOTO_FRAME.minusMs(250L)),
        MotionPhotoConfig(rangeStart = Boundary.PHOTO_FRAME.minusMs(250L)),
      )
      .addEqualityGroup(
        config.copy(rangeEnd = Boundary.PHOTO_FRAME.plusMs(100L)),
        MotionPhotoConfig(rangeEnd = Boundary.PHOTO_FRAME.plusMs(100L)),
      )
      .addEqualityGroup(
        config.copy(photoFrameTimestampMs = 420L),
        MotionPhotoConfig(photoFrameTimestampMs = 420L),
      )
      .testEquals()
  }

  @Test
  fun visualState_equalsAndHashCode_useAllProperties() {
    EqualsTester()
      .addEqualityGroup(
        MotionPhotoState.VisualState(isPhotoVisible = true, transitionDurationMs = 200L),
        MotionPhotoState.VisualState(isPhotoVisible = true, transitionDurationMs = 200L),
      )
      .addEqualityGroup(
        MotionPhotoState.VisualState(isPhotoVisible = false, transitionDurationMs = 200L),
        MotionPhotoState.VisualState(isPhotoVisible = false, transitionDurationMs = 200L),
      )
      .addEqualityGroup(
        MotionPhotoState.VisualState(isPhotoVisible = true, transitionDurationMs = 350L),
        MotionPhotoState.VisualState(isPhotoVisible = true, transitionDurationMs = 350L),
      )
      .testEquals()
  }
}
