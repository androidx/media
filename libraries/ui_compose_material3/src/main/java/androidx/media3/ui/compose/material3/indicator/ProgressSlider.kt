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

import androidx.annotation.VisibleForTesting
import androidx.collection.LongList
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.ui.compose.indicators.ProgressIndicator
import androidx.media3.ui.compose.material3.PlayerTokens
import androidx.media3.ui.compose.material3.util.clearFractionalSeekToleranceIfEquals
import androidx.media3.ui.compose.material3.util.isScrubbingModeEnabled
import androidx.media3.ui.compose.material3.util.setFractionalSeekTolerance
import androidx.media3.ui.compose.material3.util.setScrubbingModeEnabled
import androidx.media3.ui.compose.state.ProgressStateWithTickCount
import java.util.Formatter
import kotlinx.coroutines.CoroutineScope

/**
 * A Material3 [Slider] that displays the current position of the player.
 *
 * It also shows the buffered position on its track, and a label with the seek position above its
 * thumb while it's pressed, dragged or focused. If the current media item has ads, the track also
 * shows a marker at the position of each ad group.
 *
 * When [player] is an `ExoPlayer`, this composable automatically configures
 * `ScrubbingModeParameters.fractionalSeekToleranceBefore` and
 * `ScrubbingModeParameters.fractionalSeekToleranceAfter` based on the slider's width and clears
 * them to `null` when disposed.
 *
 * @param player The [Player] to get the progress from.
 * @param modifier The [Modifier] to be applied to the slider.
 */
@UnstableApi
@Composable
fun ProgressSlider(player: Player?, modifier: Modifier = Modifier) {
  ProgressSlider(
    player,
    modifier,
    onValueChangeFinished = null,
    scope = rememberCoroutineScope(),
    colors = ProgressSliderDefaults.colors(),
    interactionSource = remember { MutableInteractionSource() },
  )
}

/**
 * A Material3 [Slider] that displays the current position of the player.
 *
 * @param player The [Player] to get the progress from.
 * @param modifier The [Modifier] to be applied to the slider.
 * @param onValueChange An optional callback that is invoked continuously as the user drags the
 *   slider thumb. The lambda receives a `Float` representing the new progress value (from 0.0 to
 *   1.0). This can be used to display a preview of the seek position. You should **not** use this
 *   callback to update the slider's value, as this is handled internally.
 * @param onValueChangeFinished An optional callback that is invoked when the user has finished
 *   their interaction (by lifting their finger or tapping). The underlying `Player.seekTo`
 *   operation is performed internally just before this callback is invoked.
 * @param scope The [CoroutineScope] to use for listening to player progress updates.
 * @param colors [ProgressSliderColors] that will be used to resolve the colors used for this slider
 *   in different states, including those of the default [thumb] and [track]. See
 *   [ProgressSliderDefaults.colors].
 * @param scrubbingEnabled Whether the time bar should seek immediately as the user drags the
 *   scrubber around (`true`, the default), or only seek when the user releases the scrubber
 *   (`false`). When `true` and [player] is an `ExoPlayer`,
 *   `ScrubbingModeParameters.fractionalSeekToleranceBefore` and
 *   `ScrubbingModeParameters.fractionalSeekToleranceAfter` are automatically configured based on
 *   the slider's width and cleared to `null` when disposed.
 * @param interactionSource the [MutableInteractionSource] representing the stream of
 *   [Interactions][androidx.compose.foundation.interaction.Interaction] for this slider. You can
 *   create and pass in your own `remember`ed instance to observe `Interactions` and customize the
 *   appearance / behavior of this slider in different states.
 * @param thumb A custom thumb to be displayed on the slider, it is placed on top of the track. The
 *   lambda receives the [ProgressStateWithTickCount] as its receiver, whose
 *   [ProgressStateWithTickCount.changingProgressEnabled] is whether the slider is enabled, and a
 *   [SliderState] which is used to obtain the current seek position. By default,
 *   [ProgressSliderDefaults.Thumb] is shown, which also shows a label with the seek position while
 *   it's pressed, dragged or focused.
 * @param track A custom track to be displayed on the slider, it is placed underneath the thumb. The
 *   lambda receives the [ProgressStateWithTickCount] as its receiver, whose
 *   [ProgressStateWithTickCount.changingProgressEnabled] is whether the slider is enabled, and the
 *   current [SliderState]. By default, [ProgressSliderDefaults.Track] is shown, which also shows
 *   the buffered position and a marker for each ad group.
 */
