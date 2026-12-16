/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.exoplayer.source.preload;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import android.os.Looper;
import android.os.Message;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TimelineWithUpdatedMediaItem;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.source.WrappingMediaSource;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectorResult;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.CmcdConfiguration;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.PlayerIdAwareAllocator;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Preloads a {@link MediaSource} and provides a {@link MediaPeriod} that has data loaded before
 * playback.
 */
@UnstableApi
public final class PreloadMediaSource extends WrappingMediaSource {

  /**
   * Controls preloading of {@link PreloadMediaSource}.
   *
   * <p>The methods are called on the {@link Looper} that is passed when constructing the {@link
   * PreloadMediaSource.Factory}.
   */
  public interface PreloadControl {

    /**
     * Called from {@link PreloadMediaSource} when it has completed preparation.
     *
     * @param mediaSource The {@link PreloadMediaSource} that has completed preparation.
     * @return True if the {@code mediaSource} should continue preloading, false otherwise.
     */
    boolean onSourcePrepared(PreloadMediaSource mediaSource);

    /**
     * Called from {@link PreloadMediaSource} when it has tracks selected.
     *
     * @param mediaSource The {@link PreloadMediaSource} that has tracks selected.
     * @return True if the {@code mediaSource} should continue preloading, false otherwise.
     */
    boolean onTracksSelected(PreloadMediaSource mediaSource);

    /**
     * Called from {@link PreloadMediaSource} when it requests to continue loading.
     *
     * <p>If fully loaded, then {@link #onLoadedToTheEndOfSource(PreloadMediaSource)} will be called
     * instead.
     *
     * @param mediaSource The {@link PreloadMediaSource} that requests to continue loading.
     * @param bufferedDurationUs An estimate of the duration from the start position for which data
     *     is buffered, in microseconds.
     */
    boolean onContinueLoadingRequested(PreloadMediaSource mediaSource, long bufferedDurationUs);

    /**
     * Called from {@link PreloadMediaSource} when the player starts using this source.
     *
     * @param mediaSource The {@link PreloadMediaSource} that the player starts using.
     */
    void onUsedByPlayer(PreloadMediaSource mediaSource);

    /**
     * Called from {@link PreloadMediaSource} when it has loaded to the end of source.
     *
     * <p>The default implementation is a no-op.
     *
     * @param mediaSource The {@link PreloadMediaSource} that has loaded to the end of source.
     */
    default void onLoadedToTheEndOfSource(PreloadMediaSource mediaSource) {}

    /**
     * Called from {@link PreloadMediaSource} when loading is unable to continue due to fact that
     * the target buffer bytes set for {@link PlayerId#PRELOAD} has reached.
     *
     * <p>The default return value is {@code false}.
     *
     * @param mediaSource The {@link PreloadMediaSource} whose loading is unable to continue.
     * @return True if the allocated buffer bytes is potentially back under the limit, and the
     *     {@code mediaSource} should expect to continue loading before triggering this event again.
     */
    default boolean onLoadingUnableToContinue(PreloadMediaSource mediaSource) {
      return false;
    }

    /**
     * Called from {@link PreloadMediaSource} when an error occurs.
     *
     * @param error The {@linkplain PreloadException error}.
     * @param mediaSource The {@link PreloadMediaSource} that has the error occur.
     */
    void onPreloadError(PreloadException error, PreloadMediaSource mediaSource);
  }

  /** Factory for {@link PreloadMediaSource}. */
  public static final class Factory implements MediaSource.Factory {
    private final MediaSource.Factory mediaSourceFactory;
    private final Looper preloadLooper;
    private final LoadControl loadControl;
    private final TrackSelector trackSelector;
    private final BandwidthMeter bandwidthMeter;
    private final RendererCapabilities[] rendererCapabilities;
    private final PreloadControl preloadControl;
    private Clock clock;

