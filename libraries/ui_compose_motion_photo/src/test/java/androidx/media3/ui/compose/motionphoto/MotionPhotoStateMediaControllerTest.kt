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

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util.msToUs
import androidx.media3.extractor.metadata.MotionPhotoMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.createVideoFormat
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig.Boundary
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * Robolectric tests verifying [MotionPhotoState] and [rememberMotionPhotoState] end to end with an
 * in-process [MediaSession] and [MediaController].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MotionPhotoStateMediaControllerTest {

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val testMediaItem = MediaItem.fromUri("file:///motion_photo.jpg")

  private var controller: MediaController? = null
  private var session: MediaSession? = null

  @After
  fun tearDown() {
    controller?.release()
    controller = null
    session?.release()
    session = null
    ShadowLooper.idleMainLooper()
  }

  @Test
  fun rememberMotionPhotoState_emptyPlayer_setsMediaItemAndPrepares() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0L)
    val mediaController = connectInProcessController(player)

    setContent {
      val unused = rememberMotionPhotoState(player = mediaController, mediaItem = testMediaItem)
    }
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    assertThat(player.mediaItemCount).isEqualTo(1)
    assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun rememberMotionPhotoState_playToPhoto_resolvesPhotoFrameClipping() = runComposeUiTest {
    val player =
      createMotionPhotoFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val mediaController = connectInProcessController(player)

    setContent {
      val unused =
        rememberMotionPhotoState(
          player = mediaController,
          mediaItem = testMediaItem,
          initialConfig = MotionPhotoConfig.PLAY_TO_PHOTO,
        )
    }
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    assertThat(player.mediaItemCount).isEqualTo(1)
    assertThat(player.currentMediaItem?.localConfiguration)
      .isEqualTo(testMediaItem.localConfiguration)
    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs).isEqualTo(0L)
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
      .isEqualTo(400_000L + PHOTO_FRAME_TIMESTAMP_TOLERANCE_US)
    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun playMotion_afterFirstFrame_startsPlaybackAndHidesPhoto() = runComposeUiTest {
    val player =
      createMotionPhotoFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
      )
    val mediaController = connectInProcessController(player)
    lateinit var state: MotionPhotoState
    setContent {
      state = rememberMotionPhotoState(player = mediaController, mediaItem = testMediaItem)
    }
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    state.playMotion()
    waitForIdle()
    ShadowLooper.idleMainLooper()
    player.renderFirstFrame(true)
    ShadowLooper.idleMainLooper()
    waitForIdle()

    assertThat(player.playWhenReady).isTrue()
    assertThat(state.visualState.isPhotoVisible).isFalse()
  }

  @Test
  fun config_updatedToPlayToPhoto_updatesClippingInPlace() = runComposeUiTest {
    val player =
      createMotionPhotoFakePlayer(
        durationMs = 2_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L),
      )
    val mediaController = connectInProcessController(player)
    lateinit var state: MotionPhotoState
    setContent {
      state = rememberMotionPhotoState(player = mediaController, mediaItem = testMediaItem)
    }
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    state.config = MotionPhotoConfig.PLAY_TO_PHOTO
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    assertThat(player.mediaItemCount).isEqualTo(1)
    assertThat(player.currentTimeline.getWindow(/* windowIndex= */ 0, Timeline.Window()).uid)
      .isEqualTo("motion_photo")
    assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionUs).isEqualTo(0L)
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs)
      .isEqualTo(600_000L + PHOTO_FRAME_TIMESTAMP_TOLERANCE_US)
  }

  @Test
  fun config_endOnlyDurationBoundaryWhilePlaying_keepsPlayingAndPhotoHidden() = runComposeUiTest {
    val player =
      createMotionPhotoFakePlayer(
        durationMs = 2_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 600_000L),
      )
    val mediaController = connectInProcessController(player)
    lateinit var state: MotionPhotoState
    setContent {
      state =
        rememberMotionPhotoState(
          player = mediaController,
          mediaItem = testMediaItem,
          initialShowMotion = true,
          initialConfig = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(200L)),
        )
    }
    waitForIdle()
    ShadowLooper.idleMainLooper()
    player.renderFirstFrame(true)
    ShadowLooper.idleMainLooper()
    waitForIdle()
    player.setPosition(300L)
    ShadowLooper.idleMainLooper()
    val playWhenReadyChanges = mutableListOf<Boolean>()
    mediaController.addListener(
      object : Player.Listener {
        override fun onPlayWhenReadyChanged(
          playWhenReady: Boolean,
          reason: @Player.PlayWhenReadyChangeReason Int,
        ) {
          playWhenReadyChanges.add(playWhenReady)
        }
      }
    )

    state.config = MotionPhotoConfig(rangeEnd = Boundary.END_OF_VIDEO.minusMs(400L))
    waitForIdle()
    ShadowLooper.idleMainLooper()
    waitForIdle()

    assertThat(player.mediaItemCount).isEqualTo(1)
    assertThat(player.currentTimeline.getWindow(/* windowIndex= */ 0, Timeline.Window()).uid)
      .isEqualTo("motion_photo")
    assertThat(player.currentMediaItem?.clippingConfiguration?.endPositionUs).isEqualTo(1_600_000L)
    assertThat(playWhenReadyChanges).isEmpty()
    assertThat(player.playWhenReady).isTrue()
    assertThat(player.currentPosition).isAtLeast(300L)
    assertThat(state.visualState.isPhotoVisible).isFalse()
  }

  private fun connectInProcessController(player: Player): MediaController {
    val mediaSession = MediaSession.Builder(context, player).build()
    session = mediaSession
    val controllerFuture = MediaController.Builder(context, mediaSession.token).buildAsync()
    ShadowLooper.idleMainLooper()
    return controllerFuture.get().also { controller = it }
  }

  private fun createMotionPhotoFakePlayer(durationMs: Long, tracks: Tracks): FakePlayer =
    FakePlayer(
        bufferingDelayMs = 0L,
        playlist =
          listOf(
            MediaItemData.Builder("motion_photo")
              .setMediaItem(testMediaItem)
              .setDurationUs(msToUs(durationMs))
              .setIsSeekable(true)
              .setTracks(tracks)
              .build()
          ),
      )
      .apply { setOriginalDuration("motion_photo", durationMs) }

  private fun createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs: Long): Tracks =
    Tracks(
      listOf(
        Tracks.Group(
          TrackGroup(
            Format.Builder()
              .setContainerMimeType(MimeTypes.IMAGE_JPEG)
              .setMetadata(
                Metadata(
                  MotionPhotoMetadata(
                    /* photoStartPosition= */ 0L,
                    /* photoSize= */ 1_000L,
                    /* photoPresentationTimestampUs= */ photoPresentationTimestampUs,
                    /* videoStartPosition= */ 1_000L,
                    /* videoSize= */ 5_000L,
                  )
                )
              )
              .build()
          ),
          /* adaptiveSupported= */ false,
          intArrayOf(C.FORMAT_UNSUPPORTED_TYPE),
          booleanArrayOf(false),
        ),
        Tracks.Group(
          TrackGroup(createVideoFormat(1920, 1080)),
          /* adaptiveSupported= */ false,
          intArrayOf(C.FORMAT_HANDLED),
          booleanArrayOf(true),
        ),
      )
    )
}
