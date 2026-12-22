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

package androidx.media3.test.utils

import androidx.media3.common.AdPlaybackState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.SimpleBasePlayer.PeriodData
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.shadows.ShadowLooper

/** Unit tests for [FakePlayer]. */
@RunWith(AndroidJUnit4::class)
class FakePlayerTest {

  private val seekablePlaylist = listOf(MediaItemData.Builder("item").setIsSeekable(true).build())

  @Test
  fun setMediaItems_withMultipleDefaultMediaIdItems_setsPlaylist() {
    val player = FakePlayer()
    val firstItem = MediaItem.fromUri("https://example.com/1.mp4")
    val secondItem = MediaItem.fromUri("https://example.com/2.mp4")

    player.setMediaItems(listOf(firstItem, secondItem))

    assertThat(player.mediaItemCount).isEqualTo(2)
    assertThat(player.getMediaItemAt(0)).isEqualTo(firstItem)
    assertThat(player.getMediaItemAt(1)).isEqualTo(secondItem)
  }

  @Test
  fun setMediaItem_withEqualMediaItem_notifiesTimelineChangedAndMediaItemTransition() {
    val player = FakePlayer()
    player.setMediaItem(MediaItem.fromUri("https://example.com/video.mp4"))
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)
    val replacementItem = MediaItem.fromUri("https://example.com/video.mp4")

    player.setMediaItem(replacementItem)

    verify(listener)
      .onTimelineChanged(player.currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
    verify(listener)
      .onMediaItemTransition(replacementItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
  }

  @Test
  fun replaceMediaItem_withMatchingRange_updatesMediaItemInPlacePreservingUidAndPeriodData() {
    val initialItem = MediaItem.fromUri("https://example.com/video.mp4")
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setMediaItem(initialItem)
              .setDurationUs(1_000_000L)
              .build()
          )
      )
    player.setOriginalDuration("item_uid", originalDurationMs = 1_200L)
    player.setPosition(350L)
    val replacementItem =
      initialItem
        .buildUpon()
        .setClippingConfiguration(
          MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(100L)
            .setEndPositionMs(800L)
            .build()
        )
        .build()

    player.replaceMediaItem(0, replacementItem)

