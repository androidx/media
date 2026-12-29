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

package androidx.media3.ui.compose

import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.test.utils.FakePlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [ContentFrame]. */
@RunWith(AndroidJUnit4::class)
class ContentFrameTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun contentFrame_withSurfaceViewType_setsSurfaceViewOnPlayer() {
    val player = FakePlayer()

    composeTestRule.setContent {
      ContentFrame(player = player, surfaceType = SURFACE_TYPE_SURFACE_VIEW)
    }

    assertThat(player.videoOutput).isInstanceOf(SurfaceView::class.java)
  }

  @Test
  fun contentFrame_withTextureViewType_setsTextureViewOnPlayer() {
    val player = FakePlayer()

    composeTestRule.setContent {
      ContentFrame(player = player, surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
    }

    assertThat(player.videoOutput).isInstanceOf(TextureView::class.java)
  }

  @Test
  fun contentFrame_removedFromComposition_clearsVideoOutputOnPlayer() {
    val player = FakePlayer()
    lateinit var showFrame: MutableState<Boolean>
    composeTestRule.setContent {
      showFrame = remember { mutableStateOf(true) }
      if (showFrame.value) {
        ContentFrame(player = player)
      }
    }
    check(player.videoOutput is SurfaceView)

    showFrame.value = false
    composeTestRule.waitForIdle()

    assertThat(player.videoOutput).isNull()
  }

  @Test
  fun contentFrame_withIdlePlayer_shutterShown() {
    val player = FakePlayer()

    composeTestRule.setContent {
      ContentFrame(player) { Box(Modifier.fillMaxSize().testTag("Shutter")) }
    }

    composeTestRule.onNodeWithTag("Shutter").assertIsDisplayed()
  }

  @Test
  fun contentFrame_withFirstFrameRendered_shutterOpens() {
    val player = FakePlayer()
    composeTestRule.setContent {
      ContentFrame(player) { Box(Modifier.fillMaxSize().testTag("Shutter")) }
    }
    composeTestRule.onNodeWithTag("Shutter").assertIsDisplayed()

    player.renderFirstFrame(true)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("Shutter").assertDoesNotExist()
  }

  @Test
  fun contentFrame_withContentScaleCrop_contentSizeIncreasesAspectRatioMaintained() {
    val player = FakePlayer()
    player.videoSize = VideoSize(360, 480)
    val aspectRatio = player.videoSize.width.toFloat() / player.videoSize.height
    lateinit var contentScale: MutableState<ContentScale>
    composeTestRule.setContent {
      contentScale = remember { mutableStateOf(ContentScale.Fit) }
      ContentFrame(
        player,
        contentScale = contentScale.value,
        modifier = Modifier.testTag("ContentFrameOuter"),
        subtitles = { Box(Modifier.fillMaxSize().testTag("ScaledVideoBounds")) },
      )
    }
    val initialBounds =
      composeTestRule.onNodeWithTag("ScaledVideoBounds").getUnclippedBoundsInRoot()
    val initialAspectRatio = initialBounds.width / initialBounds.height

    contentScale.value = ContentScale.Crop
    composeTestRule.waitForIdle()

    val croppedBounds =
      composeTestRule.onNodeWithTag("ScaledVideoBounds").getUnclippedBoundsInRoot()
    val croppedAspectRatio = croppedBounds.width / croppedBounds.height

    assertThat(croppedBounds).isNotEqualTo(initialBounds)
    assertThat(abs(initialAspectRatio - aspectRatio) / aspectRatio).isLessThan(0.01f)
    assertThat(abs(croppedAspectRatio - aspectRatio) / aspectRatio).isLessThan(0.01f)
  }

  @Test
  fun contentFrame_withContentScaleCrop_clipsContentToBounds() {
    val player = FakePlayer()
    player.videoSize = VideoSize(360, 480)

    composeTestRule.setContent {
      ContentFrame(
        player,
        modifier = Modifier.size(200.dp, 100.dp).testTag("ContentFrameOuter"),
        contentScale = ContentScale.Crop,
        subtitles = { Box(Modifier.fillMaxSize().testTag("ScaledVideoBounds")) },
      )
    }

    val frameBounds = composeTestRule.onNodeWithTag("ContentFrameOuter").getBoundsInRoot()
    val videoNode = composeTestRule.onNodeWithTag("ScaledVideoBounds")
    assertThat(videoNode.getUnclippedBoundsInRoot().height).isGreaterThan(frameBounds.height)
    assertThat(videoNode.getBoundsInRoot()).isEqualTo(frameBounds)
  }

  @Test
  fun contentFrame_withAlignmentCenterStart_alignsContentToStart() {
    val player = FakePlayer()
    player.videoSize = VideoSize(360, 480)

    composeTestRule.setContent {
      ContentFrame(
        player,
        modifier = Modifier.size(200.dp, 100.dp).testTag("ContentFrameOuter"),
        alignment = Alignment.CenterStart,
        subtitles = { Box(Modifier.fillMaxSize().testTag("ScaledVideoBounds")) },
      )
    }

    val frameBounds = composeTestRule.onNodeWithTag("ContentFrameOuter").getBoundsInRoot()
    val videoBounds = composeTestRule.onNodeWithTag("ScaledVideoBounds").getBoundsInRoot()
    assertThat(videoBounds.left).isEqualTo(frameBounds.left)
    assertThat(videoBounds.top).isEqualTo(frameBounds.top)
    assertThat(videoBounds.width).isEqualTo(75.dp)
  }

  @Test
  fun contentFrame_withAudioOnlyTrack_showsArtwork() {
    val audioTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("First").setTracks(Tracks(listOf(audioTrack))).build())
      )

    composeTestRule.setContent {
      ContentFrame(player, artwork = { Box(Modifier.fillMaxSize().testTag("ArtworkTag")) })
    }

    composeTestRule.onNodeWithTag("ArtworkTag").assertIsDisplayed()
  }

  @Test
  fun contentFrame_withVideoTrack_hidesArtwork() {
    val videoTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("First").setTracks(Tracks(listOf(videoTrack))).build())
      )

    composeTestRule.setContent {
      ContentFrame(player, artwork = { Box(Modifier.fillMaxSize().testTag("ArtworkTag")) })
    }

    composeTestRule.onNodeWithTag("ArtworkTag").assertDoesNotExist()
  }

  @Test
  fun contentFrame_withUnselectedVideoTrack_showsArtwork() {
    val videoTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(false),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("First").setTracks(Tracks(listOf(videoTrack))).build())
      )

    composeTestRule.setContent {
      ContentFrame(player, artwork = { Box(Modifier.fillMaxSize().testTag("ArtworkTag")) })
    }

    composeTestRule.onNodeWithTag("ArtworkTag").assertIsDisplayed()
  }

  @Test
  fun contentFrame_withNullArtworkParam_doesNotDisplayArtwork() {
    val audioTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("First").setTracks(Tracks(listOf(audioTrack))).build())
      )

    composeTestRule.setContent { ContentFrame(player) }

    composeTestRule.onNodeWithTag("ArtworkTag").assertDoesNotExist()
  }

  @Test
  fun contentFrame_withNoTracks_doesNotDisplayArtwork() {
    val audioTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("First").setTracks(Tracks(listOf(audioTrack))).build())
      )

    composeTestRule.setContent {
      ContentFrame(player, artwork = { Box(Modifier.fillMaxSize().testTag("ArtworkTag")) })
    }

    composeTestRule.onNodeWithTag("ArtworkTag").assertIsDisplayed()

    player.setMediaItems(emptyList())
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("ArtworkTag").assertDoesNotExist()
  }

  @Test
  fun contentFrame_withIdlePlayer_drawsSubtitlesAboveShutter() {
    val player = FakePlayer()

    composeTestRule.setContent {
      ContentFrame(
        player,
        modifier = Modifier.testTag("ContentFrame"),
        subtitles = { Box(Modifier.fillMaxSize().testTag("Subtitles")) },
        shutter = { Box(Modifier.fillMaxSize().testTag("Shutter")) },
      )
    }

    composeTestRule.onNodeWithTag("Shutter").assertIsDisplayed()
    assertThat(getChildTestTagsInPaintOrder("ContentFrame"))
      .containsExactly("Shutter", "Subtitles")
      .inOrder()
  }

  @Test
  fun contentFrame_withTextTrackAndNoVideoTrack_drawsSubtitlesAboveArtwork() {
    val audioTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()),
        /* adaptiveSupported= */ true,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val textTrack =
      Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build()),
        /* adaptiveSupported= */ false,
        /* trackSupport= */ intArrayOf(C.FORMAT_HANDLED),
        /* trackSelected= */ booleanArrayOf(true),
      )
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("First").setTracks(Tracks(listOf(audioTrack, textTrack))).build()
          )
      )

    composeTestRule.setContent {
      ContentFrame(
        player,
        modifier = Modifier.testTag("ContentFrame"),
        artwork = { Box(Modifier.fillMaxSize().testTag("ArtworkTag")) },
        subtitles = { Box(Modifier.fillMaxSize().testTag("Subtitles")) },
      )
    }

    composeTestRule.onNodeWithTag("ArtworkTag").assertIsDisplayed()
    assertThat(getChildTestTagsInPaintOrder("ContentFrame"))
      .containsExactly("ArtworkTag", "Subtitles")
      .inOrder()
  }

  /**
   * Returns the test tags of the semantics children of the node with the given [tag].
   *
   * The children are in paint order (see [androidx.compose.ui.semantics.SemanticsNode.children]),
   * so each child is drawn on top of the ones before it.
   */
  private fun getChildTestTagsInPaintOrder(tag: String): List<String> =
    composeTestRule.onNodeWithTag(tag).onChildren().fetchSemanticsNodes().mapNotNull {
      it.config.getOrNull(SemanticsProperties.TestTag)
    }
}