    /**
     * Creates a new factory for {@link PreloadMediaSource}.
     *
     * @param mediaSourceFactory The underlying {@link MediaSource.Factory}.
     * @param preloadControl The {@link PreloadControl} that will control the progress of preloading
     *     the created {@link PreloadMediaSource} instances.
     * @param trackSelector The {@link TrackSelector}. The instance passed should be {@link
     *     TrackSelector#init(TrackSelector.InvalidationListener, BandwidthMeter) initialized}.
     * @param bandwidthMeter The {@link BandwidthMeter}. It should be the same bandwidth meter of
     *     the {@link ExoPlayer} that is injected by {@link
     *     ExoPlayer.Builder#setBandwidthMeter(BandwidthMeter)}.
     * @param rendererCapabilities The array of {@link RendererCapabilities}. It should be derived
     *     from the same {@link RenderersFactory} of the {@link ExoPlayer} that is injected by
     *     {@link ExoPlayer.Builder#setRenderersFactory(RenderersFactory)}.
     * @param loadControl The {@link LoadControl}. It should be the same instance of the {@link
     *     ExoPlayer} that is injected by {@link ExoPlayer.Builder#setLoadControl(LoadControl)}.
     * @param preloadLooper The {@link Looper} that will be used for preloading. It should be the
     *     same looper with {@link ExoPlayer.Builder#setPlaybackLooper(Looper)} that will play the
     *     created {@link PreloadMediaSource} instances.
     * @throws IllegalArgumentException If {@code bandwidthMeter} is {@link BandwidthMeter#NO_OP}.
     */
    public Factory(
        MediaSource.Factory mediaSourceFactory,
        PreloadControl preloadControl,
        TrackSelector trackSelector,
        BandwidthMeter bandwidthMeter,
        RendererCapabilities[] rendererCapabilities,
        LoadControl loadControl,
        Looper preloadLooper) {
      this.mediaSourceFactory = mediaSourceFactory;
      this.preloadControl = preloadControl;
      this.trackSelector = trackSelector;
      checkArgument(bandwidthMeter != BandwidthMeter.NO_OP);
      this.bandwidthMeter = bandwidthMeter;
      this.rendererCapabilities = Arrays.copyOf(rendererCapabilities, rendererCapabilities.length);
      this.loadControl = loadControl;
      this.preloadLooper = preloadLooper;
      this.clock = Clock.DEFAULT;
    }

    @CanIgnoreReturnValue
    @Override
    public Factory setCmcdConfigurationFactory(CmcdConfiguration.Factory cmcdConfigurationFactory) {
      this.mediaSourceFactory.setCmcdConfigurationFactory(cmcdConfigurationFactory);
      return this;
    }

    @CanIgnoreReturnValue
    @Override
    public Factory setDrmSessionManagerProvider(
        DrmSessionManagerProvider drmSessionManagerProvider) {
      this.mediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider);
      return this;
    }