@ExperimentalApi // TODO: b/490019662 - Move to stable/unstable
@Composable
fun ProgressSlider(
  player: Player?,
  modifier: Modifier = Modifier,
  onValueChange: ((Float) -> Unit)? = null,
  onValueChangeFinished: (() -> Unit)? = null,
  scope: CoroutineScope = rememberCoroutineScope(),
  colors: ProgressSliderColors = ProgressSliderDefaults.colors(),
  scrubbingEnabled: Boolean = true,
  interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
  thumb: @Composable ProgressStateWithTickCount.(SliderState) -> Unit = { sliderState ->
    ProgressSliderDefaults.Thumb(this, sliderState, interactionSource, colors = colors)
  },
  track: @Composable ProgressStateWithTickCount.(SliderState) -> Unit = { sliderState ->
    ProgressSliderDefaults.Track(this, sliderState, interactionSource, colors = colors)
  },
) {
  var sliderWidthPx by remember { mutableIntStateOf(0) }
  val tolerancePx = with(LocalDensity.current) { SCRUBBING_TOLERANCE.toPx() }
  ProgressIndicator(player, totalTickCount = sliderWidthPx, scope) {
    var pendingSeekPosition by remember { mutableStateOf<Float?>(null) }

    val tolerance =
      if (scrubbingEnabled && sliderWidthPx > 0) {
        (tolerancePx.toDouble() / sliderWidthPx).coerceIn(0.0, 1.0)
      } else {
        null
      }
    if (tolerance != null) {
      DisposableEffect(player, tolerance) {
        player.setFractionalSeekTolerance(toleranceBefore = tolerance, toleranceAfter = tolerance)
        onDispose {
          player.clearFractionalSeekToleranceIfEquals(
            toleranceBefore = tolerance,
            toleranceAfter = tolerance,
          )
        }
      }
    }
    // Fallback for navigating away before the trailing invoke in onValueChangeFinished is called
    DisposableEffect(player) {
      onDispose {
        player.setScrubbingModeEnabled(false)
        pendingSeekPosition = null
      }
    }
    // Cache the result to avoid repeated reflection calls
    var scrubbingEnabledForThisPlayer by
      remember(player, scrubbingEnabled) { mutableStateOf(false) }

    val sliderValue = pendingSeekPosition ?: currentPositionProgress
    val sliderState = remember { SliderState(value = sliderValue) }
    // Sync sliderState.value before Slider reads it in this composition pass (matching Material3's
    // stateless Slider delegate) rather than in a SideEffect, which would run after composition and
    // lag by one frame.
    sliderState.value = sliderValue

    Slider(
      state = sliderState,
      onValueChange = {
        if (pendingSeekPosition == null && scrubbingEnabled) {
          if (tolerance != null) {
            player.setFractionalSeekTolerance(
              toleranceBefore = tolerance,
              toleranceAfter = tolerance,
            )
          }
          player.setScrubbingModeEnabled(true)
          scrubbingEnabledForThisPlayer = player.isScrubbingModeEnabled()
        }
        pendingSeekPosition = it
        // Dispatch seeks only if they are less expensive (scrubbing mode enabled)
        if (scrubbingEnabledForThisPlayer) updateCurrentPositionProgress(it)
        onValueChange?.invoke(it)
      },
      // Measure after the caller's modifier (excluding any caller padding) and clamp to
      // constraints.maxWidth because Material3 Slider's internal minimumInteractiveComponentSize
      // enforces a 48.dp minimum even when constrained to a smaller width.
      modifier =
        modifier.layout { measurable, constraints ->
          val placeable = measurable.measure(constraints)
          sliderWidthPx = minOf(placeable.width, constraints.maxWidth)
          layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        },
      enabled = changingProgressEnabled,
      onValueChangeFinished = {
        // TODO(b/596627595): Remove this guard once Material3 Slider ignores orphaned KeyUp
        // events delivered after directional focus traversal without a matching KeyDown.
        pendingSeekPosition?.let { targetSeekPosition ->
          updateCurrentPositionProgress(targetSeekPosition)
          player.setScrubbingModeEnabled(false)
          pendingSeekPosition = null
          onValueChangeFinished?.invoke()
        }
      },
      colors = colors.sliderColors,
      interactionSource = interactionSource,
      thumb = { thumb(it) },
      track = { track(it) },
    )
  }
}

