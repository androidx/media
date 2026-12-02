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

import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.core.text.set
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueUtil
import androidx.media3.common.text.SubtitleStyle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import kotlin.math.tan
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [TextCue]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TextCueTest {

  @Test
  fun textCue_withText_rendersText() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello World").build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    onNodeWithText("Hello World").assertExists()
  }

  @Test
  fun textCue_withEmptyText_doesNotRender() = runComposeUiTest {
    val cue = Cue.Builder().setText("").setSize(1f).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    onRoot().onChildren().assertCountEquals(0)
  }

  @Test
  fun textCue_withImageCue_doesNotRender() = runComposeUiTest {
    val bitmap = createBitmap(100, 100)
    val cue = Cue.Builder().setBitmap(bitmap).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    onRoot().onChildren().assertCountEquals(0)
  }

  @Test
  fun textCue_withRelativeWidthOnly_limitsCueWidth() = runComposeUiTest {
    val longText = "Hello World Hello World Hello World Hello World"
    val cue = Cue.Builder().setText(longText).setSize(0.5f).build()

    setContent { TextCue(cue, viewportSize = IntSize(200, 150)) }

    val node = onNodeWithText(longText).fetchSemanticsNode()
    assertThat(node.size.width).isAtMost(100)
    assertThat(node.size.width).isGreaterThan(0)
  }

  @Test
  fun textCue_withAbsoluteTextSize_changesTextSize() = runComposeUiTest {
    val cueSmall =
      Cue.Builder().setText("Small").setTextSize(10f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build()
    val cueLarge =
      Cue.Builder().setText("Large").setTextSize(50f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build()

    setContent {
      Box(modifier = Modifier.fillMaxSize()) {
        TextCue(cue = cueSmall, viewportSize = IntSize(100, 100))
        TextCue(cue = cueLarge, viewportSize = IntSize(100, 100))
      }
    }

    val smallFontSize =
      onNodeWithText("Small").fetchTextLayoutResult().layoutInput.style.fontSize.value
    val largeFontSize =
      onNodeWithText("Large").fetchTextLayoutResult().layoutInput.style.fontSize.value

    assertThat(smallFontSize).isWithin(0.1f).of(with(density) { 10f.toSp().value })
    assertThat(largeFontSize).isWithin(0.1f).of(with(density) { 50f.toSp().value })
  }

  @Test
  fun textCue_withFractionalTextSize_changesTextSize() = runComposeUiTest {
    val cueSmall =
      Cue.Builder().setText("Small").setTextSize(0.1f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()
    val cueLarge =
      Cue.Builder().setText("Large").setTextSize(0.5f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

    setContent {
      Box(modifier = Modifier.fillMaxSize()) {
        TextCue(cue = cueSmall, viewportSize = IntSize(1000, 1000))
        TextCue(cue = cueLarge, viewportSize = IntSize(1000, 1000))
      }
    }

    val smallFontSize =
      onNodeWithText("Small").fetchTextLayoutResult().layoutInput.style.fontSize.value
    val largeFontSize =
      onNodeWithText("Large").fetchTextLayoutResult().layoutInput.style.fontSize.value

    // Viewport height is 1000, sizes are 0.1f (100px) and 0.5f (500px)
    assertThat(smallFontSize).isWithin(0.1f).of(with(density) { 100f.toSp().value })
    assertThat(largeFontSize).isWithin(0.1f).of(with(density) { 500f.toSp().value })
  }

  @Test
  fun textCue_withAlignNormal_isStartAligned() = runComposeUiTest {
    val cue =
      Cue.Builder().setText("A").setTextAlignment(Layout.Alignment.ALIGN_NORMAL).setSize(1f).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val textLayoutResult = onNodeWithText("A").fetchTextLayoutResult()
    val lineLeft = textLayoutResult.getLineLeft(0)
    val lineRight = textLayoutResult.getLineRight(0)
    // ALIGN_NORMAL should lay out across the full cue width and align text to the start (left in
    // LTR)
    assertThat(textLayoutResult.size.width).isEqualTo(1000)
    assertThat(lineLeft).isWithin(1f).of(0f)
    assertThat(lineRight).isLessThan(1000f)
  }

  @Test
  fun textCue_withAlignCenter_isCenterAligned() = runComposeUiTest {
    val cue =
      Cue.Builder().setText("A").setTextAlignment(Layout.Alignment.ALIGN_CENTER).setSize(1f).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val textLayoutResult = onNodeWithText("A").fetchTextLayoutResult()
    val lineLeft = textLayoutResult.getLineLeft(0)
    val lineWidth = textLayoutResult.getLineRight(0) - lineLeft
    val expectedLeft = (textLayoutResult.size.width - lineWidth) / 2f

    // ALIGN_CENTER should place the line in the middle of the full 1000px cue width
    assertThat(textLayoutResult.size.width).isEqualTo(1000)
    assertThat(lineLeft).isGreaterThan(0f)
    assertThat(lineLeft).isWithin(1f).of(expectedLeft)
  }

  @Test
  fun textCue_withAlignOpposite_isEndAligned() = runComposeUiTest {
    val cue =
      Cue.Builder()
        .setText("A")
        .setTextAlignment(Layout.Alignment.ALIGN_OPPOSITE)
        .setSize(1f)
        .build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val textLayoutResult = onNodeWithText("A").fetchTextLayoutResult()
    val lineLeft = textLayoutResult.getLineLeft(0)
    val lineRight = textLayoutResult.getLineRight(0)

    // ALIGN_OPPOSITE should place the line at the end of the full 1000px cue width
    assertThat(textLayoutResult.size.width).isEqualTo(1000)
    assertThat(lineLeft).isGreaterThan(0f)
    assertThat(lineRight).isWithin(1f).of(1000f)
  }

  @Test
  fun textCue_withDefaultSubtitleStyle_usesWhiteForegroundAndNoShadow() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.White)
    assertThat(style.shadow).isNull()
  }

  @Test
  fun textCue_withCustomForegroundColor_appliesForegroundColor() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle =
      SubtitleStyle.Builder().setForegroundColor(android.graphics.Color.YELLOW).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.color).isEqualTo(Color.Yellow)
  }

  @Test
  fun textCue_withDropShadowEdge_appliesEdgeColorShadow() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle =
      SubtitleStyle.Builder()
        .setEdgeType(SubtitleStyle.EDGE_TYPE_DROP_SHADOW)
        .setEdgeColor(android.graphics.Color.RED)
        .build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val shadow = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.shadow
    assertThat(shadow).isNotNull()
    assertThat(shadow!!.color).isEqualTo(Color.Red)
    assertThat(shadow.offset.x).isGreaterThan(0f)
    assertThat(shadow.offset.y).isGreaterThan(0f)
  }

  @Test
  fun textCue_withRaisedEdge_appliesEdgeColorShadowBelowText() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle =
      SubtitleStyle.Builder()
        .setEdgeType(SubtitleStyle.EDGE_TYPE_RAISED)
        .setEdgeColor(android.graphics.Color.RED)
        .build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val shadow = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.shadow
    assertThat(shadow).isNotNull()
    assertThat(shadow!!.color).isEqualTo(Color.Red)
    assertThat(shadow.offset.y).isGreaterThan(0f)
  }

  @Test
  fun textCue_withDepressedEdge_appliesWhiteShadowBelowText() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle =
      SubtitleStyle.Builder()
        .setEdgeType(SubtitleStyle.EDGE_TYPE_DEPRESSED)
        .setEdgeColor(android.graphics.Color.RED)
        .build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val shadow = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.shadow
    assertThat(shadow).isNotNull()
    assertThat(shadow!!.color).isEqualTo(Color.White)
    assertThat(shadow.offset.y).isGreaterThan(0f)
  }

  @Test
  fun textCue_withOutlineEdge_doesNotApplyShadow() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle = SubtitleStyle.Builder().setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    assertThat(style.shadow).isNull()
  }

  @Test
  fun textCue_withSpannedText_appliesSpanStyles() = runComposeUiTest {
    val text = SpannableString("Hello")
    text[0, 5] = ForegroundColorSpan(android.graphics.Color.RED)
    text[0, 5] = StyleSpan(Typeface.BOLD)
    val cue = Cue.Builder().setText(text).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val spanStyles = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.text.spanStyles
    assertThat(spanStyles.map { it.item })
      .containsExactly(SpanStyle(color = Color.Red), SpanStyle(fontWeight = FontWeight.Bold))
  }

  @Test
  fun textCue_withMultiParagraphAlignmentSpan_alignsLinesWithoutExtraBlankLine() =
    runComposeUiTest {
      val text = SpannableString("Short\nMuch longer second line")
      val firstLineWithNewlineLength = "Short\n".length
      // Include trailing '\n' in the first line's AlignmentSpan (as Html.fromHtml does for <div>).
      text[0, firstLineWithNewlineLength] = AlignmentSpan.Standard(Layout.Alignment.ALIGN_NORMAL)
      text[firstLineWithNewlineLength, text.length] =
        ForegroundColorSpan(android.graphics.Color.YELLOW)
      val cue = Cue.Builder().setText(text).build()

      setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

      val layoutResult = onNodeWithText("Short", substring = true).fetchTextLayoutResult()
      assertThat(layoutResult.lineCount).isEqualTo(2)
      assertThat(layoutResult.getLineLeft(0)).isWithin(1f).of(0f)
      assertThat(layoutResult.getLineRight(0)).isLessThan(layoutResult.getLineRight(1))
      // The '\n' is replaced by the paragraph boundary, so the span shifts back by one.
      assertThat(layoutResult.layoutInput.text.spanStyles)
        .containsExactly(
          AnnotatedString.Range(
            SpanStyle(color = Color.Yellow),
            start = firstLineWithNewlineLength - 1,
            end = text.length - 1,
          )
        )
    }

  @Test
  fun textCue_withAlignmentSpanOnSecondLineOnly_keepsLineBreak() = runComposeUiTest {
    val text = SpannableString("Short\nMuch longer second line")
    text["Short\n".length, text.length] = AlignmentSpan.Standard(Layout.Alignment.ALIGN_OPPOSITE)
    val cue = Cue.Builder().setText(text).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val layoutResult = onNodeWithText("Short", substring = true).fetchTextLayoutResult()
    assertThat(layoutResult.layoutInput.text.text).isEqualTo("ShortMuch longer second line")
    assertThat(layoutResult.lineCount).isEqualTo(2)
    assertThat(layoutResult.getLineEnd(0)).isEqualTo("Short".length)
  }

  @Test
  fun textCue_withOutlineEdgeAndSpanColor_keepsSpanColorInText() = runComposeUiTest {
    val text = SpannableString("Hello")
    text[0, 5] = ForegroundColorSpan(android.graphics.Color.RED)
    val cue = Cue.Builder().setText(text).build()
    val subtitleStyle =
      SubtitleStyle.Builder()
        .setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE)
        .setEdgeColor(android.graphics.Color.BLACK)
        .build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val spanStyles = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.text.spanStyles
    assertThat(spanStyles.map { it.item }).containsExactly(SpanStyle(color = Color.Red))
  }

  @Test
  fun textCue_withShearDegrees_appliesSkewX() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").setShearDegrees(-15f).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000)) }

    val geometricTransform =
      onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.textGeometricTransform
    assertThat(geometricTransform?.skewX).isWithin(0.001f).of(tan(Math.toRadians(-15.0)).toFloat())
  }

  @Test
  fun textCue_withDefaultTextSizeFractionAndNoCueTextSize_usesDefaultTextSizeFraction() =
    runComposeUiTest {
      val cue = Cue.Builder().setText("Hello").build()

      setContent {
        TextCue(cue, viewportSize = IntSize(1000, 1000), defaultTextSizeFraction = 0.2f)
      }

      val fontSize =
        onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize.value
      // Viewport height is 1000, so 0.2f is 200px.
      assertThat(fontSize).isWithin(0.1f).of(with(density) { 200f.toSp().value })
    }

  @Test
  fun textCue_withDefaultTextSizeFractionAndCueTextSize_usesCueTextSize() = runComposeUiTest {
    val cue =
      Cue.Builder().setText("Hello").setTextSize(0.1f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), defaultTextSizeFraction = 0.2f) }

    val fontSize = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style.fontSize.value
    assertThat(fontSize).isWithin(0.1f).of(with(density) { 100f.toSp().value })
  }

  @Test
  fun textCue_withCustomTypeface_appliesFontFamilyWithStyleVariants() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle = SubtitleStyle.Builder().setTypeface(Typeface.SERIF).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    // Bold and italic spans only apply on top of the typeface if it has those variants.
    val style = onNodeWithText("Hello").fetchTextLayoutResult().layoutInput.style
    val fonts = (style.fontFamily as FontListFontFamily).fonts
    assertThat(fonts.map { it.weight to it.style })
      .containsExactly(
        FontWeight.Normal to FontStyle.Normal,
        FontWeight.Bold to FontStyle.Normal,
        FontWeight.Normal to FontStyle.Italic,
        FontWeight.Bold to FontStyle.Italic,
      )
  }

  @Test
  fun textCue_withCueWindowColor_usesCueWindowColor() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").setWindowColor(android.graphics.Color.BLUE).build()
    val subtitleStyle = SubtitleStyle.Builder().setWindowColor(android.graphics.Color.RED).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val modifiers =
      onNodeWithText("Hello").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
    assertThat(modifiers).contains(Modifier.background(Color.Blue))
  }

  @Test
  fun textCue_withoutCueWindowColor_usesSubtitleStyleWindowColor() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()
    val subtitleStyle = SubtitleStyle.Builder().setWindowColor(android.graphics.Color.RED).build()

    setContent { TextCue(cue, viewportSize = IntSize(1000, 1000), subtitleStyle = subtitleStyle) }

    val modifiers =
      onNodeWithText("Hello").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
    assertThat(modifiers).contains(Modifier.background(Color.Red))
  }

  @Test
  fun getTextCueOffset_lineNumberWithUnknownFirstLineHeight_fallsBackToDefaultPosition() {
    val cue = Cue.Builder().setText("Hello").setLine(-2f, Cue.LINE_TYPE_NUMBER).build()

    val offset =
      getTextCueOffset(
        cue,
        viewWidth = 200,
        viewHeight = 150,
        textWidth = 100,
        textHeight = 20,
        firstLineHeight = null,
      )

    val expectedY = (150 * (1 - CueUtil.DEFAULT_BOTTOM_PADDING_FRACTION) - 20).roundToInt()
    assertThat(offset).isEqualTo(IntOffset(50, expectedY))
  }

  private fun SemanticsNodeInteraction.fetchTextLayoutResult(): TextLayoutResult {
    val textLayoutResults = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[GetTextLayoutResult].action?.invoke(textLayoutResults)
    return textLayoutResults.first()
  }
}