    @CanIgnoreReturnValue
    @Override
    public Factory setLoadErrorHandlingPolicy(LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
      this.mediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy);
      return this;
    }

    /**
     * Sets the {@link Clock} that will be used by the {@link PreloadMediaSource}. Should only be
     * set for testing purposes.
     *
     * @return This factory, for convenience.
     */
    @CanIgnoreReturnValue
    public Factory setClock(Clock clock) {
      this.clock = clock;
      return this;
    }

    @Override
    public int[] getSupportedTypes() {
      return this.mediaSourceFactory.getSupportedTypes();
    }

    @Override
    public PreloadMediaSource createMediaSource(MediaItem mediaItem) {
      return new PreloadMediaSource(
          mediaSourceFactory.createMediaSource(mediaItem),
          preloadControl,
          trackSelector,
          bandwidthMeter,
          rendererCapabilities,
          loadControl,
          preloadLooper,
          clock);
    }

    public PreloadMediaSource createMediaSource(MediaSource mediaSource) {
      return new PreloadMediaSource(
          mediaSource,
          preloadControl,
          trackSelector,
          bandwidthMeter,
          rendererCapabilities,
          loadControl,
          preloadLooper,
          clock);
    }
  }

  private static final String TAG = "PreloadMediaSource";
  private static final int MSG_PRELOAD = 1;
  private static final long CHECK_FOR_PRELOAD_ERROR_INTERVAL_MS = 100;
  private static final int CONTINUE_LOADING_RETRY_COUNT = 10;
  private static final long MAYBE_CONTINUE_LOADING_INTERVAL_MS = 100;

  private final PreloadControl preloadControl;
  private final TrackSelector trackSelector;
  private final BandwidthMeter bandwidthMeter;
  private final RendererCapabilities[] rendererCapabilities;
  private final LoadControl loadControl;
  private final Allocator allocator;
  private final HandlerWrapper preloadHandler;
  private final HandlerWrapper releaseHandler;
  private final Object startPreloadLock;
  private final Runnable onSourcePreparedRunnable;
  private final Runnable checkForPreloadErrorRunnable;
  private boolean preloadCalled;
  private boolean preloading;
  private boolean prepareChildSourceCalled;
  private boolean releasePreloadMediaSourceCalled;
  private long startPositionUs;
  private @Nullable Timeline timeline;
  private @Nullable Pair<PreloadMediaPeriod, MediaPeriodKey> preloadingMediaPeriodAndKey;
  private @Nullable Pair<PreloadMediaPeriod, MediaPeriodId> playingPreloadedMediaPeriodAndId;
  private @Nullable PreloadMediaPeriodCallback currentPreloadMediaPeriodCallback;
  private boolean onSourcePreparedNotified;
  private boolean onUsedByPlayerNotified;

  @SuppressWarnings("nullness:methodref.receiver.bound")
  private PreloadMediaSource(
      MediaSource mediaSource,
      PreloadControl preloadControl,
      TrackSelector trackSelector,
      BandwidthMeter bandwidthMeter,
      RendererCapabilities[] rendererCapabilities,
      LoadControl loadControl,
      Looper preloadLooper,
      Clock clock) {
    super(mediaSource);
    this.preloadControl = preloadControl;
    this.trackSelector = trackSelector;
    this.bandwidthMeter = bandwidthMeter;
    this.rendererCapabilities = rendererCapabilities;
    this.loadControl = loadControl;
    this.allocator = loadControl.getAllocator(PlayerId.PRELOAD);

    preloadHandler = clock.createHandler(preloadLooper, this::handlePreloadMessage);
    releaseHandler = clock.createHandler(preloadLooper, /* callback= */ null);
    startPreloadLock = new Object();
    onSourcePreparedRunnable = this::handleSourcePrepared;
    checkForPreloadErrorRunnable = this::checkForPreloadError;
    startPositionUs = C.TIME_UNSET;
  }

  /**
   * Preloads the {@link PreloadMediaSource} for an expected start position {@code startPositionUs}.
   *
   * <p>Can be called from any thread.
   *
   * @param startPositionUs The expected starting position in microseconds, or {@link C#TIME_UNSET}
   *     to indicate the default start position.
   */
  public void preload(long startPositionUs) {
    synchronized (startPreloadLock) {
      preloadHandler.removeMessages(MSG_PRELOAD);
      preloadHandler.obtainMessage(MSG_PRELOAD, startPositionUs).sendToTarget();
    }
  }

  /**
   * Cancels any queued {@link #preload(long)} requests, stops active preloading, and clears any
   * preloading {@link PreloadMediaPeriod}.
   *
   * <p>Can be called from any thread.
   */
  public void clear() {
    if (Looper.myLooper() == preloadHandler.getLooper()) {
      synchronized (startPreloadLock) {
        preloadHandler.removeMessages(MSG_PRELOAD);
      }
      clearInternal();
    } else {
      clearAsync();
    }
  }

  /**
   * Cancels any queued {@link #preload(long)} requests and asynchronously stops active preloading
   * and releases any preloading {@link PreloadMediaPeriod} on the preload thread.
   *
   * <p>Can be called from any thread, including while holding external locks, because clearing is
   * always posted to the preload thread.
   */
  /* package */ void clearAsync() {
    synchronized (startPreloadLock) {
      preloadHandler.removeMessages(MSG_PRELOAD);
      preloadHandler.post(this::clearInternal);
    }
  }

  /**
   * Cancels any queued {@link #preload(long)} requests and, if a preloading {@link
   * PreloadMediaPeriod} has continued loading after track selection, asynchronously stops active
   * preloading and releases it on the preload thread.
   *
   * <p>Can be called from any thread, including while holding external locks, because clearing is
   * always posted to the preload thread.
   */
  /* package */ void clearIfLoadedAsync() {
    synchronized (startPreloadLock) {
      preloadHandler.removeMessages(MSG_PRELOAD);
      preloadHandler.post(this::clearIfLoadedInternal);
    }
  }

  /**
   * Cancels any queued {@link #preload(long)} requests and stops active preloading while preserving
   * any already-preloaded {@link PreloadMediaPeriod}.
   *
   * <p>Can be called from any thread.
   */
  /* package */ void stop() {
    if (Looper.myLooper() == preloadHandler.getLooper()) {
      synchronized (startPreloadLock) {
        preloadHandler.removeMessages(MSG_PRELOAD);
      }
      stopInternal();
    } else {
      synchronized (startPreloadLock) {
        preloadHandler.removeMessages(MSG_PRELOAD);
        preloadHandler.post(this::stopInternal);
      }
    }
  }

  /**
   * Returns whether preloading is currently in the post-track-selection loading stage. Must be
   * called on the preload thread.
   */
  /* package */ boolean isLoadingAfterTracksSelected() {
    checkState(Looper.myLooper() == preloadHandler.getLooper());
    return currentPreloadMediaPeriodCallback != null
        && currentPreloadMediaPeriodCallback.trackSelected;
  }

  private boolean handlePreloadMessage(Message message) {
    if (message.what == MSG_PRELOAD) {
      preloadInternal((Long) checkNotNull(message.obj));
      return true;
    }
    return false;
  }

  // On-looper preload lifecycle methods.

  private void preloadInternal(long startPositionUs) {
    if (releasePreloadMediaSourceCalled) {
      return;
    }
    onSourcePreparedNotified = false;
    if (isUsedByPlayer()) {
      onUsedByPlayer();
    } else {
      stopInternal();
      preloading = true;
      this.startPositionUs = startPositionUs;
      setPlayerId(PlayerId.PRELOAD);
      setBandwidthMeter(bandwidthMeter);
      if (!preloadCalled) {
        loadControl.onPrepared(PlayerId.PRELOAD);
        preloadCalled = true;
      }
      prepareSourceInternal(bandwidthMeter.getTransferListener());
      checkForPreloadError();
    }
  }

  private void stopInternal() {
    preloading = false;
    preloadHandler.removeCallbacks(onSourcePreparedRunnable);
    preloadHandler.removeCallbacks(checkForPreloadErrorRunnable);
    if (currentPreloadMediaPeriodCallback != null) {
      currentPreloadMediaPeriodCallback.cancelMaybeContinueLoading();
      currentPreloadMediaPeriodCallback = null;
    }
  }

  private void clearInternal() {
    stopInternal();
    if (preloadingMediaPeriodAndKey != null) {
      mediaSource.releasePeriod(preloadingMediaPeriodAndKey.first.mediaPeriod);
      preloadingMediaPeriodAndKey = null;
    }
  }

  private void clearIfLoadedInternal() {
    if (preloadingMediaPeriodAndKey != null
        && preloadingMediaPeriodAndKey.first.hasContinuedLoadingForCurrentTrackSelection()) {
      clearInternal();
    }
  }

  @SuppressWarnings("ReferenceEquality") // Intentional check for timeline identity.
  @Override
  public void updateMediaItem(MediaItem mediaItem) {
    checkState(Looper.myLooper() == preloadHandler.getLooper());
    @Nullable Timeline oldTimeline = timeline;
    super.updateMediaItem(mediaItem);
    if (timeline != null && timeline == oldTimeline) {
      timeline = TimelineWithUpdatedMediaItem.create(timeline, mediaItem);
    }
  }

  @Override
  protected void prepareSourceInternal() {
    checkState(Looper.myLooper() == preloadHandler.getLooper());
    if (isUsedByPlayer() && !onUsedByPlayerNotified) {
      onUsedByPlayer();
    }
    maybeSetPlayerIdForAllocator();
    if (timeline != null) {
      onChildSourceInfoRefreshed(timeline);
    } else if (!prepareChildSourceCalled) {
      prepareChildSourceCalled = true;
      prepareChildSource();
    }
  }

  @Override
  protected void onChildSourceInfoRefreshed(Timeline newTimeline) {
    this.timeline = newTimeline;
    refreshSourceInfo(newTimeline);
    if (!preloading) {
      return;
    }
    preloadHandler.removeCallbacks(onSourcePreparedRunnable);
    preloadHandler.post(onSourcePreparedRunnable);
  }

  private void handleSourcePrepared() {
    if (!preloading || isUsedByPlayer() || onSourcePreparedNotified) {
      return;
    }
    onSourcePreparedNotified = true;
    if (!preloadControl.onSourcePrepared(this)) {
      stopInternal();
      return;
    }
    Pair<Object, Long> periodPosition =
        checkNotNull(timeline)
            .getPeriodPositionUs(
                new Timeline.Window(),
                new Timeline.Period(),
                /* windowIndex= */ 0,
                /* windowPositionUs= */ startPositionUs);
    MediaPeriodId mediaPeriodId = new MediaPeriodId(periodPosition.first);
    PreloadMediaPeriod mediaPeriod =
        (PreloadMediaPeriod) createPeriod(mediaPeriodId, allocator, periodPosition.second);
    PreloadMediaPeriodCallback callback = new PreloadMediaPeriodCallback(periodPosition.second);
    currentPreloadMediaPeriodCallback = callback;
    mediaPeriod.preload(callback, /* positionUs= */ periodPosition.second);
  }

  @Override
  public MediaPeriod createPeriod(MediaPeriodId id, Allocator allocator, long startPositionUs) {
    MediaPeriodKey key = new MediaPeriodKey(id, startPositionUs);
    if (preloadingMediaPeriodAndKey != null && key.equals(preloadingMediaPeriodAndKey.second)) {
      PreloadMediaPeriod mediaPeriod = checkNotNull(preloadingMediaPeriodAndKey).first;
      if (isUsedByPlayer()) {
        preloadingMediaPeriodAndKey = null;
        playingPreloadedMediaPeriodAndId = new Pair<>(mediaPeriod, id);
      }
      return mediaPeriod;
    } else if (preloadingMediaPeriodAndKey != null) {
      mediaSource.releasePeriod(checkNotNull(preloadingMediaPeriodAndKey).first.mediaPeriod);
      preloadingMediaPeriodAndKey = null;
    }

    PreloadMediaPeriod mediaPeriod =
        new PreloadMediaPeriod(mediaSource.createPeriod(id, allocator, startPositionUs));
    if (!isUsedByPlayer()) {
      preloadingMediaPeriodAndKey = new Pair<>(mediaPeriod, key);
    }
    return mediaPeriod;
  }

  @Override
  protected MediaPeriodId getMediaPeriodIdForChildMediaPeriodId(MediaPeriodId mediaPeriodId) {
    if (playingPreloadedMediaPeriodAndId != null
        && mediaPeriodIdEqualsWithoutWindowSequenceNumber(
            mediaPeriodId, checkNotNull(playingPreloadedMediaPeriodAndId).second)) {
      return checkNotNull(playingPreloadedMediaPeriodAndId).second;
    }
    return mediaPeriodId;
  }

  @Override
  public void releasePeriod(MediaPeriod mediaPeriod) {
    PreloadMediaPeriod preloadMediaPeriod = ((PreloadMediaPeriod) mediaPeriod);
    if (preloadingMediaPeriodAndKey != null
        && preloadMediaPeriod == checkNotNull(preloadingMediaPeriodAndKey).first) {
      preloadingMediaPeriodAndKey = null;
    } else if (playingPreloadedMediaPeriodAndId != null
        && preloadMediaPeriod == checkNotNull(playingPreloadedMediaPeriodAndId).first) {
      playingPreloadedMediaPeriodAndId = null;
    }
    mediaSource.releasePeriod(preloadMediaPeriod.mediaPeriod);
  }

  @Override
  protected void releaseSourceInternal() {
    if (!isUsedByPlayer()) {
      onUsedByPlayerNotified = false;
      if (preloadCalled && !releasePreloadMediaSourceCalled) {
        // PlayerId.PRELOAD takes over this source again.
        setPlayerId(PlayerId.PRELOAD);
        maybeSetPlayerIdForAllocator();
      } else {
        timeline = null;
        prepareChildSourceCalled = false;
        super.releaseSourceInternal();
      }
    }
  }

  /**
   * Releases the preloaded resources in {@link PreloadMediaSource}.
   *
   * <p>Can be called from any thread.
   */
  public void releasePreloadMediaSource() {
    synchronized (startPreloadLock) {
      preloadHandler.removeMessages(MSG_PRELOAD);
      releaseHandler.post(() -> {
        if (preloadCalled) {
          loadControl.onReleased(PlayerId.PRELOAD);
        }
        releasePreloadMediaSourceCalled = true;
        preloadCalled = false;
        clearInternal();
        startPositionUs = C.TIME_UNSET;
        onSourcePreparedNotified = false;
        releaseSourceInternal();
        synchronized (startPreloadLock) {
          preloadHandler.removeCallbacksAndMessages(null);
        }
        releaseHandler.removeCallbacksAndMessages(null);
      });
    }
  }

  private boolean isUsedByPlayer() {
    return prepareSourceCalled();
  }

  private void onUsedByPlayer() {
    synchronized (startPreloadLock) {
      preloadHandler.removeMessages(MSG_PRELOAD);
    }
    preloadControl.onUsedByPlayer(this);
    stopInternal();
    onUsedByPlayerNotified = true;
  }

  private void checkForPreloadError() {
    if (!preloading) {
      return;
    }
    try {
      maybeThrowSourceInfoRefreshError();
      if (preloadingMediaPeriodAndKey != null && currentPreloadMediaPeriodCallback != null) {
        PreloadMediaPeriod preloadingMediaPeriod = preloadingMediaPeriodAndKey.first;
        if (!preloadingMediaPeriod.prepared) {
          preloadingMediaPeriod.maybeThrowPrepareError();
        } else {
          preloadingMediaPeriod.maybeThrowStreamError();
        }
      }
      preloadHandler.removeCallbacks(checkForPreloadErrorRunnable);
      preloadHandler.postDelayed(checkForPreloadErrorRunnable, CHECK_FOR_PRELOAD_ERROR_INTERVAL_MS);
    } catch (IOException e) {
      preloadControl.onPreloadError(
          new PreloadException(this.getMediaItem(), /* message= */ null, e), this);
      stopInternal();
    }
  }

  private static boolean mediaPeriodIdEqualsWithoutWindowSequenceNumber(
      MediaPeriodId firstPeriodId, MediaPeriodId secondPeriodId) {
    return firstPeriodId.periodUid.equals(secondPeriodId.periodUid)
        && firstPeriodId.adGroupIndex == secondPeriodId.adGroupIndex
        && firstPeriodId.adIndexInAdGroup == secondPeriodId.adIndexInAdGroup
        && firstPeriodId.nextAdGroupIndex == secondPeriodId.nextAdGroupIndex;
  }

  private void maybeSetPlayerIdForAllocator() {
    if (allocator instanceof PlayerIdAwareAllocator) {
      ((PlayerIdAwareAllocator) allocator).setPlayerId(getPlayerId());
    }
  }

  private class PreloadMediaPeriodCallback implements MediaPeriod.Callback {

    private final long periodStartPositionUs;
    private boolean trackSelected;
    private int continueLoadingRetryCountBeforeCallingPreloadControlAgain;
    private @Nullable Runnable maybeContinueLoadingRunnable;
    private boolean onLoadToTheEndOfSourceNotified;

    public PreloadMediaPeriodCallback(long periodStartPositionUs) {
      this.periodStartPositionUs = periodStartPositionUs;
      continueLoadingRetryCountBeforeCallingPreloadControlAgain = C.LENGTH_UNSET;
    }

    private void cancelMaybeContinueLoading() {
      if (maybeContinueLoadingRunnable != null) {
        preloadHandler.removeCallbacks(maybeContinueLoadingRunnable);
        maybeContinueLoadingRunnable = null;
      }
    }

    @Override
    public void onPrepared(MediaPeriod mediaPeriod) {
      preloadHandler.post(() -> {
        if (!preloading
            || currentPreloadMediaPeriodCallback != this
            || preloadingMediaPeriodAndKey == null
            || isUsedByPlayer()) {
          return;
        }
        PreloadMediaPeriod preloadMediaPeriod = (PreloadMediaPeriod) mediaPeriod;
        TrackGroupArray trackGroups = preloadMediaPeriod.getTrackGroups();
        @Nullable TrackSelectorResult trackSelectorResult = null;
        MediaPeriodKey key = checkNotNull(preloadingMediaPeriodAndKey).second;
        MediaPeriodId mediaPeriodId = key.mediaPeriodId;
        try {
          trackSelectorResult =
              trackSelector.selectTracks(
                  rendererCapabilities, trackGroups, mediaPeriodId, checkNotNull(timeline));
        } catch (ExoPlaybackException e) {
          Log.e(TAG, "Failed to select tracks", e);
        }
        if (trackSelectorResult == null) {
          stopInternal();
          return;
        }
        preloadMediaPeriod.selectTracksForPreloading(
            trackSelectorResult.selections, periodStartPositionUs);
        trackSelected = true;
        if (!preloadControl.onTracksSelected(PreloadMediaSource.this)) {
          stopInternal();
          return;
        }
        loadControl.onTracksSelected(
            createLoadControlParameters(
                getPlayerId(),
                checkNotNull(timeline),
                mediaPeriodId,
                mediaPeriod.getBufferedPositionUs()),
            trackGroups,
            trackSelectorResult.selections);
        if (preloadMediaPeriod.hasContinuedLoadingForCurrentTrackSelection()
            && maybeStopLoadingForBufferedPosition(preloadMediaPeriod)) {
          return;
        }
        maybeContinueLoading(preloadMediaPeriod, mediaPeriodId);
      });
    }

    @Override
    public void onContinueLoadingRequested(MediaPeriod mediaPeriod) {
      preloadHandler.post(() -> {
        if (!preloading
            || currentPreloadMediaPeriodCallback != this
            || preloadingMediaPeriodAndKey == null
            || isUsedByPlayer()) {
          return;
        }
        PreloadMediaPeriod preloadMediaPeriod = (PreloadMediaPeriod) mediaPeriod;
        if (trackSelected && maybeStopLoadingForBufferedPosition(preloadMediaPeriod)) {
          return;
        }
        MediaPeriodKey key = checkNotNull(preloadingMediaPeriodAndKey).second;
        maybeContinueLoading(preloadMediaPeriod, key.mediaPeriodId);
      });
    }

    /**
     * Stops loading if the period is loaded to the end of the source or the preload control doesn't
     * want to continue loading for the current buffered position.
     *
     * @return Whether preloading was stopped.
     */
    private boolean maybeStopLoadingForBufferedPosition(MediaPeriod mediaPeriod) {
      long bufferedPositionUs = mediaPeriod.getBufferedPositionUs();
      if (bufferedPositionUs == C.TIME_END_OF_SOURCE) {
        onLoadToTheEndOfSource();
        return true;
      }
      if (!preloadControl.onContinueLoadingRequested(
          PreloadMediaSource.this, bufferedPositionUs - periodStartPositionUs)) {
        stopInternal();
        return true;
      }
      return false;
    }

    private void maybeContinueLoading(MediaPeriod mediaPeriod, MediaPeriodId mediaPeriodId) {
      if (!preloading
          || currentPreloadMediaPeriodCallback != this
          || preloadingMediaPeriodAndKey == null
          || preloadingMediaPeriodAndKey.first != mediaPeriod) {
        return;
      }
      if (maybeContinueLoadingRunnable != null) {
        // Remove other pending maybeContinueLoadingRunnable that are handled by this invocation.
        preloadHandler.removeCallbacks(maybeContinueLoadingRunnable);
        maybeContinueLoadingRunnable = null;
      }

      LoadControl.Parameters parameters =
          createLoadControlParameters(
              getPlayerId(),
              checkNotNull(timeline),
              mediaPeriodId,
              trackSelected ? mediaPeriod.getBufferedPositionUs() : 0L);
      if (loadControl.shouldContinueLoading(parameters)) {
        continueLoadingRetryCountBeforeCallingPreloadControlAgain = C.LENGTH_UNSET;
        mediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(periodStartPositionUs).build());
        if (trackSelected && mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE) {
          onLoadToTheEndOfSource();
        }
        return;
      }

      // LoadControl refuses loading.
      if (continueLoadingRetryCountBeforeCallingPreloadControlAgain != C.LENGTH_UNSET
          && continueLoadingRetryCountBeforeCallingPreloadControlAgain
              < CONTINUE_LOADING_RETRY_COUNT) {
        // The continueLoadingRetryCountBeforeCallingPreloadControlAgain still hasn't exhausted the
        // allowed times, we will keep retrying maybeContinueLoading before letting PreloadControl
        // know to take more actions.
        continueLoadingRetryCountBeforeCallingPreloadControlAgain++;
      } else if (preloadControl.onLoadingUnableToContinue(PreloadMediaSource.this)) {
        // The continueLoadingRetryCountBeforeCallingPreloadControlAgain has exhausted the allowed
        // times before continue loading, and we have let the PreloadControl know to make more
        // allocations available for this PreloadMediaSource, then we reset the retry count and
        // start to retry again.
        continueLoadingRetryCountBeforeCallingPreloadControlAgain = 0;
      } else {
        // The PreloadControl cannot do more to make allocations available for this
        // PreloadMediaSource. Then we will still keep retrying maybeContinueLoading just in case
        // some allocations become available by any other means.
        continueLoadingRetryCountBeforeCallingPreloadControlAgain = C.LENGTH_UNSET;
      }
      if (!preloading || currentPreloadMediaPeriodCallback != this) {
        return;
      }
      maybeContinueLoadingRunnable = () -> maybeContinueLoading(mediaPeriod, mediaPeriodId);
      preloadHandler.postDelayed(maybeContinueLoadingRunnable, MAYBE_CONTINUE_LOADING_INTERVAL_MS);
    }

    private LoadControl.Parameters createLoadControlParameters(
        PlayerId playerId,
        Timeline timeline,
        MediaPeriodId mediaPeriodId,
        long bufferedDurationUs) {
      return new LoadControl.Parameters(
          playerId,
          timeline,
          mediaPeriodId,
          /* playbackPositionUs= */ 0L,
          bufferedDurationUs,
          /* playbackSpeed= */ 1f,
          /* playWhenReady= */ false,
          /* rebuffering= */ false,
          /* targetLiveOffsetUs= */ C.TIME_UNSET,
          /* lastRebufferRealtimeMs= */ C.TIME_UNSET);
    }

    private void onLoadToTheEndOfSource() {
      if (!onLoadToTheEndOfSourceNotified) {
        preloadControl.onLoadedToTheEndOfSource(PreloadMediaSource.this);
        onLoadToTheEndOfSourceNotified = true;
      }
      stopInternal();
    }
  }

  private static class MediaPeriodKey {

    public final MediaSource.MediaPeriodId mediaPeriodId;
    private final Long startPositionUs;

    public MediaPeriodKey(MediaSource.MediaPeriodId mediaPeriodId, long startPositionUs) {
      this.mediaPeriodId = mediaPeriodId;
      this.startPositionUs = startPositionUs;
    }

    @Override
    public boolean equals(@Nullable Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof MediaPeriodKey)) {
        return false;
      }
      MediaPeriodKey mediaPeriodKey = (MediaPeriodKey) other;
      // The MediaPeriodId.windowSequenceNumber is intentionally left out of equals to ensure we
      // detect the "same" media even if it's used with a different sequence number.
      return mediaPeriodIdEqualsWithoutWindowSequenceNumber(
              this.mediaPeriodId, mediaPeriodKey.mediaPeriodId)
          && startPositionUs.equals(mediaPeriodKey.startPositionUs);
    }

    @Override
    public int hashCode() {
      // The MediaPeriodId.windowSequenceNumber is intentionally left out of hashCode to ensure we
      // detect the "same" media even if it's used with a different sequence number.
      int result = 17;
      result = 31 * result + mediaPeriodId.periodUid.hashCode();
      result = 31 * result + mediaPeriodId.adGroupIndex;
      result = 31 * result + mediaPeriodId.adIndexInAdGroup;
      result = 31 * result + mediaPeriodId.nextAdGroupIndex;
      result = 31 * result + startPositionUs.intValue();
      return result;
    }
  }
}
