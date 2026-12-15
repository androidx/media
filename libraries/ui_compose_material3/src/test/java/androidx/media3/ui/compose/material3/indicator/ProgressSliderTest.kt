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

package androidx.media3.ui.compose.material3.indicator

import android.content.Context
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Player.STATE_READY
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.ui.compose.material3.PlayerTokens
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SLIDER_TAG = "slider"
private const val THUMB_TAG = "thumb"
private const val LABEL_TAG = "label"

/** Unit test for [ProgressSlider]. */
@RunWith(AndroidJUnit4::class)
class ProgressSliderTest {
  private val testDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
  private val playersToRelease = mutableListOf<ExoPlayer>()
  @get:Rule
  val composeTestRule = createComposeRule(ComposeUiTestConfig(effectContext = testDispatcher))

  @After
  fun tearDown() {
    playersToRelease.forEach { it.release() }
    playersToRelease.clear()
  }

  @Test
  fun slider_whenItemIsNotSeekable_becomesDisabled() =
    runTest(testDispatcher) {
      val enabledItem =
        SimpleBasePlayer.MediaItemData.Builder("seekable")
          .setIsSeekable(true)
          .setDurationUs(10_000_000)
          .build()
      val disabledItem =
        SimpleBasePlayer.MediaItemData.Builder("unseekable")
          .setIsSeekable(false)
          .setDurationUs(10_000_000)
          .build()
      val player = FakePlayer(playlist = listOf(enabledItem))
      composeTestRule.setContent { ProgressSlider(player, Modifier.testTag(SLIDER_TAG)) }
      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsEnabled()

      player.setMediaItem(disabledItem.mediaItem)
      composeTestRule.waitForIdle() // propagate timeline event

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsNotEnabled()
    }

  @Test
  fun slider_whenDurationUnknown_becomesDisabled() =
    runTest(testDispatcher) {
      val durationKnownItem =
        SimpleBasePlayer.MediaItemData.Builder("seekable")
          .setIsSeekable(true)
          .setDurationUs(10_000_000)
          .build()
      val durationUnknownItem =
        SimpleBasePlayer.MediaItemData.Builder("unseekable").setIsSeekable(true).build()
      val player = FakePlayer(playlist = listOf(durationKnownItem))
      composeTestRule.setContent { ProgressSlider(player, Modifier.testTag(SLIDER_TAG)) }
      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsEnabled()

      player.setMediaItem(durationUnknownItem.mediaItem)
      composeTestRule.waitForIdle() // propagate timeline event

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsNotEnabled()
    }

  @Test
  fun slider_nonDefaultPosition_displaysScrubberProportionally() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      player.setPosition(3_000)