    assertThat(player.currentMediaItem).isEqualTo(replacementItem)
    assertThat(player.currentTimeline.getWindow(0, Timeline.Window()).uid).isEqualTo("item_uid")
    assertThat(player.currentTimeline.getPeriod(0, Timeline.Period()).originalDurationUs)
      .isEqualTo(1_200_000L)
    assertThat(player.currentPosition).isEqualTo(350L)
  }

  @Test
  fun setDuration_afterSetMediaItem_updatesDurationByMediaId() {
    val player = FakePlayer()
    player.setMediaItem(MediaItem.Builder().setMediaId("item_id").build())

    player.setDuration("item_id", durationMs = 10_000L)

    assertThat(player.duration).isEqualTo(10_000L)
  }

  @Test
  fun setDuration_afterSetMediaItem_updatesDurationByTimelineUid() {
    val player = FakePlayer()
    player.setMediaItem(MediaItem.fromUri("https://example.com/video.mp4"))
    val uid = player.currentTimeline.getUidOfPeriod(/* periodIndex= */ 0)

    player.setDuration(uid, durationMs = 10_000L)

    assertThat(player.duration).isEqualTo(10_000L)
  }

  @Test
  fun setOriginalDuration_afterSetDuration_isReportedByPeriodAndKeepsDuration() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setMediaItem(MediaItem.Builder().setMediaId("item_id").build())
              .setPositionInFirstPeriodUs(200_000L)
              .setIsPlaceholder(true)
              .build()
          )
      )
    player.setDuration("item_id", durationMs = 800L)

    player.setOriginalDuration("item_id", originalDurationMs = 1_200L)

    val period = player.currentTimeline.getPeriod(/* periodIndex= */ 0, Timeline.Period())
    assertThat(period.originalDurationUs).isEqualTo(1_200_000L)
    assertThat(period.durationUs).isEqualTo(1_000_000L)
    assertThat(period.positionInWindowUs).isEqualTo(-200_000L)
    assertThat(period.isPlaceholder).isTrue()
    assertThat(player.duration).isEqualTo(800L)
  }

  @Test
  fun setDuration_afterSetOriginalDuration_updatesPeriodDurationAndKeepsOriginalDuration() {
    val player =
      FakePlayer(
        playlist =
          listOf(MediaItemData.Builder("item_uid").setPositionInFirstPeriodUs(200_000L).build())
      )
    player.setOriginalDuration("item_uid", originalDurationMs = 1_500L)
    val periodUid = player.currentTimeline.getUidOfPeriod(/* periodIndex= */ 0)

    player.setOriginalDuration(periodUid, originalDurationMs = 1_200L)
    player.setDuration(periodUid, durationMs = 800L)

    val period = player.currentTimeline.getPeriod(/* periodIndex= */ 0, Timeline.Period())
    assertThat(period.durationUs).isEqualTo(1_000_000L)
    assertThat(period.originalDurationUs).isEqualTo(1_200_000L)
    assertThat(player.duration).isEqualTo(800L)
  }

  @Test
  fun setDuration_withMultiplePeriods_throwsIllegalArgumentException() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period_1").build(),
                  PeriodData.Builder("period_2").build(),
                )
              )
              .build()
          )
      )

    assertThrows(IllegalArgumentException::class.java) {
      player.setDuration("item_uid", durationMs = 800L)
    }
  }

  @Test
  fun setOriginalDuration_withMultiplePeriods_throwsIllegalArgumentException() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period_1").build(),
                  PeriodData.Builder("period_2").build(),
                )
              )
              .build()
          )
      )

    assertThrows(IllegalArgumentException::class.java) {
      player.setOriginalDuration("item_uid", originalDurationMs = 1_000L)
    }
  }

  @Test
  fun play_withoutCommandPlayPauseAndThrowWhenCommandUnavailable_throwsIllegalStateException() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_PLAY_PAUSE)

    assertThrows(IllegalStateException::class.java) { player.play() }
  }

  @Test
  fun setMediaItem_withoutCommandSetMediaItem_throwsIllegalStateException() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_SET_MEDIA_ITEM)
    val mediaItem = MediaItem.fromUri("https://example.com/video.mp4")

    assertThrows(IllegalStateException::class.java) { player.setMediaItem(mediaItem) }
  }

  @Test
  fun setMediaItem_withoutCommandChangeMediaItemsAndThrowWhenCommandUnavailable_setsMediaItem() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)
    val mediaItem = MediaItem.fromUri("https://example.com/video.mp4")

    player.setMediaItem(mediaItem)

    assertThat(player.currentMediaItem).isEqualTo(mediaItem)
  }

  @Test
  fun setMediaItems_singleItemWithoutCommandChangeMediaItems_throwsIllegalStateException() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_CHANGE_MEDIA_ITEMS)
    val mediaItems = listOf(MediaItem.fromUri("https://example.com/video.mp4"))

    assertThrows(IllegalStateException::class.java) { player.setMediaItems(mediaItems) }
  }

  @Test
  fun getter_withoutCommandAndThrowWhenCommandUnavailable_throwsIllegalStateException() {
    val player = FakePlayer(playlist = seekablePlaylist, throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_GET_VOLUME, Player.COMMAND_GET_TIMELINE)

    assertThrows(IllegalStateException::class.java) { player.volume }
    assertThrows(IllegalStateException::class.java) { player.currentTimeline }
    assertThat(player.currentMediaItem).isNotNull()
  }

  @Test
  fun internalHelpers_withoutGetCommandsAndThrowWhenCommandUnavailable_succeed() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setIsSeekable(true)
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
        bufferingDelayMs = 0,
        throwWhenCommandUnavailable = true,
      )
    player.removeCommands(Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM)

    player.setTracks(Tracks.EMPTY)
    player.setPositionSupplierDrivenBy(TestCoroutineScheduler())
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0, adPositionMs = 1_000L)
    player.pause()

    assertThat(player.playWhenReady).isFalse()
    assertThrows(IllegalStateException::class.java) { player.currentTimeline }
    assertThrows(IllegalStateException::class.java) { player.currentMediaItem }
  }

  @Test
  fun release_withoutCommandRelease_throwsAndLeavesReleasedFalse() {
    val player = FakePlayer(throwWhenCommandUnavailable = true)
    player.removeCommands(Player.COMMAND_RELEASE)

    assertThrows(IllegalStateException::class.java) { player.release() }
    assertThat(player.released).isFalse()

    player.addCommands(Player.COMMAND_RELEASE)
    player.release()

    assertThat(player.released).isTrue()
  }

  @Test
  fun setAudioAttributes_updatesAudioAttributesAndNotifiesListener() {
    val player = FakePlayer()
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)
    val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build()

    player.setAudioAttributes(audioAttributes, /* handleAudioFocus= */ false)

    assertThat(player.audioAttributes).isEqualTo(audioAttributes)
    verify(listener).onAudioAttributesChanged(audioAttributes)
  }

  @Test
  fun seekTo_whenIdle_keepsIdleStateAndUpdatesPosition() {
    val player = FakePlayer(playlist = seekablePlaylist, bufferingDelayMs = 100)

    player.seekTo(/* positionMs= */ 500L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    assertThat(player.playbackState).isEqualTo(Player.STATE_IDLE)
    assertThat(player.currentPosition).isEqualTo(500L)
  }

  @Test
  fun seekTo_whenReadyWithZeroBufferingDelay_staysReadyAndUpdatesPosition() {
    val player = FakePlayer(playlist = seekablePlaylist, bufferingDelayMs = 0)
    player.prepare()

    player.seekTo(/* positionMs= */ 500L)

    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    assertThat(player.currentPosition).isEqualTo(500L)
  }

  @Test
  fun seekTo_whenReadyWithBufferingDelay_buffersThenTransitionsToReady() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playlist = seekablePlaylist,
        bufferingDelayMs = 100,
      )

    player.seekTo(/* positionMs= */ 500L)

    assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
    assertThat(player.currentPosition).isEqualTo(500L)

    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
  }

  @Test
  fun seekTo_whenEndedWithEmptyTimeline_staysEnded() {
    val player = FakePlayer(playbackState = Player.STATE_ENDED, bufferingDelayMs = 0)

    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 500L)

    assertThat(player.playbackState).isEqualTo(Player.STATE_ENDED)
  }

  @Test
  fun pause_whilePlaying_positionStopsAdvancing() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = seekablePlaylist,
        bufferingDelayMs = 0,
      )
    player.setPosition(300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.pause()
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun setPlaybackState_endedWhilePlaying_positionStopsAdvancing() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = seekablePlaylist,
        bufferingDelayMs = 0,
      )
    player.setPosition(300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.setPlaybackState(Player.STATE_ENDED)
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun setPlaybackSuppressionReason_whilePlaying_positionStopsAdvancing() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = seekablePlaylist,
        bufferingDelayMs = 0,
      )
    player.setPosition(300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.setPlaybackSuppressionReason(
      Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
    )
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun setCurrentAd_whilePlaying_contentPositionStopsAdvancing() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
        bufferingDelayMs = 0,
      )
    player.setPosition(300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.contentPosition).isEqualTo(400L)
  }

  @Test
  fun play_whilePaused_doesNotRestartPositionAdvancing() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = seekablePlaylist,
        bufferingDelayMs = 0,
      )
    player.setPosition(300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
    player.pause()

    player.play()
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  @OptIn(ExperimentalCoroutinesApi::class)
  fun pause_withSchedulerDrivenPositionSupplier_positionStopsAdvancing() {
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist = seekablePlaylist,
        bufferingDelayMs = 0,
      )
    val testScheduler = TestCoroutineScheduler()
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(testScheduler)
    testScheduler.advanceTimeBy(100L)

    player.pause()
    testScheduler.advanceTimeBy(200L)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun setAdPlaybackState_updatesPeriodAndNotifiesSourceUpdate() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setDurationUs(10_000_000L)
              .setPositionInFirstPeriodUs(200_000L)
              .setIsPlaceholder(true)
              .build()
          )
      )
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)

    player.setAdPlaybackState("item_uid", adPlaybackState)

    val period = player.currentTimeline.getPeriod(/* periodIndex= */ 0, Timeline.Period())
    assertThat(period.adPlaybackState).isEqualTo(adPlaybackState)
    assertThat(period.durationUs).isEqualTo(10_200_000L)
    assertThat(period.positionInWindowUs).isEqualTo(-200_000L)
    assertThat(period.isPlaceholder).isTrue()
    verify(listener)
      .onTimelineChanged(player.currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
  }

  @Test
  fun setAdPlaybackState_multiplePeriods_throwsIllegalArgumentException() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            MediaItemData.Builder("item_uid")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period_1").build(),
                  PeriodData.Builder("period_2").build(),
                )
              )
              .build()
          )
      )

    assertThrows(IllegalArgumentException::class.java) {
      player.setAdPlaybackState("item_uid", AdPlaybackState(/* adsId= */ "ads"))
    }
  }

  @Test
  fun setAdPosition_whilePlayingAd_updatesAdPositionAndKeepsContentPosition() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = false,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
      )
    player.setPosition(1_500L)
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)

    player.setAdPosition(2_000L)

    assertThat(player.isPlayingAd).isTrue()
    assertThat(player.currentPosition).isEqualTo(2_000L)
    assertThat(player.contentPosition).isEqualTo(1_500L)
  }

  @Test
  fun setCurrentAd_withAdPositionMs_updatesAdIndicesAndPosition() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L, 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = false,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
      )
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0, adPositionMs = 4_000L)

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 1, adPositionMs = 500L)

    assertThat(player.currentAdGroupIndex).isEqualTo(0)
    assertThat(player.currentAdIndexInAdGroup).isEqualTo(1)
    assertThat(player.currentPosition).isEqualTo(500L)
  }

  @Test
  fun pause_whilePlayingAd_adPositionStopsAdvancing() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
        bufferingDelayMs = 0,
      )
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0, adPositionMs = 300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.pause()
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun setPlaybackState_bufferingWhilePlayingAd_adPositionStopsAdvancing() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist =
          listOf(
            MediaItemData.Builder("item")
              .setPeriods(
                listOf(
                  PeriodData.Builder("period")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build()
          ),
        bufferingDelayMs = 0,
      )
    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0, adPositionMs = 300L)
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

    player.setPlaybackState(Player.STATE_BUFFERING)
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)

    assertThat(player.currentPosition).isEqualTo(400L)
  }

  @Test
  fun builder_setsInitialPropertiesAndAvailableCommands() {
    val trackSelectionParameters =
      TrackSelectionParameters.Builder().setMaxVideoBitrate(500).build()
    val playlist =
      listOf(
        MediaItemData.Builder("item_1").setIsSeekable(true).setDurationUs(10_000_000L).build(),
        MediaItemData.Builder("item_2").setIsSeekable(true).setDurationUs(20_000_000L).build(),
      )

    val player =
      FakePlayer.Builder()
        .setPlaybackState(Player.STATE_READY)
        .setPlayWhenReady(true)
        .setPlaylist(playlist)
        .setPlaybackSpeed(1.5f)
        .setTrackSelectionParameters(trackSelectionParameters)
        .setBufferingDelayMs(0L)
        .setThrowWhenCommandUnavailable(true)
        .build()

    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    assertThat(player.playWhenReady).isTrue()
    assertThat(player.mediaItemCount).isEqualTo(2)
    assertThat(player.duration).isEqualTo(10_000L)
    assertThat(player.playbackParameters).isEqualTo(PlaybackParameters(1.5f))
    assertThat(player.trackSelectionParameters).isEqualTo(trackSelectionParameters)
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isTrue()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isTrue()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)).isFalse()
    player.seekTo(/* positionMs= */ 500L)
    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    assertThrows(IllegalStateException::class.java) { player.seekToPreviousMediaItem() }
  }

  @Test
  fun setCurrentAd_updatesAvailableSeekCommands() {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* ...adGroupTimesUs= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, /* ...adDurationsUs= */ 5_000_000L)
    val player =
      FakePlayer(
        playbackState = Player.STATE_READY,
        playWhenReady = true,
        playlist =
          listOf(
            MediaItemData.Builder("item_0")
              .setIsSeekable(true)
              .setPeriods(
                listOf(
                  PeriodData.Builder("period_0")
                    .setDurationUs(10_000_000L)
                    .setAdPlaybackState(adPlaybackState)
                    .build()
                )
              )
              .build(),
            MediaItemData.Builder("item_1").setIsSeekable(true).setDurationUs(10_000_000L).build(),
          ),
        bufferingDelayMs = 0,
      )
    check(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    check(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0, adPositionMs = 1_000L)

    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isFalse()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isFalse()

    player.setCurrentAd(C.INDEX_UNSET, C.INDEX_UNSET)

    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isTrue()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isTrue()

    player.seekToNext()

    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isTrue()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)).isTrue()
    assertThat(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isFalse()
  }
}
