/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.media3.ui.compose.material3

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.media3.common.AdViewProvider
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.BitmapLoader
import androidx.media3.test.utils.FakePlayer
import androidx.media3.ui.compose.AdOverlay
import androidx.media3.ui.compose.Artwork
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.concurrent.GlideFutures
import com.google.common.truth.Truth
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [androidx.media3.ui.compose.material3.Player] Composable. */
@RunWith(AndroidJUnit4::class)
class PlayerTest {

  @get:Rule val composeTestRule = createComposeRule()
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val playerTestTag = "player_under_test"

  private fun findCenterControls() =
    composeTestRule.onNode(
      hasContentDescription(context.getString(R.string.playpause_button_play)) or
        hasContentDescription(context.getString(R.string.playpause_button_pause))
    )

  private fun findBottomControls() =
    composeTestRule.onAllNodesWithText("00:00", useUnmergedTree = true)

  @Test
  fun player_controlsVisible() {
    composeTestRule.setContent { Player(player = FakePlayer(), showControls = true) }

    findCenterControls().assertIsDisplayed()
    findBottomControls().assertCountEquals(2)
    findBottomControls().onFirst().assertIsDisplayed()
    findBottomControls().onLast().assertIsDisplayed()
  }

  @Test
  fun player_controlsHidden() {
    composeTestRule.setContent { Player(player = FakePlayer(), showControls = false) }

    findCenterControls().assertDoesNotExist()
    findBottomControls().assertCountEquals(0)
  }

  @Test
  fun player_tapShowsHiddenControls() {
    composeTestRule.setContent {
      var showControls by remember { mutableStateOf(false) }
      Player(
        player = FakePlayer(),
        showControls = showControls,
        modifier = Modifier.testTag(playerTestTag).clickable { showControls = !showControls },
      )
    }
    findCenterControls().assertDoesNotExist()
    findBottomControls().assertCountEquals(0)

    composeTestRule.onNodeWithTag(playerTestTag).performClick()

    findCenterControls().assertIsDisplayed()
    findBottomControls().assertCountEquals(2)
    findBottomControls().onFirst().assertIsDisplayed()
    findBottomControls().onLast().assertIsDisplayed()
  }