@Composable
private fun SeekPositionLabel(
  progressState: ProgressStateWithTickCount,
  sliderState: SliderState,
  colors: ProgressSliderColors,
) {
  val locale = LocalLocale.current.platformLocale
  val formatBuilder = remember { StringBuilder() }
  val formatter = remember(locale) { Formatter(formatBuilder, locale) }
  Text(
    text =
      Util.getStringForTime(
        formatBuilder,
        formatter,
        progressState.progressToPosition(sliderState.coercedValueAsFraction),
      ),
    modifier =
      Modifier.background(colors.labelContainerColor, RoundedCornerShape(8.dp))
        .padding(horizontal = 8.dp, vertical = 4.dp),
    color = colors.labelContentColor,
    maxLines = 1,
    softWrap = false,
    style = PlayerTokens.ValueIndicatorLabelTextStyle.copy(fontFeatureSettings = "tnum"),
  )
}

/** Contains the default values used by [ProgressSlider]. */
@ExperimentalApi // TODO(b/490019662): Move to stable/unstable
object ProgressSliderDefaults {

  /**
   * Creates [ProgressSliderColors] for a [ProgressSlider]. Colors that are [Color.Unspecified] get
   * their default value:
   * - The thumb and track colors are those of Material3's [SliderDefaults.colors].
   * - The buffered track color is the active track color at 50% of its opacity.
   * - The label colors are based on the primary colors of the `MaterialTheme`.
   * - The disabled buffered track color is the buffered track color at 38% of its opacity if
   *   [bufferedTrackColor] is specified, or the disabled active track color at 50% of its opacity
   *   otherwise.
   * - Unplayed ad markers use a translucent highlight color, and played ad markers aren't shown.
   * - The disabled ad marker colors are the enabled colors at 38% of their opacity.
   *
   * @param thumbColor The color of the thumb.
   * @param activeTrackColor The color of the track before the thumb.
   * @param inactiveTrackColor The color of the track after the thumb.
   * @param bufferedTrackColor The color of the buffered part of the track after the thumb.
   * @param labelContainerColor The color of the container of the seek position label.
   * @param labelContentColor The color of the text of the seek position label.
   * @param disabledThumbColor The color of the thumb when the slider is disabled.
   * @param disabledActiveTrackColor The color of the track before the thumb when the slider is
   *   disabled.
   * @param disabledInactiveTrackColor The color of the track after the thumb when the slider is
   *   disabled.
   * @param disabledBufferedTrackColor The color of the buffered part of the track after the thumb
   *   when the slider is disabled.
   * @param adMarkerColor The color of the markers of ad groups that still have ads to play.
   *   [Color.Transparent] hides them.
   * @param playedAdMarkerColor The color of the markers of ad groups whose ads have all been
   *   played. [Color.Transparent] hides them.
   * @param disabledAdMarkerColor The color of the markers of ad groups that still have ads to play
   *   when the slider is disabled.
   * @param disabledPlayedAdMarkerColor The color of the markers of ad groups whose ads have all
   *   been played when the slider is disabled.
   */
  @Composable
  fun colors(
    thumbColor: Color = Color.Unspecified,
    activeTrackColor: Color = Color.Unspecified,
    inactiveTrackColor: Color = Color.Unspecified,
    bufferedTrackColor: Color = Color.Unspecified,
    labelContainerColor: Color = Color.Unspecified,
    labelContentColor: Color = Color.Unspecified,
    disabledThumbColor: Color = Color.Unspecified,
    disabledActiveTrackColor: Color = Color.Unspecified,
    disabledInactiveTrackColor: Color = Color.Unspecified,
    disabledBufferedTrackColor: Color = Color.Unspecified,
    adMarkerColor: Color = Color.Unspecified,
    playedAdMarkerColor: Color = Color.Unspecified,
    disabledAdMarkerColor: Color = Color.Unspecified,
    disabledPlayedAdMarkerColor: Color = Color.Unspecified,
  ): ProgressSliderColors {
    val sliderColors = SliderDefaults.colors()
    val resolvedActiveTrackColor = activeTrackColor.takeOrElse { sliderColors.activeTrackColor }
    val resolvedBufferedTrackColor = bufferedTrackColor.takeOrElse {
      resolvedActiveTrackColor.copy(alpha = resolvedActiveTrackColor.alpha * BufferedTrackAlpha)
    }
    val resolvedDisabledActiveTrackColor = disabledActiveTrackColor.takeOrElse {
      sliderColors.disabledActiveTrackColor
    }
    val resolvedAdMarkerColor = adMarkerColor.takeOrElse { DefaultAdMarkerColor }
    val resolvedPlayedAdMarkerColor = playedAdMarkerColor.takeOrElse { Color.Transparent }
    return ProgressSliderColors(
      thumbColor = thumbColor.takeOrElse { sliderColors.thumbColor },
      activeTrackColor = resolvedActiveTrackColor,
      inactiveTrackColor = inactiveTrackColor.takeOrElse { sliderColors.inactiveTrackColor },
      bufferedTrackColor = resolvedBufferedTrackColor,
      labelContainerColor =
        labelContainerColor.takeOrElse { PlayerTokens.ValueIndicatorContainerColor },
      labelContentColor =
        labelContentColor.takeOrElse { PlayerTokens.ValueIndicatorLabelTextColor },
      disabledThumbColor = disabledThumbColor.takeOrElse { sliderColors.disabledThumbColor },
      disabledActiveTrackColor = resolvedDisabledActiveTrackColor,
      disabledInactiveTrackColor =
        disabledInactiveTrackColor.takeOrElse { sliderColors.disabledInactiveTrackColor },
      disabledBufferedTrackColor =
        disabledBufferedTrackColor.takeOrElse {
          if (bufferedTrackColor.isSpecified) {
            bufferedTrackColor.copy(alpha = bufferedTrackColor.alpha * DisabledAlpha)
          } else {
            resolvedDisabledActiveTrackColor.copy(
              alpha = resolvedDisabledActiveTrackColor.alpha * BufferedTrackAlpha
            )
          }
        },
      adMarkerColor = resolvedAdMarkerColor,
      playedAdMarkerColor = resolvedPlayedAdMarkerColor,
      disabledAdMarkerColor =
        disabledAdMarkerColor.takeOrElse {
          resolvedAdMarkerColor.copy(alpha = resolvedAdMarkerColor.alpha * DisabledAlpha)
        },
      disabledPlayedAdMarkerColor =
        disabledPlayedAdMarkerColor.takeOrElse {
          resolvedPlayedAdMarkerColor.copy(
            alpha = resolvedPlayedAdMarkerColor.alpha * DisabledAlpha
          )
        },
    )
  }