      composeTestRule.setContent { ProgressSlider(player, Modifier.testTag(SLIDER_TAG)) }

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsEnabled()
      assertThatSliderValueEquals(0.3f)
    }

  @Config(qualifiers = "w320dp-h470dp")
  @Test
  fun slider_timePasses_displaysCorrectPosition() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playbackState = STATE_READY,
          playWhenReady = true,
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setDurationUs(50_000_000)
                .setIsSeekable(true)
                .build()
            ),
        )
      player.setPositionSupplierDrivenBy(testDispatcher.scheduler)
      composeTestRule.setContent {
        ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
      }
      assertThat(player.currentPosition).isEqualTo(16) // first recomposition
      val sliderWidth =
        composeTestRule.onNodeWithTag(SLIDER_TAG).fetchSemanticsNode().boundsInWindow.width
      assertThat(sliderWidth).isEqualTo(320)

      composeTestRule.runOnUiThread { testScheduler.advanceTimeBy(44.milliseconds) }
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(60)
        assertThatSliderValueEquals(0f)
      }

      composeTestRule.runOnUiThread { testScheduler.advanceTimeBy(24.milliseconds) }
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(100) // 84 + 16 for recomposition
        assertThatSliderValueEquals(1 / sliderWidth)
      }

      composeTestRule.runOnUiThread { testScheduler.advanceTimeBy(204.milliseconds) }
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(320) // 304 + 16 for recomposition
        assertThatSliderValueEquals(2 / sliderWidth)
      }

      composeTestRule.runOnUiThread { testScheduler.advanceTimeBy(204.milliseconds) }
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(540) // 524 + 16 for recomposition
        assertThatSliderValueEquals(3 / sliderWidth)
      }

      // The last 4 pixels are: 49375   -> 49531.25 -> 49687.5 -> 49843.75  ->  50000
      //                          |-----x-----|-----x-----|-----x-----|-----x-----|
      //                          a-----------|-----------|--b-----c--|--d----e---|
      testScheduler.advanceTimeBy((49375 - 540 - 16).milliseconds)
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(49375) // point a
        assertThatSliderValueEquals(1f - 4 / sliderWidth) // right on the tick
      }

      testScheduler.advanceTimeBy((315 - 16).milliseconds)
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(49690) // point b
        assertThatSliderValueEquals(1f - 2 / sliderWidth) // snap to third last tick
      }

      testScheduler.advanceTimeBy((150 - 16).milliseconds)
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(49840) // point c
        assertThatSliderValueEquals(1f - 1 / sliderWidth) // snap to penultimate tick
      }

      testScheduler.advanceTimeBy(40.milliseconds) // no "-16", no recomposition
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(49880) // point d
        assertThatSliderValueEquals(1f - 1 / sliderWidth) // snap to penultimate tick, like c
      }

      testScheduler.advanceTimeBy((100 - 16).milliseconds) // final recomposition
      composeTestRule.runOnIdle {
        assertThat(player.currentPosition).isEqualTo(49980) // point e
        assertThatSliderValueEquals(1f)
      }
    }

  @Test
  fun slider_tapInCentre_playerPositionUpdatedOnceThumbLifted() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f)) // drag detection
      }
      testScheduler.runCurrent()

      assertThatSliderValueEquals(0.5f)
      assertThat(player.currentPosition).isEqualTo(0)

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      assertThatSliderValueEquals(0.5f)
      assertThat(player.currentPosition).isEqualTo(5_000)
    }

  @Test
  fun slider_receivesNewPlayer_updatesCorrectly() =
    runTest(testDispatcher) {
      val player1 =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item1")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      player1.setPosition(2_000)
      val player2 =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item2")
                .setDurationUs(20_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      player2.setPosition(15_000)
      val currentPlayer = mutableStateOf(player1)
      composeTestRule.setContent {
        ProgressSlider(currentPlayer.value, Modifier.testTag(SLIDER_TAG))
      }

      assertThatSliderValueEquals(0.2f)

      currentPlayer.value = player2
      composeTestRule.waitForIdle()

      assertThatSliderValueEquals(0.75f)
    }

  @Test
  fun slider_dragAndRelease_transitionsScrubbingMode() =
    runTest(testDispatcher) {
      val fakePlayer =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      val player = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer))
      doReturn(true).`when`(player).isScrubbingModeEnabled

      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          scrubbingEnabled = true,
        )
      }

      // Drag starts
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()
      verify(player).isScrubbingModeEnabled = true

      // Verify scrubbing position changed during drag
      assertThat(player.currentPosition).isEqualTo(5_000)

      // Drag continues
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { moveBy(Offset(slop, 0f)) }
      testScheduler.runCurrent()

      // Finish drag, lift pointer
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      verify(player).isScrubbingModeEnabled = false
    }

  @Test
  fun slider_dragAndRelease_transitionsScrubbingMode_compositionPlayer() =
    runTest(testDispatcher) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val player = CompositionPlayer.Builder(context).build()
      val mediaItem = MediaItem.fromUri("asset:///some_asset")
      val editedMediaItem = EditedMediaItem.Builder(mediaItem).setDurationUs(10_000_000L).build()
      val sequence =
        EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))
      val composition = Composition.Builder(ImmutableList.of(sequence)).build()
      player.setComposition(composition)
      player.prepare()

      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          scrubbingEnabled = true,
        )
      }

      // Drag starts
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()
      assertThat(player.isScrubbingModeEnabled).isTrue()

      // Verify scrubbing position changed during drag
      assertThat(player.currentPosition).isEqualTo(5_000)

      // Drag continues
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { moveBy(Offset(slop, 0f)) }
      testScheduler.runCurrent()

      // Finish drag, lift pointer
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      assertThat(player.isScrubbingModeEnabled).isFalse()
    }

  @Test
  fun slider_receivesNewPlayerMidDrag_transitionsScrubbingMode() =
    runTest(testDispatcher) {
      val fakePlayer1 =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item1")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      val fakePlayer2 =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item2")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      val player1 = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer1))
      val player2 = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer2))

      val currentPlayer = mutableStateOf<Player>(player1)
      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = currentPlayer.value,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          scrubbingEnabled = true,
        )
      }

      // Drag starts on player1
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()
      verify(player1).isScrubbingModeEnabled = true

      // Swap players mid-drag
      currentPlayer.value = player2
      composeTestRule.waitForIdle()

      // player1 should have scrubbing disabled when it leaves composition
      verify(player1).isScrubbingModeEnabled = false

      // Drag continues
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { moveBy(Offset(slop, 0f)) }
      testScheduler.runCurrent()

      // player2 should have scrubbing mode enabled since we continued dragging
      verify(player2).isScrubbingModeEnabled = true

      // Finish drag, lift pointer
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      // player2 should have scrubbing mode disabled at the end
      verify(player2).isScrubbingModeEnabled = false
    }

  @Test
  fun slider_whenDragged_displaysSeekTimeLabelCenteredAboveThumb() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      val expectedLabel = "00:05"
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
        }
      }

      // Label is hidden initially
      composeTestRule.onNodeWithText(expectedLabel, useUnmergedTree = true).assertDoesNotExist()

      // Drag from the center of the slider (which corresponds to 5 seconds)
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      // The label should now be displayed
      composeTestRule.onNodeWithText(expectedLabel, useUnmergedTree = true).assertIsDisplayed()

      val sliderBounds = composeTestRule.onNodeWithTag(SLIDER_TAG).fetchSemanticsNode().boundsInRoot
      val labelBounds =
        composeTestRule
          .onNodeWithText(expectedLabel, useUnmergedTree = true)
          .fetchSemanticsNode()
          .boundsInRoot

      // The label is centered above the thumb
      assertThat(labelBounds.center.x).isWithin(1f).of(sliderBounds.center.x)
      val handleHeightPx = with(composeTestRule.density) { PlayerTokens.HandleHeight.toPx() }
      assertThat(labelBounds.bottom).isAtMost(sliderBounds.center.y - (handleHeightPx / 2))

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText(expectedLabel, useUnmergedTree = true).assertDoesNotExist()
    }

  // Pressing without crossing touchSlop doesn't start a drag, so Material3 keeps the slider value
  // at the current position until the pointer is released.
  @Test
  fun slider_whenPressed_displaysCurrentPositionLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      composeTestRule.setContent {
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
        }
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { down(center) }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertIsDisplayed()
      composeTestRule.onNodeWithText("00:05", useUnmergedTree = true).assertDoesNotExist()

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertDoesNotExist()
      composeTestRule.onNodeWithText("00:05", useUnmergedTree = true).assertDoesNotExist()
    }

  @Test
  fun slider_whenFocused_displaysSeekTimeLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      composeTestRule.setContent {
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
        }
      }
      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertDoesNotExist()

      composeTestRule.onNodeWithTag(SLIDER_TAG).requestFocus()
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertIsDisplayed()
    }

  @Test
  fun slider_whenUnfocused_hidesSeekTimeLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      val interactionSource = MutableInteractionSource()
      composeTestRule.setContent {
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player,
            Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            interactionSource = interactionSource,
          )
        }
      }
      val focus = FocusInteraction.Focus()
      interactionSource.tryEmit(focus)
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertIsDisplayed()

      interactionSource.tryEmit(FocusInteraction.Unfocus(focus))
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertDoesNotExist()
    }

  @Test
  fun slider_whenDragCancelled_hidesSeekTimeLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
        }
      }
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      composeTestRule.onNodeWithText("00:05", useUnmergedTree = true).assertIsDisplayed()

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { cancel() }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("00:05", useUnmergedTree = true).assertDoesNotExist()
    }

  // A caller's interaction source can keep reporting interactions after seeking is disabled, for
  // example when the current item becomes unseekable mid-drag.
  @Test
  fun thumb_seekingDisabledWhileInteracting_hidesLabel() =
    runTest(testDispatcher) {
      val seekableItem =
        SimpleBasePlayer.MediaItemData.Builder("seekable")
          .setIsSeekable(true)
          .setDurationUs(10_000_000)
          .build()
      val unseekableItem =
        SimpleBasePlayer.MediaItemData.Builder("unseekable")
          .setIsSeekable(false)
          .setDurationUs(10_000_000)
          .build()
      val player = FakePlayer(playlist = listOf(seekableItem, unseekableItem))
      val interactionSource = MutableInteractionSource()
      composeTestRule.setContent {
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player,
            Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            interactionSource = interactionSource,
          )
        }
      }
      interactionSource.tryEmit(FocusInteraction.Focus())
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertIsDisplayed()

      player.seekToNextMediaItem()
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsNotEnabled()
      composeTestRule.onNodeWithText("00:00", useUnmergedTree = true).assertDoesNotExist()
    }

  @Test
  fun slider_customColors_appliesLabelContentColorToSeekTimeLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      composeTestRule.setContent {
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player = player,
            modifier = Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            colors = ProgressSliderDefaults.colors(labelContentColor = Color.Red),
          )
        }
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).requestFocus()
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      val textLayoutResults = mutableListOf<TextLayoutResult>()
      composeTestRule
        .onNodeWithText("00:00", useUnmergedTree = true)
        .fetchSemanticsNode()
        .config[GetTextLayoutResult]
        .action
        ?.invoke(textLayoutResults)
      assertThat(textLayoutResults.first().layoutInput.style.color).isEqualTo(Color.Red)
    }

  @Test
  fun thumb_customLabel_replacesSeekPositionLabel() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      val interactionSource = MutableInteractionSource()
      var labelSliderValue = -1f
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player,
            Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            interactionSource = interactionSource,
            thumb = { sliderState ->
              ProgressSliderDefaults.Thumb(this, sliderState, interactionSource) {
                labelSliderValue = it.value
                Text("Custom label")
              }
            },
          )
        }
      }

      composeTestRule.onNodeWithText("Custom label", useUnmergedTree = true).assertDoesNotExist()

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      composeTestRule.onNodeWithText("Custom label", useUnmergedTree = true).assertIsDisplayed()
      composeTestRule.onNodeWithText("00:05", useUnmergedTree = true).assertDoesNotExist()
      assertThat(labelSliderValue).isWithin(0.01f).of(0.5f)
    }

  // The modifier constrains the Material3 thumb, so it shrinks to 20dp instead of 44dp.
  @Test
  fun thumb_shortHeight_placesLabelAboveThumbTop() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      val interactionSource = MutableInteractionSource()
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player,
            Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            interactionSource = interactionSource,
            thumb = { sliderState ->
              ProgressSliderDefaults.Thumb(
                this,
                sliderState,
                interactionSource,
                Modifier.height(20.dp).testTag(THUMB_TAG),
                // Use a label without padding, so its bounds are its visible edges
                label = { Box(Modifier.size(40.dp, 20.dp).testTag(LABEL_TAG)) },
              )
            },
          )
        }
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      val thumbBounds =
        composeTestRule
          .onNodeWithTag(THUMB_TAG, useUnmergedTree = true)
          .fetchSemanticsNode()
          .boundsInRoot
      val labelBounds =
        composeTestRule
          .onNodeWithTag(LABEL_TAG, useUnmergedTree = true)
          .fetchSemanticsNode()
          .boundsInRoot
      val spacePx = with(composeTestRule.density) { 12.dp.toPx() }
      assertThat(thumbBounds.height).isWithin(1f).of(with(composeTestRule.density) { 20.dp.toPx() })
      assertThat(labelBounds.bottom).isWithin(1f).of(thumbBounds.top - spacePx)
    }

  // The modifier enlarges the outer Box to 60dp, while the Material3 thumb stays 44dp and centered.
  @Test
  fun thumb_tallHeight_placesLabelAboveThumbTop() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      val interactionSource = MutableInteractionSource()
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        // Leave room above the slider so the label placed above the thumb stays within root bounds.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player,
            Modifier.testTag(SLIDER_TAG),
            scope = backgroundScope,
            interactionSource = interactionSource,
            thumb = { sliderState ->
              ProgressSliderDefaults.Thumb(
                this,
                sliderState,
                interactionSource,
                Modifier.height(60.dp).testTag(THUMB_TAG),
                // Use a label without padding, so its bounds are its visible edges
                label = { Box(Modifier.size(40.dp, 20.dp).testTag(LABEL_TAG)) },
              )
            },
          )
        }
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()

      val outerBounds =
        composeTestRule
          .onNodeWithTag(THUMB_TAG, useUnmergedTree = true)
          .fetchSemanticsNode()
          .boundsInRoot
      val labelBounds =
        composeTestRule
          .onNodeWithTag(LABEL_TAG, useUnmergedTree = true)
          .fetchSemanticsNode()
          .boundsInRoot
      // The 44dp thumb is centered in the 60dp Box, so its top edge is 8dp below the Box's top
      // edge.
      val thumbTop = outerBounds.top + with(composeTestRule.density) { 8.dp.toPx() }
      val spacePx = with(composeTestRule.density) { 12.dp.toPx() }
      assertThat(outerBounds.height).isWithin(1f).of(with(composeTestRule.density) { 60.dp.toPx() })
      assertThat(labelBounds.bottom).isWithin(1f).of(thumbTop - spacePx)
    }

  @Test
  fun slider_customThumbAndTrack_rendersCustomSlots() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      player.setPosition(5_000)
      var customThumbSliderValue = -1f
      var customTrackEnabled = false

      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          thumb = { sliderState ->
            customThumbSliderValue = sliderState.value
            Box(Modifier.size(4.dp).testTag("customThumb"))
          },
          track = { _ ->
            customTrackEnabled = changingProgressEnabled
            Box(Modifier.fillMaxWidth().height(4.dp).testTag("customTrack"))
          },
        )
      }

      composeTestRule.onNodeWithTag("customThumb", useUnmergedTree = true).assertIsDisplayed()
      composeTestRule.onNodeWithTag("customTrack", useUnmergedTree = true).assertIsDisplayed()
      assertThat(customThumbSliderValue).isEqualTo(0.5f)
      assertThat(customTrackEnabled).isTrue()
    }

  @Test
  fun slider_emptyThumb_seeksOnDrag() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          thumb = {},
        )
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      assertThat(player.currentPosition).isEqualTo(5_000)
    }

  @Test
  fun bufferedSegmentBounds_ltr_spansFromThumbToBufferedPosition() {
    val bounds =
      bufferedSegmentBounds(
        width = 100f,
        thumbFraction = 0.2f,
        bufferedFraction = 0.6f,
        endCornerSize = 8f,
        isRtl = false,
      )

    assertThat(bounds!!.start).isWithin(1e-4f).of(20f)
    assertThat(bounds.endInclusive).isWithin(1e-4f).of(60f)
  }

  @Test
  fun bufferedSegmentBounds_rtl_isMirrored() {
    val bounds =
      bufferedSegmentBounds(
        width = 100f,
        thumbFraction = 0.2f,
        bufferedFraction = 0.6f,
        endCornerSize = 8f,
        isRtl = true,
      )

    assertThat(bounds!!.start).isWithin(1e-4f).of(40f)
    assertThat(bounds.endInclusive).isWithin(1e-4f).of(80f)
  }

  @Test
  fun bufferedSegmentBounds_bufferedPositionBehindThumb_returnsNull() {
    val bounds =
      bufferedSegmentBounds(
        width = 100f,
        thumbFraction = 0.2f,
        bufferedFraction = 0.15f,
        endCornerSize = 8f,
        isRtl = false,
      )

    assertThat(bounds).isNull()
  }

  @Test
  fun bufferedSegmentBounds_beyondTrack_isCoercedIntoTrack() {
    val bounds =
      bufferedSegmentBounds(
        width = 100f,
        thumbFraction = 0.8f,
        bufferedFraction = 1.2f,
        endCornerSize = 8f,
        isRtl = true,
      )

    assertThat(bounds!!.start).isWithin(1e-4f).of(0f)
    assertThat(bounds.endInclusive).isWithin(1e-4f).of(20f)
  }

  @Test
  fun bufferedSegmentBounds_thumbWithinEndCorner_returnsNull() {
    val bounds =
      bufferedSegmentBounds(
        width = 100f,
        thumbFraction = 0.95f,
        bufferedFraction = 1f,
        endCornerSize = 8f,
        isRtl = false,
      )

    assertThat(bounds).isNull()
  }

  @Test
  fun adGroupMarkerCenter_midroll_isCenteredOnPosition() {
    val center =
      adGroupMarkerCenter(width = 100f, positionFraction = 0.5f, markerWidth = 4f, isRtl = false)

    assertThat(center).isWithin(1e-4f).of(50f)
  }

  @Test
  fun adGroupMarkerCenter_preroll_staysWithinTrack() {
    val center =
      adGroupMarkerCenter(width = 100f, positionFraction = 0f, markerWidth = 4f, isRtl = false)

    assertThat(center).isWithin(1e-4f).of(2f)
  }

  @Test
  fun adGroupMarkerCenter_postroll_staysWithinTrack() {
    val center =
      adGroupMarkerCenter(width = 100f, positionFraction = 1f, markerWidth = 4f, isRtl = false)

    assertThat(center).isWithin(1e-4f).of(98f)
  }

  @Test
  fun adGroupMarkerCenter_rtl_isMirrored() {
    val center =
      adGroupMarkerCenter(width = 100f, positionFraction = 0.25f, markerWidth = 4f, isRtl = true)

    assertThat(center).isWithin(1e-4f).of(75f)
  }

  @Test
  @Config(minSdk = 26)
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun slider_adGroups_drawsUnplayedAndPlayedMarkers() =
    runTest(testDispatcher) {
      val adPlaybackState =
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 2_500_000L, 7_500_000L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
      val player =
        FakePlayer(
          playbackState = STATE_READY,
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("ItemWithAds")
                .setIsSeekable(true)
                .setDurationUs(10_000_000L)
                .setPeriods(
                  listOf(
                    SimpleBasePlayer.PeriodData.Builder("Period")
                      .setDurationUs(10_000_000L)
                      .setAdPlaybackState(adPlaybackState)
                      .build()
                  )
                )
                .build()
            ),
        )

      lateinit var hostView: View
      composeTestRule.setContent {
        hostView = LocalView.current
        // Leave room above the slider so API 35+ edge-to-edge status bar chrome doesn't overlap it.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player = player,
            modifier = Modifier.width(200.dp).testTag(SLIDER_TAG),
            scope = backgroundScope,
            colors =
              ProgressSliderDefaults.colors(
                activeTrackColor = Color.Red,
                inactiveTrackColor = Color.Red,
                bufferedTrackColor = Color.Red,
                adMarkerColor = Color.Yellow,
                playedAdMarkerColor = Color.Blue,
              ),
            thumb = {},
          )
        }
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      waitForFrameCommit(hostView)

      val pixels = composeTestRule.onNodeWithTag(SLIDER_TAG).captureToImage().toPixelMap()
      val centerY = pixels.height / 2
      val trackColors = setOf(Color.Red, Color.Blue, Color.Yellow)
      val trackColumns = (0 until pixels.width).filter { pixels[it, centerY] in trackColors }
      assertThat(trackColumns).isNotEmpty()
      val trackLeft = trackColumns.first()
      val trackWidth = trackColumns.last() - trackLeft + 1
      assertThat(pixels[trackLeft + trackWidth / 4, centerY]).isEqualTo(Color.Blue)
      assertThat(pixels[trackLeft + trackWidth / 2, centerY]).isEqualTo(Color.Red)
      assertThat(pixels[trackLeft + trackWidth * 3 / 4, centerY]).isEqualTo(Color.Yellow)
    }

  @Test
  @Config(minSdk = 26)
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun slider_adGroupsWithDefaultPlayedColor_hidesPlayedMarker() =
    runTest(testDispatcher) {
      val adPlaybackState =
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 2_500_000L, 7_500_000L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
      val player =
        FakePlayer(
          playbackState = STATE_READY,
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("ItemWithAds")
                .setIsSeekable(true)
                .setDurationUs(10_000_000L)
                .setPeriods(
                  listOf(
                    SimpleBasePlayer.PeriodData.Builder("Period")
                      .setDurationUs(10_000_000L)
                      .setAdPlaybackState(adPlaybackState)
                      .build()
                  )
                )
                .build()
            ),
        )

      lateinit var hostView: View
      composeTestRule.setContent {
        hostView = LocalView.current
        // Leave room above the slider so API 35+ edge-to-edge status bar chrome doesn't overlap it.
        Box(modifier = Modifier.padding(top = 100.dp)) {
          ProgressSlider(
            player = player,
            modifier = Modifier.width(200.dp).testTag(SLIDER_TAG),
            scope = backgroundScope,
            colors =
              ProgressSliderDefaults.colors(
                activeTrackColor = Color.Red,
                inactiveTrackColor = Color.Red,
                bufferedTrackColor = Color.Red,
                adMarkerColor = Color.Yellow,
              ),
            thumb = {},
          )
        }
      }
      composeTestRule.waitForIdle()
      testScheduler.runCurrent()
      waitForFrameCommit(hostView)

      val pixels = composeTestRule.onNodeWithTag(SLIDER_TAG).captureToImage().toPixelMap()
      val centerY = pixels.height / 2
      val trackColors = setOf(Color.Red, Color.Yellow)
      val trackColumns = (0 until pixels.width).filter { pixels[it, centerY] in trackColors }
      assertThat(trackColumns).isNotEmpty()
      val trackLeft = trackColumns.first()
      val trackWidth = trackColumns.last() - trackLeft + 1
      assertThat(pixels[trackLeft + trackWidth / 4, centerY]).isEqualTo(Color.Red)
      assertThat(pixels[trackLeft + trackWidth * 3 / 4, centerY]).isEqualTo(Color.Yellow)
    }

  @Test
  fun slider_dragAndRelease_firesCallbacksCorrectly() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      var lastProgressValue: Float? = null
      var onValueChangeFinishedCount = 0
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          onValueChange = { progressValue -> lastProgressValue = progressValue },
          onValueChangeFinished = { onValueChangeFinishedCount++ },
          scope = backgroundScope,
        )
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f)) // drag detection
      }
      testScheduler.runCurrent()

      assertThat(lastProgressValue).isEqualTo(0.5f)
      assertThat(onValueChangeFinishedCount).isEqualTo(0)

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      assertThat(onValueChangeFinishedCount).isEqualTo(1)
    }

  @Test
  fun slider_scrubbingDisabled_doesNotTransitionScrubbingMode() =
    runTest(testDispatcher) {
      val fakePlayer =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      val player = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer))

      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          scrubbingEnabled = false,
        )
      }

      // Drag starts
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()
      verify(player, never()).isScrubbingModeEnabled = true

      // Finish drag, lift pointer
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      verify(player).isScrubbingModeEnabled = false
    }

  @Test
  fun slider_scrubbingEnabledByDefault_transitionsScrubbingMode() =
    runTest(testDispatcher) {
      val fakePlayer =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )
      val player = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer))
      composeTestRule.setContent {
        ProgressSlider(player, Modifier.testTag(SLIDER_TAG), scope = backgroundScope)
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveTo(centerRight)
      }
      testScheduler.runCurrent()

      verify(player).isScrubbingModeEnabled = true
    }

  @Test
  fun slider_nonExoPlayer_scrubbingEnabled_doesNotScrubImmediately() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("Item")
                .setDurationUs(10_000_000)
                .setIsSeekable(true)
                .build()
            )
        )

      var slop = 0f

      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.testTag(SLIDER_TAG),
          scope = backgroundScope,
          scrubbingEnabled = true,
        )
      }

      // Drag starts
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()

      // The position should NOT update during drag because scrubbing is unsupported
      assertThat(player.currentPosition).isEqualTo(0)

      // Finish drag, lift pointer
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput { up() }
      testScheduler.runCurrent()

      // The position should update ONLY after pointer is lifted
      assertThat(player.currentPosition).isEqualTo(5_000)
    }

  @Test
  fun slider_liveStream_rendersCorrectProgress() =
    runTest(testDispatcher) {
      val liveItem =
        SimpleBasePlayer.MediaItemData.Builder("LiveItem")
          .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
          .setPresentationStartTimeMs(100_000L)
          .setWindowStartTimeMs(150_000L)
          .setElapsedRealtimeEpochOffsetMs(500_000L)
          .setDurationUs(50_000_000L)
          .setIsSeekable(true)
          .build()
      val player = FakePlayer(playlist = listOf(liveItem))
      player.setPosition(10_000)

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.testTag(SLIDER_TAG))
      }

      assertThatSliderValueEquals(0.2f) // 10s / 50s total
    }

  @Test
  fun slider_liveStreamSeekable_seekingUpdatesPlayerPosition() =
    runTest(testDispatcher) {
      val liveItem =
        SimpleBasePlayer.MediaItemData.Builder("LiveItem")
          .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
          .setPresentationStartTimeMs(100_000L)
          .setWindowStartTimeMs(150_000L)
          .setElapsedRealtimeEpochOffsetMs(500_000L)
          .setDurationUs(50_000_000L)
          .setIsSeekable(true)
          .build()
      val player = FakePlayer(playlist = listOf(liveItem))
      player.setPosition(10_000)

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.testTag(SLIDER_TAG))
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        up()
      }
      testScheduler.runCurrent()

      assertThat(player.currentPosition).isEqualTo(25_000)
    }

  @Test
  fun slider_liveStreamNonSeekable_sliderDisabled() =
    runTest(testDispatcher) {
      val nonSeekableLiveItem =
        SimpleBasePlayer.MediaItemData.Builder("NonSeekableLiveItem")
          .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
          .setPresentationStartTimeMs(100_000L)
          .setWindowStartTimeMs(150_000L)
          .setElapsedRealtimeEpochOffsetMs(500_000L)
          .setDurationUs(50_000_000L)
          .setIsSeekable(false)
          .build()
      val player = FakePlayer(playlist = listOf(nonSeekableLiveItem))

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.testTag(SLIDER_TAG))
      }

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsNotEnabled()
    }

  @Test
  fun slider_withExoPlayer_setsFractionalSeekToleranceFromWidth() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      player.scrubbingModeParameters =
        player.scrubbingModeParameters
          .buildUpon()
          .setShouldIncreaseCodecOperatingRate(false)
          .build()

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.width(200.dp).testTag(SLIDER_TAG))
      }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.01)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.01)
      assertThat(player.scrubbingModeParameters.shouldIncreaseCodecOperatingRate).isFalse()
    }

  @Test
  fun slider_withExoPlayerAndCustomDensity_setsDensityIndependentFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()

      composeTestRule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(2f)) {
          ProgressSlider(player = player, modifier = Modifier.width(100.dp).testTag(SLIDER_TAG))
        }
      }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.02)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.02)
    }

  @Test
  fun slider_withExoPlayerAndHorizontalPadding_excludesPaddingFromFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()

      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.width(250.dp).padding(horizontal = 25.dp).testTag(SLIDER_TAG),
        )
      }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.01)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.01)
    }

  @Test
  fun slider_withExoPlayerAndZeroWidth_leavesFractionalSeekToleranceNull() =
    runTest(testDispatcher) {
      val player = createExoPlayer()

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.width(0.dp).testTag(SLIDER_TAG))
      }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
    }

  @Test
  fun slider_withExoPlayerInZeroWidthParent_leavesFractionalSeekToleranceNull() =
    runTest(testDispatcher) {
      val player = createExoPlayer()

      composeTestRule.setContent { Box(Modifier.width(0.dp)) { ProgressSlider(player = player) } }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
    }

  @Test
  fun slider_withExoPlayerAndWidthSmallerThanTolerance_clampsFractionalSeekToleranceToOne() =
    runTest(testDispatcher) {
      val player = createExoPlayer()

      composeTestRule.setContent {
        ProgressSlider(player = player, modifier = Modifier.width(1.dp).testTag(SLIDER_TAG))
      }
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(1.0)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(1.0)
    }

  @Test
  fun slider_withExoPlayerAndWidthChanged_updatesFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      val sliderWidth = mutableStateOf(100.dp)
      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.width(sliderWidth.value).testTag(SLIDER_TAG),
        )
      }
      composeTestRule.waitForIdle()

      sliderWidth.value = 250.dp
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.008)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.008)
    }

  @Test
  fun slider_withExoPlayerAndWidthCollapsedToZero_clearsFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      val sliderWidth = mutableStateOf(100.dp)
      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.width(sliderWidth.value).testTag(SLIDER_TAG),
        )
      }
      composeTestRule.waitForIdle()

      sliderWidth.value = 0.dp
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
    }

  @Test
  fun slider_receivesNewExoPlayer_clearsOldAndSetsNewFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player1 = createExoPlayer()
      val player2 = createExoPlayer()
      val currentPlayer = mutableStateOf(player1)
      composeTestRule.setContent {
        ProgressSlider(
          player = currentPlayer.value,
          modifier = Modifier.width(250.dp).testTag(SLIDER_TAG),
        )
      }
      composeTestRule.waitForIdle()

      currentPlayer.value = player2
      composeTestRule.waitForIdle()

      assertThat(player1.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player1.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
      assertThat(player2.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.008)
      assertThat(player2.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.008)
    }

  @Test
  fun slider_disposed_clearsFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      player.scrubbingModeParameters =
        player.scrubbingModeParameters
          .buildUpon()
          .setShouldIncreaseCodecOperatingRate(false)
          .build()
      val showSlider = mutableStateOf(true)
      composeTestRule.setContent {
        if (showSlider.value) {
          ProgressSlider(player = player, modifier = Modifier.width(200.dp).testTag(SLIDER_TAG))
        }
      }
      composeTestRule.waitForIdle()

      showSlider.value = false
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
      assertThat(player.scrubbingModeParameters.shouldIncreaseCodecOperatingRate).isFalse()
    }

  @Test
  fun slider_disposedAfterAnotherSliderSharesExoPlayer_preservesNewSliderFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      val showFirstSlider = mutableStateOf(true)
      val showSecondSlider = mutableStateOf(false)
      composeTestRule.setContent {
        if (showFirstSlider.value) {
          ProgressSlider(player = player, modifier = Modifier.width(100.dp))
        }
        if (showSecondSlider.value) {
          ProgressSlider(player = player, modifier = Modifier.width(250.dp))
        }
      }
      composeTestRule.waitForIdle()
      showSecondSlider.value = true
      composeTestRule.waitForIdle()

      showFirstSlider.value = false
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.008)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.008)
    }

  @Test
  fun slider_dragAfterOverlaySliderDisposed_restoresFractionalSeekToleranceOnDragStart() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      player.setMediaSource(FakeMediaSource())
      player.prepare()
      while (player.playbackState != STATE_READY) {
        shadowOf(Looper.getMainLooper()).idle()
      }
      val showOverlaySlider = mutableStateOf(false)
      var slop = 0f
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        ProgressSlider(
          player = player,
          modifier = Modifier.width(100.dp).testTag(SLIDER_TAG),
          scope = backgroundScope,
        )
        if (showOverlaySlider.value) {
          ProgressSlider(
            player = player,
            modifier = Modifier.width(250.dp),
            scope = backgroundScope,
          )
        }
      }
      composeTestRule.waitForIdle()
      showOverlaySlider.value = true
      composeTestRule.waitForIdle()
      showOverlaySlider.value = false
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
      }
      testScheduler.runCurrent()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.02)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.02)
    }

  @Test
  fun slider_scrubbingDisabledAfterBeingEnabled_clearsFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      val scrubbingEnabled = mutableStateOf(true)
      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.width(200.dp).testTag(SLIDER_TAG),
          scrubbingEnabled = scrubbingEnabled.value,
        )
      }
      composeTestRule.waitForIdle()

      scrubbingEnabled.value = false
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isNull()
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isNull()
    }

  @Test
  fun slider_scrubbingDisabled_doesNotModifyFractionalSeekTolerance() =
    runTest(testDispatcher) {
      val player = createExoPlayer()
      player.scrubbingModeParameters =
        player.scrubbingModeParameters
          .buildUpon()
          .setFractionalSeekTolerance(/* toleranceBefore= */ 0.1, /* toleranceAfter= */ 0.1)
          .build()
      val showSlider = mutableStateOf(true)
      composeTestRule.setContent {
        if (showSlider.value) {
          ProgressSlider(
            player = player,
            modifier = Modifier.width(200.dp).testTag(SLIDER_TAG),
            scrubbingEnabled = false,
          )
        }
      }
      composeTestRule.waitForIdle()

      showSlider.value = false
      composeTestRule.waitForIdle()

      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceBefore).isEqualTo(0.1)
      assertThat(player.scrubbingModeParameters.fractionalSeekToleranceAfter).isEqualTo(0.1)
    }

  @Test
  fun slider_focusedHorizontallyViaDpad_doesNotSeekOrInvokeFinished() =
    runTest(testDispatcher) {
      val fakePlayer =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      fakePlayer.setPosition(3_000)
      val player = mock(ExoPlayer::class.java, delegatesTo<Any>(fakePlayer))
      var onValueChangeFinishedCount = 0
      val adjacentButtonFocusRequester = FocusRequester()
      composeTestRule.setContent {
        Row(modifier = Modifier.fillMaxWidth()) {
          ProgressSlider(
            player = player,
            modifier = Modifier.weight(1f).testTag(SLIDER_TAG),
            onValueChangeFinished = { onValueChangeFinishedCount++ },
            scope = backgroundScope,
          )
          Button(onClick = {}, modifier = Modifier.focusRequester(adjacentButtonFocusRequester)) {}
        }
      }
      composeTestRule.runOnIdle { adjacentButtonFocusRequester.requestFocus() }

      composeTestRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsFocused()
      assertThat(player.currentPosition).isEqualTo(3_000)
      assertThat(onValueChangeFinishedCount).isEqualTo(0)
      verify(player, never()).isScrubbingModeEnabled = false
    }

  @Test
  fun slider_focusedViaDpadAfterPriorSeek_retainsCurrentPosition() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      var slop = 0f
      val adjacentButtonFocusRequester = FocusRequester()
      composeTestRule.setContent {
        slop = LocalViewConfiguration.current.touchSlop
        Row(modifier = Modifier.fillMaxWidth()) {
          ProgressSlider(
            player = player,
            modifier = Modifier.weight(1f).testTag(SLIDER_TAG),
            scope = backgroundScope,
          )
          Button(onClick = {}, modifier = Modifier.focusRequester(adjacentButtonFocusRequester)) {}
        }
      }
      composeTestRule.onNodeWithTag(SLIDER_TAG).performTouchInput {
        down(center)
        moveBy(Offset(slop, 0f))
        up()
      }
      assertThat(player.currentPosition).isEqualTo(5_000)
      player.setPosition(7_000)
      composeTestRule.runOnIdle { adjacentButtonFocusRequester.requestFocus() }

      composeTestRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }

      composeTestRule.onNodeWithTag(SLIDER_TAG).assertIsFocused()
      assertThat(player.currentPosition).isEqualTo(7_000)
    }

  @Test
  fun slider_dpadKeyWhenFocused_seeksAndInvokesFinished() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem")
                .setIsSeekable(true)
                .setDurationUs(10_000_000)
                .build()
            )
        )
      player.setPosition(3_000)
      var onValueChangeFinishedCount = 0
      val sliderFocusRequester = FocusRequester()
      composeTestRule.setContent {
        ProgressSlider(
          player = player,
          modifier = Modifier.focusRequester(sliderFocusRequester).testTag(SLIDER_TAG),
          onValueChangeFinished = { onValueChangeFinishedCount++ },
          scope = backgroundScope,
        )
      }
      composeTestRule.runOnIdle { sliderFocusRequester.requestFocus() }

      composeTestRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }

      assertThat(player.currentPosition).isGreaterThan(3_000)
      assertThat(onValueChangeFinishedCount).isEqualTo(1)
    }

  private fun createExoPlayer(): ExoPlayer {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return TestExoPlayerBuilder(context).build().also { playersToRelease.add(it) }
  }

  private fun assertThatSliderValueEquals(value: Float) {
    composeTestRule
      .onNodeWithTag(SLIDER_TAG)
      .assertRangeInfoEquals(ProgressBarRangeInfo(current = value, range = 0f..1f, steps = 0))
  }

  private fun waitForFrameCommit(hostView: View) {
    // On API 37+, Robolectric enables real draw traversals backed by an asynchronous RenderThread,
    // while Compose's captureToImage() skips waiting for FrameCommitCallback on Robolectric. Force
    // a redraw and wait for the frame to commit before reading pixels via PixelCopy.
    if (Build.VERSION.SDK_INT >= 37) {
      val latch = CountDownLatch(1)
      composeTestRule.runOnIdle {
        hostView.rootView.viewTreeObserver.registerFrameCommitCallback { latch.countDown() }
        hostView.rootView.invalidate()
      }
      composeTestRule.waitUntil(timeoutMillis = 2_000) {
        composeTestRule.runOnUiThread { hostView.rootView.invalidate() }
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        composeTestRule.waitForIdle()
        latch.await(10, TimeUnit.MILLISECONDS)
      }
    }
  }
}
