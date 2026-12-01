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

import android.graphics.Rect
import android.view.accessibility.CaptioningManager
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueUtil
import androidx.media3.common.text.SubtitleStyle
import androidx.media3.ui.compose.state.rememberCuesState

/**
 * A Composable for rendering subtitle cues from a Media3 [Player].
 *
 * This view observes cue changes from the [Player] using [rememberCuesState].
 *
 * Text cues are styled using the user's system caption preferences (see [CaptioningManager]).
 * Styling embedded in the cue text (for example colors, bold or underline) is applied on top of the
 * caption style. Text cues with an unset or [Cue.LINE_TYPE_NUMBER] line are moved vertically so
 * they don't overlap other text cues.
 *
 * This component currently only supports horizontal text and bitmap cues, support for vertical text
 * cues will be added later.
 *
 * @param player The [Player] instance to observe for cues.
 * @param modifier The [Modifier] to be applied to the layout.
 */
@Composable
internal fun Subtitles(player: Player?, modifier: Modifier = Modifier) {
  val cues = rememberCuesState(player).cues
  if (cues.isEmpty()) return

  val context = LocalContext.current
  val captioningManager =
    remember(context) { context.getSystemService(CaptioningManager::class.java) }
  val subtitleStyle =
    remember(captioningManager) {
      captioningManager?.let { SubtitleStyle.fromCaptionStyle(it.userStyle) }
        ?: SubtitleStyle.DEFAULT
    }
  val defaultTextSizeFraction =
    remember(captioningManager) {
      CueUtil.DEFAULT_TEXT_SIZE_FRACTION * (captioningManager?.fontScale ?: 1f)
    }

  BoxWithConstraints(modifier = modifier) {
    val viewportSize = IntSize(constraints.maxWidth, constraints.maxHeight)
    Layout(
      content = {
        for (cue in cues) {
          key(cue) {
            if (cue.bitmap != null) {
              ImageCue(cue, IntRect(IntOffset.Zero, viewportSize))
            } else {
              TextCue(
                cue,
                viewportSize,
                subtitleStyle = subtitleStyle,
                defaultTextSizeFraction = defaultTextSizeFraction,
              )
            }
          }
        }
      }
    ) { measurables, _ ->
      placeCues(measurables, viewportSize)
    }
  }
}

/**
 * Places the measurables of [ImageCue] and [TextCue] composables within a viewport of the given
 * size.
 *
 * Bitmap cues place themselves. Text cues are placed at [getTextCueOffset] and then moved by
 * [avoidOverlappingTextCues].
 */
private fun MeasureScope.placeCues(
  measurables: List<Measurable>,
  viewportSize: IntSize,
): MeasureResult {
  val textCues = ArrayList<Cue>(measurables.size)
  val textCueRects = ArrayList<Rect>(measurables.size)
  val placeables = measurables.map { measurable ->
    // Cues are sized relative to the viewport rather than by the constraints.
    val placeable = measurable.measure(Constraints())
    val cue = measurable.layoutId as? Cue ?: return@map placeable
    val offset =
      getTextCueOffset(
        cue = cue,
        viewWidth = viewportSize.width,
        viewHeight = viewportSize.height,
        textWidth = placeable.width,
        textHeight = placeable.height,
        firstLineHeight = placeable[FirstLineHeight].takeIf { it != AlignmentLine.Unspecified },
      )
    val rect = Rect(offset.x, offset.y, offset.x + placeable.width, offset.y + placeable.height)
    textCues.add(cue)
    textCueRects.add(rect)
    placeable
  }
  avoidOverlappingTextCues(textCues, textCueRects, viewportSize.height)
  return layout(viewportSize.width, viewportSize.height) {
    var textCueIndex = 0
    for (i in placeables.indices) {
      if (measurables[i].layoutId is Cue) {
        val rect = textCueRects[textCueIndex++]
        placeables[i].place(rect.left, rect.top)
      } else {
        // ImageCue places itself within the viewport.
        placeables[i].place(0, 0)
      }
    }
  }
}

/**
 * Moves the bounds of text cues vertically so they don't overlap.
 *
 * Cues with a [Cue.LINE_TYPE_FRACTION] line aren't moved. Other cues are moved in list order past
 * cues placed before them and past all unmoved cues: upward if their line is unset or negative,
 * downward otherwise.
 *
 * @param cues The text cues, in list order.
 * @param rects The bounds of each of [cues], in pixels, which are updated in place.
 * @param viewportHeight The height of the viewport, in pixels.
 */
private fun avoidOverlappingTextCues(cues: List<Cue>, rects: List<Rect>, viewportHeight: Int) {
  val placedRects = ArrayList<Rect>(rects.size)
  for (i in cues.indices) {
    if (!cues[i].isMovable()) {
      placedRects.add(rects[i])
    }
  }
  for (i in cues.indices) {
    val cue = cues[i]
    if (!cue.isMovable()) {
      continue
    }
    val rect = rects[i]
    val resolvedTop =
      CueUtil.resolveVerticalOverlap(
        rect,
        placedRects,
        /* viewportTop= */ 0,
        viewportHeight,
        /* preferUpward= */ cue.line == Cue.DIMEN_UNSET || cue.line < 0,
      )
    rect.offsetTo(rect.left, resolvedTop)
    placedRects.add(rect)
  }
}

private fun Cue.isMovable(): Boolean = line == Cue.DIMEN_UNSET || lineType == Cue.LINE_TYPE_NUMBER
