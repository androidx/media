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

package androidx.media3.demo.motionphoto.layout

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.listenTo
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.material3.indicator.ProgressSlider
import androidx.media3.ui.compose.material3.indicator.ProgressSliderDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val FRAME_MARKER_STROKE_WIDTH = 2.5.dp
private val FRAME_MARKER_GAP_WIDTH = 1.5.dp
private val LEGEND_DOT_SIZE = 8.dp

/**
 * Full-screen picker that lets the user scrub a Motion Photo's video track and extract a custom
 * still photo frame.
 *
 * @param player The [Player] previewing the Motion Photo's video track, or `null` while detached.
 * @param customPhotoFrameTimestampMs Current custom photo frame timestamp in milliseconds, or
 *   [C.TIME_UNSET] if using the original container metadata frame.
 * @param onUseFrame Suspend callback invoked with the selected playback position in milliseconds
 *   when the user asks to use the current frame.
 * @param onDismiss Called when the user cancels picking a frame.
 * @param modifier The [Modifier] to be applied to the picker layout.
 * @param onResetFrame Called when the user asks to go back to the original photo, or `null` to not
 *   offer it.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
internal fun CustomPhotoFramePicker(
  player: Player?,
  customPhotoFrameTimestampMs: Long,
  onUseFrame: suspend (positionMs: Long) -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  onResetFrame: (() -> Unit)? = null,
) {
  BackHandler(onBack = onDismiss)

  var originalPhotoFrameTimestampMs by remember(player) { mutableLongStateOf(C.TIME_UNSET) }
  LaunchedEffect(player) {
    val activePlayer = player ?: return@LaunchedEffect
    fun updateOriginalPhotoFrame() {
      val photoUs = findPhotoPresentationTimestampUs(activePlayer)
      originalPhotoFrameTimestampMs =
        if (photoUs != C.TIME_UNSET) Util.usToMs(photoUs) else C.TIME_UNSET
    }
    updateOriginalPhotoFrame()
    activePlayer.listenTo(Player.EVENT_TRACKS_CHANGED) { updateOriginalPhotoFrame() }
  }

  val interactionSource = remember { MutableInteractionSource() }
  val backgroundColor = MaterialTheme.colorScheme.background
  val originalMarkerColor = MaterialTheme.colorScheme.outline
  val customMarkerColor = MaterialTheme.colorScheme.primary

  Box(modifier = modifier.fillMaxSize().background(backgroundColor)) {
    ContentFrame(
      player = player,
      modifier = Modifier.fillMaxSize(),
      surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
      shutter = { Box(Modifier.fillMaxSize().background(backgroundColor)) },
    )

    Column(
      modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      ProgressSlider(
        player = player,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        interactionSource = interactionSource,
        thumb = { sliderState ->
          ProgressSliderDefaults.Thumb(this, sliderState, interactionSource) {
            Text(
              text = "${progressToPosition(it.coercedValueAsFraction)} ms",
              modifier =
                Modifier.background(
                    MaterialTheme.colorScheme.inverseSurface,
                    MaterialTheme.shapes.small,
                  )
                  .padding(horizontal = 8.dp, vertical = 4.dp),
              color = MaterialTheme.colorScheme.inverseOnSurface,
            )
          }
        },
        track = { sliderState ->
          Box {
            ProgressSliderDefaults.Track(this@ProgressSlider, sliderState, interactionSource)
            FrameMarkers(
              durationMs = durationMs,
              originalPhotoFrameTimestampMs = originalPhotoFrameTimestampMs,
              originalMarkerColor = originalMarkerColor,
              customPhotoFrameTimestampMs = customPhotoFrameTimestampMs,
              customMarkerColor = customMarkerColor,
              gapColor = backgroundColor,
              modifier = Modifier.matchParentSize(),
            )
          }
        },
      )
      FrameMarkerLegend(
        originalPhotoFrameTimestampMs = originalPhotoFrameTimestampMs,
        originalMarkerColor = originalMarkerColor,
        customPhotoFrameTimestampMs = customPhotoFrameTimestampMs,
        customMarkerColor = customMarkerColor,
      )
      PickerActionChips(
        canUseFrame = player != null,
        onUseFrame = {
          val positionMs = player?.currentPosition ?: return@PickerActionChips
          onUseFrame(positionMs)
        },
        onDismiss = onDismiss,
        onResetFrame = onResetFrame,
      )
    }
  }
}

@Composable
private fun PickerActionChips(
  canUseFrame: Boolean,
  onUseFrame: suspend () -> Unit,
  onDismiss: () -> Unit,
  onResetFrame: (() -> Unit)?,
  modifier: Modifier = Modifier,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  val chipColors = motionPhotoChipColors()
  var useFrameJob by remember { mutableStateOf<Job?>(null) }

  Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    FilterChip(
      selected = false,
      enabled = canUseFrame && useFrameJob == null,
      onClick = {
        if (useFrameJob == null) {
          val job =
            scope.launch(start = CoroutineStart.LAZY) {
              try {
                onUseFrame()
              } finally {
                if (useFrameJob === coroutineContext[Job]) {
                  useFrameJob = null
                }
              }
            }
          useFrameJob = job
          job.start()
        }
      },
      label = { Text("Use frame") },
      colors = chipColors,
    )
    if (onResetFrame != null) {
      FilterChip(
        selected = false,
        enabled = useFrameJob == null,
        onClick = onResetFrame,
        label = { Text("Reset frame") },
        colors = chipColors,
      )
    }
    FilterChip(
      selected = false,
      onClick = {
        useFrameJob?.cancel()
        onDismiss()
      },
      label = { Text("Cancel") },
      colors = chipColors,
    )
  }
}

@Composable
private fun FrameMarkerLegend(
  originalPhotoFrameTimestampMs: Long,
  originalMarkerColor: Color,
  customPhotoFrameTimestampMs: Long,
  customMarkerColor: Color,
  modifier: Modifier = Modifier,
) {
  if (
    originalPhotoFrameTimestampMs == C.TIME_UNSET && customPhotoFrameTimestampMs == C.TIME_UNSET
  ) {
    return
  }
  val labelStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
  val textColor = MaterialTheme.colorScheme.onSurfaceVariant
  FlowRow(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    if (originalPhotoFrameTimestampMs != C.TIME_UNSET) {
      LegendItem(
        color = originalMarkerColor,
        text = "Original: $originalPhotoFrameTimestampMs ms",
        style = labelStyle,
        textColor = textColor,
      )
    }
    if (customPhotoFrameTimestampMs != C.TIME_UNSET) {
      LegendItem(
        color = customMarkerColor,
        text = "Current: $customPhotoFrameTimestampMs ms",
        style = labelStyle,
        textColor = textColor,
      )
    }
  }
}

@Composable
private fun LegendItem(color: Color, text: String, style: TextStyle, textColor: Color) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(modifier = Modifier.size(LEGEND_DOT_SIZE).background(color, CircleShape))
    Text(text = text, style = style, color = textColor)
  }
}

@Composable
private fun FrameMarkers(
  durationMs: Long,
  originalPhotoFrameTimestampMs: Long,
  originalMarkerColor: Color,
  customPhotoFrameTimestampMs: Long,
  customMarkerColor: Color,
  gapColor: Color,
  modifier: Modifier = Modifier,
) {
  if (durationMs <= 0L) {
    return
  }
  Canvas(modifier = modifier) {
    val strokeWidth = FRAME_MARKER_STROKE_WIDTH.toPx()
    if (size.width < strokeWidth) {
      return@Canvas
    }
    val gapWidth = strokeWidth + 2f * FRAME_MARKER_GAP_WIDTH.toPx()
    fun drawMarker(timestampMs: Long, color: Color) {
      if (timestampMs == C.TIME_UNSET) {
        return
      }
      val fraction = (timestampMs.toFloat() / durationMs).coerceIn(0f, 1f)
      val x = (fraction * size.width).coerceIn(strokeWidth / 2f, size.width - strokeWidth / 2f)
      drawLine(
        color = gapColor,
        start = Offset(x, 0f),
        end = Offset(x, size.height),
        strokeWidth = gapWidth,
      )
      drawLine(
        color = color,
        start = Offset(x, strokeWidth / 2f),
        end = Offset(x, size.height - strokeWidth / 2f),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round,
      )
    }
    scale(scaleX = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, scaleY = 1f) {
      drawMarker(originalPhotoFrameTimestampMs, originalMarkerColor)
      drawMarker(customPhotoFrameTimestampMs, customMarkerColor)
    }
  }
}