  /**
   * The default thumb of [ProgressSlider]. It's a Material3 [SliderDefaults.Thumb] that also shows
   * a [label] above it while it's pressed, dragged or focused.
   *
   * @param progressState The [ProgressStateWithTickCount] of the [ProgressSlider], which converts
   *   the slider value to the seek position. The thumb is enabled if
   *   [ProgressStateWithTickCount.changingProgressEnabled] is `true`.
   * @param sliderState The [SliderState] which is used to obtain the current seek position.
   * @param interactionSource The [MutableInteractionSource] of the [ProgressSlider]. The label is
   *   shown while it reports a press, drag or focus, unless
   *   [ProgressStateWithTickCount.changingProgressEnabled] is `false`.
   * @param modifier The [Modifier] to be applied to the thumb.
   * @param colors [ProgressSliderColors] that will be used to resolve the colors used for this
   *   thumb and its default [label] in different states. See [ProgressSliderDefaults.colors].
   * @param label The label shown centered 12dp above the thumb. The lambda receives the
   *   [progressState] as its receiver and the [sliderState]. By default, it shows the seek
   *   position.
   */
  @Composable
  fun Thumb(
    progressState: ProgressStateWithTickCount,
    sliderState: SliderState,
    interactionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
    colors: ProgressSliderColors = colors(),
    label: @Composable ProgressStateWithTickCount.(SliderState) -> Unit = {
      SeekPositionLabel(this, it, colors)
    },
  ) {
    val interactions = rememberInteractions(interactionSource)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
      // Wrap only the thumb, so that this Box has the measured size of the thumb and its top edge
      // is the top edge of the thumb, even if the modifier shrinks or enlarges the outer Box
      Box(contentAlignment = Alignment.Center) {
        if (progressState.changingProgressEnabled && interactions.isNotEmpty()) {
          Box(
            Modifier.align(Alignment.TopCenter).layout { measurable, _ ->
              // Measure the label without the thumb's constraints, so that a narrow thumb doesn't
              // squeeze it
              val labelPlaceable = measurable.measure(Constraints())
              // Report 0,0 size to the parent Box, so the label does not influence its size
              layout(0, 0) {
                labelPlaceable.placeRelative(
                  // Center the label horizontally relative to the thumb center
                  x = -labelPlaceable.width / 2,
                  // Leave ValueIndicatorActiveBottomSpace between label's bottom and thumb's top
                  y =
                    -labelPlaceable.height -
                      PlayerTokens.ValueIndicatorActiveBottomSpace.roundToPx(),
                )
              }
            }
          ) {
            progressState.label(sliderState)
          }
        }
        SliderDefaults.Thumb(
          colors = colors.sliderColors,
          interactionSource = interactionSource,
          enabled = progressState.changingProgressEnabled,
          thumbSize = ThumbSize,
        )
      }
    }
  }

  /**
   * The default track of [ProgressSlider]. It's a Material3 [SliderDefaults.Track] that also shows
   * the buffered position of the player between the thumb and
   * [ProgressStateWithTickCount.bufferedPositionProgress], and a marker at each of the
   * [ProgressStateWithTickCount.unplayedAdGroupPositionsMs] and
   * [ProgressStateWithTickCount.playedAdGroupPositionsMs]. Unlike [SliderDefaults.Track], it has no
   * gap around the thumb.
   *
   * @param progressState The [ProgressStateWithTickCount] of the [ProgressSlider]. The track is
   *   enabled if [ProgressStateWithTickCount.changingProgressEnabled] is `true`.
   * @param sliderState The [SliderState] which is used to obtain the current active track.
   * @param interactionSource The [InteractionSource] of the [ProgressSlider]. The buffered position
   *   is frozen while the thumb is pressed or dragged.
   * @param modifier The [Modifier] to be applied to the track.
   * @param colors [ProgressSliderColors] that will be used to resolve the colors used for this
   *   track and its ad markers in different states. See [ProgressSliderDefaults.colors].
   */
  @Composable
  fun Track(
    progressState: ProgressStateWithTickCount,
    sliderState: SliderState,
    interactionSource: InteractionSource,
    modifier: Modifier = Modifier,
    colors: ProgressSliderColors = colors(),
  ) {
    val enabled = progressState.changingProgressEnabled
    val interactions = rememberInteractions(interactionSource)
    val isPressedOrDragged = interactions.any {
      it is DragInteraction.Start || it is PressInteraction.Press
    }
    // Snapshot bufferedPositionProgress in composition only when freezing it on press or drag.
    // Otherwise, defer reading it to drawWithContent, so that buffering updates only redraw the
    // track without recomposing it.
    val frozenBufferedPos =
      remember(progressState, isPressedOrDragged) {
        if (isPressedOrDragged) progressState.bufferedPositionProgress else null
      }
    val path = remember { Path() }

    SliderDefaults.Track(
      sliderState = sliderState,
      modifier =
        modifier.drawWithContent {
          drawContent()
          val endCornerRadius = CornerRadius(size.height / 2f)
          val isRtl = layoutDirection == LayoutDirection.Rtl
          val bounds =
            bufferedSegmentBounds(
              width = size.width,
              thumbFraction = sliderState.coercedValueAsFraction,
              bufferedFraction = frozenBufferedPos ?: progressState.bufferedPositionProgress,
              endCornerSize = endCornerRadius.x,
              isRtl = isRtl,
            )
          if (bounds != null) {
            // The corners next to the thumb are square, as there's no gap around it.
            val leftCornerRadius = if (isRtl) endCornerRadius else CornerRadius.Zero
            val rightCornerRadius = if (isRtl) CornerRadius.Zero else endCornerRadius

            path.rewind()
            path.addRoundRect(
              RoundRect(
                left = bounds.start,
                top = 0f,
                right = bounds.endInclusive,
                bottom = size.height,
                topLeftCornerRadius = leftCornerRadius,
                bottomLeftCornerRadius = leftCornerRadius,
                topRightCornerRadius = rightCornerRadius,
                bottomRightCornerRadius = rightCornerRadius,
              )
            )
            drawPath(path = path, color = colors.bufferedTrackColor(enabled))
          }

          // Draw the ad group markers on top, clipped to the rounded ends of the track. Draw the
          // unplayed ones last, so that they stay visible where they overlap played ones.
          val unplayedPositionsMs = progressState.unplayedAdGroupPositionsMs
          val playedPositionsMs = progressState.playedAdGroupPositionsMs
          val unplayedColor = colors.adMarkerColor(enabled, played = false)
          val playedColor = colors.adMarkerColor(enabled, played = true)
          val durationMs = progressState.durationMs
          val drawUnplayed = unplayedPositionsMs.isNotEmpty() && unplayedColor.alpha > 0f
          val drawPlayed = playedPositionsMs.isNotEmpty() && playedColor.alpha > 0f
          if ((!drawUnplayed && !drawPlayed) || durationMs <= 0) return@drawWithContent
          val markerWidth = AdMarkerWidth.toPx().coerceAtMost(size.width)
          path.rewind()
          path.addRoundRect(RoundRect(0f, 0f, size.width, size.height, endCornerRadius))
          clipPath(path) {
            if (drawPlayed) {
              drawAdMarkers(playedPositionsMs, playedColor, durationMs, markerWidth, isRtl)
            }
            if (drawUnplayed) {
              drawAdMarkers(unplayedPositionsMs, unplayedColor, durationMs, markerWidth, isRtl)
            }
          }
        },
      enabled = enabled,
      colors = colors.sliderColors,
      // TODO(b/590777429): Support a gap around the thumb once SliderState exposes the measured
      //  thumb width.
      thumbTrackGapSize = 0.dp,
      trackInsideCornerSize = 0.dp,
    )
  }
}

