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

package androidx.media3.ui.compose.state

import android.os.SystemClock
import androidx.collection.emptyLongList
import androidx.collection.longListOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Player.COMMAND_GET_CURRENT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_DEFAULT_POSITION
import androidx.media3.common.Player.STATE_READY
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.test.utils.FakePlayer
import androidx.media3.ui.compose.testutils.advancePrecisely
import androidx.media3.ui.compose.testutils.createMediaItemDataWithAds
import androidx.media3.ui.compose.testutils.createReadyPlayerPlayingAd
import androidx.media3.ui.compose.testutils.createReadyPlayerWithAds
import androidx.media3.ui.compose.testutils.createReadyPlayerWithClippedItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithMultiPeriodItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithSingleItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithUnknownPeriodDuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [ProgressStateWithTickCount]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProgressStateWithTickCountTest {

  @Test
  fun rememberProgressStateWithTickCount_withNullPlayer_returnsDefaultValues() = runComposeUiTest {
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player = null, totalTickCount = 10) }

    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.changingProgressEnabled).isFalse()
    assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
  }

  @Test
  fun originalDurationMs_clippedItem_returnsOriginalDuration() = runComposeUiTest {
    val player = createReadyPlayerWithClippedItem()
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(5_000L)
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
  }

  @Test
  fun originalDurationMs_multiPeriodItem_returnsDuration() = runComposeUiTest {
    val player = createReadyPlayerWithMultiPeriodItem()
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(90_000L)
    assertThat(state.originalDurationMs).isEqualTo(90_000L)
  }

  @Test
  fun originalDurationMs_timelineCommandUnavailable_returnsDuration() = runComposeUiTest {
    val player = createReadyPlayerWithClippedItem()
    player.removeCommands(Player.COMMAND_GET_TIMELINE)
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(5_000L)
    assertThat(state.originalDurationMs).isEqualTo(5_000L)
  }

  @Test
  fun originalDurationMs_currentMediaItemCommandUnavailable_returnsTimeUnset() = runComposeUiTest {
    val player = createReadyPlayerWithClippedItem()
    player.removeCommands(COMMAND_GET_CURRENT_MEDIA_ITEM)
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
  }

  @Test
  fun originalDurationMs_unknownPeriodDuration_returnsDuration() = runComposeUiTest {
    val player = createReadyPlayerWithUnknownPeriodDuration()
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(10_000L)
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
  }

  @Test
  fun originalDurationMs_playingAd_returnsAdDuration() = runComposeUiTest {
    val player = createReadyPlayerPlayingAd()
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.durationMs).isEqualTo(1_000L)
    assertThat(state.originalDurationMs).isEqualTo(1_000L)
  }

  @Test
  fun adGroupPositions_noAds_isEmpty() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_prerollMidrollAndPostroll_returnsPositionsOfAdGroups() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(
          /* adsId= */ "ads",
          /* adGroupTimesUs...= */ 0L,
          4_000_000L,
          C.TIME_END_OF_SOURCE,
        )
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(0L, 4_000L, 10_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_playedAdGroup_isInPlayedPositions() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L, 5_000_000L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(5_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(longListOf(0L))
  }

  @Test
  fun adGroupPositions_skippedFailedAndPlayedAdGroups_areInPlayedPositions() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(
            /* adsId= */ "ads",
            /* adGroupTimesUs...= */ 0L,
            2_000_000L,
            4_000_000L,
            // Resolves to the 10s default media item duration of createReadyPlayerWithAds.
            C.TIME_END_OF_SOURCE,
          )
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
          .withAdCount(/* adGroupIndex= */ 2, /* adCount= */ 1)
          .withAdLoadError(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0)
          .withAdCount(/* adGroupIndex= */ 3, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 3, /* adIndexInAdGroup= */ 0)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(2_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(longListOf(0L, 4_000L, 10_000L))
  }

  @Test
  fun adGroupPositions_partiallyPlayedAdGroup_isInUnplayedPositions() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L, 5_000_000L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
          .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(0L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(longListOf(5_000L))
  }

  @Test
  fun adGroupPositions_allAdGroupsPlayed_unplayedIsEmpty() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L, 5_000_000L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
          .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
          .withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(longListOf(0L, 5_000L))
  }

  @Test
  fun adGroupPositions_removedAdGroup_excludesRemovedAdGroup() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L, 5_000_000L)
          .withRemovedAdGroupCount(/* removedAdGroupCount= */ 1)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(5_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_postrollInPeriodWithUnknownDuration_excludesPostroll() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(
          /* adsId= */ "ads",
          /* adGroupTimesUs...= */ 5_000_000L,
          C.TIME_END_OF_SOURCE,
        ),
        periodDurationUs = C.TIME_UNSET,
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(5_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_livePostrollPlaceholder_excludesPlaceholder() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 5_000_000L)
          .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(5_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_adGroupAfterEndOfMediaItem_clampsPositionToDuration() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 11_000_000L),
        durationUs = 10_000_000L,
        periodDurationUs = 12_000_000L,
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(10_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_clippedItem_excludesPreClipAdsAndShiftsRemaining() = runComposeUiTest {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_000_000L,
        clipEndUs = 7_000_000L,
        adPlaybackState =
          AdPlaybackState(
            /* adsId= */ "ads", /* adGroupTimesUs...= */
            1_000_000L,
            2_000_000L,
            4_000_000L,
          ),
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(0L, 2_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_unknownWindowDuration_isEmpty() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 5_000_000L),
        durationUs = C.TIME_UNSET,
        periodDurationUs = 10_000_000L,
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_multiPeriodItem_offsetsPositionsByPeriodPositionInWindow() =
    runComposeUiTest {
      val player =
        createReadyPlayerWithMultiPeriodItem(
          period0AdPlaybackState =
            AdPlaybackState(/* adsId= */ "ads0", /* adGroupTimesUs...= */ 10_000_000L),
          period1AdPlaybackState =
            AdPlaybackState(/* adsId= */ "ads1", /* adGroupTimesUs...= */ 20_000_000L),
        )
      lateinit var state: ProgressStateWithTickCount

      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

      assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(10_000L, 50_000L))
      assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
    }

  @Test
  fun adGroupPositions_multiPeriodItemWithPlayedAdGroup_offsetsPlayedPosition() = runComposeUiTest {
    val player =
      createReadyPlayerWithMultiPeriodItem(
        period0AdPlaybackState =
          AdPlaybackState(/* adsId= */ "ads0", /* adGroupTimesUs...= */ 10_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0),
        period1AdPlaybackState =
          AdPlaybackState(/* adsId= */ "ads1", /* adGroupTimesUs...= */ 20_000_000L),
      )
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(50_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(longListOf(10_000L))
  }

  @Test
  fun adGroupPositions_playingAd_isEmptyUntilContentResumes() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000_000L)
      )
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())

    player.setCurrentAd(adGroupIndex = C.INDEX_UNSET, adIndexInAdGroup = C.INDEX_UNSET)
    waitForIdle()

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(0L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_liveStream_isEmpty() = runComposeUiTest {
    val liveItem =
      createMediaItemDataWithAds(
          uid = "LiveItem",
          adPlaybackState = AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 5_000_000L),
        )
        .buildUpon()
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .build()
    val player =
      FakePlayer(playbackState = STATE_READY, playWhenReady = true, playlist = listOf(liveItem))
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_timelineCommandUnavailable_isEmpty() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 5_000_000L)
      )
    player.removeCommands(Player.COMMAND_GET_TIMELINE)
    lateinit var state: ProgressStateWithTickCount

    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(emptyLongList())
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_durationChanged_updatesPostrollPosition() = runComposeUiTest {
    val player =
      createReadyPlayerWithAds(
        AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ C.TIME_END_OF_SOURCE)
      )
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(10_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())

    player.setDuration(uid = "SingleItem", durationMs = 20_000L)
    waitForIdle()

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(20_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun adGroupPositions_mediaItemTransition_returnsPositionsOfNewMediaItem() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        bufferingDelayMs = 0,
        playlist =
          listOf(
            createMediaItemDataWithAds(
              uid = "First",
              adPlaybackState =
                AdPlaybackState(/* adsId= */ "ads0", /* adGroupTimesUs...= */ 2_000_000L),
            ),
            createMediaItemDataWithAds(
              uid = "Second",
              adPlaybackState =
                AdPlaybackState(/* adsId= */ "ads1", /* adGroupTimesUs...= */ 4_000_000L),
            ),
          ),
      )
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(2_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())

    player.seekToNextMediaItem()
    waitForIdle()

    assertThat(state.unplayedAdGroupPositionsMs).isEqualTo(longListOf(4_000L))
    assertThat(state.playedAdGroupPositionsMs).isEqualTo(emptyLongList())
  }

  @Test
  fun progressUpdatingTenTimes_positionChangesByOneTick() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    val currentItemDuration = player.duration
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    mainClock.advancePrecisely(currentItemDuration / 10)

    assertThat(player.currentPosition).isEqualTo(currentItemDuration / 10)
    assertThat(state.currentPositionProgress).isEqualTo(0.1f)
  }

  @Test
  fun progressUpdatingTenTimes_moveClockByFractionalTicks_positionUpdatesOnTheGrid() =
    runComposeUiTest {
      val player = createReadyPlayerWithSingleItem()
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      lateinit var state: ProgressStateWithTickCount
      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

      mainClock.advancePrecisely(2345)

      assertThat(player.currentPosition).isEqualTo(2_345)
      assertThat(state.currentPositionProgress).isEqualTo(0.2f)
    }

  @Test
  fun totalTickCountZero_currentPositionTickAlwaysZero() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 0) }

    mainClock.advanceTimeByFrame()

    // Even though real position moves, it's impossible to tell which tick it corresponds to
    assertThat(player.currentPosition).isEqualTo(16)
    assertThat(state.currentPositionProgress).isEqualTo(0f)

    mainClock.advancePrecisely(1984)

    assertThat(player.currentPosition).isEqualTo(2000)
    assertThat(state.currentPositionProgress).isEqualTo(0f)
  }

  @Test
  fun progressUpdateWithCoPrimeDeltaAndSpeedNumerator_positionDriftsThenEvensOut() =
    runComposeUiTest {
      val player = createReadyPlayerWithSingleItem()
      player.setPlaybackSpeed(1.5f) // Awkward division of 1000 by 3/2 where 1000 and 3 are coprime.
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      lateinit var state: ProgressStateWithTickCount
      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

      mainClock.advancePrecisely(666)

      assertThat(player.currentPosition).isEqualTo(999)
      assertThat(state.currentPositionProgress).isEqualTo(0.1f)

      mainClock.advancePrecisely(400)

      assertThat(player.currentPosition).isEqualTo(1599)
      assertThat(state.currentPositionProgress).isEqualTo(0.2f)

      mainClock.advancePrecisely(267)

      assertThat(player.currentPosition).isEqualTo(1999)
      assertThat(state.currentPositionProgress).isEqualTo(0.2f)

      mainClock.advancePrecisely(667)

      assertThat(player.currentPosition).isEqualTo(3000)
      assertThat(state.currentPositionProgress).isEqualTo(0.3f) // catches up with the grid

      mainClock.advancePrecisely(1000)

      assertThat(player.currentPosition).isEqualTo(4500)
      assertThat(state.currentPositionProgress).isEqualTo(0.5f)

      mainClock.advancePrecisely(1000)

      assertThat(player.currentPosition).isEqualTo(6_000)
      assertThat(state.currentPositionProgress).isEqualTo(0.6f) // catches up with the grid
    }

  @Test
  fun playerWithoutRelevantCommand_timePassesButValuesRemainDefaultAndUnchanged() =
    runComposeUiTest {
      val player = createReadyPlayerWithSingleItem()
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      player.removeCommands(COMMAND_GET_CURRENT_MEDIA_ITEM)
      lateinit var state: ProgressStateWithTickCount
      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

      mainClock.advancePrecisely(2345)

      assertThat(state.currentPositionProgress).isEqualTo(0f)
      assertThat(state.bufferedPositionProgress).isEqualTo(0f)
      assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
      assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    }

  @Test
  fun playerReadyAndPlaying_durationKnownLater_updatePropagatesImmediatelyAsEvent() =
    runComposeUiTest {
      val player =
        FakePlayer(
          playbackState = STATE_READY,
          playWhenReady = true,
          playlist = listOf(MediaItemData.Builder("SingleItem").build()),
        )
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      lateinit var state: ProgressStateWithTickCount
      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }
      assertThat(state.currentPositionProgress).isEqualTo(0f)
      assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
      assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)

      mainClock.advancePrecisely(2345)
      assertThat(state.currentPositionProgress).isEqualTo(0f)

      mainClock.advancePrecisely(2345)
      player.setDuration("SingleItem", 10_000)
      waitForIdle()

      assertThat(player.duration).isEqualTo(10_000)
      assertThat(player.currentPosition).isEqualTo(4690)
      assertThat(state.durationMs).isEqualTo(10_000)
      assertThat(state.originalDurationMs).isEqualTo(10_000)
      assertThat(state.currentPositionProgress).isEqualTo(0.5f)
    }

  @Test
  fun playerReadyAndPlaying_durationUnknown_currentPositionTickAlwaysZero() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("SingleItem").build()),
      )
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }
    val durationUnknownUpdate = FALLBACK_UPDATE_INTERVAL_MS
    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.changingProgressEnabled).isFalse()
    assertThat(player.duration).isEqualTo(C.TIME_UNSET)
    assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)

    mainClock.advancePrecisely(durationUnknownUpdate - 100)

    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.changingProgressEnabled).isFalse()
    assertThat(player.currentPosition).isEqualTo(durationUnknownUpdate - 100)

    mainClock.advancePrecisely(100)
    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.changingProgressEnabled).isFalse()
    assertThat(player.currentPosition).isEqualTo(durationUnknownUpdate)
  }

  @Test
  fun playerReadyAndPlaying_durationInvalid_changingProgressEnabledFalse() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("SingleItem").build()),
      )
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(player.duration).isEqualTo(C.TIME_UNSET)
    assertThat(state.changingProgressEnabled).isFalse()

    player.setDuration("SingleItem", 0L)
    waitForIdle()
    assertThat(player.duration).isEqualTo(0L)
    assertThat(state.changingProgressEnabled).isFalse()
  }

  @Test
  fun playerReadyAndPaused_bufferedDurationKnownLater_updatePropagatesAtFallbackInterval() =
    runComposeUiTest {
      val player = createReadyPlayerWithSingleItem()
      player.pause()
      lateinit var state: ProgressStateWithTickCount
      setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }
      val pausedUpdate = FALLBACK_UPDATE_INTERVAL_MS
      mainClock.advancePrecisely(200)
      player.setBufferedPositionMs(1234)

      mainClock.advancePrecisely(300)

      assertThat(state.bufferedPositionProgress).isEqualTo(0f)

      mainClock.advancePrecisely(pausedUpdate - 500)

      assertThat(player.bufferedPosition).isEqualTo(1234)
      assertThat(state.bufferedPositionProgress).isEqualTo(0.1f)
    }

  @Test
  fun updateTickCount_updatesProgressInterval() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    lateinit var totalTickCount: MutableIntState
    setContent {
      totalTickCount = remember { mutableIntStateOf(10) }
      state = rememberProgressStateWithTickCount(player, totalTickCount = totalTickCount.intValue)
    }

    mainClock.advancePrecisely(1000)

    assertThat(player.currentPosition).isEqualTo(1000)
    assertThat(state.currentPositionProgress).isEqualTo(0.1f)

    // new interval grid is 2000ms, not 1000ms as before
    totalTickCount.intValue = 5
    waitForIdle()

    assertThat(player.currentPosition).isEqualTo(1016)
    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    mainClock.advancePrecisely(1000)

    assertThat(player.currentPosition).isEqualTo(2016)
    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    mainClock.advancePrecisely(3000)
    assertThat(player.currentPosition).isEqualTo(5016)
    assertThat(state.currentPositionProgress).isEqualTo(0.6f)

    mainClock.advancePrecisely(4984)
    assertThat(player.currentPosition).isEqualTo(10000)
    assertThat(state.currentPositionProgress).isEqualTo(1f)
  }

  @Test
  fun updateTickCount_withoutObserving_doesNotUpdateRegularly() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    setContent {
      val testScope = rememberCoroutineScope()
      state = remember { ProgressStateWithTickCount(player, totalTickCount = 10, testScope) }
    }

    // Assert no progress in state even if clock advances.
    mainClock.advancePrecisely(1000)
    assertThat(player.currentPosition).isEqualTo(1000)
    assertThat(state.currentPositionProgress).isEqualTo(0f)

    // Set new tick count and assert there is just a momentary update but no automatic progress
    state.updateTotalTickCount(100)
    waitForIdle()
    mainClock.advancePrecisely(1000)

    assertThat(player.currentPosition).isAtLeast(2000)
    assertThat(state.currentPositionProgress).isEqualTo(0.1f)
  }

  @Test
  fun playerIdle_reportsInitialPlaceholderDataAndDoesNotBlockMainThread() = runComposeUiTest {
    val player = FakePlayer(playbackState = Player.STATE_IDLE, playlist = listOf())
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }
    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)

    // Wait for any pending updates to verify the state stays the same and is not blocked on the
    // main thread.
    mainClock.advancePrecisely(200)

    assertThat(state.currentPositionProgress).isEqualTo(0f)
    assertThat(state.bufferedPositionProgress).isEqualTo(0f)
    assertThat(state.durationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
  }

  @Test
  fun playerEnded_reportsFinalStateAndDoesNotBlockMainThread() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }
    player.setPosition(10_000)
    player.setBufferedPositionMs(10_000)
    waitForIdle()

    // Check state before change to ENDED
    assertThat(state.currentPositionProgress).isEqualTo(1f)
    assertThat(state.bufferedPositionProgress).isEqualTo(1f)
    assertThat(state.durationMs).isEqualTo(10_000)
    assertThat(state.originalDurationMs).isEqualTo(10_000)

    player.setPlaybackState(Player.STATE_ENDED)

    // Immediately after the change before running the playback state update
    assertThat(state.currentPositionProgress).isEqualTo(1f)
    assertThat(state.bufferedPositionProgress).isEqualTo(1f)
    assertThat(state.durationMs).isEqualTo(10_000)
    assertThat(state.originalDurationMs).isEqualTo(10_000)

    waitForIdle()

    // After completing any pending updates to ensure the main thread is not blocked.
    assertThat(state.currentPositionProgress).isEqualTo(1f)
    assertThat(state.bufferedPositionProgress).isEqualTo(1f)
    assertThat(state.durationMs).isEqualTo(10_000)
    assertThat(state.originalDurationMs).isEqualTo(10_000)
  }

  @Test
  fun observe_goesOutOfScope_stopsUpdatingRegularly() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    lateinit var observeEnabled: MutableState<Boolean>
    setContent {
      observeEnabled = remember { mutableStateOf(true) }
      val testScope = rememberCoroutineScope()
      state = remember { ProgressStateWithTickCount(player, totalTickCount = 10, testScope) }
      LaunchedEffect(observeEnabled.value) {
        if (observeEnabled.value) {
          state.observe()
        }
      }
    }

    // Assert progress if clock advances.
    mainClock.advancePrecisely(1000)
    assertThat(player.currentPosition).isEqualTo(1000)
    assertThat(state.currentPositionProgress).isEqualTo(0.1f)

    // Stop observing and verify no further updates.
    observeEnabled.value = false
    waitForIdle()
    mainClock.advancePrecisely(1000)

    assertThat(player.currentPosition).isAtLeast(2000)
    assertThat(state.currentPositionProgress).isEqualTo(0.1f)
  }

  @Test
  fun progressToPosition_returnsCorrectPosition() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem() // duration is 10_000ms
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.progressToPosition(0f)).isEqualTo(0L)
    assertThat(state.progressToPosition(0.25f)).isEqualTo(2500L)
    assertThat(state.progressToPosition(0.5f)).isEqualTo(5000L)
    assertThat(state.progressToPosition(1f)).isEqualTo(10000L)
  }

  @Test
  fun progressToPosition_withNullPlayer_returnsZero() = runComposeUiTest {
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player = null, totalTickCount = 10) }

    assertThat(state.progressToPosition(0.5f)).isEqualTo(0L)
  }

  @Test
  fun progressToPosition_withDurationUnset_returnsZero() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = true,
        playlist = listOf(MediaItemData.Builder("SingleItem").build()),
      )
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(player.duration).isEqualTo(C.TIME_UNSET)
    assertThat(state.progressToPosition(0.5f)).isEqualTo(0L)
  }

  @Test
  fun playerReady_withLiveStream_exposesLiveState() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("LiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(1000L)
        .setWindowStartTimeMs(1000L)
        .setElapsedRealtimeEpochOffsetMs(0L)
        .build()

    val player =
      FakePlayer(playbackState = STATE_READY, playWhenReady = true, playlist = listOf(liveItem))

    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.isLive).isTrue()
    assertThat(state.liveOffsetMs).isNotEqualTo(C.TIME_UNSET)
  }

  @Test
  fun playerSeekTo_updatesCurrentPositionProgress() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = false,
        bufferingDelayMs = 0,
        playlist =
          listOf(
            MediaItemData.Builder("SingleItem")
              .setDurationUs(10_000_000L)
              .setIsSeekable(true)
              .build()
          ),
      )
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.currentPositionProgress).isEqualTo(0f)

    player.seekTo(5_000)
    waitForIdle()

    assertThat(state.currentPositionProgress).isEqualTo(0.5f)
  }

  @Test
  fun seekToDefaultPosition_updatesCurrentPositionProgress() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = false,
        bufferingDelayMs = 0,
        playlist =
          listOf(
            MediaItemData.Builder("SingleItem")
              .setDurationUs(10_000_000L)
              .setIsSeekable(true)
              .build()
          ),
      )
    player.setPosition(5_000)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.currentPositionProgress).isEqualTo(0.5f)

    state.seekToDefaultPosition()
    waitForIdle()

    assertThat(state.currentPositionProgress).isEqualTo(0f)
  }

  @Test
  fun seekToDefaultPosition_withLiveStream_updatesLiveOffset() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("LiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(100_000L)
        // The current time is the end of the window.
        .setElapsedRealtimeEpochOffsetMs(150_000L - SystemClock.elapsedRealtime())
        .setDefaultPositionUs(40_000_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = false,
        bufferingDelayMs = 0,
        playlist = listOf(liveItem),
      )
    player.setPosition(10_000)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.targetLiveOffsetMs).isWithin(100L).of(10_000L)
    val initialLiveOffsetMs = state.liveOffsetMs
    assertThat(state.isLive).isTrue()
    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    state.seekToDefaultPosition()
    waitForIdle()

    assertThat(state.currentPositionProgress).isEqualTo(0.8f)
    assertThat(state.liveOffsetMs).isWithin(100L).of(initialLiveOffsetMs - 30_000L)
    assertThat(state.liveOffsetMs).isWithin(100L).of(state.targetLiveOffsetMs)
  }

  @Test
  fun playerReady_withSlidingLiveStream_exposesLiveState() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("SlidingLiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(150_000L)
        .setElapsedRealtimeEpochOffsetMs(500_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()

    val player =
      FakePlayer(playbackState = STATE_READY, playWhenReady = false, playlist = listOf(liveItem))
    player.setPosition(10_000)

    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.isLive).isTrue()
    assertThat(state.currentPositionProgress).isEqualTo(0.2f)
    assertThat(state.liveOffsetMs).isNotEqualTo(C.TIME_UNSET)
  }

  @Test
  fun seekToDefaultPosition_withSlidingLiveStream_updatesLiveOffset() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("SlidingLiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(150_000L)
        .setElapsedRealtimeEpochOffsetMs(500_000L)
        .setDefaultPositionUs(40_000_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = false,
        bufferingDelayMs = 0,
        playlist = listOf(liveItem),
      )
    player.setPosition(10_000)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    val initialLiveOffsetMs = state.liveOffsetMs
    assertThat(state.isLive).isTrue()
    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    state.seekToDefaultPosition()
    waitForIdle()

    assertThat(state.currentPositionProgress).isEqualTo(0.8f)
    assertThat(state.liveOffsetMs).isWithin(100L).of(initialLiveOffsetMs - 30_000L)
  }

  @Test
  fun slidingLiveStream_mapsToAvailableWindow() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("SlidingLiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(150_000L)
        .setElapsedRealtimeEpochOffsetMs(500_000L)
        .setDefaultPositionUs(40_000_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = false,
        bufferingDelayMs = 0,
        playlist = listOf(liveItem),
      )
    player.setPosition(10_000)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    state.updateCurrentPositionProgress(0.6f)
    waitForIdle()

    assertThat(player.currentPosition).isEqualTo(30_000L)
  }

  @Test
  fun availableCommandsChanged_togglesSeekToDefaultPositionEnabled() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem()
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.seekToDefaultPositionEnabled).isTrue()

    player.removeCommands(COMMAND_SEEK_TO_DEFAULT_POSITION)
    waitForIdle()

    assertThat(state.seekToDefaultPositionEnabled).isFalse()

    player.addCommands(COMMAND_SEEK_TO_DEFAULT_POSITION)
    waitForIdle()

    assertThat(state.seekToDefaultPositionEnabled).isTrue()
  }

  @Test
  fun slidingLiveStream_playing_keepsProgressRelativeToSlidingWindow() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("SlidingLiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(150_000L)
        .setElapsedRealtimeEpochOffsetMs(500_000L)
        .setDefaultPositionUs(40_000_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()
    val player =
      FakePlayer(
        playbackState = STATE_READY,
        playWhenReady = true,
        bufferingDelayMs = 0,
        playlist = listOf(liveItem),
      )
    player.setPosition(10_000)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(player, totalTickCount = 10) }

    assertThat(state.currentPositionProgress).isEqualTo(0.2f)

    mainClock.advancePrecisely(1_000)

    assertThat(state.currentPositionProgress).isEqualTo(0.2f)
  }

  @Test
  fun liveStream_playingAd_reportsIsLiveFalse() = runComposeUiTest {
    val liveItem =
      MediaItemData.Builder("LiveItem")
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
        .setPresentationStartTimeMs(100_000L)
        .setWindowStartTimeMs(150_000L)
        .setElapsedRealtimeEpochOffsetMs(500_000L)
        .setDurationUs(50_000_000L)
        .setIsSeekable(true)
        .build()
    val basePlayer =
      FakePlayer(playbackState = STATE_READY, playWhenReady = false, playlist = listOf(liveItem))
    val adPlayingPlayer =
      object : ForwardingPlayer(basePlayer) {
        override fun isPlayingAd(): Boolean = true
      }

    lateinit var state: ProgressStateWithTickCount
    setContent { state = rememberProgressStateWithTickCount(adPlayingPlayer, totalTickCount = 10) }

    assertThat(state.isLive).isFalse()
    assertThat(state.liveOffsetMs).isEqualTo(C.TIME_UNSET)
  }

  @Test
  fun observe_nullPlayer_suspendsUntilCancelled() = runTest {
    val state = ProgressStateWithTickCount(player = null, scope = backgroundScope)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }
}
