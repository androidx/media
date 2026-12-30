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

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.TextStyle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util.getStringForTime
import androidx.media3.ui.compose.indicators.TimeText
import androidx.media3.ui.compose.state.ProgressStateWithTickInterval
import java.util.Formatter
import kotlinx.coroutines.CoroutineScope

/**
 * A composable that displays the current position of the player.
 *
 * @param player The [Player] to get the position from.
 * @param modifier The [Modifier] to be applied to the text.
 * @param color The [Color] to be applied to the text. If [Color.Unspecified], and [style] has no
 *   color set, this will be [androidx.compose.material3.LocalContentColor].
 * @param style Style configuration for the text such as color, font, and line height. Tabular
 *   numerals (`fontFeatureSettings = "tnum"`) are applied by default unless
 *   [TextStyle.fontFeatureSettings] is set.
 * @param scope The [CoroutineScope] to use for listening to player progress updates.
 */
@UnstableApi
@Composable
fun PositionText(
  player: Player?,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  style: TextStyle = LocalTextStyle.current,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  TimeText(player, modifier, color, TimeFormat.position(), style, scope)
}

/**
 * A composable that displays the duration of the media.
 *
 * @param player The [Player] to get the duration from.
 * @param modifier The [Modifier] to be applied to the text.
 * @param color The [Color] to be applied to the text. If [Color.Unspecified], and [style] has no
 *   color set, this will be [androidx.compose.material3.LocalContentColor].
 * @param style Style configuration for the text such as color, font, and line height. Tabular
 *   numerals (`fontFeatureSettings = "tnum"`) are applied by default unless
 *   [TextStyle.fontFeatureSettings] is set.
 * @param scope The [CoroutineScope] to use for listening to player progress updates.
 */
@UnstableApi
@Composable
fun DurationText(
  player: Player?,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  style: TextStyle = LocalTextStyle.current,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  TimeText(player, modifier, color, TimeFormat.duration(), style, scope)
}

/**
 * A composable that displays the duration of the media.
 *
 * @param player The [Player] to get the duration from.
 * @param modifier The [Modifier] to be applied to the text.
 * @param showNegative Whether to display the remaining time with a minus sign.
 * @param color The [Color] to be applied to the text. If [Color.Unspecified], and [style] has no
 *   color set, this will be [androidx.compose.material3.LocalContentColor].
 * @param style Style configuration for the text such as color, font, and line height. Tabular
 *   numerals (`fontFeatureSettings = "tnum"`) are applied by default unless
 *   [TextStyle.fontFeatureSettings] is set.
 * @param scope The [CoroutineScope] to use for listening to player progress updates.
 */
@UnstableApi
@Composable
fun RemainingDurationText(
  player: Player?,
  modifier: Modifier = Modifier,
  showNegative: Boolean = false,
  color: Color = Color.Unspecified,
  style: TextStyle = LocalTextStyle.current,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  TimeText(player, modifier, color, TimeFormat.remaining(showNegative), style, scope)
}

/**
 * A composable that displays the duration of the media.
 *
 * @param player The [Player] to get the duration from.
 * @param modifier The [Modifier] to be applied to the text.
 * @param separator The separator string to be used between the current position and duration.
 * @param color The [Color] to be applied to the text. If [Color.Unspecified], and [style] has no
 *   color set, this will be [androidx.compose.material3.LocalContentColor].
 * @param style Style configuration for the text such as color, font, and line height. Tabular
 *   numerals (`fontFeatureSettings = "tnum"`) are applied by default unless
 *   [TextStyle.fontFeatureSettings] is set.
 * @param scope The [CoroutineScope] to use for listening to player progress updates.
 */
@UnstableApi
@Composable
fun PositionAndDurationText(
  player: Player?,
  modifier: Modifier = Modifier,
  separator: String = " / ",
  color: Color = Color.Unspecified,
  style: TextStyle = LocalTextStyle.current,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  TimeText(player, modifier, color, TimeFormat.positionAndDuration(separator), style, scope)
}

