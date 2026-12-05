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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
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
  // Cues without content render nothing, so they're removed to keep one layout child per cue.
  val cues = rememberCuesState(player).cues.filter { it.hasContent() }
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
              ImageCue(cue, viewportSize)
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
      placeCues(measurables, cues, viewportSize)
    }
  }
}

/**
 * Places the measurables of [ImageCue] and [TextCue] composables within a viewport of the given
 * size.
 *
 * Bitmap cues are placed at [getImageCueOffset]. Text cues are placed at [getTextCueOffset] and
 * then moved by [avoidOverlappingTextCues].
 *
 * @param measurables The measurables of the cue composables, one for each of [cues] in order.
 * @param cues The cues rendered by [measurables].
 * @param viewportSize The size of the viewport, in pixels.
 */
private fun MeasureScope.placeCues(
  measurables: List<Measurable>,
  cues: List<Cue>,
  viewportSize: IntSize,
): MeasureResult {
  check(measurables.size == cues.size)
  // Cues are sized relative to the viewport rather than by the constraints.
  val placeables = measurables.map { it.measure(Constraints()) }
  val rects = cues.mapIndexed { i, cue ->
    val placeable = placeables[i]
    val offset =
      if (cue.bitmap != null) {
        getImageCueOffset(
          cue,
          viewWidth = viewportSize.width,
          viewHeight = viewportSize.height,
          imageWidth = placeable.width,
          imageHeight = placeable.height,
        )
      } else {
        getTextCueOffset(
          cue,
          viewWidth = viewportSize.width,
          viewHeight = viewportSize.height,
          textWidth = placeable.width,
          textHeight = placeable.height,
          firstLineHeight = placeable[FirstLineHeight].takeIf { it != AlignmentLine.Unspecified },
        )
      }
    Rect(offset.x, offset.y, offset.x + placeable.width, offset.y + placeable.height)
  }
  avoidOverlappingTextCues(cues, rects, viewportSize.height)
  return layout(viewportSize.width, viewportSize.height) {
    for (i in placeables.indices) {
      placeables[i].place(rects[i].left, rects[i].top)
    }
  }
}

/**
 * Moves the bounds of text cues vertically so they don't overlap.
 *
 * Bitmap cues are ignored, and text cues with a [Cue.LINE_TYPE_FRACTION] line aren't moved. Other
 * text cues are moved past text cues placed before them and past all unmoved text cues: upward if
 * their line is unset or negative, downward otherwise. Cues moving downward are placed in list
 * order and cues moving upward in reverse list order, so that in both cases earlier cues end up
 * above later cues and simultaneous cues read top-to-bottom in document order.
 *
 * @param cues The cues, in list order.
 * @param rects The bounds of each of [cues], in pixels, which are updated in place.
 * @param viewportHeight The height of the viewport, in pixels.
 */
private fun avoidOverlappingTextCues(cues: List<Cue>, rects: List<Rect>, viewportHeight: Int) {
  val placedRects = ArrayList<Rect>(rects.size)
  for (i in cues.indices) {
    if (cues[i].bitmap == null && !cues[i].isMovable()) {
      placedRects.add(rects[i])
    }
  }
  fun placeMovableTextCue(i: Int) {
    val rect = rects[i]
    val resolvedTop =
      CueUtil.resolveVerticalOverlap(
        rect,
        placedRects,
        /* viewportTop= */ 0,
        viewportHeight,
        /* preferUpward= */ cues[i].prefersUpward(),
      )
    rect.offsetTo(rect.left, resolvedTop)
    placedRects.add(rect)
  }
  for (i in cues.indices) {
    if (cues[i].isMovableText() && !cues[i].prefersUpward()) {
      placeMovableTextCue(i)
    }
  }
  for (i in cues.indices.reversed()) {
    if (cues[i].isMovableText() && cues[i].prefersUpward()) {
      placeMovableTextCue(i)
    }
  }
}

private fun Cue.isMovable(): Boolean = line == Cue.DIMEN_UNSET || lineType == Cue.LINE_TYPE_NUMBER

private fun Cue.isMovableText(): Boolean = bitmap == null && isMovable()

private fun Cue.prefersUpward(): Boolean = line == Cue.DIMEN_UNSET || line < 0

private fun Cue.hasContent(): Boolean = bitmap != null || !text.isNullOrEmpty()