/**
 * Returns the horizontal bounds of the buffered segment of a track, from the thumb to the buffered
 * position, or `null` if the segment is empty.
 *
 * Like Material3's [SliderDefaults.Track], which stops drawing the inactive track once the thumb is
 * within [endCornerSize] of the end, this also returns `null` then, so that the segment doesn't
 * float on its own past the end of the track.
 *
 * @param width The width of the track.
 * @param thumbFraction The position of the thumb as a fraction of the track.
 * @param bufferedFraction The buffered position as a fraction of the track.
 * @param endCornerSize The radius of the rounded corners at the end of the track.
 * @param isRtl Whether the track is laid out from right to left.
 */
@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal fun bufferedSegmentBounds(
  width: Float,
  thumbFraction: Float,
  bufferedFraction: Float,
  endCornerSize: Float,
  isRtl: Boolean,
): ClosedFloatingPointRange<Float>? {
  val thumb = width * thumbFraction
  if (thumb >= width - endCornerSize) return null
  val start = thumb.coerceIn(0f, width)
  val end = (width * bufferedFraction).coerceIn(0f, width)
  if (end <= start) return null
  return if (isRtl) (width - end)..(width - start) else start..end
}

private fun DrawScope.drawAdMarkers(
  positionsMs: LongList,
  color: Color,
  durationMs: Long,
  markerWidth: Float,
  isRtl: Boolean,
) {
  positionsMs.forEach { positionMs ->
    val markerCenter =
      adGroupMarkerCenter(
        width = size.width,
        positionFraction = positionMs.toFloat() / durationMs,
        markerWidth = markerWidth,
        isRtl = isRtl,
      )
    drawLine(
      color = color,
      start = Offset(markerCenter, 0f),
      end = Offset(markerCenter, size.height),
      strokeWidth = markerWidth,
    )
  }
}

