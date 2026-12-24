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

package androidx.media3.ui.compose.material3.text

import android.content.Context
import android.graphics.Bitmap
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.accessibility.CaptioningManager
import android.view.accessibility.CaptioningManager.CaptionStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.core.text.set
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.text.CueUtil
import androidx.media3.common.text.SubtitleStyle
import androidx.media3.test.utils.FakePlayer
import androidx.media3.ui.compose.material3.R
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.namedTestValues
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.testValues
import com.google.testing.junit.testparameterinjector.TestParameter
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestParameterInjector
import org.robolectric.Shadows.shadowOf

private val VIEWPORT = IntSize(300, 200)

// The bottom of a cue with an unset line, which is placed above the default bottom padding.
private val DEFAULT_CUE_BOTTOM = VIEWPORT.height * (1 - CueUtil.DEFAULT_BOTTOM_PADDING_FRACTION)

/** Unit test for [Subtitles]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestParameterInjector::class)
class SubtitlesTest {

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val shadowCaptioningManager =
    shadowOf(context.getSystemService(CaptioningManager::class.java))

  @Test
  fun subtitles_withImageCue_rendersImage() = runComposeUiTest {
    val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    val cues = listOf(Cue.Builder().setBitmap(bitmap).build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }

    setContent { Subtitles(player = player) }

    onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue)).assertExists()
  }

  @Test
  fun subtitles_whenCuesChange_createsNewNode() = runComposeUiTest {
    val player = FakePlayer()
    val firstCue = Cue.Builder().setText("first subtitle").build()
    val secondCue = Cue.Builder().setText("second subtitle").build()

    player.setCurrentCues(CueGroup(listOf(firstCue), 0))
    setContent { Subtitles(player = player) }

    val firstNodeId = onNodeWithText("first subtitle").fetchSemanticsNode().id

    player.setCurrentCues(CueGroup(listOf(secondCue), 0))
    waitForIdle()

    val secondNodeId = onNodeWithText("second subtitle").fetchSemanticsNode().id

    // Subtitles are properly keyed on 'cue' (rather than on loop index)
    assertNotEquals(firstNodeId, secondNodeId)
  }

  @Test
  fun subtitles_withUserStyle_usesUserStyle() = runComposeUiTest {
    setUserStyle(foregroundColor = Color.Yellow)
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }

    setContent { Subtitles(player = player) }

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.Yellow)
  }

  @Test
  fun subtitles_withFontScale_scalesDefaultTextSize() = runComposeUiTest {
    shadowCaptioningManager.setFontScale(2f)
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }

    setContent { Subtitles(player = player) }

    val fontSize = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize
    val viewHeight = onRoot().fetchSemanticsNode().size.height
    val expectedFontSize =
      with(density) { (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * 2f * viewHeight).toSp() }
    assertThat(fontSize.value).isWithin(0.01f).of(expectedFontSize.value)
  }

  @Test
  fun subtitles_withUserStyleChangedWhileNoCuesShown_usesUserStyleForNextCues() = runComposeUiTest {
    val player = FakePlayer()
    player.setCurrentCues(CueGroup(listOf(Cue.Builder().setText("first").build()), 0))
    setContent { Subtitles(player = player) }
    player.setCurrentCues(CueGroup.EMPTY_TIME_ZERO)
    waitForIdle()
    setUserStyle(foregroundColor = Color.Yellow)

    player.setCurrentCues(CueGroup(listOf(Cue.Builder().setText("second").build()), 0))
    waitForIdle()

    val style = onNodeWithText("second").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.Yellow)
  }

  @Test
  fun subtitles_withUserStyleChangedWhileCuesShown_restylesCues() = runComposeUiTest {
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }
    setContent { Subtitles(player = player) }

    setUserStyle(foregroundColor = Color.Yellow)
    waitForIdle()

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.Yellow)
  }

  @Test
  fun subtitles_withFontScaleChangedWhileCuesShown_rescalesDefaultTextSize(
    @TestParameter
    change: FontScaleChange =
      namedTestValues(
        "validToValid" to FontScaleChange(newSystemFontScale = 1.5f, expectedFontScale = 1.5f),
        "validToNan" to FontScaleChange(newSystemFontScale = Float.NaN, expectedFontScale = 1f),
      )
  ) = runComposeUiTest {
    shadowCaptioningManager.setFontScale(2f)
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }
    setContent { Subtitles(player = player) }
    val viewHeight = onRoot().fetchSemanticsNode().size.height
    val fontSizeBefore =
      onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize.value

    shadowCaptioningManager.setFontScale(change.newSystemFontScale)
    waitForIdle()

    val fontSizeAfter =
      onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize.value
    assertThat(fontSizeBefore)
      .isWithin(0.01f)
      .of(with(density) { (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * 2f * viewHeight).toSp().value })
    assertThat(fontSizeAfter)
      .isWithin(0.01f)
      .of(
        with(density) {
          (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * change.expectedFontScale * viewHeight).toSp().value
        }
      )
  }

  @Test
  fun subtitles_customFontScale_overridesSystemFontScale() = runComposeUiTest {
    shadowCaptioningManager.setFontScale(2f)
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }

    setContent { Subtitles(player = player, fontScale = 1f) }

    val fontSize = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize
    val viewHeight = onRoot().fetchSemanticsNode().size.height
    val expectedFontSize =
      with(density) { (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * viewHeight).toSp() }
    assertThat(fontSize.value).isWithin(0.01f).of(expectedFontSize.value)
  }

  @Test
  fun subtitles_invalidFontScale_throws(
    @TestParameter fontScale: Float = testValues(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)
  ) = runComposeUiTest {
    val player = FakePlayer()

    assertThrows(IllegalArgumentException::class.java) {
      setContent { Subtitles(player = player, fontScale = fontScale) }
    }
  }

  @Test
  fun subtitles_customStyle_overridesUserStyle() = runComposeUiTest {
    setUserStyle(foregroundColor = Color.Yellow)
    val cues = listOf(Cue.Builder().setText("Hello").build())
    val player = FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) }
    val customStyle =
      SubtitleStyle.Builder().setForegroundColor(android.graphics.Color.CYAN).build()

    setContent { Subtitles(player = player, style = customStyle) }

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.Cyan)
  }

  @Test
  fun subtitles_embeddedStylingNone_ignoresEmbeddedSpansAndCueSize() = runComposeUiTest {
    val text = SpannableString("Hello")
    text[0, 5] = ForegroundColorSpan(android.graphics.Color.RED)
    val cue = Cue.Builder().setText(text).setTextSize(0.2f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

    setSubtitlesContent(
      listOf(cue),
      viewportSize = VIEWPORT,
      embeddedStyling = EMBEDDED_STYLING_NONE,
    )

    val layoutInput = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput
    assertThat(layoutInput.text.spanStyles).isEmpty()
    assertThat(layoutInput.style.fontSize.value)
      .isWithin(0.01f)
      .of(with(density) { (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * VIEWPORT.height).toSp().value })
  }

  @Test
  fun subtitles_embeddedStylingNoFontSizes_ignoresSizeSpansAndCueSizeKeepsColorSpan() =
    runComposeUiTest {
      val text = SpannableString("Hello")
      text[0, 5] = ForegroundColorSpan(android.graphics.Color.RED)
      text[0, 5] = AbsoluteSizeSpan(40)
      val cue = Cue.Builder().setText(text).setTextSize(0.2f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

      setSubtitlesContent(
        listOf(cue),
        viewportSize = VIEWPORT,
        embeddedStyling = EMBEDDED_STYLING_NO_FONT_SIZES,
      )

      val layoutInput = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput
      assertThat(layoutInput.text.spanStyles.map { it.item })
        .containsExactly(SpanStyle(color = Color.Red))
      assertThat(layoutInput.style.fontSize.value)
        .isWithin(0.01f)
        .of(with(density) { (CueUtil.DEFAULT_TEXT_SIZE_FRACTION * VIEWPORT.height).toSp().value })
    }

  @Test
  fun subtitles_withEmbeddedStylingChangedWhileCuesShown_restylesCues() = runComposeUiTest {
    val text = SpannableString("Hello")
    text[0, 5] = ForegroundColorSpan(android.graphics.Color.RED)
    val player =
      FakePlayer().apply {
        setCurrentCues(CueGroup(listOf(Cue.Builder().setText(text).build()), 0))
      }
    var embeddedStyling: @EmbeddedStyling Int by mutableIntStateOf(EMBEDDED_STYLING_ALL)
    setContent { Subtitles(player = player, embeddedStyling = embeddedStyling) }

    embeddedStyling = EMBEDDED_STYLING_NONE
    waitForIdle()

    val layoutInput = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput
    assertThat(layoutInput.text.spanStyles).isEmpty()
  }

  @Test
  fun subtitles_withUnrecognizedEmbeddedStyling_throwsIllegalArgumentException(
    @TestParameter embeddedStyling: Int = testValues(-1, 3)
  ) = runComposeUiTest {
    assertThrows(IllegalArgumentException::class.java) {
      setSubtitlesContent(
        listOf(Cue.Builder().setText("Hello").build()),
        viewportSize = VIEWPORT,
        embeddedStyling = embeddedStyling,
      )
    }
  }

  @Test
  fun subtitles_textCueWithoutPositionAndLine_fallsBackToDefaultPositions() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build() // Position/line are DIMEN_UNSET

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    val expectedX = (200f - node.size.width) / 2f
    // The bottom of the cue is placed above the default bottom padding.
    val expectedY = 150f * (1 - CueUtil.DEFAULT_BOTTOM_PADDING_FRACTION) - node.size.height

    // allow 1px rounding error
    assertThat(node.positionInRoot.x).isWithin(1f).of(expectedX)
    assertThat(node.positionInRoot.y).isWithin(1f).of(expectedY)
  }

  @Test
  fun subtitles_textCueWithAnchorTypeStart_positionsCorrectly() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("Hello")
        .setPosition(0.3f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(0.4f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    assertThat(node.positionInRoot.x).isWithin(1f).of(200f * 0.3f)
    assertThat(node.positionInRoot.y).isWithin(1f).of(150f * 0.4f)
  }

  @Test
  fun subtitles_textCueWithAnchorTypeMiddle_positionsCorrectly() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("Hello")
        .setPosition(0.5f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    val expectedX = 100f - node.size.width / 2f
    val expectedY = 75f - node.size.height / 2f
    assertThat(node.positionInRoot.x).isWithin(1f).of(expectedX)
    assertThat(node.positionInRoot.y).isWithin(1f).of(expectedY)
  }

  @Test
  fun subtitles_textCueWithAnchorTypeEnd_positionsCorrectly() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("Hello")
        .setPosition(1.0f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_END)
        .setLine(1.0f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    val expectedX = 200f - node.size.width
    val expectedY = 150f - node.size.height
    assertThat(node.positionInRoot.x).isWithin(1f).of(expectedX)
    assertThat(node.positionInRoot.y).isWithin(1f).of(expectedY)
  }

  @Test
  fun subtitles_textCueWithNegativeLineNumber_positionsFromBottom() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").setLine(-2f, Cue.LINE_TYPE_NUMBER).build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    val textLayoutResult = onNodeWithText("Hello").fetchTextLayoutResult()
    val firstLineHeight = textLayoutResult.getLineBottom(0) - textLayoutResult.getLineTop(0)

    // -2 line number means (-2 + 1) * firstLineHeight + viewHeight - textHeight
    // which is viewHeight - textHeight - firstLineHeight
    val expectedY = 150f - node.size.height - firstLineHeight
    assertThat(node.positionInRoot.y).isWithin(1f).of(expectedY)
  }

  @Test
  fun subtitles_textCueWithZeroSizedViewport_placedAtZero() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()

    setSubtitlesContent(cue, viewportSize = IntSize(0, 0))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    // Since the viewport is (0, 0), the clamped offsets will be 0
    assertThat(node.positionInRoot.x).isWithin(1f).of(0f)
    assertThat(node.positionInRoot.y).isWithin(1f).of(0f)
  }

  @Test
  fun subtitles_textCueWithOffsetExceedingViewport_clampsWithinViewportBounds() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("Hello")
        .setPosition(1.2f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(1.2f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    val expectedX = 200f - node.size.width
    val expectedY = 150f - node.size.height

    assertThat(node.positionInRoot.x).isWithin(1f).of(expectedX)
    assertThat(node.positionInRoot.y).isWithin(1f).of(expectedY)
  }

  @Test
  fun subtitles_textCueWithNegativeOffset_clampsToViewportOrigin() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("Hello")
        .setPosition(-0.5f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(-0.5f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node = onNodeWithText("Hello").fetchSemanticsNode()
    assertThat(node.positionInRoot.x).isWithin(1f).of(0f)
    assertThat(node.positionInRoot.y).isWithin(1f).of(0f)
  }

  @Test
  fun subtitles_textCueWithStartAnchoredPositionNearRightEdge_capsWidthAndKeepsAnchor() =
    runComposeUiTest {
      val longText = "Hello World Hello World Hello World Hello World"
      val cue =
        Cue.Builder()
          .setText(longText)
          .setPosition(0.8f)
          .setPositionAnchor(Cue.ANCHOR_TYPE_START)
          .build()

      setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

      val node = onNodeWithText(longText).fetchSemanticsNode()
      // Remaining width from position 0.8f to 1.0f in a 200px viewport is 40px
      assertThat(node.size.width).isAtMost(40)
      assertThat(node.positionInRoot.x).isWithin(1f).of(160f)
    }

  @Test
  fun subtitles_imageCueWithoutPositionAndLine_centersImage() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).build() // Position/line are DIMEN_UNSET

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.positionInRoot.x).isEqualTo(75f) // (200 - 50) / 2
    assertThat(node.positionInRoot.y).isEqualTo(65f) // (150 - 20) / 2
  }

  @Test
  fun subtitles_imageCueWithAnchorTypeStart_positionsCorrectly() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue =
      Cue.Builder()
        .setBitmap(bitmap)
        .setPosition(0.3f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(0.4f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.positionInRoot.x).isEqualTo(60f) // 200 * 0.3
    assertThat(node.positionInRoot.y).isEqualTo(60f) // 150 * 0.4
  }

  @Test
  fun subtitles_imageCueWithAnchorTypeMiddle_positionsCorrectly() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue =
      Cue.Builder()
        .setBitmap(bitmap)
        .setPosition(0.5f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    // Position 100, but centered around it, so subtract half the bitmap width (50 / 2 = 25)
    assertThat(node.positionInRoot.x).isEqualTo(75f) // (200 - 50) / 2
    // Line 75, centered around it, subtract half height (20 / 2 = 10)
    assertThat(node.positionInRoot.y).isEqualTo(65f) // (150 - 20) / 2
  }

  @Test
  fun subtitles_imageCueWithAnchorTypeEnd_positionsCorrectly() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue =
      Cue.Builder()
        .setBitmap(bitmap)
        .setPosition(1.0f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_END)
        .setLine(1.0f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    // Position 200, anchored at end, subtract full width (50)
    assertThat(node.positionInRoot.x).isEqualTo(150f) // 200 - 50
    // Line 150, anchored at end, subtract full height (20)
    assertThat(node.positionInRoot.y).isEqualTo(130f) // 150 - 20
  }

  @Test
  fun subtitles_imageCueWithLineNumber_centersImageVertically() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).setLine(-1f, Cue.LINE_TYPE_NUMBER).build()

    setSubtitlesContent(cue, viewportSize = IntSize(200, 150))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    // Line numbers aren't supported for bitmap cues, so the line is treated as unset.
    assertThat(node.positionInRoot.x).isEqualTo(75f) // (200 - 50) / 2
    assertThat(node.positionInRoot.y).isEqualTo(65f) // (150 - 20) / 2
  }

  @Test
  fun subtitles_imageCueWithZeroSizedViewport_placedAroundZero() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).build()

    setSubtitlesContent(cue, viewportSize = IntSize(0, 0))

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()

    // Intrinsic size should be maintained, but placed relative to a 0x0 viewport.
    assertThat(node.size.width).isEqualTo(50)
    assertThat(node.size.height).isEqualTo(20)
    assertThat(node.positionInRoot.x).isEqualTo(-25f) // (0 - 50) / 2
    assertThat(node.positionInRoot.y).isEqualTo(-10f) // (0 - 20) / 2
  }

  @Test
  fun subtitles_multiLineNegativeLineCues_shiftsEarlierCueAbove() = runComposeUiTest {
    val firstCue =
      Cue.Builder().setText("Line 1\nLine 2").setLine(-1f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()
    val secondCue =
      Cue.Builder().setText("Second").setLine(-2f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()

    setSubtitlesContent(listOf(firstCue, secondCue), VIEWPORT)

    val firstBounds = onNodeWithText("Line 1\nLine 2").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second").fetchSemanticsNode().boundsInRoot
    // The second cue keeps its position, 1 line above the bottom of the viewport.
    assertThat(secondBounds.bottom).isWithin(1f).of(VIEWPORT.height - secondBounds.height)
    assertThat(firstBounds.bottom).isWithin(1f).of(secondBounds.top)
  }

  @Test
  fun subtitles_multiLinePositiveLineCues_stacksWithoutOverlap() = runComposeUiTest {
    val firstCue =
      Cue.Builder().setText("Line 1\nLine 2").setLine(0f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()
    val secondCue =
      Cue.Builder().setText("Second").setLine(1f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()

    setSubtitlesContent(listOf(firstCue, secondCue), VIEWPORT)

    val firstBounds = onNodeWithText("Line 1\nLine 2").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second").fetchSemanticsNode().boundsInRoot
    assertThat(firstBounds.top).isWithin(1f).of(0f)
    assertThat(secondBounds.top).isWithin(1f).of(firstBounds.bottom)
  }

  @Test
  fun subtitles_simultaneousUnsetLineCues_stacksInDocumentOrder() = runComposeUiTest {
    val firstCue = Cue.Builder().setText("First").build()
    val secondCue = Cue.Builder().setText("Second").build()
    val thirdCue = Cue.Builder().setText("Third").build()

    setSubtitlesContent(listOf(firstCue, secondCue, thirdCue), VIEWPORT)

    val firstBounds = onNodeWithText("First").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second").fetchSemanticsNode().boundsInRoot
    val thirdBounds = onNodeWithText("Third").fetchSemanticsNode().boundsInRoot
    assertThat(thirdBounds.bottom).isWithin(1f).of(DEFAULT_CUE_BOTTOM)
    assertThat(secondBounds.bottom).isWithin(1f).of(thirdBounds.top)
    assertThat(firstBounds.bottom).isWithin(1f).of(secondBounds.top)
  }

  @Test
  fun subtitles_sameLineSideBySideCues_staysOnSameLine() = runComposeUiTest {
    val leftCue =
      Cue.Builder()
        .setText("Left")
        .setLine(-1f, Cue.LINE_TYPE_NUMBER)
        .setPosition(0.25f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setSize(0.4f)
        .build()
    val rightCue =
      Cue.Builder()
        .setText("Right")
        .setLine(-1f, Cue.LINE_TYPE_NUMBER)
        .setPosition(0.75f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setSize(0.4f)
        .build()

    setSubtitlesContent(listOf(leftCue, rightCue), VIEWPORT)

    val leftBounds = onNodeWithText("Left").fetchSemanticsNode().boundsInRoot
    val rightBounds = onNodeWithText("Right").fetchSemanticsNode().boundsInRoot
    assertThat(rightBounds.top).isWithin(1f).of(leftBounds.top)
    assertThat(rightBounds.bottom).isWithin(1f).of(leftBounds.bottom)
    assertThat(leftBounds.right).isAtMost(rightBounds.left)
  }

  @Test
  fun subtitles_reverseOrderedCollidingNegativeLines_shiftsEarlierCueAbove() = runComposeUiTest {
    val firstCue =
      Cue.Builder().setText("First").setLine(-3f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()
    val secondCue =
      Cue.Builder()
        .setText("Second top\nSecond bottom")
        .setLine(-2f, Cue.LINE_TYPE_NUMBER)
        .setSize(1f)
        .build()

    setSubtitlesContent(listOf(firstCue, secondCue), VIEWPORT)

    val firstBounds = onNodeWithText("First").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second top\nSecond bottom").fetchSemanticsNode().boundsInRoot
    // The second cue keeps its position, 1 line above the bottom of the viewport.
    assertThat(secondBounds.bottom).isWithin(1f).of(VIEWPORT.height - firstBounds.height)
    assertThat(firstBounds.bottom).isWithin(1f).of(secondBounds.top)
  }

  @Test
  fun subtitles_unsetLineCueBeforeFractionalCue_shiftsAboveFixedCue() = runComposeUiTest {
    val movableCue = Cue.Builder().setText("Movable").build()
    val fixedCue =
      Cue.Builder()
        .setText("Fixed")
        .setLine(1 - CueUtil.DEFAULT_BOTTOM_PADDING_FRACTION, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .build()

    setSubtitlesContent(listOf(movableCue, fixedCue), VIEWPORT)

    val movableBounds = onNodeWithText("Movable").fetchSemanticsNode().boundsInRoot
    val fixedBounds = onNodeWithText("Fixed").fetchSemanticsNode().boundsInRoot
    assertThat(fixedBounds.bottom).isWithin(1f).of(DEFAULT_CUE_BOTTOM)
    assertThat(movableBounds.bottom).isWithin(1f).of(fixedBounds.top)
  }

  @Test
  fun subtitles_overlappingFractionalCues_keepsFixedPositions() = runComposeUiTest {
    val firstCue =
      Cue.Builder()
        .setText("First")
        .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .build()
    val secondCue =
      Cue.Builder()
        .setText("Second")
        .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .build()

    setSubtitlesContent(listOf(firstCue, secondCue), VIEWPORT)

    val firstBounds = onNodeWithText("First").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second").fetchSemanticsNode().boundsInRoot
    assertThat(firstBounds.bottom).isWithin(1f).of(VIEWPORT.height * 0.5f)
    assertThat(secondBounds.bottom).isWithin(1f).of(VIEWPORT.height * 0.5f)
  }

  @Test
  fun subtitles_unsetLineTextOverlappingBitmap_neitherCueMoves() = runComposeUiTest {
    val bitmapCue =
      Cue.Builder()
        .setBitmap(Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888))
        .setLine(0.98f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_END)
        .setPosition(0.5f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
        .setSize(0.5f)
        .setBitmapHeight(0.3f)
        .build()
    val textCue = Cue.Builder().setText("Text").build()

    setSubtitlesContent(listOf(bitmapCue, textCue), VIEWPORT)

    val bitmapBounds =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
        .boundsInRoot
    val textBounds = onNodeWithText("Text").fetchSemanticsNode().boundsInRoot
    assertThat(bitmapBounds.overlaps(textBounds)).isTrue()
    assertThat(bitmapBounds.bottom).isWithin(1f).of(VIEWPORT.height * 0.98f)
    assertThat(textBounds.bottom).isWithin(1f).of(DEFAULT_CUE_BOTTOM)
  }

  @Test
  fun subtitles_emptyTextCueWithSize_doesNotMoveOtherCues() = runComposeUiTest {
    val emptyCue = Cue.Builder().setText("").setSize(1f).build()
    val textCue = Cue.Builder().setText("Text").build()

    setSubtitlesContent(listOf(emptyCue, textCue), VIEWPORT)

    val textBounds = onNodeWithText("Text").fetchSemanticsNode().boundsInRoot
    assertThat(textBounds.bottom).isWithin(1f).of(DEFAULT_CUE_BOTTOM)
  }

  @Test
  fun subtitles_overlappingCueAdded_shiftsExistingCueAboveNewCue() = runComposeUiTest {
    val firstCue =
      Cue.Builder().setText("Line 1\nLine 2").setLine(-1f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()
    val secondCue =
      Cue.Builder().setText("Second").setLine(-2f, Cue.LINE_TYPE_NUMBER).setSize(1f).build()
    val player = FakePlayer().apply { setCurrentCues(CueGroup(listOf(firstCue), 0)) }
    setSubtitlesContent(player, VIEWPORT)
    val firstBoundsBefore = onNodeWithText("Line 1\nLine 2").fetchSemanticsNode().boundsInRoot

    player.setCurrentCues(CueGroup(listOf(firstCue, secondCue), 0))
    waitForIdle()

    val firstBounds = onNodeWithText("Line 1\nLine 2").fetchSemanticsNode().boundsInRoot
    val secondBounds = onNodeWithText("Second").fetchSemanticsNode().boundsInRoot
    assertThat(firstBoundsBefore.bottom).isWithin(1f).of(VIEWPORT.height.toFloat())
    // The new cue keeps its position, 1 line above the bottom of the viewport.
    assertThat(secondBounds.bottom).isWithin(1f).of(VIEWPORT.height - secondBounds.height)
    assertThat(firstBounds.bottom).isWithin(1f).of(secondBounds.top)
  }

  private fun ComposeUiTest.setSubtitlesContent(cue: Cue, viewportSize: IntSize) {
    setSubtitlesContent(listOf(cue), viewportSize)
  }

  private fun ComposeUiTest.setSubtitlesContent(
    cues: List<Cue>,
    viewportSize: IntSize,
    embeddedStyling: @EmbeddedStyling Int = EMBEDDED_STYLING_ALL,
  ) {
    setSubtitlesContent(
      FakePlayer().apply { setCurrentCues(CueGroup(cues, 0)) },
      viewportSize,
      embeddedStyling = embeddedStyling,
    )
  }

  /**
   * Sets the content to [Subtitles] for [player] in a [Box] of [viewportSize] at the root's origin,
   * so positions are relative to the viewport.
   */
  private fun ComposeUiTest.setSubtitlesContent(
    player: Player,
    viewportSize: IntSize,
    embeddedStyling: @EmbeddedStyling Int = EMBEDDED_STYLING_ALL,
  ) {
    setContent {
      val size =
        with(LocalDensity.current) { DpSize(viewportSize.width.toDp(), viewportSize.height.toDp()) }
      Box(Modifier.size(size)) {
        Subtitles(
          player = player,
          modifier = Modifier.fillMaxSize(),
          embeddedStyling = embeddedStyling,
        )
      }
    }
  }

  private fun SemanticsNodeInteraction.fetchTextLayoutResult(): TextLayoutResult {
    val textLayoutResults = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[GetTextLayoutResult].action?.invoke(textLayoutResults)
    return textLayoutResults.first()
  }

  private fun setUserStyle(foregroundColor: Color) {
    shadowCaptioningManager.setUserStyle(
      /* foregroundColor= */ foregroundColor.toArgb(),
      /* backgroundColor= */ Color.Black.toArgb(),
      CaptionStyle.EDGE_TYPE_NONE,
      /* edgeColor= */ Color.Black.toArgb(),
      /* windowColor= */ Color.Transparent.toArgb(),
      /* typeface= */ null,
    )
  }

  /**
   * A change of the system caption font scale, and the font scale [Subtitles] is expected to use.
   */
  data class FontScaleChange(val newSystemFontScale: Float, val expectedFontScale: Float)
}
