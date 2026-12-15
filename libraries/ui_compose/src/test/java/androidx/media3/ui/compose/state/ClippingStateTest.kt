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

import android.annotation.SuppressLint
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.SimpleBasePlayer.PeriodData
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.FakePlayer
import androidx.media3.ui.compose.testutils.createReadyPlayerPlayingAd
import androidx.media3.ui.compose.testutils.createReadyPlayerWithClippedItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithMultiPeriodItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithSingleItem
import androidx.media3.ui.compose.testutils.createReadyPlayerWithUnknownPeriodDuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Unit tests for [ClippingState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@UnstableApi
class ClippingStateTest {

  @Test
  fun constructor_nullPlayer_initializesWithDefaults() {
    val state = ClippingState(player = null)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun observe_nullPlayer_suspendsUntilCancelled() = runTest {
    val state = ClippingState(player = null)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }

  @Test
  fun constructor_clippedPlayer_initializesFromTimeline() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_000_000L,
        clipEndUs = 7_000_000L,
        isSeekable = true,
      )

    val state = ClippingState(player)

    assertThat(state.isEnabled).isTrue()
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)
    assertThat(state.isClipped).isTrue()
  }

  @Test
  fun constructor_unclippedPlayer_initializesAsNotClipped() {
    val player = createReadyPlayerWithSingleItem(durationUs = 10_000_000L, isSeekable = true)

    val state = ClippingState(player)

    assertThat(state.isEnabled).isTrue()
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_startClipOnly_preservesEndOfSource() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_500_500L,
        clipEndUs = 10_000_000L,
      )

    val state = ClippingState(player)

    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(2_500L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isTrue()
  }

  @Test
  fun constructor_endClipOnly_reportsClipped() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 0L,
        clipEndUs = 6_000_000L,
      )

    val state = ClippingState(player)

    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(6_000L)
    assertThat(state.isClipped).isTrue()
  }

  @Test
  fun constructor_subMillisecondEndClip_reportsClipped() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 0L,
        clipEndUs = 9_999_999L,
      )

    val state = ClippingState(player)

    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(9_999L)
    assertThat(state.isClipped).isTrue()
  }

  // The clip end and the original duration both round down to 10_000 ms.
  @Test
  fun constructor_endInLastMillisecond_reportsNotClipped() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_500L,
        clipStartUs = 0L,
        clipEndUs = 10_000_200L,
      )

    val state = ClippingState(player)

    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_subMillisecondStartClip_reportsNotClipped() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 500L,
        clipEndUs = 10_000_000L,
      )

    val state = ClippingState(player)

    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_emptyPlaylist_disablesStateWithDefaults() {
    val player = FakePlayer(playbackState = Player.STATE_IDLE, playlist = emptyList())

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_unknownPeriodDuration_disablesStateAsNotClipped() {
    val player =
      createReadyPlayerWithUnknownPeriodDuration(durationUs = 10_000_000L, isSeekable = true)

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_unseekableItem_disablesStateAndReportsBounds() {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_000_000L,
        clipEndUs = 7_000_000L,
        isSeekable = false,
      )

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)
    assertThat(state.isClipped).isTrue()
  }

  @Test
  fun constructor_placeholderItem_disablesState() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_BUFFERING,
        playlist =
          listOf(
            MediaItemData.Builder("Placeholder")
              .setDurationUs(10_000_000L)
              .setIsSeekable(true)
              .setIsPlaceholder(true)
              .build()
          ),
      )

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
  }

  @Test
  fun constructor_liveSlidingWindow_disablesStateAndReportsNotClipped() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playlist =
          listOf(
            MediaItemData.Builder("LiveItem")
              .setIsDynamic(true)
              .setIsSeekable(true)
              .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
              .setDurationUs(30_000_000L)
              .setPositionInFirstPeriodUs(5_000_000L)
              .setPeriods(
                listOf(
                  PeriodData.Builder("LivePeriod")
                    .setDurationUs(40_000_000L)
                    .setOriginalDurationUs(40_000_000L)
                    .build()
                )
              )
              .build()
          ),
      )

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_multiPeriodItem_disablesStateAndReportsNotClipped() {
    val player = createReadyPlayerWithMultiPeriodItem(isSeekable = true)

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_playingAd_disablesStateAndReportsNotClipped() {
    val player = createReadyPlayerPlayingAd(isSeekable = true)

    val state = ClippingState(player)

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun constructor_requiredCommandsUnavailable_disablesState() {
    val withoutChangeMediaItems =
      createReadyPlayerWithClippedItem(isSeekable = true).apply {
        removeCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)
      }
    val withoutTimeline =
      createReadyPlayerWithClippedItem(isSeekable = true).apply {
        removeCommands(Player.COMMAND_GET_TIMELINE)
      }
    val withoutCurrentMediaItem =
      createReadyPlayerWithClippedItem(isSeekable = true).apply {
        removeCommands(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
      }

    val stateWithoutChange = ClippingState(withoutChangeMediaItems)
    val stateWithoutTimeline = ClippingState(withoutTimeline)
    val stateWithoutCurrentItem = ClippingState(withoutCurrentMediaItem)

    assertThat(stateWithoutChange.isEnabled).isFalse()
    assertThat(stateWithoutTimeline.isEnabled).isFalse()
    assertThat(stateWithoutTimeline.isClipped).isFalse()
    assertThat(stateWithoutCurrentItem.isEnabled).isFalse()
    assertThat(stateWithoutCurrentItem.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(stateWithoutCurrentItem.isClipped).isFalse()
  }

  @Test
  fun observe_mediaItemTransition_updatesBounds() = runComposeUiTest {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playlist =
          listOf(
            MediaItemData.Builder("Clipped")
              .setDurationUs(5_000_000L)
              .setPositionInFirstPeriodUs(2_000_000L)
              .setIsSeekable(true)
              .setPeriods(
                listOf(
                  PeriodData.Builder("Period0")
                    .setDurationUs(7_000_000L)
                    .setOriginalDurationUs(10_000_000L)
                    .build()
                )
              )
              .build(),
            MediaItemData.Builder("Unclipped")
              .setDurationUs(20_000_000L)
              .setIsSeekable(true)
              .build(),
          ),
      )
    lateinit var state: ClippingState
    setContent { state = rememberClippingState(player) }
    assertThat(state.isClipped).isTrue()
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)

    player.seekToNextMediaItem()
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
    assertThat(state.originalDurationMs).isEqualTo(20_000L)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun observe_adEntryAndExit_updatesEnabledAndBounds() = runComposeUiTest {
    val player =
      createReadyPlayerPlayingAd(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_000_000L,
        clipEndUs = 7_000_000L,
        adDurationUs = 1_000_000L,
        isSeekable = true,
      )
    lateinit var state: ClippingState
    setContent { state = rememberClippingState(player) }
    assertThat(state.isEnabled).isFalse()
    assertThat(state.isClipped).isFalse()

    player.setCurrentAd(C.INDEX_UNSET, C.INDEX_UNSET)
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)
    assertThat(state.isClipped).isTrue()

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)
    waitForIdle()

    assertThat(state.isEnabled).isFalse()
    assertThat(state.originalDurationMs).isEqualTo(C.TIME_UNSET)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun observe_availableCommandsChanged_updatesEnabledAndBounds() = runComposeUiTest {
    val player =
      createReadyPlayerWithClippedItem(
        originalDurationUs = 10_000_000L,
        clipStartUs = 2_000_000L,
        clipEndUs = 7_000_000L,
        isSeekable = true,
      )
    lateinit var state: ClippingState
    setContent { state = rememberClippingState(player) }
    assertThat(state.isEnabled).isTrue()
    assertThat(state.isClipped).isTrue()

    player.removeCommands(Player.COMMAND_GET_TIMELINE)
    waitForIdle()

    assertThat(state.isEnabled).isFalse()
    assertThat(state.isClipped).isFalse()

    player.addCommands(Player.COMMAND_GET_TIMELINE)
    waitForIdle()

    assertThat(state.isEnabled).isTrue()
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)
    assertThat(state.isClipped).isTrue()
  }

  @Test
  fun updateClippingRange_playerIgnoresClipping_doesNotMaskLocally() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem(durationUs = 10_000_000L, isSeekable = true)
    lateinit var state: ClippingState
    setContent { state = rememberClippingState(player) }

    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)
    waitForIdle()

    assertThat(player.currentMediaItem?.clippingConfiguration)
      .isEqualTo(
        MediaItem.ClippingConfiguration.Builder()
          .setStartPositionMs(2_000L)
          .setEndPositionMs(7_000L)
          .build()
      )
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun observe_inPlaceClippingRoundTrip_updatesState() = runComposeUiTest {
    val player = InPlaceClippingPlayer(originalDurationUs = 10_000_000L)
    lateinit var state: ClippingState
    setContent { state = rememberClippingState(player) }
    assertThat(state.isClipped).isFalse()

    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)
    waitForIdle()

    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(2_000L)
    assertThat(state.endPositionMs).isEqualTo(7_000L)
    assertThat(state.isClipped).isTrue()

    state.clearClipping()
    waitForIdle()

    assertThat(state.originalDurationMs).isEqualTo(10_000L)
    assertThat(state.startPositionMs).isEqualTo(0L)
    assertThat(state.endPositionMs).isEqualTo(C.TIME_END_OF_SOURCE)
    assertThat(state.isClipped).isFalse()
  }

  @Test
  fun isClipped_boundsChangeWhileClipped_doesNotRecomposeReader() = runComposeUiTest {
    val player = InPlaceClippingPlayer(originalDurationUs = 10_000_000L)
    lateinit var state: ClippingState
    var observedIsClipped = false
    var compositionCount = 0
    setContent {
      state = rememberClippingState(player)
      observedIsClipped = state.isClipped
      compositionCount++
    }
    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)
    waitForIdle()
    val compositionCountWhileClipped = compositionCount

    state.updateClippingRange(startPositionMs = 3_000L, endPositionMs = 6_000L)
    waitForIdle()

    assertThat(state.startPositionMs).isEqualTo(3_000L)
    assertThat(state.endPositionMs).isEqualTo(6_000L)
    assertThat(observedIsClipped).isTrue()
    assertThat(compositionCount).isEqualTo(compositionCountWhileClipped)
  }

  @Test
  fun updateClippingRange_coversWholeMedia_sendsUnsetConfiguration() {
    val player = createReadyPlayerWithSingleItem(durationUs = 10_000_000L, isSeekable = true)
    val state = ClippingState(player)
    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)

    state.updateClippingRange(startPositionMs = 0L, endPositionMs = 10_000L)

    assertThat(player.currentMediaItem?.clippingConfiguration)
      .isEqualTo(MediaItem.ClippingConfiguration.UNSET)
  }

  // Verifies fractional-millisecond originalDurationUs (e.g. 10_000_500 us -> 10_000 ms).
  @Test
  fun updateClippingRange_nonZeroStartEndAtDuration_normalizesEnd() {
    val player = createReadyPlayerWithSingleItem(durationUs = 10_000_500L, isSeekable = true)
    val state = ClippingState(player)

    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = state.originalDurationMs)

    assertThat(player.currentMediaItem?.clippingConfiguration)
      .isEqualTo(
        MediaItem.ClippingConfiguration.Builder()
          .setStartPositionMs(2_000L)
          .setEndPositionMs(C.TIME_END_OF_SOURCE)
          .build()
      )
  }

  @Test
  fun updateClippingRange_stateDisabled_doesNotReplaceMediaItem() {
    val disabledPlayers =
      listOf(
        createReadyPlayerPlayingAd(isSeekable = true),
        createReadyPlayerWithMultiPeriodItem(isSeekable = true),
        createReadyPlayerWithSingleItem(durationUs = C.TIME_UNSET, isSeekable = true),
        createReadyPlayerWithSingleItem(durationUs = 10_000_000L, isSeekable = false),
      )
    for (player in disabledPlayers) {
      val state = ClippingState(player)

      state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 5_000L)

      assertThat(state.isEnabled).isFalse()
      assertThat(player.currentMediaItem?.clippingConfiguration)
        .isEqualTo(MediaItem.ClippingConfiguration.UNSET)
    }
  }

  @Test
  fun updateClippingRange_requiredCommandUnavailable_doesNotReplaceMediaItem() {
    val missingCommands =
      listOf(
        Player.COMMAND_CHANGE_MEDIA_ITEMS,
        Player.COMMAND_GET_TIMELINE,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
      )
    for (missingCommand in missingCommands) {
      val player = createReadyPlayerWithSingleItem(durationUs = 10_000_000L, isSeekable = true)
      player.removeCommands(missingCommand)
      val state = ClippingState(player)

      state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)

      player.addCommands(missingCommand)
      assertThat(player.currentMediaItem?.clippingConfiguration)
        .isEqualTo(MediaItem.ClippingConfiguration.UNSET)
    }
  }

  @Test
  fun updateClippingRange_unchangedConfiguration_doesNotReplaceMediaItem() {
    val player = InPlaceClippingPlayer(originalDurationUs = 10_000_000L)
    val state = ClippingState(player)
    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)

    state.updateClippingRange(startPositionMs = 2_000L, endPositionMs = 7_000L)

    assertThat(player.replaceMediaItemsCount).isEqualTo(1)
  }

  @Test
  @SuppressLint("Range") // Deliberately testing invalid values
  fun updateClippingRange_invalidBounds_throws() {
    val state = ClippingState(player = null)

    assertThrows(IllegalArgumentException::class.java) {
      state.updateClippingRange(startPositionMs = -1L, endPositionMs = 5_000L)
    }
    assertThrows(IllegalArgumentException::class.java) {
      state.updateClippingRange(startPositionMs = 5_000L, endPositionMs = 4_000L)
    }
  }

  @Test
  @SuppressLint("Range") // Deliberately testing invalid values
  fun updateClippingRange_negativeStartAndEnd_reportsNegativeStart() {
    val state = ClippingState(player = null)

    val exception =
      assertThrows(IllegalArgumentException::class.java) {
        state.updateClippingRange(startPositionMs = -3L, endPositionMs = -5L)
      }

    assertThat(exception).hasMessageThat().contains("startPositionMs must be non-negative")
  }

  @Test
  fun clearClipping_clippedItem_sendsUnsetConfiguration() {
    val player = createReadyPlayerWithClippingConfiguration(durationUs = 10_000_000L)
    val state = ClippingState(player)

    state.clearClipping()

    assertThat(player.currentMediaItem?.clippingConfiguration)
      .isEqualTo(MediaItem.ClippingConfiguration.UNSET)
  }

  @Test
  fun clearClipping_stateDisabled_sendsUnsetConfiguration() {
    val player = createReadyPlayerWithClippingConfiguration(durationUs = C.TIME_UNSET)
    val state = ClippingState(player)

    state.clearClipping()

    assertThat(state.isEnabled).isFalse()
    assertThat(player.currentMediaItem?.clippingConfiguration)
      .isEqualTo(MediaItem.ClippingConfiguration.UNSET)
  }

  @Test
  fun clearClipping_unclippedItem_doesNotReplaceMediaItem() {
    val player = InPlaceClippingPlayer(originalDurationUs = 10_000_000L)
    val state = ClippingState(player)

    state.clearClipping()

    assertThat(player.replaceMediaItemsCount).isEqualTo(0)
  }

  @Test
  fun clearClipping_requiredCommandUnavailable_doesNotReplaceMediaItem() {
    val missingCommands =
      listOf(
        Player.COMMAND_CHANGE_MEDIA_ITEMS,
        Player.COMMAND_GET_TIMELINE,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
      )
    for (missingCommand in missingCommands) {
      val player = createReadyPlayerWithClippingConfiguration(durationUs = 10_000_000L)
      player.removeCommands(missingCommand)
      val state = ClippingState(player)

      state.clearClipping()

      player.addCommands(missingCommand)
      assertThat(player.currentMediaItem?.clippingConfiguration?.startPositionMs).isEqualTo(2_000L)
    }
  }

  /**
   * Creates a ready player with a single seekable media item whose [MediaItem] requests clipping
   * from 2s.
   */
  private fun createReadyPlayerWithClippingConfiguration(durationUs: Long): FakePlayer {
    val mediaItem =
      MediaItem.Builder()
        .setClippingConfiguration(
          MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2_000L).build()
        )
        .build()
    return FakePlayer(
      playbackState = Player.STATE_READY,
      playlist =
        listOf(
          MediaItemData.Builder("SingleItem")
            .setMediaItem(mediaItem)
            .setDurationUs(durationUs)
            .setIsSeekable(true)
            .build()
        ),
    )
  }

  /** Minimal [SimpleBasePlayer] that applies [MediaItem.ClippingConfiguration] to its timeline. */
  private class InPlaceClippingPlayer(private val originalDurationUs: Long) :
    SimpleBasePlayer(Looper.myLooper()!!) {
    private var currentState: State = buildState(MediaItem.EMPTY)

    /** The number of times the player handled a media item replacement. */
    var replaceMediaItemsCount = 0
      private set

    override fun getState(): State = currentState

    override fun handleReplaceMediaItems(
      fromIndex: Int,
      toIndex: Int,
      mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
      replaceMediaItemsCount++
      currentState = buildState(mediaItems.single())
      invalidateState()
      return Futures.immediateVoidFuture()
    }

    private fun buildState(mediaItem: MediaItem): State {
      val config = mediaItem.clippingConfiguration
      val clipStartUs = config.startPositionUs.coerceIn(0L, originalDurationUs)
      val clipEndUs =
        if (config.endPositionUs == C.TIME_END_OF_SOURCE) {
          originalDurationUs
        } else {
          config.endPositionUs.coerceIn(clipStartUs, originalDurationUs)
        }
      return State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
        .setPlaybackState(STATE_READY)
        .setPlaylist(
          listOf(
            MediaItemData.Builder("SingleItem")
              .setMediaItem(mediaItem)
              .setDurationUs(clipEndUs - clipStartUs)
              .setPositionInFirstPeriodUs(clipStartUs)
              .setIsSeekable(true)
              .setPeriods(
                listOf(
                  PeriodData.Builder("Period")
                    .setDurationUs(clipEndUs)
                    .setOriginalDurationUs(originalDurationUs)
                    .build()
                )
              )
              .build()
          )
        )
        .build()
    }
  }
}
