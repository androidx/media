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
import static java.lang.Math.abs;
import static java.lang.annotation.ElementType.TYPE_USE;

import android.content.Context;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRendererCapabilitiesList;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.PlaybackLooperProvider;
import androidx.media3.exoplayer.RendererCapabilitiesList;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SampleQueue;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import com.google.common.base.Predicate;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;

/**
 * A preload manager that preloads with the {@link PreloadMediaSource} to load the media data into
 * the {@link SampleQueue}.
 */
@UnstableApi
public final class DefaultPreloadManager
    extends BasePreloadManager<Integer, DefaultPreloadManager.PreloadStatus> {

  /** A builder for {@link DefaultPreloadManager} instances. */
  public static final class Builder extends BuilderBase<Integer, PreloadStatus> {

    private final Context context;
    private DataSource.@Nullable Factory dataSourceFactory;
    private PlaybackLooperProvider preloadLooperProvider;
    private TrackSelector.Factory trackSelectorFactory;
    private Supplier<BandwidthMeter> bandwidthMeterSupplier;
    private Supplier<RenderersFactory> renderersFactorySupplier;
    private Supplier<LoadControl> loadControlSupplier;
    private @Nullable Cache cache;
    private Executor cachingExecutor;
    private boolean removeCachedContentOnSourceRelease;
    private Clock clock;
    private boolean buildCalled;
    private boolean buildExoPlayerCalled;

    /**
     * Creates a builder.
     *
     * @param context A {@link Context}.
     * @param targetPreloadStatusControl A {@link TargetPreloadStatusControl}.
     */
    public Builder(
        Context context,
        TargetPreloadStatusControl<Integer, PreloadStatus> targetPreloadStatusControl) {
      this(context, new SimpleRankingDataComparator(), targetPreloadStatusControl);
    }

    /**
     * Creates a builder.
     *
     * @param context A {@link Context}.
     * @param rankingDataComparator A {@link SimpleRankingDataComparator}.
     * @param targetPreloadStatusControl A {@link TargetPreloadStatusControl}.
     */
    public Builder(
        Context context,
        SimpleRankingDataComparator rankingDataComparator,
        TargetPreloadStatusControl<Integer, PreloadStatus> targetPreloadStatusControl) {
      super(
          rankingDataComparator,
          targetPreloadStatusControl,
          new DefaultMediaSourceFactorySupplier(context));
      this.context = context;
      this.preloadLooperProvider = new PlaybackLooperProvider();
      this.trackSelectorFactory = DefaultTrackSelector::new;
      this.bandwidthMeterSupplier = () -> DefaultBandwidthMeter.getSingletonInstance(context);
      this.renderersFactorySupplier = Suppliers.memoize(() -> new DefaultRenderersFactory(context));
      this.loadControlSupplier = Suppliers.memoize(DefaultLoadControl::new);
      this.cachingExecutor = Runnable::run;
      this.removeCachedContentOnSourceRelease = true;
      this.clock = Clock.DEFAULT;
    }

    /**
     * @deprecated Use {@link #setMediaSourceFactorySupplier(MediaSourceFactorySupplier)} instead.
     *     If an app still uses this method, it should be aware that the set {@link
     *     MediaSource.Factory} may not have the {@link #setCache(Cache) set Cache} and {@link
     *     #setDataSourceFactory(DataSource.Factory) set DataSource.Factory} injected.
     */
    @Deprecated
    @CanIgnoreReturnValue
    public Builder setMediaSourceFactory(MediaSource.Factory mediaSourceFactory) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.mediaSourceFactorySupplier =
          new MediaSourceFactorySupplier() {
            @Override
            @CanIgnoreReturnValue
            public MediaSourceFactorySupplier setCache(@Nullable Cache cache) {
              return this;
            }

            @Override
            @CanIgnoreReturnValue
            public MediaSourceFactorySupplier setDataSourceFactory(
                DataSource.@Nullable Factory dataSourceFactory) {
              return this;
            }

            @Override
            public MediaSource.Factory get() {
              return mediaSourceFactory;
            }
          };
      return this;
    }

    /**
     * Sets the {@link MediaSourceFactorySupplier} which supplies the {@link MediaSource.Factory}
     * that will be used by the built {@link DefaultPreloadManager} and {@link ExoPlayer}.
     *
     * <p>The default is a {@link MediaSourceFactorySupplier} that creates a {@link
     * DefaultMediaSourceFactory} with the {@linkplain #setCache(Cache) set cache} and the
     * {@linkplain #setDataSourceFactory(DataSource.Factory) set DataSource.Factory}.
     *
     * @param mediaSourceFactorySupplier A {@link MediaSourceFactorySupplier}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setMediaSourceFactorySupplier(
        MediaSourceFactorySupplier mediaSourceFactorySupplier) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.mediaSourceFactorySupplier =
          mediaSourceFactorySupplier.setCache(cache).setDataSourceFactory(dataSourceFactory);
      return this;
    }

    /**
     * Sets the {@link DataSource.Factory} that will be used by the built {@link
     * DefaultPreloadManager} and {@link ExoPlayer}.
     *
     * <p>The {@link DataSource.Factory} will be used as the upstream {@link DataSource.Factory} for
     * caching the media items, and propagated to the {@link MediaSource.Factory} used by {@link
     * DefaultPreloadManager} and {@link ExoPlayer} for media source creation. Once set, the {@link
     * DataSource.Factory} will be passed into the existing {@linkplain
     * MediaSourceFactorySupplier#setDataSourceFactory(DataSource.Factory)
     * MediaSourceFactorySupplier} on this builder, and the {@link MediaSourceFactorySupplier} later
     * set to this builder.
     *
     * @param dataSourceFactory A {@link DataSource.Factory}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setDataSourceFactory(DataSource.Factory dataSourceFactory) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.dataSourceFactory = dataSourceFactory;
      this.mediaSourceFactorySupplier.setDataSourceFactory(dataSourceFactory);
      return this;
    }

    /**
     * Sets the {@link RenderersFactory} that will be used by the built {@link
     * DefaultPreloadManager} and {@link ExoPlayer}.
     *
     * <p>The default is a {@link DefaultRenderersFactory}.
     *
     * @param renderersFactory A {@link RenderersFactory}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setRenderersFactory(RenderersFactory renderersFactory) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.renderersFactorySupplier = () -> renderersFactory;
      return this;
    }

    /**
     * Sets the {@link TrackSelector.Factory} that will be used by the built {@link
     * DefaultPreloadManager} and {@link ExoPlayer}.
     *
     * <p>The default is a {@link TrackSelector.Factory} that always creates a new {@link
     * DefaultTrackSelector}.
     *
     * @param trackSelectorFactory A {@link TrackSelector.Factory}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setTrackSelectorFactory(TrackSelector.Factory trackSelectorFactory) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.trackSelectorFactory = trackSelectorFactory;
      return this;
    }

    /**
     * Sets the {@link LoadControl} that will be used by the built {@link DefaultPreloadManager} and
     * {@link ExoPlayer}.
     *
     * <p>The default is a {@link DefaultLoadControl}.
     *
     * @param loadControl A {@link LoadControl}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setLoadControl(LoadControl loadControl) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.loadControlSupplier = () -> loadControl;
      return this;
    }

    /**
     * Sets the {@link BandwidthMeter} that will be used by the built {@link DefaultPreloadManager}
     * and {@link ExoPlayer}.
     *
     * <p>The default is a {@link DefaultBandwidthMeter}.
     *
     * @param bandwidthMeter A {@link BandwidthMeter}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     * @throws IllegalArgumentException If {@code bandwidthMeter} is {@link BandwidthMeter#NO_OP}.
     */
    @CanIgnoreReturnValue
    public Builder setBandwidthMeter(BandwidthMeter bandwidthMeter) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      checkArgument(bandwidthMeter != BandwidthMeter.NO_OP);
      this.bandwidthMeterSupplier = () -> bandwidthMeter;
      return this;
    }

    /**
     * Sets the {@link Looper} that will be used for preload and playback.
     *
     * <p>The backing thread should run with priority {@link Process#THREAD_PRIORITY_AUDIO} and
     * should handle messages within 10ms.
     *
     * <p>The default is a looper that is associated with a new thread created internally.
     *
     * @param preloadLooper A {@link Looper}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called, or when the {@linkplain
     *     Looper#getMainLooper() main looper} is passed in.
     */
    @CanIgnoreReturnValue
    public Builder setPreloadLooper(Looper preloadLooper) {
      checkState(!buildCalled && !buildExoPlayerCalled && preloadLooper != Looper.getMainLooper());
      this.preloadLooperProvider = new PlaybackLooperProvider(preloadLooper);
      return this;
    }

    /**
     * Sets the {@link Cache} that will be used by the built {@link DefaultPreloadManager} and
     * {@link ExoPlayer}.
     *
     * <p>The {@link Cache} will be used for caching the media items, and propagated to the {@link
     * MediaSource.Factory} used by {@link DefaultPreloadManager} and {@link ExoPlayer} for media
     * source creation. Once set, the {@link Cache} will be passed into the existing {@linkplain
     * MediaSourceFactorySupplier#setCache(Cache) MediaSourceFactorySupplier} on this builder, and
     * the {@link MediaSourceFactorySupplier} later set to this builder.
     *
     * <p>The default is {@code null}. If an app will return {@link
     * PreloadStatus#specifiedRangeCached(long, long)} or {@link
     * PreloadStatus#specifiedRangeCached(long)} in its implementation of {@link
     * TargetPreloadStatusControl}, a non-null instance must be passed.
     *
     * @param cache A {@link Cache}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setCache(@Nullable Cache cache) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.cache = cache;
      this.mediaSourceFactorySupplier.setCache(cache);
      return this;
    }

    /**
     * Sets an {@link Executor} used to cache data.
     *
     * <p>The default is {@code Runnable::run}, which will cause each caching task to download data
     * on a separate download thread. Passing an {@link Executor} that uses multiple threads will
     * speed up caching tasks that can be split into smaller parts for parallel execution.
     *
     * @param executor An {@link Executor}.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setCachingExecutor(Executor executor) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.cachingExecutor = executor;
      return this;
    }

    /**
     * Sets whether cached content should be removed when a managed source is released from the
     * {@link DefaultPreloadManager} (via {@link DefaultPreloadManager#remove(MediaItem)}, {@link
     * DefaultPreloadManager#remove(MediaSource)}, {@link
     * DefaultPreloadManager#removeMediaItems(List)}, {@link
     * DefaultPreloadManager#removeMediaSources(List)}, {@link DefaultPreloadManager#reset()}, or
     * {@link DefaultPreloadManager#release()}).
     *
     * <p>The default is {@code true}. Set this to {@code false} when the cached content should be
     * retained across source releases and the cached content eviction will be managed by the {@link
     * Cache} itself. Any in-progress pre-caching is still canceled when a source is released even
     * when set to {@code false}; only already-cached content is retained.
     *
     * @param removeCachedContentOnSourceRelease Whether cached content should be removed when a
     *     source is released.
     * @return This builder.
     * @throws IllegalStateException If {@link #build()}, {@link #buildExoPlayer()} or {@link
     *     #buildExoPlayer(ExoPlayer.Builder)} has already been called.
     */
    @CanIgnoreReturnValue
    public Builder setRemoveCachedContentOnSourceRelease(
        boolean removeCachedContentOnSourceRelease) {
      checkState(!buildCalled && !buildExoPlayerCalled);
      this.removeCachedContentOnSourceRelease = removeCachedContentOnSourceRelease;
      return this;
    }

    /**
     * Sets the {@link Clock} that will be used the {@link DefaultPreloadManager}. Should only be
     * set for testing purposes.
     *
     * @return This builder.
     */
    @VisibleForTesting
    @CanIgnoreReturnValue
    public Builder setClock(Clock clock) {
      this.clock = clock;
      return this;
    }

    /**
     * Builds an {@link ExoPlayer}.
     *
     * <p>See {@link #buildExoPlayer(ExoPlayer.Builder)} for the list of values populated on and
     * resulting from this builder that the built {@link ExoPlayer} uses.
     *
     * <p>For the other configurations than above, the built {@link ExoPlayer} uses the default
     * values, see {@link ExoPlayer.Builder#Builder(Context)} for the list of default values.
     *
     * @return An {@link ExoPlayer} instance.
     */
    public ExoPlayer buildExoPlayer() {
      return buildExoPlayer(new ExoPlayer.Builder(context));
    }

    /**
     * Builds an {@link ExoPlayer} with an {@link ExoPlayer.Builder} passed in.
     *
     * <p>The built {@link ExoPlayer} uses the following values populated on and resulting from this
     * builder:
     *
     * <ul>
     *   <li>{@link #setMediaSourceFactorySupplier(MediaSourceFactorySupplier)} MediaSource.Factory}
     *   <li>{@link #setRenderersFactory(RenderersFactory) RenderersFactory}
     *   <li>{@link #setTrackSelectorFactory(TrackSelector.Factory) TrackSelector.Factory}
     *   <li>{@link #setLoadControl(LoadControl) LoadControl}
     *   <li>{@link #setBandwidthMeter(BandwidthMeter) BandwidthMeter}
     *   <li>{@linkplain #setPreloadLooper(Looper)} preload looper}
     * </ul>
     *
     * <p>For the other configurations than above, the built {@link ExoPlayer} uses the values from
     * the passed {@link ExoPlayer.Builder}.
     *
     * @param exoPlayerBuilder An {@link ExoPlayer.Builder} that is used to build the {@link
     *     ExoPlayer}.
     * @return An {@link ExoPlayer} instance.
     */
    public ExoPlayer buildExoPlayer(ExoPlayer.Builder exoPlayerBuilder) {
      buildExoPlayerCalled = true;
      return exoPlayerBuilder
          .setMediaSourceFactory(mediaSourceFactorySupplier.get())
          .setBandwidthMeter(bandwidthMeterSupplier.get())
          .setRenderersFactory(renderersFactorySupplier.get())
          .setLoadControl(loadControlSupplier.get())
          .setPlaybackLooperProvider(preloadLooperProvider)
          .setTrackSelector(trackSelectorFactory.createTrackSelector(context))
          .build();
    }

    /**
     * Builds a {@link DefaultPreloadManager} instance.
     *
     * @throws IllegalStateException If this method has already been called.
     */
    @Override
    public DefaultPreloadManager build() {
      checkState(!buildCalled);
      buildCalled = true;
      return new DefaultPreloadManager(this);
    }
  }

  /** Defines the preload status for the {@link DefaultPreloadManager}. */
  public static final class PreloadStatus {

    /**
     * Stages for the preload status. One of {@link #STAGE_NOT_PRELOADED}, {@link
     * #STAGE_SPECIFIED_RANGE_CACHED}, {@link #STAGE_SOURCE_PREPARED}, {@link
     * #STAGE_TRACKS_SELECTED} or {@link #STAGE_SPECIFIED_RANGE_LOADED}.
     */
    @Documented
    @Retention(RetentionPolicy.SOURCE)
    @Target(TYPE_USE)
    @IntDef(
        value = {
          STAGE_NOT_PRELOADED,
          STAGE_SPECIFIED_RANGE_CACHED,
          STAGE_SOURCE_PREPARED,
          STAGE_TRACKS_SELECTED,
          STAGE_SPECIFIED_RANGE_LOADED
        })
    public @interface Stage {}

    /** The media item has not preloaded yet. */
    public static final int STAGE_NOT_PRELOADED = Integer.MIN_VALUE;

    /**
     * The media item has been cached for a specific range defined by {@code startPositionMs} and
     * {@code durationMs}.
     */
    public static final int STAGE_SPECIFIED_RANGE_CACHED = -1;

    /** The {@link PreloadMediaSource} has completed preparation. */
    public static final int STAGE_SOURCE_PREPARED = 0;

    /** The {@link PreloadMediaSource} has tracks selected. */
    public static final int STAGE_TRACKS_SELECTED = 1;

    /**
     * The {@link PreloadMediaSource} has been loaded for a specific range defined by {@code
     * startPositionMs} and {@code durationMs}.
     */
    public static final int STAGE_SPECIFIED_RANGE_LOADED = 2;

    /** A {@link PreloadStatus} indicating that the media item should not be preloaded. */
    public static final PreloadStatus PRELOAD_STATUS_NOT_PRELOADED =
        new PreloadStatus(
            STAGE_NOT_PRELOADED, /* startPositionMs= */ C.TIME_UNSET, /* durationMs= */ 0);

    /** A {@link PreloadStatus} indicating that the source has completed preparation. */
    public static final PreloadStatus PRELOAD_STATUS_SOURCE_PREPARED =
        new PreloadStatus(
            STAGE_SOURCE_PREPARED, /* startPositionMs= */ C.TIME_UNSET, /* durationMs= */ 0);

    /** A {@link PreloadStatus} indicating that the source has tracks selected. */
    public static final PreloadStatus PRELOAD_STATUS_TRACKS_SELECTED =
        new PreloadStatus(
            STAGE_TRACKS_SELECTED, /* startPositionMs= */ C.TIME_UNSET, /* durationMs= */ 0);

    /** The stage for the preload status. */
    public final @Stage int stage;

    /**
     * The start position in milliseconds from which the source should be loaded, or {@link
     * C#TIME_UNSET} to indicate the default start position.
     */
    public final long startPositionMs;

    /**
     * The duration in milliseconds for which the source should be loaded from the {@code
     * startPositionMs}, or {@link C#TIME_UNSET} to indicate that the source should be loaded to end
     * of source.
     */
    public final long durationMs;

    private PreloadStatus(@Stage int stage, long startPositionMs, long durationMs) {
      checkArgument(startPositionMs == C.TIME_UNSET || startPositionMs >= 0);
      checkArgument(durationMs == C.TIME_UNSET || durationMs >= 0);
      this.stage = stage;
      this.startPositionMs = startPositionMs;
      this.durationMs = durationMs;
    }

    /**
     * Returns a {@link PreloadStatus} indicating to load the source from the default start position
     * and for the specified duration (in milliseconds).
     */
    public static PreloadStatus specifiedRangeLoaded(long durationMs) {
      return new PreloadStatus(
          STAGE_SPECIFIED_RANGE_LOADED, /* startPositionMs= */ C.TIME_UNSET, durationMs);
    }

    /**
     * Returns a {@link PreloadStatus} indicating to load the source from the specified start
     * position (in milliseconds) and for the specified duration (in milliseconds).
     */
    public static PreloadStatus specifiedRangeLoaded(long startPositionMs, long durationMs) {
      return new PreloadStatus(STAGE_SPECIFIED_RANGE_LOADED, startPositionMs, durationMs);
    }

    /**
     * Returns a {@link PreloadStatus} indicating to cache the media item from the default start
     * position and for the specified duration (in milliseconds).
     */
    public static PreloadStatus specifiedRangeCached(long durationMs) {
      return new PreloadStatus(
          STAGE_SPECIFIED_RANGE_CACHED, /* startPositionMs= */ C.TIME_UNSET, durationMs);
    }

    /**
     * Returns a {@link PreloadStatus} indicating to cache the media item from the specified start
     * position (in milliseconds) and for the specified duration (in milliseconds).
     */
    public static PreloadStatus specifiedRangeCached(long startPositionMs, long durationMs) {
      return new PreloadStatus(STAGE_SPECIFIED_RANGE_CACHED, startPositionMs, durationMs);
    }

    private boolean isPreloadingCategory() {
      return stage == STAGE_SOURCE_PREPARED
          || stage == STAGE_TRACKS_SELECTED
          || stage == STAGE_SPECIFIED_RANGE_LOADED;
    }

    private boolean isPreCachingCategory() {
      return stage == STAGE_SPECIFIED_RANGE_CACHED;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (this == obj) {
        return true;
      }
      if (obj == null || getClass() != obj.getClass()) {
        return false;
      }
      PreloadStatus other = (PreloadStatus) obj;
      return stage == other.stage
          && startPositionMs == other.startPositionMs
          && durationMs == other.durationMs;
    }

    @Override
    public int hashCode() {
      int result = 17;
      result = 31 * result + stage;
      result = 31 * result + (int) startPositionMs;
      result = 31 * result + (int) durationMs;
      return result;
    }
  }

  /**
   * A {@link RankingDataComparator} which compares the ranks of the media items based on their
   * distances to the {@linkplain #setCurrentPlayingIndex(int) index of current playing media item}.
   */
  public static class SimpleRankingDataComparator implements RankingDataComparator<Integer> {

    private int currentPlayingIndex;
    private @Nullable InvalidationListener invalidationListener;

    /** Creates a {@link SimpleRankingDataComparator}. */
    public SimpleRankingDataComparator() {
      this.currentPlayingIndex = C.INDEX_UNSET;
    }

    @Override
    public final void setInvalidationListener(@Nullable InvalidationListener invalidationListener) {
      this.invalidationListener = invalidationListener;
    }

    /**
     * Sets the index of the current playing media.
     *
     * @param currentPlayingIndex The index of current playing media.
     * @throws IllegalStateException If this comparator is attached to a {@link
     *     DefaultPreloadManager} and this method is called from {@link
     *     TargetPreloadStatusControl#getTargetPreloadStatus}.
     */
    public final void setCurrentPlayingIndex(int currentPlayingIndex) {
      if (currentPlayingIndex != this.currentPlayingIndex) {
        this.currentPlayingIndex = currentPlayingIndex;
        if (invalidationListener != null) {
          invalidationListener.onRankingDataComparatorInvalidated();
        }
      }
    }

    /**
     * Compares the ranks of two media items based on their distances to the current playing index.
     * The media item with lower rank will be preloaded earlier than the other. If the ranks of the
     * two media items are equal, the relative preload order of them is arbitrary.
     *
     * <p>Apps can override this method if a more fine-tuned comparison logic is needed.
     *
     * @param o1 The index of the first media item to be compared.
     * @param o2 The index of the second media item to be compared.
     * @return A negative integer, zero, or a positive integer as the rank of the first media item
     *     is less than, equal to, or greater than the second.
     */
    @Override
    public int compare(Integer o1, Integer o2) {
      return Integer.compare(abs(o1 - currentPlayingIndex), abs(o2 - currentPlayingIndex));
    }

    /** Returns the index of the current playing media, or {@link C#INDEX_UNSET} if not set. */
    protected final int getCurrentPlayingIndex() {
      return currentPlayingIndex;
    }
  }

  private final RendererCapabilitiesList rendererCapabilitiesList;
  private final TrackSelector trackSelector;
  private final PlaybackLooperProvider preloadLooperProvider;
  private final PreloadMediaSource.Factory preloadMediaSourceFactory;
  private final @Nullable HandlerThread preCacheThread;
  private final PreCacheHelper.@Nullable Factory preCacheHelperFactory;
  private final boolean removeCachedContentOnSourceRelease;
  private final HandlerWrapper preloadHandler;
  private boolean releaseCalled;

  private DefaultPreloadManager(Builder builder) {
    super(
        builder.rankingDataComparator,
        builder.targetPreloadStatusControl,
        builder.mediaSourceFactorySupplier.get());
    rendererCapabilitiesList =
        new DefaultRendererCapabilitiesList.Factory(builder.renderersFactorySupplier.get())
            .createRendererCapabilitiesList();
    preloadLooperProvider = builder.preloadLooperProvider;
    trackSelector = builder.trackSelectorFactory.createTrackSelector(builder.context);
    BandwidthMeter bandwidthMeter = builder.bandwidthMeterSupplier.get();
    trackSelector.init(trackSelector::onParametersActivated, bandwidthMeter);
    Looper preloadLooper = preloadLooperProvider.obtainLooper();
    preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
                builder.mediaSourceFactorySupplier.get(),
                new PreloadMediaSourceControl(),
                trackSelector,
                bandwidthMeter,
                rendererCapabilitiesList.getRendererCapabilities(),
                builder.loadControlSupplier.get(),
                preloadLooper)
            .setClock(builder.clock);
    @Nullable Cache cache = builder.cache;
    if (cache != null) {
      preCacheThread = new HandlerThread("DefaultPreloadManager:PreCacheHelper");
      preCacheThread.start();
      DataSource.Factory upstreamDataSourceFactory =
          builder.dataSourceFactory != null
              ? builder.dataSourceFactory
              : new DefaultDataSource.Factory(builder.context);
      preCacheHelperFactory =
          new PreCacheHelper.Factory(
                  builder.context, cache, upstreamDataSourceFactory, preCacheThread.getLooper())
              .setDownloadExecutor(builder.cachingExecutor)
              .setListener(new PreCacheHelperListener());
    } else {
      preCacheThread = null;
      preCacheHelperFactory = null;
    }
    removeCachedContentOnSourceRelease = builder.removeCachedContentOnSourceRelease;
    preloadHandler = builder.clock.createHandler(preloadLooper, /* callback= */ null);
  }

  /**
   * Sets the index of the current playing media.
   *
   * @param currentPlayingIndex The index of current playing media.
   * @throws IllegalStateException If this method is called from {@link
   *     TargetPreloadStatusControl#getTargetPreloadStatus}.
   */
  public void setCurrentPlayingIndex(int currentPlayingIndex) {
    verifyNotQueryingTargetPreloadStatus();
    SimpleRankingDataComparator rankingDataComparator =
        (SimpleRankingDataComparator) this.rankingDataComparator;
    rankingDataComparator.setCurrentPlayingIndex(currentPlayingIndex);
  }

  @Override
  protected MediaSourceHolder createMediaSourceHolder(
      MediaItem mediaItem, @Nullable MediaSource mediaSource, Integer rankingData) {
    PreloadMediaSource preloadMediaSource =
        mediaSource != null
            ? preloadMediaSourceFactory.createMediaSource(mediaSource)
            : preloadMediaSourceFactory.createMediaSource(mediaItem);
    return new PreloadMediaSourceHolder(mediaItem, preloadMediaSource, rankingData);
  }

  @Override
  protected void preloadMediaSourceHolderInternal(
      MediaSourceHolder mediaSourceHolder, PreloadStatus targetPreloadStatus) {
    if (releaseCalled) {
      return;
    }
    checkArgument(mediaSourceHolder instanceof PreloadMediaSourceHolder);
    PreloadMediaSourceHolder preloadMediaSourceHolder =
        (PreloadMediaSourceHolder) mediaSourceHolder;
    PreloadMediaSource preloadMediaSource = preloadMediaSourceHolder.getMediaSource();
    maybeClearPreloadMediaSource(preloadMediaSource, targetPreloadStatus);
    if (targetPreloadStatus.stage != PreloadStatus.STAGE_SPECIFIED_RANGE_CACHED
        && preloadMediaSourceHolder.preCacheHelper != null) {
      preloadMediaSourceHolder.preCacheHelper.stop();
    }
    if (targetPreloadStatus.equals(PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED)) {
      onSkipped(
          preloadMediaSource,
          preloadStatus -> preloadStatus.stage == PreloadStatus.STAGE_NOT_PRELOADED);
    } else if (targetPreloadStatus.stage == PreloadStatus.STAGE_SPECIFIED_RANGE_CACHED) {
      if (preloadMediaSourceHolder.preCacheHelper == null) {
        PreCacheHelper.Factory preCacheHelperFactory =
            checkNotNull(
                this.preCacheHelperFactory, "DefaultPreloadManager wasn't configured with a Cache");
        preloadMediaSourceHolder.preCacheHelper =
            preCacheHelperFactory.create(mediaSourceHolder.mediaItem);
      }
      checkNotNull(preloadMediaSourceHolder.preCacheHelper)
          .preCache(targetPreloadStatus.startPositionMs, targetPreloadStatus.durationMs);
    } else {
      preloadMediaSource.preload(Util.msToUs(targetPreloadStatus.startPositionMs));
    }
  }

  private void maybeClearPreloadMediaSource(
      PreloadMediaSource preloadMediaSource, PreloadStatus targetPreloadStatus) {
    if (targetPreloadStatus.stage == PreloadStatus.STAGE_NOT_PRELOADED
        || targetPreloadStatus.stage == PreloadStatus.STAGE_SPECIFIED_RANGE_CACHED
        || targetPreloadStatus.stage == PreloadStatus.STAGE_SOURCE_PREPARED) {
      // For simplicity, we only attempt to clear the in-memory sample data when the apps
      // temporarily don't require the current media to be loaded, which means that the cached
      // content on disk may still persist. All data will be removed only when this media is
      // removed from DefaultPreloadManager (unless setRemoveCachedContentOnSourceRelease(false)
      // is set).
      preloadMediaSource.clearAsync();
    } else if (Flags.isEnabled(Flags.FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE)
        && targetPreloadStatus.stage == PreloadStatus.STAGE_TRACKS_SELECTED) {
      // Clear only if samples were already loaded after track selection, so sources already at
      // STAGE_TRACKS_SELECTED keep their prepared MediaPeriod without re-preparing.
      preloadMediaSource.clearIfLoadedAsync();
    }
  }

  @Override
  /* package */ void stopMediaSourceHolder(MediaSourceHolder mediaSourceHolder) {
    if (releaseCalled) {
      return;
    }
    checkArgument(mediaSourceHolder instanceof PreloadMediaSourceHolder);
    PreloadMediaSourceHolder preloadMediaSourceHolder =
        (PreloadMediaSourceHolder) mediaSourceHolder;
    if (preloadMediaSourceHolder.preCacheHelper != null) {
      preloadMediaSourceHolder.preCacheHelper.stop();
    }
    preloadMediaSourceHolder.getMediaSource().stop();
  }

  @Override
  /* package */ void clearMediaSourceHolder(MediaSourceHolder mediaSourceHolder) {
    checkArgument(mediaSourceHolder instanceof PreloadMediaSourceHolder);
    ((PreloadMediaSourceHolder) mediaSourceHolder).getMediaSource().clearAsync();
  }

  @Override
  protected void releaseSourceInternal(MediaSource mediaSource) {
    if (releaseCalled) {
      return;
    }
    checkArgument(mediaSource instanceof PreloadMediaSource);
    ((PreloadMediaSource) mediaSource).releasePreloadMediaSource();
  }

  @Override
  protected void releaseMediaSourceHolderInternal(MediaSourceHolder mediaSourceHolder) {
    if (releaseCalled) {
      return;
    }
    super.releaseMediaSourceHolderInternal(mediaSourceHolder);
    checkArgument(mediaSourceHolder instanceof PreloadMediaSourceHolder);
    PreloadMediaSourceHolder preloadMediaSourceHolder =
        (PreloadMediaSourceHolder) mediaSourceHolder;
    if (preloadMediaSourceHolder.preCacheHelper != null) {
      preloadMediaSourceHolder.preCacheHelper.release(removeCachedContentOnSourceRelease);
      preloadMediaSourceHolder.preCacheHelper = null;
    }
  }

  @Override
  protected void releaseInternal() {
    releaseCalled = true;
    releasePreloadUtils();
    releasePreCacheUtils();
  }

  private void releasePreloadUtils() {
    preloadHandler.post(() -> {
      rendererCapabilitiesList.release();
      trackSelector.release();
      preloadLooperProvider.releaseLooper();
    });
  }

  private void releasePreCacheUtils() {
    if (preCacheThread != null) {
      preCacheThread.quitSafely();
    }
  }

  @VisibleForTesting
  /* package */ @Nullable Looper getPreCacheLooper() {
    return preCacheThread != null ? preCacheThread.getLooper() : null;
  }

  private final class PreCacheHelperListener implements PreCacheHelper.Listener {

    @Override
    public void onPrepared(MediaItem originalMediaItem, MediaItem updatedMediaItem) {
      PreloadStatus targetPreloadStatus =
          getTargetPreloadStatusIfCurrentlyPreloading(originalMediaItem);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreCachingCategory()) {
        // If the originalMediaItem is not the currently pre-caching, skip silently as invalidate()
        // must have called.
        return;
      }
      MediaSource updatedMediaSource =
          preloadMediaSourceFactory.createMediaSource(updatedMediaItem);
      onMediaSourceUpdated(originalMediaItem, updatedMediaSource);
    }

    @Override
    public void onPreCacheCompleted(MediaItem mediaItem) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaItem);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreCachingCategory()) {
        // If the mediaItem is not the currently caching, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      DefaultPreloadManager.this.onCompleted(
          mediaItem, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }

    @Override
    public void onPrepareError(MediaItem mediaItem, IOException error) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaItem);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreCachingCategory()) {
        // If the mediaItem is not the currently caching, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      PreloadException preloadException =
          new PreloadException(mediaItem, /* message= */ null, error);
      DefaultPreloadManager.this.onError(
          preloadException, mediaItem, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }

    @Override
    public void onDownloadError(MediaItem mediaItem, IOException error) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaItem);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreCachingCategory()) {
        // If the mediaItem is not the currently caching, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      PreloadException preloadException =
          new PreloadException(mediaItem, /* message= */ null, error);
      DefaultPreloadManager.this.onError(
          preloadException, mediaItem, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }
  }

  private final class PreloadMediaSourceControl implements PreloadMediaSource.PreloadControl {
    @Override
    public boolean onSourcePrepared(PreloadMediaSource mediaSource) {
      return continueOrCompletePreloading(
          mediaSource,
          /* continueLoadingPredicate= */ status ->
              status.stage > PreloadStatus.STAGE_SOURCE_PREPARED);
    }

    @Override
    public boolean onTracksSelected(PreloadMediaSource mediaSource) {
      return continueOrCompletePreloading(
          mediaSource,
          /* continueLoadingPredicate= */ status ->
              status.stage > PreloadStatus.STAGE_TRACKS_SELECTED);
    }

    @Override
    public boolean onContinueLoadingRequested(
        PreloadMediaSource mediaSource, long bufferedDurationUs) {
      return continueOrCompletePreloading(
          mediaSource,
          /* continueLoadingPredicate= */ status ->
              status.stage == PreloadStatus.STAGE_SPECIFIED_RANGE_LOADED
                  && status.durationMs != C.TIME_UNSET
                  && status.durationMs > Util.usToMs(bufferedDurationUs));
    }

    @Override
    public void onUsedByPlayer(PreloadMediaSource mediaSource) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaSource);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreloadingCategory()) {
        // If the mediaSource is not the currently loading, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      DefaultPreloadManager.this.onSkipped(
          mediaSource, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }

    @Override
    public void onLoadedToTheEndOfSource(PreloadMediaSource mediaSource) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaSource);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreloadingCategory()) {
        // If the mediaSource is not the currently loading, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      DefaultPreloadManager.this.onCompleted(
          mediaSource, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }

    @Override
    public void onPreloadError(PreloadException error, PreloadMediaSource mediaSource) {
      @Nullable PreloadStatus targetPreloadStatus =
          getTargetPreloadStatusIfCurrentlyPreloading(mediaSource);
      if (targetPreloadStatus == null || !targetPreloadStatus.isPreloadingCategory()) {
        // If the mediaSource is not the currently loading, skip silently as invalidate() must have
        // been called, and a new sequence of preloading must have started.
        return;
      }
      DefaultPreloadManager.this.onError(
          error, mediaSource, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
    }

    @Override
    public boolean onLoadingUnableToContinue(PreloadMediaSource mediaSource) {
      int minStageForLoading =
          mediaSource.isLoadingAfterTracksSelected()
              ? PreloadStatus.STAGE_TRACKS_SELECTED
              : PreloadStatus.STAGE_SOURCE_PREPARED;
      return clearMediaSourceHolderIfCurrentlyPreloading(
          mediaSource, status -> status.stage > minStageForLoading);
    }

    private boolean continueOrCompletePreloading(
        PreloadMediaSource mediaSource, Predicate<PreloadStatus> continueLoadingPredicate) {
      PreloadStatus targetPreloadStatus = getTargetPreloadStatusIfCurrentlyPreloading(mediaSource);
      if (targetPreloadStatus != null && targetPreloadStatus.isPreloadingCategory()) {
        if (continueLoadingPredicate.apply(targetPreloadStatus)) {
          return true;
        }
        DefaultPreloadManager.this.onCompleted(
            mediaSource, preloadStatus -> preloadStatus.equals(targetPreloadStatus));
      }
      // If the mediaSource is not the currently loading, skip silently as invalidate() must have
      // been called, and a new sequence of preloading must have started.
      return false;
    }
  }

  private static class DefaultMediaSourceFactorySupplier implements MediaSourceFactorySupplier {

    private final Context context;
    private final Supplier<DefaultMediaSourceFactory> defaultMediaSourceFactorySupplier;
    private @Nullable Cache cache;
    private DataSource.@Nullable Factory dataSourceFactory;

    private DefaultMediaSourceFactorySupplier(Context context) {
      this.context = context;
      defaultMediaSourceFactorySupplier =
          Suppliers.memoize(() -> new DefaultMediaSourceFactory(context));
    }

    @Override
    @CanIgnoreReturnValue
    public DefaultMediaSourceFactorySupplier setCache(@Nullable Cache cache) {
      this.cache = cache;
      return this;
    }

    @Override
    @CanIgnoreReturnValue
    public DefaultMediaSourceFactorySupplier setDataSourceFactory(
        DataSource.@Nullable Factory dataSourceFactory) {
      this.dataSourceFactory = dataSourceFactory;
      return this;
    }

    @Override
    public MediaSource.Factory get() {
      DefaultMediaSourceFactory defaultMediaSourceFactory = defaultMediaSourceFactorySupplier.get();
      DataSource.Factory dataSourceFactory =
          this.dataSourceFactory != null
              ? this.dataSourceFactory
              : new DefaultDataSource.Factory(context);
      @Nullable Cache cache = this.cache;
      if (cache != null) {
        CacheDataSource.Factory cacheDataSourceFactory =
            new CacheDataSource.Factory()
                .setUpstreamDataSourceFactory(dataSourceFactory)
                .setCache(cache)
                .setCacheWriteDataSinkFactory(null);
        defaultMediaSourceFactory.setDataSourceFactory(cacheDataSourceFactory);
      } else {
        defaultMediaSourceFactory.setDataSourceFactory(dataSourceFactory);
      }
      return defaultMediaSourceFactory;
    }
  }

  private final class PreloadMediaSourceHolder extends MediaSourceHolder {

    public @Nullable PreCacheHelper preCacheHelper;

    public PreloadMediaSourceHolder(
        MediaItem mediaItem, PreloadMediaSource mediaSource, Integer rankingData) {
      super(mediaItem, rankingData, mediaSource);
    }

    @Override
    public synchronized PreloadMediaSource getMediaSource() {
      return (PreloadMediaSource) super.getMediaSource();
    }
  }
}