/**
 * Returns the horizontal center of the marker of an ad group, centered on its position but kept
 * within the track.
 *
 * @param width The width of the track.
 * @param positionFraction The position of the ad group as a fraction of the track.
 * @param markerWidth The width of the marker. Must not be greater than [width].
 * @param isRtl Whether the track is laid out from right to left.
 */
@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal fun adGroupMarkerCenter(
  width: Float,
  positionFraction: Float,
  markerWidth: Float,
  isRtl: Boolean,
): Float {
  val halfWidth = markerWidth / 2
  val center = (width * positionFraction).coerceIn(halfWidth, width - halfWidth)
  return if (isRtl) width - center else center
}

@Composable
private fun rememberInteractions(interactionSource: InteractionSource): List<Interaction> {
  val interactions = remember(interactionSource) { mutableStateListOf<Interaction>() }
  LaunchedEffect(interactionSource) {
    interactionSource.interactions.collect { interaction ->
      when (interaction) {
        is FocusInteraction.Focus -> interactions.add(interaction)
        is FocusInteraction.Unfocus -> interactions.remove(interaction.focus)
        is PressInteraction.Press -> interactions.add(interaction)
        is PressInteraction.Release -> interactions.remove(interaction.press)
        is PressInteraction.Cancel -> interactions.remove(interaction.press)
        is DragInteraction.Start -> interactions.add(interaction)
        is DragInteraction.Stop -> interactions.remove(interaction.start)
        is DragInteraction.Cancel -> interactions.remove(interaction.start)
      }
    }
  }
  return interactions
}

private val ThumbSize = DpSize(PlayerTokens.HandleWidth, PlayerTokens.HandleHeight)
private const val BufferedTrackAlpha = 0.5f
private const val DisabledAlpha = 0.38f
private val DefaultAdMarkerColor = Color(0xB2FFFF00)
private val AdMarkerWidth = 4.dp
private val SCRUBBING_TOLERANCE = 2.dp