/**
 * Progress indicator that represents the [Player's][Player] progress state in textual form.
 *
 * It displays the up-to-date current position and duration of the media, formatted by
 * [getStringForTime].
 *
 * @param player The [Player] to get the progress from.
 * @param modifier The [Modifier] to be applied to the text.
 * @param color The [Color] to be applied to the text. If [Color.Unspecified], and [style] has no
 *   color set, this will be [androidx.compose.material3.LocalContentColor].
 * @param timeFormat The [TimeFormat] to use for displaying the time.
 * @param style Style configuration for the text such as color, font, and line height. Tabular
 *   numerals (`fontFeatureSettings = "tnum"`) are applied by default unless
 *   [TextStyle.fontFeatureSettings] is set.
 * @param scope Coroutine scope to listen to the progress updates from the player.
 */
@UnstableApi
@Composable
fun TimeText(
  player: Player?,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  timeFormat: TimeFormat,
  style: TextStyle = LocalTextStyle.current,
  scope: CoroutineScope = rememberCoroutineScope(),
) {
  TimeText(player, scope = scope) { TimeText(state = this, timeFormat, modifier, color, style) }
}

@Composable
private fun TimeText(
  state: ProgressStateWithTickInterval,
  timeFormat: TimeFormat,
  modifier: Modifier,
  color: Color,
  style: TextStyle,
) {
  val locale = LocalLocale.current.platformLocale
  val formatBuilder = remember { StringBuilder() }
  val formatter = remember(locale) { Formatter(formatBuilder, locale) }
  val text =
    when (timeFormat.format) {
      TimeFormat.POSITION -> getStringForTime(formatBuilder, formatter, state.currentPositionMs)
      TimeFormat.DURATION -> getStringForTime(formatBuilder, formatter, state.durationMs)
      TimeFormat.REMAINING ->
        if (state.durationMs != C.TIME_UNSET) {
          val remainingMs =
            if (timeFormat.showNegative) {
              state.currentPositionMs - state.durationMs
            } else {
              state.durationMs - state.currentPositionMs
            }
          getStringForTime(formatBuilder, formatter, remainingMs)
        } else {
          getStringForTime(formatBuilder, formatter, C.TIME_UNSET)
        }

      TimeFormat.POSITION_AND_DURATION ->
        "${getStringForTime(formatBuilder, formatter, state.currentPositionMs)}${timeFormat.separator}${getStringForTime(formatBuilder, formatter, state.durationMs)}"

      else -> throw IllegalStateException("Unrecognized TimeFormat ${timeFormat.format}")
    }
  Text(
    text,
    modifier,
    color = color,
    maxLines = 1,
    softWrap = false,
    style = TextStyle(fontFeatureSettings = "tnum").merge(style),
  )
}

/**
 * A class for specifying the format of the time to be displayed by [TimeText].
 *
 * Instances of this class can be created using the factory methods, such as [position], [duration],
 * [remaining], and [positionAndDuration].
 */
@Immutable
@UnstableApi
class TimeFormat
private constructor(
  internal val format: Int,
  internal val separator: String?,
  internal val showNegative: Boolean,
) {
  companion object {
    internal const val POSITION = 0
    internal const val DURATION = 1
    internal const val REMAINING = 2
    internal const val POSITION_AND_DURATION = 3

    /** Creates a [TimeFormat] that displays the current position of the player. */
    fun position(): TimeFormat = TimeFormat(POSITION, null, false)

    /** Creates a [TimeFormat] that displays the total duration of the media. */
    fun duration(): TimeFormat = TimeFormat(DURATION, null, false)

    /**
     * Creates a [TimeFormat] that displays the remaining time of the media.
     *
     * @param showNegative Whether to display the remaining time with a minus sign.
     */
    fun remaining(showNegative: Boolean = false): TimeFormat =
      TimeFormat(REMAINING, null, showNegative)

    /**
     * Creates a [TimeFormat] that displays both the current position and the total duration.
     *
     * @param separator The separator string to be used between the current position and duration.
     */
    fun positionAndDuration(separator: String = " / "): TimeFormat =
      TimeFormat(POSITION_AND_DURATION, separator, false)
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is TimeFormat) return false
    return format == other.format &&
      separator == other.separator &&
      showNegative == other.showNegative
  }

  override fun hashCode(): Int {
    var result = format.hashCode()
    result = 31 * result + (separator?.hashCode() ?: 0)
    result = 31 * result + showNegative.hashCode()
    return result
  }
}
