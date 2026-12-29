/*
 * Copyright (C) 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.exoplayer;

import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.abs;
import static java.lang.Math.max;
import static java.lang.annotation.ElementType.TYPE_USE;

import android.os.Handler;
import android.util.Pair;
import androidx.annotation.IntDef;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.C;
import androidx.media3.common.Player.RepeatMode;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.exoplayer.ExoPlayer.PreloadConfiguration;
import androidx.media3.exoplayer.analytics.AnalyticsCollector;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import com.google.common.collect.ImmutableList;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Holds a queue of media periods, from the currently playing media period at the front to the
 * loading media period at the end of the queue, with methods for controlling loading and updating
 * the queue. Also has a reference to the media period currently being read.
 */
/* package */ final class MediaPeriodQueue {

  /**
   * Initial renderer position offset used for the first item in the queue, in microseconds.
   *
   * <p>Choosing a positive value, larger than any reasonable single media duration, ensures three
   * things:
   *
   * <ul>
   *   <li>Media that accidentally or intentionally starts with small negative timestamps doesn't
   *       send samples with negative timestamps to decoders. This makes rendering more robust as
   *       many decoders are known to have problems with negative timestamps.
   *   <li>Enqueueing media after the initial item with a non-zero start offset (e.g. content after
   *       ad breaks or live streams) is virtually guaranteed to stay in the positive timestamp
   *       range even when seeking back. This prevents renderer resets that are required if the
   *       allowed timestamp range may become negative.
   *   <li>Choosing a large value with zeros at all relevant digits simplifies debugging as the
   *       original timestamp of the media is still visible.
   * </ul>
   */
  public static final long INITIAL_RENDERER_POSITION_OFFSET_US = 1_000_000_000_000L;

  /**
   * Limits the maximum number of periods to buffer ahead of the current playing period. The
   * buffering policy normally prevents buffering too far ahead, but the policy could allow too many
   * small periods to be buffered if the period count were not limited.
   */
  private static final int MAXIMUM_BUFFER_AHEAD_PERIODS = 100;

  /**
   * The maximum acceptable difference between the effective start positions of live streams in
   * playlists to not re-create the period. This happens when forward projecting the start position
   * in a playlist, where subsequent Timeline refresh operations may move the effective start
   * position of the stream. The default value is 5 seconds to account for potential snapping of
   * this start position to chunk boundaries.
   */
  private static final long MAX_EFFECTIVE_START_POSITION_DIFF_WITH_PROJECTION_US =
      5 * C.MICROS_PER_SECOND;

  private final Timeline.Period period;
  private final Timeline.Window window;
  private final AnalyticsCollector analyticsCollector;
  private final HandlerWrapper analyticsCollectorHandler;
  private final MediaPeriodHolder.Factory mediaPeriodHolderFactory;

  private long nextWindowSequenceNumber;
  private @RepeatMode int repeatMode;
  private boolean shuffleModeEnabled;
  private PreloadConfiguration preloadConfiguration;
  private @Nullable MediaPeriodHolder playing;
  private final @Nullable MediaPeriodHolder[] readingPeriods;
  private final @Nullable MediaPeriodHolder[] prewarmingPeriods;
  private @Nullable MediaPeriodHolder loading;
  private @Nullable MediaPeriodHolder preloading;
  private int length;
  private @Nullable Object oldFrontPeriodUid;
  private long oldFrontPeriodWindowSequenceNumber;
  private List<MediaPeriodHolder> preloadPriorityList;

  /**
   * Creates a new media period queue.
   *
   * @param analyticsCollector An {@link AnalyticsCollector} to be informed of queue changes.
   * @param analyticsCollectorHandler The {@link Handler} to call {@link AnalyticsCollector} methods
   *     on.
   * @param mediaPeriodHolderFactory A {@link MediaPeriodHolder.Factory} to create holders.
   * @param preloadConfiguration A {@link PreloadConfiguration} for preloading playlist items.
   * @param rendererCount Number of {@link Renderer renderers} in use by the player.
   */
  public MediaPeriodQueue(
      AnalyticsCollector analyticsCollector,
      HandlerWrapper analyticsCollectorHandler,
      MediaPeriodHolder.Factory mediaPeriodHolderFactory,
      PreloadConfiguration preloadConfiguration,
      int rendererCount) {
    this.analyticsCollector = analyticsCollector;
    this.analyticsCollectorHandler = analyticsCollectorHandler;
    this.mediaPeriodHolderFactory = mediaPeriodHolderFactory;
    this.preloadConfiguration = preloadConfiguration;
    period = new Timeline.Period();
    window = new Timeline.Window();
    preloadPriorityList = new ArrayList<>();
    readingPeriods = new MediaPeriodHolder[rendererCount];
    prewarmingPeriods = new MediaPeriodHolder[rendererCount];
  }

  /**
   * Sets the {@link RepeatMode} and returns whether the repeat mode change has modified the reading
   * or pre-warming media periods. If it has modified the reading period then it is necessary to
   * seek to the current playback position. If it has modified the pre-warming period then it is
   * necessary to reset any pre-warming renderers. A value of {@code 0} is returned if it has
   * neither modified the reading period nor the pre-warming period.
   *
   * @param timeline The current timeline.
   * @param repeatMode The new repeat mode.
   * @return {@link UpdatePeriodQueueResult} with flags denoting if the repeat mode change altered
   *     the current reading or pre-warming media periods.
   */
  public int updateRepeatMode(Timeline timeline, @RepeatMode int repeatMode) {
    this.repeatMode = repeatMode;
    return updateForPlaybackModeChange(timeline);
  }

  /**
   * Sets whether shuffling is enabled and returns whether the shuffle mode change has modified the
   * reading or pre-warming media periods. If it has modified the reading period, then it is
   * necessary to seek to the current playback position. If it has modified the pre-warming period
   * then it is necessary to reset any pre-warming renderers. A value of {@code 0} is returned if it
   * has neither modified the reading period nor the pre-warming period.
   *
   * @param timeline The current timeline.
   * @param shuffleModeEnabled Whether shuffling mode is enabled.
   * @return {@link UpdatePeriodQueueResult} with flags denoting if the shuffle mode change altered
   *     the current reading or pre-warming media periods.
   */
  public @UpdatePeriodQueueResult int updateShuffleModeEnabled(
      Timeline timeline, boolean shuffleModeEnabled) {
    this.shuffleModeEnabled = shuffleModeEnabled;
    return updateForPlaybackModeChange(timeline);
  }

  /**
   * Updates the preload configuration.
   *
   * @param timeline The current timeline.
   * @param preloadConfiguration The new preload configuration.
   */
  public void updatePreloadConfiguration(
      Timeline timeline, PreloadConfiguration preloadConfiguration) {
    this.preloadConfiguration = preloadConfiguration;
    invalidatePreloadPool(timeline);
  }

  /** Returns whether {@code mediaPeriod} is the current loading media period. */
  public boolean isLoading(MediaPeriod mediaPeriod) {
    return loading != null && loading.mediaPeriod.equals(mediaPeriod);
  }

  /** Returns whether {@code mediaPeriod} is the current preloading media period. */
  public boolean isPreloading(MediaPeriod mediaPeriod) {
    return preloading != null && preloading.mediaPeriod.equals(mediaPeriod);
  }

  /**
   * If there is a loading period, reevaluates its buffer.
   *
   * @param rendererPositionUs The current renderer position.
   */
  public void reevaluateBuffer(long rendererPositionUs) {
    if (loading != null) {
      loading.reevaluateBuffer(rendererPositionUs);
    }
  }

  /** Returns whether a new loading media period should be enqueued, if available. */
  public boolean shouldLoadNextMediaPeriod() {
    return loading == null
        || (!loading.info.isFinal
            && loading.isFullyBuffered()
            && loading.info.durationUs != C.TIME_UNSET
            && length < MAXIMUM_BUFFER_AHEAD_PERIODS);
  }

  /**
   * Returns the {@link MediaPeriodInfo} for the next media period to load.
   *
   * @param rendererPositionUs The current renderer position.
   * @param playbackInfo The current playback information.
   * @return The {@link MediaPeriodInfo} for the next media period to load, or {@code null} if not
   *     yet known.
   */
  public @Nullable MediaPeriodInfo getNextMediaPeriodInfo(
      long rendererPositionUs, PlaybackInfo playbackInfo) {
    return loading == null
        ? getFirstMediaPeriodInfo(playbackInfo)
        : getFollowingMediaPeriodInfo(playbackInfo.timeline, loading, rendererPositionUs);
  }

  /**
   * Enqueues a new media period holder based on the specified information as the new loading media
   * period, and returns it.
   *
   * @param info Information used to identify this media period in its timeline period.
   */
  public MediaPeriodHolder enqueueNextMediaPeriodHolder(MediaPeriodInfo info) {
    long rendererPositionOffsetUs =
        loading == null
            ? INITIAL_RENDERER_POSITION_OFFSET_US
            : (loading.getRendererOffset() + loading.info.durationUs - info.startPositionUs);
    @Nullable MediaPeriodHolder newPeriodHolder = removePreloadedMediaPeriodHolder(info);
    if (newPeriodHolder == null) {
      newPeriodHolder = mediaPeriodHolderFactory.create(info, rendererPositionOffsetUs);
    } else {
      newPeriodHolder.info = info;
      newPeriodHolder.setRendererOffset(rendererPositionOffsetUs);
    }
    if (loading != null) {
      loading.setNext(newPeriodHolder);
    } else {
      playing = newPeriodHolder;
      Arrays.fill(readingPeriods, newPeriodHolder);
      Arrays.fill(prewarmingPeriods, newPeriodHolder);
    }
    oldFrontPeriodUid = null;
    loading = newPeriodHolder;
    length++;
    notifyQueueUpdate();
    return newPeriodHolder;
  }

  /** Invalidates the preload pool. */
  public void invalidatePreloadPool(Timeline timeline) {
    if (preloadConfiguration.targetPreloadDurationUs == C.TIME_UNSET || loading == null) {
      releasePreloadPool();
      return;
    }
    MediaPeriodHolder loading = this.loading;
    List<MediaPeriodHolder> newPreloadPriorityList = new ArrayList<>();
    Pair<Object, Long> defaultPositionOfNextWindow =
        getDefaultPeriodPositionOfNextWindow(timeline, loading.info.id.periodUid);
    if (defaultPositionOfNextWindow != null
        && !timeline
            .getWindow(
                timeline.getPeriodByUid(defaultPositionOfNextWindow.first, period).windowIndex,
                window)
            .isLive()) {
      long windowSequenceNumber =
          resolvePeriodUidToWindowSequenceNumberInPreloadPeriods(defaultPositionOfNextWindow.first);
      if (windowSequenceNumber == C.INDEX_UNSET) {
        windowSequenceNumber = nextWindowSequenceNumber++;
      }
      @Nullable MediaPeriodInfo nextInfo =
          getMediaPeriodInfoForPeriodPosition(
              timeline,
              defaultPositionOfNextWindow.first,
              defaultPositionOfNextWindow.second,
              windowSequenceNumber);
      @Nullable MediaPeriodHolder nextMediaPeriodHolder =
          removePreloadedMediaPeriodHolder(nextInfo);
      if (nextMediaPeriodHolder == null) {
        // The holder's renderer position offset may be different and is reset when enqueuing.
        long rendererPositionOffsetUs =
            loading.getRendererOffset() + loading.info.durationUs - nextInfo.startPositionUs;
        nextMediaPeriodHolder = mediaPeriodHolderFactory.create(nextInfo, rendererPositionOffsetUs);
      }
      newPreloadPriorityList.add(nextMediaPeriodHolder);
    }
    releaseAndResetPreloadPriorityList(newPreloadPriorityList);
  }

  /** Returns whether any period in the preload pool has started preparing. */
  public boolean hasStartedPreloading() {
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      if (preloadPriorityList.get(i).prepareCalled) {
        return true;
      }
    }
    return false;
  }

  /** Removes all periods from the preload pool and releases them. */
  public void releasePreloadPool() {
    if (!preloadPriorityList.isEmpty()) {
      releaseAndResetPreloadPriorityList(new ArrayList<>());
    }
  }

  private @Nullable MediaPeriodHolder removePreloadedMediaPeriodHolder(MediaPeriodInfo info) {
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      MediaPeriodHolder mediaPeriodHolder = preloadPriorityList.get(i);
      if (mediaPeriodHolder.canBeUsedForMediaPeriodInfo(info)) {
        return preloadPriorityList.remove(i);
      }
    }
    return null;
  }

  private void releaseAndResetPreloadPriorityList(List<MediaPeriodHolder> newPriorityList) {
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      preloadPriorityList.get(i).release();
    }
    preloadPriorityList = newPriorityList;
    preloading = null;
    maybeUpdatePreloadMediaPeriodHolder();
  }

  private MediaPeriodInfo getMediaPeriodInfoForPeriodPosition(
      Timeline timeline, Object periodUid, long positionUs, long windowSequenceNumber) {
    MediaPeriodId mediaPeriodId =
        resolveMediaPeriodIdForAds(
            timeline, periodUid, positionUs, windowSequenceNumber, window, period);
    return mediaPeriodId.isAd()
        ? getMediaPeriodInfoForAd(
            timeline,
            mediaPeriodId.periodUid,
            mediaPeriodId.adGroupIndex,
            mediaPeriodId.adIndexInAdGroup,
            /* contentPositionUs= */ positionUs,
            mediaPeriodId.windowSequenceNumber)
        : getMediaPeriodInfoForContent(
            timeline,
            mediaPeriodId.periodUid,
            /* startPositionUs= */ positionUs,
            /* liveStreamStartPositionProjectionUs= */ C.TIME_UNSET,
            /* requestedContentPositionUs= */ C.TIME_UNSET,
            mediaPeriodId.windowSequenceNumber);
  }

  private @Nullable Pair<Object, Long> getDefaultPeriodPositionOfNextWindow(
      Timeline timeline, Object periodUid) {
    int nextWindowIndex =
        timeline.getNextWindowIndex(
            timeline.getPeriodByUid(periodUid, period).windowIndex, repeatMode, shuffleModeEnabled);
    return nextWindowIndex != C.INDEX_UNSET
        ? timeline.getPeriodPositionUs(
            window, period, nextWindowIndex, /* windowPositionUs= */ C.TIME_UNSET)
        : null;
  }

  /**
   * Returns the loading period holder which is at the end of the queue, or null if the queue is
   * empty.
   */
  public @Nullable MediaPeriodHolder getLoadingPeriod() {
    return loading;
  }

  /** Returns the preloading period holder, or null if there is no preloading period. */
  public @Nullable MediaPeriodHolder getPreloadingPeriod() {
    return preloading;
  }

  /**
   * Returns the playing period holder which is at the front of the queue, or null if the queue is
   * empty.
   */
  public @Nullable MediaPeriodHolder getPlayingPeriod() {
    return playing;
  }

  /** Returns the reading period holder, or null if the queue is empty. */
  public @Nullable MediaPeriodHolder getReadingPeriod(int index) {
    return readingPeriods[index];
  }

  /** Returns the earliest reading period holder in the queue, or null if the queue is empty. */
  public @Nullable MediaPeriodHolder getEarliestReadingPeriod() {
    MediaPeriodHolder periodHolder = playing;
    while (periodHolder != null) {
      for (MediaPeriodHolder readingPeriod : readingPeriods) {
        if (periodHolder.equals(readingPeriod)) {
          return periodHolder;
        }
      }
      periodHolder = periodHolder.getNext();
    }
    return periodHolder;
  }

  /** Returns the latest reading period holder in the queue, or null if the queue is empty. */
  public @Nullable MediaPeriodHolder getLatestReadingPeriod() {
    if (readingPeriods.length == 0) {
      return null;
    }
    MediaPeriodHolder periodHolder = playing;
    MediaPeriodHolder latestReadingPeriod = readingPeriods[0];
    while (periodHolder != null) {
      for (MediaPeriodHolder readingPeriod : readingPeriods) {
        if (periodHolder.equals(readingPeriod)) {
          latestReadingPeriod = periodHolder;
          break;
        }
      }
      periodHolder = periodHolder.getNext();
    }
    return latestReadingPeriod;
  }

  /** Returns the prewarming period holder, or null if the queue is empty. */
  public @Nullable MediaPeriodHolder getPrewarmingPeriod(int index) {
    return prewarmingPeriods[index];
  }

  /** Returns the earliest prewarming period holder in the queue, or null if the queue is empty. */
  public @Nullable MediaPeriodHolder getEarliestPrewarmingPeriod() {
    MediaPeriodHolder periodHolder = playing;
    while (periodHolder != null) {
      for (MediaPeriodHolder prewarmingPeriod : prewarmingPeriods) {
        if (periodHolder.equals(prewarmingPeriod)) {
          return periodHolder;
        }
      }
      periodHolder = periodHolder.getNext();
    }
    return periodHolder;
  }

  /**
   * Continues reading from the next period holder in the queue.
   *
   * @return The updated reading period holder.
   */
  public MediaPeriodHolder advanceReadingPeriod() {
    for (int i = 0; i < readingPeriods.length; i++) {
      MediaPeriodHolder unused = advanceReadingPeriod(i);
    }
    return checkNotNull(readingPeriods[0]);
  }

  /**
   * Continues reading from the next period holder in the queue.
   *
   * @return The updated reading period holder.
   */
  public MediaPeriodHolder advanceReadingPeriod(int index) {
    if (Objects.equals(prewarmingPeriods[index], readingPeriods[index])) {
      prewarmingPeriods[index] = checkNotNull(readingPeriods[index]).getNext();
    }
    readingPeriods[index] = checkNotNull(readingPeriods[index]).getNext();
    notifyQueueUpdate();
    return checkNotNull(readingPeriods[index]);
  }

  /** Continues pre-warming from the next period holder in the queue. */
  public void advancePrewarmingPeriod() {
    for (int i = 0; i < prewarmingPeriods.length; i++) {
      advancePrewarmingPeriod(i);
    }
  }

  /** Continues pre-warming from the next period holder in the queue. */
  public void advancePrewarmingPeriod(int index) {
    prewarmingPeriods[index] = checkNotNull(prewarmingPeriods[index]).getNext();
    notifyQueueUpdate();
  }

  /**
   * Dequeues the playing period holder from the front of the queue and advances the playing period
   * holder to be the next item in the queue.
   *
   * @return The updated playing period holder, or null if the queue is or becomes empty.
   */
  public @Nullable MediaPeriodHolder advancePlayingPeriod() {
    if (playing == null) {
      return null;
    }
    updateReadingMatchingPlayingPeriod();
    updatePrewarmingMatchingPlayingPeriod();
    checkNotNull(playing);
    playing.release();
    length--;
    if (length == 0) {
      loading = null;
      oldFrontPeriodUid = playing.uid;
      oldFrontPeriodWindowSequenceNumber = playing.info.id.windowSequenceNumber;
    }
    playing = playing.getNext();
    notifyQueueUpdate();
    return playing;
  }

  private void updateReadingMatchingPlayingPeriod() {
    checkNotNull(playing);
    for (int i = 0; i < readingPeriods.length; i++) {
      if (playing.equals(readingPeriods[i])) {
        readingPeriods[i] = playing.getNext();
      }
    }
  }

  private void updatePrewarmingMatchingPlayingPeriod() {
    checkNotNull(playing);
    for (int i = 0; i < prewarmingPeriods.length; i++) {
      if (playing.equals(prewarmingPeriods[i])) {
        prewarmingPeriods[i] = playing.getNext();
      }
    }
  }

  /**
   * Removes all period holders after the given period holder.
   *
   * <p>This process may remove the currently reading period holder. If that is the case, the
   * reading period holder is set to be the same as the playing period holder at the front of the
   * queue.
   *
   * <p>This process may remove the currently pre-warming period holder. If that is the case, the
   * pre-warming period holder is set to be the same as the reading period holder.
   *
   * <p>A value of {@code 0} is returned if the process has neither removed the reading period nor
   * the pre-warming period.
   *
   * @param mediaPeriodHolder The media period holder that shall be the new end of the queue.
   * @return {@link UpdatePeriodQueueResult} with flags denoting if the reading or pre-warming
   *     periods were removed.
   */
  public int removeAfter(MediaPeriodHolder mediaPeriodHolder) {
    checkNotNull(mediaPeriodHolder);
    if (mediaPeriodHolder.equals(loading)) {
      return 0;
    }
    int removedResult = 0;
    loading = mediaPeriodHolder;
    while (mediaPeriodHolder.getNext() != null) {
      mediaPeriodHolder = checkNotNull(mediaPeriodHolder.getNext());
      for (int i = 0; i < readingPeriods.length; i++) {
        if (mediaPeriodHolder.equals(readingPeriods[i])) {
          readingPeriods[i] = loading;
          prewarmingPeriods[i] = loading;
          removedResult |= UPDATE_PERIOD_QUEUE_ALTERED_READING_PERIOD;
          removedResult |= UPDATE_PERIOD_QUEUE_ALTERED_PREWARMING_PERIOD;
        }
      }
      for (int i = 0; i < prewarmingPeriods.length; i++) {
        if (mediaPeriodHolder.equals(prewarmingPeriods[i])) {
          prewarmingPeriods[i] = readingPeriods[i];
          removedResult |= UPDATE_PERIOD_QUEUE_ALTERED_PREWARMING_PERIOD;
        }
      }
      mediaPeriodHolder.release();
      length--;
    }
    checkNotNull(loading).setNext(null);
    notifyQueueUpdate();
    return removedResult;
  }

  /**
   * Sets the preloading period to the next period in the queue to preload or to null, if all
   * periods in the preload pool are fully loaded.
   */
  public void maybeUpdatePreloadMediaPeriodHolder() {
    if (preloading != null && !preloading.isFullyPreloaded()) {
      return;
    }
    preloading = null;
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      MediaPeriodHolder mediaPeriodHolder = preloadPriorityList.get(i);
      if (!mediaPeriodHolder.isFullyPreloaded()) {
        preloading = mediaPeriodHolder;
        break;
      }
    }
  }

  public @Nullable MediaPeriodHolder getPreloadHolderByMediaPeriod(MediaPeriod mediaPeriod) {
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      MediaPeriodHolder mediaPeriodHolder = preloadPriorityList.get(i);
      if (mediaPeriodHolder.mediaPeriod.equals(mediaPeriod)) {
        return mediaPeriodHolder;
      }
    }
    return null;
  }

  /** Clears the queue. */
  public void clear() {
    if (length == 0) {
      return;
    }
    MediaPeriodHolder front = checkNotNull(playing);
    oldFrontPeriodUid = front.uid;
    oldFrontPeriodWindowSequenceNumber = front.info.id.windowSequenceNumber;
    while (front != null) {
      front.release();
      front = front.getNext();
    }
    playing = null;
    loading = null;
    Arrays.fill(readingPeriods, null);
    Arrays.fill(prewarmingPeriods, null);
    length = 0;
    notifyQueueUpdate();
  }

  /**
   * Updates media periods in the queue to take into account the latest timeline, and returns
   * whether the timeline change has modified the current reading or pre-warming periods. The method
   * returns {@code 0} if all changes have been handled and the reading/pre-warming periods have not
   * been affected. If the reading period has been affected, then it is necessary to seek to the
   * current playback position. If the pre-warming period has been affected, then it is necessary to
   * reset any pre-warming renderers. The method assumes that the first media period in the queue is
   * still consistent with the new timeline.
   *
   * @param timeline The new timeline.
   * @param rendererPositionUs The current renderer position in microseconds.
   * @param rendererReadingPositionsUs The positions up to which the renderers have read to in their
   *     current reading media period in microseconds, or {@link C#TIME_END_OF_SOURCE} if they have
   *     read to the end.
   * @param rendererPrewarmingPositionsUs The positions up to which the renderers have read to in
   *     their current pre-warming media period in microseconds, or {@link C#TIME_END_OF_SOURCE} if
   *     they have read to the end.
   * @return {@link UpdatePeriodQueueResult} denoting whether the timeline change has modified the
   *     reading or pre-warming media periods.
   */
  public @MediaPeriodQueue.UpdatePeriodQueueResult int updateQueuedPeriods(
      Timeline timeline,
      long rendererPositionUs,
      long[] rendererReadingPositionsUs,
      long[] rendererPrewarmingPositionsUs) {
    // TODO: Merge this into setTimeline so that the queue gets updated as soon as the new timeline
    // is set, once all cases handled by ExoPlayerImplInternal.handleMediaSourceListInfoRefreshed
    // can be handled here.
    MediaPeriodHolder previousPeriodHolder = null;
    MediaPeriodHolder periodHolder = playing;
    while (periodHolder != null) {
      MediaPeriodInfo oldPeriodInfo = periodHolder.info;

      // Get period info based on new timeline.
      MediaPeriodInfo newPeriodInfo;
      if (previousPeriodHolder == null) {
        // The id and start position of the first period have already been verified by
        // ExoPlayerImplInternal.handleMediaSourceListInfoRefreshed. Just update duration,
        // isLastInTimeline and isLastInPeriod flags.
        newPeriodInfo = getUpdatedMediaPeriodInfo(timeline, oldPeriodInfo);
      } else {
        newPeriodInfo =
            getFollowingMediaPeriodInfo(timeline, previousPeriodHolder, rendererPositionUs);
        if (newPeriodInfo == null || !canKeepMediaPeriodHolder(oldPeriodInfo, newPeriodInfo)) {
          // We've loaded a next media period that is not in the new timeline
          // or the new media period has a different id or start position.
          return removeAfter(previousPeriodHolder);
        } else if (oldPeriodInfo.startPositionUs != newPeriodInfo.startPositionUs) {
          // If we can keep it, but the calculated start position changed, update back to the
          // previous value to ensure it matches the actual data being loaded.
          newPeriodInfo =
              newPeriodInfo.copyWithStartPositionUs(
                  oldPeriodInfo.startPositionUs, oldPeriodInfo.liveStreamStartPositionProjectionUs);
        }
      }

      // Use the new period info, but keep the old requested content position to avoid overriding it
      // by the default content position generated in getFollowingMediaPeriodInfo.
      periodHolder.info =
          newPeriodInfo.copyWithRequestedContentPositionUs(
              oldPeriodInfo.requestedContentPositionUs);

      if (oldPeriodInfo.durationUs != newPeriodInfo.durationUs) {
        // Check whether we've read beyond the new duration.
        long newDurationInRendererTime =
            newPeriodInfo.durationUs == C.TIME_UNSET
                ? Long.MAX_VALUE
                : periodHolder.toRendererTime(newPeriodInfo.durationUs);
        // Determine if any stream has over-read the boundary. Seamless transitions are exempt.
        boolean isReadingAndReadBeyondNewDuration =
            !periodHolder.info.isFollowedByTransitionToSameStream
                && hasAnyRendererReadBeyondDuration(
                    readingPeriods,
                    rendererReadingPositionsUs,
                    periodHolder,
                    newDurationInRendererTime);

        boolean isPrewarmingAndReadBeyondNewDuration =
            hasAnyRendererReadBeyondDuration(
                prewarmingPeriods,
                rendererPrewarmingPositionsUs,
                periodHolder,
                newDurationInRendererTime);
        // Remove all subsequent periods.
        @MediaPeriodQueue.UpdatePeriodQueueResult int removeAfterResult = removeAfter(periodHolder);
        if (removeAfterResult != 0) {
          return removeAfterResult;
        }
        int result = 0;
        if (isReadingAndReadBeyondNewDuration
            && (oldPeriodInfo.durationUs != C.TIME_UNSET
                || oldPeriodInfo.id.nextAdGroupIndex != C.INDEX_UNSET)) {
          // Duration changes from unset to set are usually acceptable, unless they involve a
          // post-roll ad whose position was previously unknown (e.g., at the end of a live stream).
          result |= UPDATE_PERIOD_QUEUE_ALTERED_READING_PERIOD;
        }
        if (isPrewarmingAndReadBeyondNewDuration) {
          result |= UPDATE_PERIOD_QUEUE_ALTERED_PREWARMING_PERIOD;
        }
        return result;
      }

      previousPeriodHolder = periodHolder;
      periodHolder = periodHolder.getNext();
    }
    return 0;
  }

  /**
   * Returns whether any renderer has progressed beyond the duration of the specified media period.
   */
  private boolean hasAnyRendererReadBeyondDuration(
      @Nullable MediaPeriodHolder[] rendererPeriods,
      long[] positionsUs,
      MediaPeriodHolder periodHolder,
      long durationInRendererTime) {
    for (int i = 0; i < rendererPeriods.length; i++) {
      MediaPeriodHolder rendererPeriod = rendererPeriods[i];
      if (rendererPeriod == null) {
        continue;
      }
      // A renderer is "beyond" if it moved to a later period or reached the boundary of this one.
      if (isPeriodAfter(rendererPeriod, periodHolder)
          || (rendererPeriod.equals(periodHolder)
              && (positionsUs[i] == C.TIME_END_OF_SOURCE
                  || positionsUs[i] >= durationInRendererTime))) {
        return true;
      }
    }
    return false;
  }

  /** Returns whether {@code current} follows {@code target} in the queue. */
  private boolean isPeriodAfter(MediaPeriodHolder current, MediaPeriodHolder target) {
    MediaPeriodHolder next = target.getNext();
    while (next != null) {
      if (next.equals(current)) {
        return true;
      }
      next = next.getNext();
    }
    return false;
  }

  /**
   * Returns new media period info based on specified {@code mediaPeriodInfo} but taking into
   * account the current timeline. This method must only be called if the period is still part of
   * the current timeline.
   *
   * @param timeline The current timeline used to update the media period.
   * @param info Media period info for a media period based on an old timeline.
   * @return The updated media period info for the current timeline.
   */
  public MediaPeriodInfo getUpdatedMediaPeriodInfo(Timeline timeline, MediaPeriodInfo info) {
    MediaPeriodId id = info.id;
    boolean isLastInPeriod = isLastInPeriod(id);
    boolean isLastInWindow = isLastInWindow(timeline, id);
    boolean isLastInTimeline = isLastInTimeline(timeline, id, isLastInPeriod);
    long durationUs = getMediaPeriodDuration(timeline, info.id);
    timeline.getPeriodByUid(info.id.periodUid, period);
    boolean isFollowedByTransitionToSameStream =
        id.isAd()
            ? period.isServerSideInsertedAdGroup(id.adGroupIndex)
            : (id.nextAdGroupIndex != C.INDEX_UNSET
                && period.isServerSideInsertedAdGroup(id.nextAdGroupIndex)
                && !period.isLivePostrollPlaceholder(id.nextAdGroupIndex));
    return new MediaPeriodInfo(
        id,
        info.startPositionUs,
        info.liveStreamStartPositionProjectionUs,
        info.requestedContentPositionUs,
        durationUs,
        isFollowedByTransitionToSameStream,
        isLastInPeriod,
        isLastInWindow,
        /* isFinal= */ isLastInTimeline);
  }

  /**
   * Resolves the specified timeline period and position to a {@link MediaPeriodId} that should be
   * played, returning an identifier for an ad group if one needs to be played before the specified
   * position, or an identifier for a content media period if not.
   *
   * @param timeline The timeline the period is part of.
   * @param periodUid The uid of the timeline period to play.
   * @param positionUs The next content position in the period to play.
   * @return The identifier for the first media period to play, taking into account unplayed ads.
   */
  public MediaPeriodId resolveMediaPeriodIdForAds(
      Timeline timeline, Object periodUid, long positionUs) {
    long windowSequenceNumber =
        resolvePeriodUidToWindowSequenceNumber(timeline, periodUid, /* currentPeriodId= */ null);
    return resolveMediaPeriodIdForAds(
        timeline, periodUid, positionUs, windowSequenceNumber, window, period);
  }

  /**
   * Resolves the specified timeline period and position to a {@link MediaPeriodId} that should be
   * played, returning an identifier for an ad group if one needs to be played before the specified
   * position, or an identifier for a content media period if not.
   *
   * @param timeline The timeline the period is part of.
   * @param periodUid The uid of the timeline period to play.
   * @param positionUs The next content position in the period to play.
   * @param windowSequenceNumber The sequence number of the window in the buffered sequence of
   *     windows this period is part of.
   * @param window A scratch {@link Window}.
   * @param period A scratch {@link Period}.
   * @return The identifier for the first media period to play, taking into account unplayed ads.
   */
  private static MediaPeriodId resolveMediaPeriodIdForAds(
      Timeline timeline,
      Object periodUid,
      long positionUs,
      long windowSequenceNumber,
      Window window,
      Period period) {
    timeline.getPeriodByUid(periodUid, period);
    timeline.getWindow(period.windowIndex, window);
    // Skip ignorable server side inserted ad periods.
    for (int periodIndex = timeline.getIndexOfPeriod(periodUid);
        isSkippableAdPeriod(period) && periodIndex <= window.lastPeriodIndex;
        periodIndex++) {
      timeline.getPeriod(periodIndex, period, /* setIds= */ true);
      periodUid = checkNotNull(period.uid);
    }
    timeline.getPeriodByUid(periodUid, period);
    int adGroupIndex = period.getAdGroupIndexForPositionUs(positionUs);
    if (adGroupIndex == C.INDEX_UNSET) {
      int nextAdGroupIndex = period.getAdGroupIndexAfterPositionUs(positionUs);
      return new MediaPeriodId(periodUid, windowSequenceNumber, nextAdGroupIndex);
    } else {
      int adIndexInAdGroup = period.getFirstAdIndexToPlay(adGroupIndex);
      return new MediaPeriodId(periodUid, adGroupIndex, adIndexInAdGroup, windowSequenceNumber);
    }
  }

  private static boolean isSkippableAdPeriod(Timeline.Period period) {
    int adGroupCount = period.getAdGroupCount();
    int effectiveAdGroupCount = adGroupCount - period.getRemovedAdGroupCount();
    if (effectiveAdGroupCount == 0
        || (effectiveAdGroupCount == 1 && period.isLivePostrollPlaceholder(adGroupCount - 1))
        || !period.isServerSideInsertedAdGroup(period.getRemovedAdGroupCount())
        || period.getAdGroupIndexForPositionUs(0L) != C.INDEX_UNSET) {
      return false;
    }
    if (period.durationUs == 0) {
      return true;
    }
    long contentResumeOffsetUs = 0;
    int lastIndexInclusive =
        adGroupCount - (period.isLivePostrollPlaceholder(adGroupCount - 1) ? 2 : 1);
    for (int i = 0; i <= lastIndexInclusive; i++) {
      contentResumeOffsetUs += period.getContentResumeOffsetUs(/* adGroupIndex= */ i);
    }
    return period.durationUs <= contentResumeOffsetUs;
  }

  /**
   * Resolves the specified timeline period and position to a {@link MediaPeriodId} that should be
   * played after a period position change, returning an identifier for an ad group if one needs to
   * be played before the specified position, or an identifier for a content media period if not.
   *
   * @param playbackInfo The current playback information.
   * @param timeline The timeline the period is part of.
   * @param periodUid The uid of the timeline period to play.
   * @param positionUs The next content position in the period to play.
   * @param enforceAdPlayback Whether to enforce playback of ads before {@code positionUs}.
   * @param transitionsFromPlaceholderPeriod Whether the previous period was a placeholder.
   * @return The identifier for the first media period to play, taking into account unplayed ads.
   */
  public MediaPeriodId resolveMediaPeriodIdForAdsAfterPeriodPositionChange(
      PlaybackInfo playbackInfo,
      Timeline timeline,
      Object periodUid,
      long positionUs,
      boolean enforceAdPlayback,
      boolean transitionsFromPlaceholderPeriod) {
    long windowSequenceNumber =
        resolvePeriodUidToWindowSequenceNumber(timeline, periodUid, playbackInfo.periodId);
    Object periodUidToPlay = periodUid;
    if (!enforceAdPlayback && !transitionsFromPlaceholderPeriod) {
      MediaPeriodId oldPeriodId = playbackInfo.periodId;
      if (oldPeriodId.isAd()) {
        // Ad playback not enforced. Check whether we are still playing in the same ad group.
        MediaPeriodId resolvedPeriodId =
            resolveMediaPeriodIdForAds(
                timeline, periodUidToPlay, positionUs, windowSequenceNumber, window, period);
        if (resolvedPeriodId.isAd()
            && oldPeriodId.periodUid.equals(resolvedPeriodId.periodUid)
            && oldPeriodId.windowSequenceNumber == resolvedPeriodId.windowSequenceNumber
            && oldPeriodId.adGroupIndex == resolvedPeriodId.adGroupIndex) {
          int nextAdIndexInAdGroup =
              period.getNextAdIndexToPlay(
                  oldPeriodId.adGroupIndex,
                  /* lastPlayedAdIndex= */ oldPeriodId.adIndexInAdGroup - 1);
          int adCountInAdGroup = period.getAdCountInAdGroup(oldPeriodId.adGroupIndex);
          if (adCountInAdGroup == C.LENGTH_UNSET || nextAdIndexInAdGroup < adCountInAdGroup) {
            // Keep playing the current ad or advance to the next unplayed ad in the same ad group.
            return nextAdIndexInAdGroup == oldPeriodId.adIndexInAdGroup
                ? oldPeriodId
                : new MediaPeriodId(
                    oldPeriodId.periodUid,
                    oldPeriodId.adGroupIndex,
                    nextAdIndexInAdGroup,
                    oldPeriodId.windowSequenceNumber);
          }
        }
      }
      // If not enforced, we only make sure windowSequenceNumber and nextAdGroupIndex are correct.
      timeline.getPeriodByUid(periodUid, period);
      int nextAdGroupIndex = period.getAdGroupIndexAfterPositionUs(positionUs);
      return new MediaPeriodId(periodUid, windowSequenceNumber, nextAdGroupIndex);
    }
    // Check for preceding ad periods in multi-period window.
    timeline.getPeriodByUid(periodUid, period);
    timeline.getWindow(period.windowIndex, window);
    boolean seenAdPeriod = false;
    for (int i = timeline.getIndexOfPeriod(periodUid); i >= window.firstPeriodIndex; i--) {
      timeline.getPeriod(/* periodIndex= */ i, period, /* setIds= */ true);
      boolean isAdPeriod = period.getAdGroupCount() > 0;
      seenAdPeriod |= isAdPeriod;
      if (period.getAdGroupIndexForPositionUs(period.durationUs) != C.INDEX_UNSET) {
        // Roll forward to preceding un-played ad period.
        periodUidToPlay = checkNotNull(period.uid);
      }
      if (seenAdPeriod && (!isAdPeriod || period.durationUs != 0)) {
        // Stop for any periods except un-played ads with no content.
        break;
      }
    }
    // Find ad at or before the position.
    MediaPeriodId mediaPeriodId =
        resolveMediaPeriodIdForAds(
            timeline, periodUidToPlay, positionUs, windowSequenceNumber, window, period);
    if (mediaPeriodId.adGroupIndex != C.INDEX_UNSET && !enforceAdPlayback) {
      // If not enforced and transitioning from the placeholder, an exact match of the position to
      // the ad group start is still played (preroll or an ad at startPositionUs > 0).
      timeline.getPeriodByUid(mediaPeriodId.periodUid, period);
      if (period.adPlaybackState.getAdGroup(mediaPeriodId.adGroupIndex).timeUs != positionUs) {
        int nextAdGroupIndex = period.getAdGroupIndexAfterPositionUs(positionUs);
        return new MediaPeriodId(
            mediaPeriodId.periodUid, mediaPeriodId.windowSequenceNumber, nextAdGroupIndex);
      }
    }
    return mediaPeriodId;
  }

  // Internal methods.

  private void notifyQueueUpdate() {
    ImmutableList.Builder<MediaPeriodId> builder = ImmutableList.builder();
    @Nullable MediaPeriodHolder period = playing;
    while (period != null) {
      builder.add(period.info.id);
      period = period.getNext();
    }
    // TODO: Update analytics post to provide correct info on current reading period state
    @Nullable MediaPeriodId readingPeriodId =
        (readingPeriods.length == 0 || readingPeriods[0] == null)
            ? null
            : readingPeriods[0].info.id;
    analyticsCollectorHandler.post(
        () -> analyticsCollector.updateMediaPeriodQueueInfo(builder.build(), readingPeriodId));
  }

  /**
   * Resolves the specified period uid to a corresponding window sequence number. Either by reusing
   * the window sequence number of an existing matching media period or by creating a new window
   * sequence number.
   *
   * @param timeline The timeline the period is part of.
   * @param periodUid The uid of the timeline period.
   * @param currentPeriodId The current {@link PlaybackInfo#periodId}, or {@code null} if not
   *     available.
   * @return A window sequence number for a media period created for this timeline period.
   */
  private long resolvePeriodUidToWindowSequenceNumber(
      Timeline timeline, Object periodUid, @Nullable MediaPeriodId currentPeriodId) {
    int windowIndex = timeline.getPeriodByUid(periodUid, period).windowIndex;
    if (oldFrontPeriodUid != null) {
      int oldFrontPeriodIndex = timeline.getIndexOfPeriod(oldFrontPeriodUid);
      if (oldFrontPeriodIndex != C.INDEX_UNSET) {
        int oldFrontWindowIndex = timeline.getPeriod(oldFrontPeriodIndex, period).windowIndex;
        if (oldFrontWindowIndex == windowIndex) {
          // Try to match old front uid after the queue has been cleared.
          return oldFrontPeriodWindowSequenceNumber;
        }
      }
    }
    MediaPeriodHolder mediaPeriodHolder = playing;
    while (mediaPeriodHolder != null) {
      if (mediaPeriodHolder.uid.equals(periodUid)) {
        // Reuse window sequence number of first exact period match.
        return mediaPeriodHolder.info.id.windowSequenceNumber;
      }
      mediaPeriodHolder = mediaPeriodHolder.getNext();
    }
    mediaPeriodHolder = playing;
    while (mediaPeriodHolder != null) {
      int indexOfHolderInTimeline = timeline.getIndexOfPeriod(mediaPeriodHolder.uid);
      if (indexOfHolderInTimeline != C.INDEX_UNSET) {
        int holderWindowIndex = timeline.getPeriod(indexOfHolderInTimeline, period).windowIndex;
        if (holderWindowIndex == windowIndex) {
          // As an alternative, try to match other periods of the same window.
          return mediaPeriodHolder.info.id.windowSequenceNumber;
        }
      }
      mediaPeriodHolder = mediaPeriodHolder.getNext();
    }
    if (playing == null
        && currentPeriodId != null
        && currentPeriodId.windowSequenceNumber != C.INDEX_UNSET) {
      int currentPeriodIndex = timeline.getIndexOfPeriod(currentPeriodId.periodUid);
      if (currentPeriodIndex != C.INDEX_UNSET) {
        int currentWindowIndex = timeline.getPeriod(currentPeriodIndex, period).windowIndex;
        if (currentWindowIndex == windowIndex) {
          // If the queue is empty after a seek or reset before the new period has been enqueued,
          // reuse the window sequence number already assigned to the current period id.
          return currentPeriodId.windowSequenceNumber;
        }
      }
    }

    long windowSequenceNumber = resolvePeriodUidToWindowSequenceNumberInPreloadPeriods(periodUid);
    if (windowSequenceNumber != C.INDEX_UNSET) {
      return windowSequenceNumber;
    }

    // If no match is found, create new sequence number.
    windowSequenceNumber = nextWindowSequenceNumber++;
    if (playing == null) {
      // If the queue is empty, save it as old front uid to allow later reuse.
      oldFrontPeriodUid = periodUid;
      oldFrontPeriodWindowSequenceNumber = windowSequenceNumber;
    }
    return windowSequenceNumber;
  }

  private long resolvePeriodUidToWindowSequenceNumberInPreloadPeriods(Object periodUid) {
    for (int i = 0; i < preloadPriorityList.size(); i++) {
      MediaPeriodHolder preloadHolder = preloadPriorityList.get(i);
      if (preloadHolder.uid.equals(periodUid)) {
        // Found a match in the preload periods.
        return preloadHolder.info.id.windowSequenceNumber;
      }
    }
    return C.INDEX_UNSET;
  }

  /**
   * Returns whether a period described by {@code oldInfo} can be kept for playing the media period
   * described by {@code newInfo}.
   */
  private boolean canKeepMediaPeriodHolder(MediaPeriodInfo oldInfo, MediaPeriodInfo newInfo) {
    if (!oldInfo.id.equals(newInfo.id)) {
      return false;
    }
    if (oldInfo.startPositionUs == newInfo.startPositionUs) {
      return true;
    }
    // The start position changed. If this is caused by an acceptable difference from the forward
    // projection into live streams, keep the old period.
    if (oldInfo.liveStreamStartPositionProjectionUs == C.TIME_UNSET
        || newInfo.liveStreamStartPositionProjectionUs == C.TIME_UNSET) {
      return false;
    }
    long oldEffectiveStartPositionUs =
        oldInfo.startPositionUs - oldInfo.liveStreamStartPositionProjectionUs;
    long newEffectiveStartPositionUs =
        newInfo.startPositionUs - newInfo.liveStreamStartPositionProjectionUs;
    return abs(newEffectiveStartPositionUs - oldEffectiveStartPositionUs)
        < MAX_EFFECTIVE_START_POSITION_DIFF_WITH_PROJECTION_US;
  }

  /**
   * Returns whether a duration change of a period is compatible with keeping the following periods.
   */
  /* package */ static boolean areDurationsCompatible(long previousDurationUs, long newDurationUs) {
    return previousDurationUs == C.TIME_UNSET || previousDurationUs == newDurationUs;
  }

  /**
   * Updates the queue for any playback mode change, and returns whether the change was fully
   * handled. If not, it is necessary to seek to the current playback position.
   *
   * @param timeline The current timeline.
   * @return {@link UpdatePeriodQueueResult} with flags denoting if the playback mode change altered
   *     the current reading or pre-warming media periods.
   */
  private int updateForPlaybackModeChange(Timeline timeline) {
    // Find the last existing period holder that matches the new period order.
    MediaPeriodHolder lastValidPeriodHolder = playing;
    if (lastValidPeriodHolder == null) {
      return 0;
    }
    int currentPeriodIndex = timeline.getIndexOfPeriod(lastValidPeriodHolder.uid);
    while (true) {
      int nextPeriodIndex =
          timeline.getNextPeriodIndex(
              currentPeriodIndex, period, window, repeatMode, shuffleModeEnabled);
      while (checkNotNull(lastValidPeriodHolder).getNext() != null
          && !lastValidPeriodHolder.info.isLastInTimelinePeriod) {
        lastValidPeriodHolder = lastValidPeriodHolder.getNext();
      }

      MediaPeriodHolder nextMediaPeriodHolder = lastValidPeriodHolder.getNext();
      if (nextPeriodIndex == C.INDEX_UNSET || nextMediaPeriodHolder == null) {
        break;
      }
      int nextPeriodHolderPeriodIndex = timeline.getIndexOfPeriod(nextMediaPeriodHolder.uid);
      if (nextPeriodHolderPeriodIndex != nextPeriodIndex) {
        break;
      }
      lastValidPeriodHolder = nextMediaPeriodHolder;
      currentPeriodIndex = nextPeriodIndex;
    }

    // Release any period holders that don't match the new period order.
    @MediaPeriodQueue.UpdatePeriodQueueResult
    int removeAfterResult = removeAfter(lastValidPeriodHolder);

    // Update the period info for the last holder, as it may now be the last period in the timeline.
    lastValidPeriodHolder.info = getUpdatedMediaPeriodInfo(timeline, lastValidPeriodHolder.info);
    // If renderers may have read from a period that's been removed, it is necessary to restart.
    return removeAfterResult;
  }

  /**
   * Returns the first {@link MediaPeriodInfo} to play, based on the specified playback position.
   */
  private MediaPeriodInfo getFirstMediaPeriodInfo(PlaybackInfo playbackInfo) {
    return getMediaPeriodInfo(
        playbackInfo.timeline,
        playbackInfo.periodId,
        playbackInfo.requestedContentPositionUs,
        /* startPositionUs= */ playbackInfo.positionUs,
        /* liveStreamStartPositionProjectionUs= */ C.TIME_UNSET);
  }

  /**
   * Returns the {@link MediaPeriodInfo} for the media period following {@code mediaPeriodHolder}'s
   * media period.
   *
   * @param timeline The current timeline.
   * @param mediaPeriodHolder The media period holder.
   * @param rendererPositionUs The current renderer position in microseconds.
   * @return The following media period's info, or {@code null} if it is not yet possible to get the
   *     next media period info.
   */
  private @Nullable MediaPeriodInfo getFollowingMediaPeriodInfo(
      Timeline timeline, MediaPeriodHolder mediaPeriodHolder, long rendererPositionUs) {
    // TODO: This method is called repeatedly from ExoPlayerImplInternal.maybeUpdateLoadingPeriod
    // but if the timeline is not ready to provide the next period it can't return a non-null value
    // until the timeline is updated. Store whether the next timeline period is ready when the
    // timeline is updated, to avoid repeatedly checking the same timeline.
    MediaPeriodInfo mediaPeriodInfo = mediaPeriodHolder.info;
    // The expected delay until playback transitions to the new period is equal the duration of
    // media that's currently buffered (assuming no interruptions). This is used to project forward
    // the start position for transitions to new windows.
    long bufferedDurationUs =
        mediaPeriodHolder.getRendererOffset() + mediaPeriodInfo.durationUs - rendererPositionUs;
    return mediaPeriodInfo.isLastInTimelinePeriod
        ? getFirstMediaPeriodInfoOfNextPeriod(timeline, mediaPeriodHolder, bufferedDurationUs)
        : getFollowingMediaPeriodInfoOfCurrentPeriod(
            timeline, mediaPeriodHolder, bufferedDurationUs);
  }

  /**
   * Returns the first {@link MediaPeriodInfo} that follows the given {@linkplain MediaPeriodHolder
   * media period holder}, or null if there is no following info. This can be the first info of the
   * next period in the current (multi-period) window, or the first info in the next window in the
   * timeline.
   *
   * @param timeline The timeline with period and window information
   * @param mediaPeriodHolder The media period holder for which to get the following info.
   * @param bufferedDurationUs The buffered duration, in microseconds.
   * @return The first media period info of the next period in the timeline, or null.
   */
  private @Nullable MediaPeriodInfo getFirstMediaPeriodInfoOfNextPeriod(
      Timeline timeline, MediaPeriodHolder mediaPeriodHolder, long bufferedDurationUs) {
    MediaPeriodInfo mediaPeriodInfo = mediaPeriodHolder.info;
    int currentPeriodIndex = timeline.getIndexOfPeriod(mediaPeriodInfo.id.periodUid);
    int nextPeriodIndex =
        timeline.getNextPeriodIndex(
            currentPeriodIndex, period, window, repeatMode, shuffleModeEnabled);
    if (nextPeriodIndex == C.INDEX_UNSET) {
      // We can't create a next period yet.
      return null;
    }
    long startPositionUs = 0;
    long liveStreamStartPositionProjectionUs = C.TIME_UNSET;
    long contentPositionUs = 0;
    int nextWindowIndex =
        timeline.getPeriod(nextPeriodIndex, period, /* setIds= */ true).windowIndex;
    Object nextPeriodUid = checkNotNull(period.uid);
    long windowSequenceNumber = mediaPeriodInfo.id.windowSequenceNumber;
    if (timeline.getWindow(nextWindowIndex, window).firstPeriodIndex == nextPeriodIndex) {
      // We're starting to buffer a new window.
      contentPositionUs = C.TIME_UNSET;
      if (shouldUseLiveStartPositionProjection(
          timeline, period.windowIndex, period.durationUs, window)) {
        // When playback transitions to this window we'll want it to be from its default start
        // position, so project the default start position forward by the duration of the buffer,
        // and start buffering from this point.
        liveStreamStartPositionProjectionUs = max(0, bufferedDurationUs);
      }
      @Nullable Pair<Object, Long> defaultPositionUs =
          timeline.getPeriodPositionUs(
              window,
              period,
              nextWindowIndex,
              /* windowPositionUs= */ C.TIME_UNSET,
              liveStreamStartPositionProjectionUs);
      if (defaultPositionUs == null) {
        return null;
      }
      nextPeriodUid = defaultPositionUs.first;
      startPositionUs = defaultPositionUs.second;
      @Nullable MediaPeriodHolder nextMediaPeriodHolder = mediaPeriodHolder.getNext();
      if (nextMediaPeriodHolder != null && nextMediaPeriodHolder.uid.equals(nextPeriodUid)) {
        windowSequenceNumber = nextMediaPeriodHolder.info.id.windowSequenceNumber;
      } else {
        long windowSequenceNumberFromPreload =
            resolvePeriodUidToWindowSequenceNumberInPreloadPeriods(nextPeriodUid);
        windowSequenceNumber =
            windowSequenceNumberFromPreload == C.INDEX_UNSET
                ? nextWindowSequenceNumber++
                : windowSequenceNumberFromPreload;
      }
    }

    @Nullable MediaPeriodId periodId =
        resolveMediaPeriodIdForAds(
            timeline, nextPeriodUid, startPositionUs, windowSequenceNumber, window, period);
    if (contentPositionUs != C.TIME_UNSET
        && mediaPeriodInfo.requestedContentPositionUs != C.TIME_UNSET) {
      boolean precedingPeriodHasServerSideInsertedAds =
          hasServerSideInsertedAds(mediaPeriodInfo.id.periodUid, timeline);
      // Handle the requested content position for period transitions within the same window.
      if (periodId.isAd() && precedingPeriodHasServerSideInsertedAds) {
        // Propagate the requested position to the following ad period in the same window.
        contentPositionUs = mediaPeriodInfo.requestedContentPositionUs;
      } else if (precedingPeriodHasServerSideInsertedAds) {
        // Use the requested content position of the preceding ad period as the start position.
        startPositionUs = mediaPeriodInfo.requestedContentPositionUs;
      }
    }
    return getMediaPeriodInfo(
        timeline,
        periodId,
        contentPositionUs,
        startPositionUs,
        liveStreamStartPositionProjectionUs);
  }

  /**
   * Gets the {@link MediaPeriodInfo} that follows {@code mediaPeriodHolder} within the current
   * period.
   *
   * @param timeline The timeline with period and window information
   * @param mediaPeriodHolder The media period holder for which to get the following info.
   * @param bufferedDurationUs The buffered duration, in microseconds.
   * @return The following {@link MediaPeriodInfo} in the current period.
   */
  private @Nullable MediaPeriodInfo getFollowingMediaPeriodInfoOfCurrentPeriod(
      Timeline timeline, MediaPeriodHolder mediaPeriodHolder, long bufferedDurationUs) {
    MediaPeriodInfo mediaPeriodInfo = mediaPeriodHolder.info;
    MediaPeriodId currentPeriodId = mediaPeriodInfo.id;
    timeline.getPeriodByUid(currentPeriodId.periodUid, period);
    if (currentPeriodId.isAd()) {
      int adGroupIndex = currentPeriodId.adGroupIndex;
      int adCountInCurrentAdGroup = period.getAdCountInAdGroup(adGroupIndex);
      if (adCountInCurrentAdGroup == C.LENGTH_UNSET) {
        return null;
      }
      int nextAdIndexInAdGroup =
          period.getNextAdIndexToPlay(adGroupIndex, currentPeriodId.adIndexInAdGroup);
      if (nextAdIndexInAdGroup < adCountInCurrentAdGroup) {
        // Play the next ad in the ad group if it's available.
        return getMediaPeriodInfoForAd(
            timeline,
            currentPeriodId.periodUid,
            adGroupIndex,
            nextAdIndexInAdGroup,
            mediaPeriodInfo.requestedContentPositionUs,
            currentPeriodId.windowSequenceNumber);
      } else {
        // Play content from the ad group position.
        long startPositionUs = mediaPeriodInfo.requestedContentPositionUs;
        long liveStreamStartPositionProjectionUs = C.TIME_UNSET;
        if (startPositionUs == C.TIME_UNSET) {
          if (shouldUseLiveStartPositionProjection(
              timeline, period.windowIndex, period.durationUs, window)) {
            // If we're transitioning from an ad group to content starting from its default
            // position, project the start position forward as if transitioning to a new window.
            liveStreamStartPositionProjectionUs = max(0, bufferedDurationUs);
          }
          @Nullable Pair<Object, Long> defaultPositionUs =
              timeline.getPeriodPositionUs(
                  window,
                  period,
                  period.windowIndex,
                  /* windowPositionUs= */ C.TIME_UNSET,
                  liveStreamStartPositionProjectionUs);
          if (defaultPositionUs == null) {
            return null;
          }
          startPositionUs = defaultPositionUs.second;
        }
        long minStartPositionUs =
            getMinStartPositionAfterAdGroupUs(
                timeline, currentPeriodId.periodUid, currentPeriodId.adGroupIndex);
        return getMediaPeriodInfoForContent(
            timeline,
            currentPeriodId.periodUid,
            max(minStartPositionUs, startPositionUs),
            liveStreamStartPositionProjectionUs,
            mediaPeriodInfo.requestedContentPositionUs,
            currentPeriodId.windowSequenceNumber);
      }
    } else if (currentPeriodId.nextAdGroupIndex != C.INDEX_UNSET
        && period.isLivePostrollPlaceholder(currentPeriodId.nextAdGroupIndex)) {
      // The next ad group is the postroll placeholder. Ignore and try the next timeline period.
      return getFirstMediaPeriodInfoOfNextPeriod(timeline, mediaPeriodHolder, bufferedDurationUs);
    } else {
      // Play the next ad group if it's still available.
      int adIndexInAdGroup = period.getFirstAdIndexToPlay(currentPeriodId.nextAdGroupIndex);
      boolean isPlayedServerSideInsertedAd =
          period.isServerSideInsertedAdGroup(currentPeriodId.nextAdGroupIndex)
              && period.getAdState(currentPeriodId.nextAdGroupIndex, adIndexInAdGroup)
                  == AdPlaybackState.AD_STATE_PLAYED;
      if (adIndexInAdGroup == period.getAdCountInAdGroup(currentPeriodId.nextAdGroupIndex)
          || isPlayedServerSideInsertedAd) {
        // The next ad group has no ads left to play or is a played SSAI ad group. Play content from
        // the end position instead.
        long startPositionUs =
            getMinStartPositionAfterAdGroupUs(
                timeline, currentPeriodId.periodUid, currentPeriodId.nextAdGroupIndex);
        return getMediaPeriodInfoForContent(
            timeline,
            currentPeriodId.periodUid,
            startPositionUs,
            /* liveStreamStartPositionProjectionUs= */ C.TIME_UNSET,
            /* requestedContentPositionUs= */ mediaPeriodInfo.durationUs,
            currentPeriodId.windowSequenceNumber);
      }
      return getMediaPeriodInfoForAd(
          timeline,
          currentPeriodId.periodUid,
          /* adGroupIndex= */ currentPeriodId.nextAdGroupIndex,
          adIndexInAdGroup,
          /* contentPositionUs= */ mediaPeriodInfo.durationUs,
          currentPeriodId.windowSequenceNumber);
    }
  }

  private boolean hasServerSideInsertedAds(Object periodUid, Timeline timeline) {
    int adGroupCount = timeline.getPeriodByUid(periodUid, period).getAdGroupCount();
    int firstAdGroupIndex = period.getRemovedAdGroupCount();
    int effectiveAdGroupCount = adGroupCount - firstAdGroupIndex;
    return effectiveAdGroupCount > 0
        && period.isServerSideInsertedAdGroup(firstAdGroupIndex)
        && (effectiveAdGroupCount > 1
            || period.getAdGroupTimeUs(firstAdGroupIndex) != C.TIME_END_OF_SOURCE);
  }

  private MediaPeriodInfo getMediaPeriodInfo(
      Timeline timeline,
      MediaPeriodId id,
      long requestedContentPositionUs,
      long startPositionUs,
      long liveStreamStartPositionProjectionUs) {
    timeline.getPeriodByUid(id.periodUid, period);
    if (id.isAd()) {
      return getMediaPeriodInfoForAd(
          timeline,
          id.periodUid,
          id.adGroupIndex,
          id.adIndexInAdGroup,
          requestedContentPositionUs,
          id.windowSequenceNumber);
    } else {
      return getMediaPeriodInfoForContent(
          timeline,
          id.periodUid,
          startPositionUs,
          liveStreamStartPositionProjectionUs,
          requestedContentPositionUs,
          id.windowSequenceNumber);
    }
  }

  private MediaPeriodInfo getMediaPeriodInfoForAd(
      Timeline timeline,
      Object periodUid,
      int adGroupIndex,
      int adIndexInAdGroup,
      long contentPositionUs,
      long windowSequenceNumber) {
    MediaPeriodId id =
        new MediaPeriodId(periodUid, adGroupIndex, adIndexInAdGroup, windowSequenceNumber);
    long durationUs =
        timeline
            .getPeriodByUid(id.periodUid, period)
            .getAdDurationUs(id.adGroupIndex, id.adIndexInAdGroup);
    long startPositionUs =
        adIndexInAdGroup == period.getFirstAdIndexToPlay(adGroupIndex)
            ? period.getAdResumePositionUs()
            : 0;
    boolean isFollowedByTransitionToSameStream =
        period.isServerSideInsertedAdGroup(id.adGroupIndex);
    if (durationUs != C.TIME_UNSET && startPositionUs >= durationUs) {
      // Ensure start position doesn't exceed duration.
      startPositionUs = max(0, durationUs - 1);
    }
    return new MediaPeriodInfo(
        id,
        startPositionUs,
        /* liveStreamStartPositionProjectionUs= */ C.TIME_UNSET,
        /* requestedContentPositionUs= */ contentPositionUs,
        durationUs,
        isFollowedByTransitionToSameStream,
        /* isLastInTimelinePeriod= */ false,
        /* isLastInTimelineWindow= */ false,
        /* isFinal= */ false);
  }

  private MediaPeriodInfo getMediaPeriodInfoForContent(
      Timeline timeline,
      Object periodUid,
      long startPositionUs,
      long liveStreamStartPositionProjectionUs,
      long requestedContentPositionUs,
      long windowSequenceNumber) {
    timeline.getPeriodByUid(periodUid, period);
    int nextAdGroupIndex = period.getAdGroupIndexAfterPositionUs(startPositionUs);
    if (nextAdGroupIndex != C.INDEX_UNSET
        && period.isServerSideInsertedAdGroup(nextAdGroupIndex)
        && period.getAdGroupTimeUs(nextAdGroupIndex) == period.durationUs
        && period.hasPlayedAdGroup(nextAdGroupIndex)) {
      // Ignore SSAI post-rolls if already played.
      nextAdGroupIndex = C.INDEX_UNSET;
    }
    boolean isFollowedByTransitionToSameStream =
        nextAdGroupIndex != C.INDEX_UNSET
            && period.isServerSideInsertedAdGroup(nextAdGroupIndex)
            && !period.isLivePostrollPlaceholder(nextAdGroupIndex);
    MediaPeriodId id = new MediaPeriodId(periodUid, windowSequenceNumber, nextAdGroupIndex);
    boolean isLastInPeriod = isLastInPeriod(id);
    boolean isLastInWindow = isLastInWindow(timeline, id);
    boolean isLastInTimeline = isLastInTimeline(timeline, id, isLastInPeriod);
    long durationUs = getMediaPeriodDuration(timeline, id);
    if (durationUs != C.TIME_UNSET && startPositionUs >= durationUs) {
      // Ensure start position doesn't exceed duration.
      startPositionUs = max(0, durationUs - 1);
    }
    return new MediaPeriodInfo(
        id,
        startPositionUs,
        liveStreamStartPositionProjectionUs,
        requestedContentPositionUs,
        durationUs,
        isFollowedByTransitionToSameStream,
        isLastInPeriod,
        isLastInWindow,
        /* isFinal= */ isLastInTimeline);
  }

  private boolean isLastInPeriod(MediaPeriodId id) {
    return !id.isAd() && id.nextAdGroupIndex == C.INDEX_UNSET;
  }

  private boolean isLastInWindow(Timeline timeline, MediaPeriodId id) {
    if (!isLastInPeriod(id)) {
      return false;
    }
    int windowIndex = timeline.getPeriodByUid(id.periodUid, period).windowIndex;
    int periodIndex = timeline.getIndexOfPeriod(id.periodUid);
    return timeline.getWindow(windowIndex, window).lastPeriodIndex == periodIndex;
  }

  private boolean isLastInTimeline(
      Timeline timeline, MediaPeriodId id, boolean isLastMediaPeriodInPeriod) {
    int periodIndex = timeline.getIndexOfPeriod(id.periodUid);
    int windowIndex = timeline.getPeriod(periodIndex, period).windowIndex;
    return !timeline.getWindow(windowIndex, window).isDynamic
        && timeline.isLastPeriod(periodIndex, period, window, repeatMode, shuffleModeEnabled)
        && isLastMediaPeriodInPeriod;
  }

  private long getMediaPeriodDuration(Timeline timeline, MediaPeriodId id) {
    timeline.getPeriodByUid(id.periodUid, period);
    if (id.isAd()) {
      return period.getAdDurationUs(id.adGroupIndex, id.adIndexInAdGroup);
    } else if (id.nextAdGroupIndex != C.INDEX_UNSET) {
      long adGroupTimeUs = period.getAdGroupTimeUs(id.nextAdGroupIndex);
      return adGroupTimeUs == C.TIME_END_OF_SOURCE ? period.getDurationUs() : adGroupTimeUs;
    } else {
      return period.getDurationUs();
    }
  }

  private long getMinStartPositionAfterAdGroupUs(
      Timeline timeline, Object periodUid, int adGroupIndex) {
    timeline.getPeriodByUid(periodUid, period);
    long startPositionUs = period.getAdGroupTimeUs(adGroupIndex);
    if (startPositionUs == C.TIME_END_OF_SOURCE) {
      return period.durationUs;
    }
    return startPositionUs + period.getContentResumeOffsetUs(adGroupIndex);
  }

  private static boolean shouldUseLiveStartPositionProjection(
      Timeline timeline, int windowIndex, long periodDurationUs, Timeline.Window window) {
    if (periodDurationUs != C.TIME_UNSET) {
      return false;
    }
    timeline.getWindow(windowIndex, window);
    return window.isDynamic && !window.isPlaceholder;
  }

  /**
   * Results for calls to {link MediaPeriodQueue} methods that may alter the reading or prewarming
   * periods in the queue like {@link #updateQueuedPeriods}, {@link #removeAfter}, {@link
   * #updateShuffleModeEnabled}, and {@link #updateRepeatMode}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef(
      flag = true,
      value = {
        UPDATE_PERIOD_QUEUE_ALTERED_READING_PERIOD,
        UPDATE_PERIOD_QUEUE_ALTERED_PREWARMING_PERIOD
      })
  /* package */ @interface UpdatePeriodQueueResult {}

  /** The update altered the reading period which means that a seek is required. */
  /* package */ static final int UPDATE_PERIOD_QUEUE_ALTERED_READING_PERIOD = 1;

  /**
   * The update altered the pre-warming period which means that pre-warming renderers should be
   * reset.
   */
  /* package */ static final int UPDATE_PERIOD_QUEUE_ALTERED_PREWARMING_PERIOD = 1 << 1;
}
