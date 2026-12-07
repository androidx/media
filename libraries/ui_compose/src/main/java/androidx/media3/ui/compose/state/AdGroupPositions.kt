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

package androidx.media3.ui.compose.state

import androidx.collection.LongList
import androidx.collection.MutableLongList
import androidx.collection.emptyLongList
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util

/**
 * The positions of the ad groups of a media item, in milliseconds from the start of its window,
 * split by whether all of their ads have been played, skipped or failed.
 */
internal class AdGroupPositions(
  val unplayedPositionsMs: LongList,
  val playedPositionsMs: LongList,
) {
  companion object {
    val EMPTY = AdGroupPositions(emptyLongList(), emptyLongList())
  }
}

/**
 * Returns the positions of the ad groups in the periods of the window at [windowIndex] of
 * [timeline], or [AdGroupPositions.EMPTY] if the duration of the window is unknown.
 */
internal fun getAdGroupPositions(
  timeline: Timeline,
  windowIndex: Int,
  window: Timeline.Window = Timeline.Window(),
  period: Timeline.Period = Timeline.Period(),
): AdGroupPositions {
  timeline.getWindow(windowIndex, window)
  val windowDurationUs = window.durationUs
  if (windowDurationUs == C.TIME_UNSET) {
    return AdGroupPositions.EMPTY
  }
  var unplayedPositionsMs: MutableLongList? = null
  var playedPositionsMs: MutableLongList? = null
  for (periodIndex in window.firstPeriodIndex..window.lastPeriodIndex) {
    timeline.getPeriod(periodIndex, period)
    for (adGroupIndex in period.removedAdGroupCount until period.adGroupCount) {
      if (period.isLivePostrollPlaceholder(adGroupIndex)) {
        continue
      }
      var adGroupTimeInPeriodUs = period.getAdGroupTimeUs(adGroupIndex)
      if (adGroupTimeInPeriodUs == C.TIME_END_OF_SOURCE) {
        if (period.durationUs == C.TIME_UNSET) {
          // The position of a postroll is unknown if the duration of its period is unknown.
          continue
        }
        adGroupTimeInPeriodUs = period.durationUs
      }
      val adGroupTimeInWindowUs = adGroupTimeInPeriodUs + period.positionInWindowUs
      if (adGroupTimeInWindowUs >= 0) {
        // The period can extend past the end of the window, so clamp to the end of the window.
        val positionMs = Util.usToMs(minOf(adGroupTimeInWindowUs, windowDurationUs))
        if (period.hasPlayedAdGroup(adGroupIndex)) {
          val list = playedPositionsMs ?: MutableLongList().also { playedPositionsMs = it }
          list.add(positionMs)
        } else {
          val list = unplayedPositionsMs ?: MutableLongList().also { unplayedPositionsMs = it }
          list.add(positionMs)
        }
      }
    }
  }
  if (unplayedPositionsMs == null && playedPositionsMs == null) {
    return AdGroupPositions.EMPTY
  }
  return AdGroupPositions(
    unplayedPositionsMs ?: emptyLongList(),
    playedPositionsMs ?: emptyLongList(),
  )
}
