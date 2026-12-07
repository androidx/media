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

package androidx.media3.ui.compose.material3.indicator

import androidx.compose.material3.SliderColors
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.media3.common.util.ExperimentalApi

/**
 * The colors of the parts of a [ProgressSlider] in its enabled and disabled states.
 *
 * Use [ProgressSliderDefaults.colors] to create an instance with the default colors.
 *
 * @property thumbColor The color of the thumb.
 * @property activeTrackColor The color of the track before the thumb.
 * @property inactiveTrackColor The color of the track after the thumb.
 * @property bufferedTrackColor The color of the buffered part of the track after the thumb, drawn
 *   over [inactiveTrackColor].
 * @property labelContainerColor The color of the container of the seek position label above the
 *   thumb.
 * @property labelContentColor The color of the text of the seek position label above the thumb.
 * @property disabledThumbColor The color of the thumb when the slider is disabled.
 * @property disabledActiveTrackColor The color of the track before the thumb when the slider is
 *   disabled.
 * @property disabledInactiveTrackColor The color of the track after the thumb when the slider is
 *   disabled.
 * @property disabledBufferedTrackColor The color of the buffered part of the track after the thumb
 *   when the slider is disabled.
 * @property adMarkerColor The color of the markers of ad groups that still have ads to play.
 *   [Color.Transparent] hides them.
 * @property playedAdMarkerColor The color of the markers of ad groups whose ads have all been
 *   played, skipped or failed. [Color.Transparent] hides them.
 * @property disabledAdMarkerColor The color of the markers of ad groups that still have ads to play
 *   when the slider is disabled.
 * @property disabledPlayedAdMarkerColor The color of the markers of ad groups whose ads have all
 *   been played, skipped or failed when the slider is disabled.
 */
@Immutable
@ExperimentalApi // TODO(b/490019662): Move to stable/unstable
class ProgressSliderColors(
  val thumbColor: Color,
  val activeTrackColor: Color,
  val inactiveTrackColor: Color,
  val bufferedTrackColor: Color,
  val labelContainerColor: Color,
  val labelContentColor: Color,
  val disabledThumbColor: Color,
  val disabledActiveTrackColor: Color,
  val disabledInactiveTrackColor: Color,
  val disabledBufferedTrackColor: Color,
  val adMarkerColor: Color,
  val playedAdMarkerColor: Color,
  val disabledAdMarkerColor: Color,
  val disabledPlayedAdMarkerColor: Color,
) {

  /** The Material3 [SliderColors] for the thumb and the track derived from these colors. */
  internal val sliderColors: SliderColors =
    SliderColors(
      thumbColor = thumbColor,
      activeTrackColor = activeTrackColor,
      // The slider has no steps, so there are no ticks.
      activeTickColor = activeTrackColor,
      inactiveTrackColor = inactiveTrackColor,
      inactiveTickColor = inactiveTrackColor,
      disabledThumbColor = disabledThumbColor,
      disabledActiveTrackColor = disabledActiveTrackColor,
      disabledActiveTickColor = disabledActiveTrackColor,
      disabledInactiveTrackColor = disabledInactiveTrackColor,
      disabledInactiveTickColor = disabledInactiveTrackColor,
    )

  /**
   * Returns a copy of these colors, replacing the colors that aren't [Color.Unspecified] with the
   * given ones.
   */
  fun copy(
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
  ): ProgressSliderColors =
    ProgressSliderColors(
      thumbColor = thumbColor.takeOrElse { this.thumbColor },
      activeTrackColor = activeTrackColor.takeOrElse { this.activeTrackColor },
      inactiveTrackColor = inactiveTrackColor.takeOrElse { this.inactiveTrackColor },
      bufferedTrackColor = bufferedTrackColor.takeOrElse { this.bufferedTrackColor },
      labelContainerColor = labelContainerColor.takeOrElse { this.labelContainerColor },
      labelContentColor = labelContentColor.takeOrElse { this.labelContentColor },
      disabledThumbColor = disabledThumbColor.takeOrElse { this.disabledThumbColor },
      disabledActiveTrackColor =
        disabledActiveTrackColor.takeOrElse { this.disabledActiveTrackColor },
      disabledInactiveTrackColor =
        disabledInactiveTrackColor.takeOrElse { this.disabledInactiveTrackColor },
      disabledBufferedTrackColor =
        disabledBufferedTrackColor.takeOrElse { this.disabledBufferedTrackColor },
      adMarkerColor = adMarkerColor.takeOrElse { this.adMarkerColor },
      playedAdMarkerColor = playedAdMarkerColor.takeOrElse { this.playedAdMarkerColor },
      disabledAdMarkerColor = disabledAdMarkerColor.takeOrElse { this.disabledAdMarkerColor },
      disabledPlayedAdMarkerColor =
        disabledPlayedAdMarkerColor.takeOrElse { this.disabledPlayedAdMarkerColor },
    )

  internal fun bufferedTrackColor(enabled: Boolean): Color =
    if (enabled) bufferedTrackColor else disabledBufferedTrackColor

  internal fun adMarkerColor(enabled: Boolean, played: Boolean): Color =
    when {
      enabled && played -> playedAdMarkerColor
      enabled -> adMarkerColor
      played -> disabledPlayedAdMarkerColor
      else -> disabledAdMarkerColor
    }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ProgressSliderColors) return false
    return thumbColor == other.thumbColor &&
      activeTrackColor == other.activeTrackColor &&
      inactiveTrackColor == other.inactiveTrackColor &&
      bufferedTrackColor == other.bufferedTrackColor &&
      labelContainerColor == other.labelContainerColor &&
      labelContentColor == other.labelContentColor &&
      disabledThumbColor == other.disabledThumbColor &&
      disabledActiveTrackColor == other.disabledActiveTrackColor &&
      disabledInactiveTrackColor == other.disabledInactiveTrackColor &&
      disabledBufferedTrackColor == other.disabledBufferedTrackColor &&
      adMarkerColor == other.adMarkerColor &&
      playedAdMarkerColor == other.playedAdMarkerColor &&
      disabledAdMarkerColor == other.disabledAdMarkerColor &&
      disabledPlayedAdMarkerColor == other.disabledPlayedAdMarkerColor
  }

  override fun hashCode(): Int {
    var result = thumbColor.hashCode()
    result = 31 * result + activeTrackColor.hashCode()
    result = 31 * result + inactiveTrackColor.hashCode()
    result = 31 * result + bufferedTrackColor.hashCode()
    result = 31 * result + labelContainerColor.hashCode()
    result = 31 * result + labelContentColor.hashCode()
    result = 31 * result + disabledThumbColor.hashCode()
    result = 31 * result + disabledActiveTrackColor.hashCode()
    result = 31 * result + disabledInactiveTrackColor.hashCode()
    result = 31 * result + disabledBufferedTrackColor.hashCode()
    result = 31 * result + adMarkerColor.hashCode()
    result = 31 * result + playedAdMarkerColor.hashCode()
    result = 31 * result + disabledAdMarkerColor.hashCode()
    result = 31 * result + disabledPlayedAdMarkerColor.hashCode()
    return result
  }
}
