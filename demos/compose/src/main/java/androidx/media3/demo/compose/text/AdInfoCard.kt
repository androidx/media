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

package androidx.media3.demo.compose.text

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.Util.getStringForTime
import androidx.media3.common.util.Util.usToMs
import androidx.media3.demo.compose.R
import androidx.media3.ui.compose.state.ProgressStateWithTickInterval
import androidx.media3.ui.compose.state.rememberCurrentAdState
import androidx.media3.ui.compose.state.rememberProgressStateWithTickCount
import androidx.media3.ui.compose.state.rememberProgressStateWithTickInterval
import java.util.Formatter

/**
 * A [Card] displaying active ad metadata, remaining time, skip countdown, and progress when the
 * [player] is playing an ad. Composes nothing when no ad is playing.
 */
@Composable
internal fun AdInfoCard(player: Player?, modifier: Modifier = Modifier) {
  val currentAdState = rememberCurrentAdState(player)
  if (!currentAdState.isPlayingAd) {
    return
  }
  val tickProgressState = rememberProgressStateWithTickInterval(player, tickIntervalMs = 1000L)

  Card(modifier) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val adLabel =
            if (currentAdState.adCountInAdGroup != C.LENGTH_UNSET) {
              stringResource(
                R.string.ad_info_index_of_count,
                currentAdState.adIndexInAdGroup + 1,
                currentAdState.adCountInAdGroup,
              )
            } else {
              stringResource(R.string.ad_info_label)
            }
          Text(text = adLabel, style = MaterialTheme.typography.titleMedium)
          if (currentAdState.adGroupIndex != C.INDEX_UNSET) {
            Text(
              text = stringResource(R.string.ad_info_group, currentAdState.adGroupIndex + 1),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        AdRemainingTimeText(tickProgressState)
      }

      val skipInfo = currentAdState.skipInfo
      if (skipInfo != null) {
        AdSkipStatusText(tickProgressState, skipInfo)
      }

      AdProgressBar(player, Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun AdRemainingTimeText(progressState: ProgressStateWithTickInterval) {
  val durationMs = progressState.durationMs
  if (durationMs == C.TIME_UNSET) {
    return
  }
  val locale = LocalLocale.current.platformLocale
  val (formatBuilder, formatter) =
    remember(locale) {
      val builder = StringBuilder()
      builder to Formatter(builder, locale)
    }
  val remainingMs = (durationMs - progressState.currentPositionMs).coerceAtLeast(0L)
  val remainingText = getStringForTime(formatBuilder, formatter, remainingMs)
  Text(
    text = stringResource(R.string.ad_info_remaining, remainingText),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
private fun AdSkipStatusText(
  progressState: ProgressStateWithTickInterval,
  skipInfo: AdPlaybackState.SkipInfo,
) {
  val currentPositionMs = progressState.currentPositionMs
  if (
    skipInfo.skipDurationUs != C.TIME_UNSET &&
      currentPositionMs >= usToMs(skipInfo.skipOffsetUs + skipInfo.skipDurationUs)
  ) {
    return
  }
  val remainingSkipMs = (usToMs(skipInfo.skipOffsetUs) - currentPositionMs).coerceAtLeast(0L)
  val skipText =
    if (remainingSkipMs > 0L) {
      val remainingSeconds = ((remainingSkipMs + 999L) / 1000L).toInt()
      pluralStringResource(R.plurals.ad_info_skippable_in, remainingSeconds, remainingSeconds)
    } else {
      stringResource(R.string.ad_info_skippable_now)
    }
  Text(
    text = skipText,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
private fun AdProgressBar(player: Player?, modifier: Modifier = Modifier) {
  var barWidthPx by remember { mutableIntStateOf(0) }
  val progressState = rememberProgressStateWithTickCount(player, totalTickCount = barWidthPx)
  val thumbColor = MaterialTheme.colorScheme.primary
  Box(
    contentAlignment = Alignment.Center,
    modifier =
      modifier
        .height(AD_PROGRESS_THUMB_HEIGHT)
        .onSizeChanged { barWidthPx = it.width }
        .drawWithContent {
          drawContent()
          val thumbWidthPx = AD_PROGRESS_THUMB_WIDTH.toPx()
          val thumbHeightPx = AD_PROGRESS_THUMB_HEIGHT.toPx()
          val progress = progressState.currentPositionProgress.coerceIn(0f, 1f)
          val thumbLeft = (size.width - thumbWidthPx) * progress
          drawRoundRect(
            color = thumbColor,
            topLeft = Offset(thumbLeft, (size.height - thumbHeightPx) / 2f),
            size = Size(thumbWidthPx, thumbHeightPx),
            cornerRadius = CornerRadius(AD_PROGRESS_THUMB_CORNER_RADIUS.toPx()),
          )
        },
  ) {
    LinearProgressIndicator(
      progress = { progressState.currentPositionProgress },
      modifier = Modifier.fillMaxWidth(),
      gapSize = 0.dp,
      drawStopIndicator = {},
    )
  }
}

private val AD_PROGRESS_THUMB_WIDTH = 3.dp
private val AD_PROGRESS_THUMB_HEIGHT = 7.dp
private val AD_PROGRESS_THUMB_CORNER_RADIUS = 1.5.dp