  @Test
  fun player_showControlsFalse_hidesCustomControls() {
    composeTestRule.setContent {
      Player(
        FakePlayer(),
        showControls = false,
        topControls = { Box(Modifier.testTag("topControls")) { BasicText("Top") } },
        centerControls = { Box(Modifier.testTag("centerControls")) { BasicText("Center") } },
        bottomControls = { Box(Modifier.testTag("bottomControls")) { BasicText("Bottom") } },
      )
    }

    composeTestRule.onNodeWithTag("topControls", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("centerControls", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("bottomControls", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun player_customControls_areDisplayedAndAlignedCorrectly() {
    val player = FakePlayer()
    var tolerance = 1f
    composeTestRule.setContent {
      tolerance = with(LocalDensity.current) { 1.dp.toPx() }
      Player(
        player,
        Modifier.testTag(playerTestTag),
        showControls = true,
        topControls = { Box(Modifier.testTag("topControls")) { BasicText("Top") } },
        centerControls = { Box(Modifier.testTag("centerControls")) { BasicText("Center") } },
        bottomControls = { Box(Modifier.testTag("bottomControls")) { BasicText("Bottom") } },
      )
    }

    composeTestRule.onNodeWithTag(playerTestTag).assertExists()
    composeTestRule.onNodeWithTag("topControls", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("centerControls", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("bottomControls", useUnmergedTree = true).assertIsDisplayed()

    val playerBounds =
      composeTestRule.onNodeWithTag(playerTestTag).fetchSemanticsNode().boundsInRoot
    val topControlsBounds =
      composeTestRule
        .onNodeWithTag("topControls", useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot
    val centerControlsBounds =
      composeTestRule
        .onNodeWithTag("centerControls", useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot
    val bottomControlsBounds =
      composeTestRule
        .onNodeWithTag("bottomControls", useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot

    Truth.assertThat(topControlsBounds.top).isWithin(tolerance).of(playerBounds.top)
    Truth.assertThat(centerControlsBounds.center.x).isWithin(tolerance).of(playerBounds.center.x)
    Truth.assertThat(centerControlsBounds.center.y).isWithin(tolerance).of(playerBounds.center.y)
    Truth.assertThat(bottomControlsBounds.bottom).isWithin(tolerance).of(playerBounds.bottom)
  }

  @Test
  fun player_customControls_reactToPlayerChange() {
    val player = FakePlayer()
    lateinit var isPlayerNull: MutableState<Boolean>
    composeTestRule.setContent {
      isPlayerNull = remember { mutableStateOf(false) }
      val currentPlayer = if (isPlayerNull.value) null else player
      Player(
        player = currentPlayer,
        Modifier.testTag(playerTestTag),
        showControls = true,
        topControls = {
          val tag =
            if (currentPlayer != null) "topControlsWithPlayer" else "topControlsWithoutPlayer"
          Box(Modifier.testTag(tag)) { BasicText("Top") }
        },
        centerControls = {
          val tag =
            if (currentPlayer != null) "centerControlsWithPlayer" else "centerControlsWithoutPlayer"
          Box(Modifier.testTag(tag)) { BasicText("Center") }
        },
        bottomControls = {
          val tag =
            if (currentPlayer != null) "bottomControlsWithPlayer" else "bottomControlsWithoutPlayer"
          Box(Modifier.testTag(tag)) { BasicText("Bottom") }
        },
      )
    }

    composeTestRule.onNodeWithTag(playerTestTag).assertExists()
    composeTestRule
      .onNodeWithTag("topControlsWithPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("centerControlsWithPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("bottomControlsWithPlayer", useUnmergedTree = true)
      .assertIsDisplayed()

    isPlayerNull.value = true
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithTag("topControlsWithoutPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("centerControlsWithoutPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("bottomControlsWithoutPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
  }

  @Test
  fun player_customShutter_reactToPlayerChange() {
    val player = FakePlayer()
    lateinit var isPlayerNull: MutableState<Boolean>
    composeTestRule.setContent {
      isPlayerNull = remember { mutableStateOf(false) }
      Player(
        player = if (isPlayerNull.value) null else player,
        Modifier.testTag(playerTestTag),
        shutter = { Box(Modifier.testTag("customShutter").fillMaxSize()) },
      )
    }
    player.renderFirstFrame(true)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("customShutter", useUnmergedTree = true).assertIsNotDisplayed()

    isPlayerNull.value = true
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("customShutter", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun player_errorControls_areDisplayedAndAlignedCorrectly() {
    val player = FakePlayer()
    composeTestRule.setContent {
      Player(
        player,
        Modifier.testTag(playerTestTag),
        errorOverlay = { Box(Modifier.testTag("errorMessage")) { BasicText("Error") } },
      )
    }

    composeTestRule.onNodeWithTag(playerTestTag).assertExists()
    composeTestRule.onNodeWithTag("errorMessage", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun player_customErrorMessage_reactsToPlayerChange() {
    val player = FakePlayer()
    lateinit var isPlayerNull: MutableState<Boolean>
    composeTestRule.setContent {
      isPlayerNull = remember { mutableStateOf(false) }
      val currentPlayer = if (isPlayerNull.value) null else player
      Player(
        player = currentPlayer,
        Modifier.testTag(playerTestTag),
        errorOverlay = {
          val tag =
            if (currentPlayer != null) "errorMessageWithPlayer" else "errorMessageWithoutPlayer"
          Box(Modifier.testTag(tag)) { BasicText("Error") }
        },
      )
    }

    composeTestRule
      .onNodeWithTag("errorMessageWithPlayer", useUnmergedTree = true)
      .assertIsDisplayed()

    isPlayerNull.value = true
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithTag("errorMessageWithoutPlayer", useUnmergedTree = true)
      .assertIsDisplayed()
  }

  @Test
  fun player_customArtwork_displayedWhenAudioTrackSelected() {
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
      Player(player, artwork = { Box(Modifier.fillMaxSize().testTag("CustomArtworkTag")) })
    }

    composeTestRule.onNodeWithTag("CustomArtworkTag").assertIsDisplayed()
  }

  @Test
  fun player_glideAsBitmapLoaderBackend_loadsArtworkBitmap() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val glideBitmapLoader = GlideBitmapLoader(context)
    val originalBitmap = createBitmap(1, 1)
    originalBitmap.eraseColor(Color.RED)
    val outputStream = ByteArrayOutputStream()
    originalBitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
    val validImageData = outputStream.toByteArray()
    val mediaItem =
      MediaItem.Builder()
        .setMediaMetadata(
          MediaMetadata.Builder()
            .setTitle("Track Title")
            .setArtworkData(validImageData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            .build()
        )
        .build()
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
          listOf(
            MediaItemData.Builder("First")
              .setMediaItem(mediaItem)
              .setTracks(Tracks(listOf(audioTrack)))
              .build()
          )
      )

    composeTestRule.setContent {
      Player(
        player,
        artwork = {
          Artwork(
            player = player,
            contentDescription = "Album Artwork",
            bitmapLoader = glideBitmapLoader,
            modifier = Modifier.fillMaxSize().testTag("ArtworkBackendTag"),
          )
        },
      )
    }

    // We assert against the contentDescription because it is uniquely applied to the Image
    // composable upon a successful load. Asserting against the testTag("ArtworkBackendTag")
    // would falsely pass even on failure, as it applies to the fallback Box wrapper.
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      composeTestRule
        .onAllNodes(hasContentDescription("Album Artwork"))
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onNodeWithContentDescription("Album Artwork").assertIsDisplayed()
  }

  @Test
  fun player_customAdsSlot_fillsPlayerBoundsNotVideoBounds() {
    val player = FakePlayer().apply { setVideoSize(VideoSize(/* width= */ 160, /* height= */ 90)) }

    composeTestRule.setContent {
      Player(
        player = player,
        modifier = Modifier.size(width = 200.dp, height = 400.dp).testTag(playerTestTag),
        showControls = false,
        ads = { Box(Modifier.fillMaxSize().testTag("adsSlot")) },
      )
    }

    val playerBounds =
      composeTestRule.onNodeWithTag(playerTestTag).fetchSemanticsNode().boundsInRoot
    val adsBounds = composeTestRule.onNodeWithTag("adsSlot").fetchSemanticsNode().boundsInRoot
    composeTestRule.onNodeWithTag("adsSlot").assertIsDisplayed()
    Truth.assertThat(adsBounds).isEqualTo(playerBounds)
  }

  @Test
  fun player_adOverlayInAdsSlot_attachesAndSizesAdViewGroup() {
    val adViewGroup = FrameLayout(context)
    val adViewProvider = AdViewProvider { adViewGroup }

    composeTestRule.setContent {
      Player(
        player = FakePlayer(),
        modifier = Modifier.size(width = 200.dp, height = 400.dp).testTag(playerTestTag),
        ads = { AdOverlay(adViewProvider) },
      )
    }

    val playerBounds =
      composeTestRule.onNodeWithTag(playerTestTag).fetchSemanticsNode().boundsInRoot
    Truth.assertThat(adViewGroup.parent).isNotNull()
    Truth.assertThat(adViewGroup.isAttachedToWindow).isTrue()
    Truth.assertThat(adViewGroup.width).isEqualTo(playerBounds.width.roundToInt())
    Truth.assertThat(adViewGroup.height).isEqualTo(playerBounds.height.roundToInt())
  }

  @Test
  fun player_withAdsSlot_drawsAdsAboveContentAndBelowErrorAndControls() {
    composeTestRule.setContent {
      Player(
        player = FakePlayer(),
        modifier = Modifier.size(width = 200.dp, height = 400.dp).testTag(playerTestTag),
        shutter = { Box(Modifier.testTag("shutter")) },
        subtitles = { Box(Modifier.testTag("subtitles")) },
        artwork = null,
        showControls = true,
        topControls = { Box(Modifier.testTag("topControls")) },
        centerControls = { Box(Modifier.testTag("centerControls")) },
        bottomControls = { Box(Modifier.testTag("bottomControls")) },
        errorOverlay = { Box(Modifier.testTag("errorOverlay")) },
        ads = { Box(Modifier.testTag("ads")) },
      )
    }

    Truth.assertThat(getDescendantTestTagsInPaintOrder(playerTestTag))
      .containsExactly(
        "shutter",
        "subtitles",
        "ads",
        "errorOverlay",
        "topControls",
        "centerControls",
        "bottomControls",
      )
      .inOrder()
  }

  /**
   * Returns the test tags of all semantics descendants of the node with [tag] in paint order (see
   * [SemanticsNode.children]), so each node is drawn on top of the ones before it.
   */
  private fun getDescendantTestTagsInPaintOrder(tag: String): List<String> {
    val tags = mutableListOf<String>()
    fun collect(node: SemanticsNode) {
      for (child in node.children) {
        child.config.getOrNull(SemanticsProperties.TestTag)?.let(tags::add)
        collect(child)
      }
    }
    collect(composeTestRule.onNodeWithTag(tag).fetchSemanticsNode())
    return tags
  }

  private class GlideBitmapLoader(private val context: Context) : BitmapLoader {
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
      return GlideFutures.submit(Glide.with(context).asBitmap().load(uri))
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
      return GlideFutures.submit(Glide.with(context).asBitmap().load(data))
    }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
      if (metadata.artworkData != null) {
        return decodeBitmap(metadata.artworkData!!)
      }
      return metadata.artworkUri?.let { loadBitmap(it) }
    }

    override fun supportsMimeType(mimeType: String): Boolean = true
  }
}
