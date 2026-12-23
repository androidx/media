/*
 * Copyright 2024 The Android Open Source Project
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
package androidx.media3.exoplayer.hls;

import static androidx.media3.common.AdPlaybackState.AD_STATE_AVAILABLE;
import static androidx.media3.common.AdPlaybackState.AD_STATE_ERROR;
import static androidx.media3.common.AdPlaybackState.AD_STATE_PLAYED;
import static androidx.media3.common.AdPlaybackState.AD_STATE_SKIPPED;
import static androidx.media3.common.AdPlaybackState.AD_STATE_UNAVAILABLE;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_INTERNAL;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_REMOVE;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SILENCE_SKIP;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SKIP;
import static androidx.media3.common.Player.STATE_IDLE;
import static androidx.media3.common.util.Util.castNonNull;
import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.common.util.Util.postOrRun;
import static androidx.media3.common.util.Util.usToMs;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.CUE_TRIGGER_POST;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.CUE_TRIGGER_PRE;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.SNAP_TYPE_IN;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.SNAP_TYPE_OUT;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.lang.Math.abs;
import static java.lang.Math.max;
import static java.lang.Math.min;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LongSparseArray;
import android.util.Pair;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AdPlaybackState.AdGroup;
import androidx.media3.common.AdPlaybackState.SkipInfo;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaItem.AdsConfiguration;
import androidx.media3.common.MediaItem.LocalConfiguration;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.PlayerMessage;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ads.AdsLoader;
import androidx.media3.exoplayer.source.ads.AdsMediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

/**
 * An {@linkplain AdsLoader ads loader} that reads interstitials from the HLS playlist, adds them to
 * the {@link AdPlaybackState} and passes the ad playback state to {@link
 * EventListener#onAdPlaybackState(AdPlaybackState)}.
 *
 * <p>An ads ID must be unique within the playlist of ExoPlayer. If this is the case, a single
 * {@link HlsInterstitialsAdsLoader} instance can be passed to multiple {@linkplain AdsMediaSource
 * ads media sources}. These ad media source can be added to the same playlist as far as each of the
 * sources have a different ads IDs.
 *
 * <p>This class is confined to the Looper on which it was created. All public methods must be
 * called from the thread associated with this Looper.
 */
@SuppressWarnings({"PatternMatchingInstanceof", "EffectivelyPrivate"})
@UnstableApi
public final class HlsInterstitialsAdsLoader implements AdsLoader {

  /** Holds a list of {@linkplain Asset assets}. */
  public static final class AssetList {

    /* package */ static final AssetList EMPTY =
        new AssetList(ImmutableList.of(), /* skipInfo= */ null);

    /** The list of assets. */
    public final ImmutableList<Asset> assets;

    /** The skip control information, or {@code null} if not specified. */
    public final @Nullable SkipInfo skipInfo;

    /** Creates an instance. */
    /* package */ AssetList(ImmutableList<Asset> assets, @Nullable SkipInfo skipInfo) {
      this.assets = assets;
      this.skipInfo = skipInfo;
    }

    @Override
    public boolean equals(@Nullable Object o) {
      if (this == o) {
        return true;
      }
      if (!(o instanceof AssetList)) {
        return false;
      }
      AssetList assetList = (AssetList) o;
      return Objects.equals(assets, assetList.assets)
          && Objects.equals(skipInfo, assetList.skipInfo);
    }

    @Override
    public int hashCode() {
      return Objects.hash(assets, skipInfo);
    }
  }

  /**
   * An asset with a URI and a duration.
   *
   * <p>See RFC 8216bis, appendix D.2, X-ASSET-LIST.
   */
  public static final class Asset {

    /** A uri to an HLS source. */
    public final Uri uri;

    /** The duration, in microseconds. */
    public final long durationUs;

    /** Creates an instance. */
    /* package */ Asset(Uri uri, long durationUs) {
      this.uri = uri;
      this.durationUs = durationUs;
    }

    @Override
    public boolean equals(@Nullable Object o) {
      if (this == o) {
        return true;
      }
      if (!(o instanceof Asset)) {
        return false;
      }
      Asset asset = (Asset) o;
      return durationUs == asset.durationUs && Objects.equals(uri, asset.uri);
    }

    @Override
    public int hashCode() {
      return Objects.hash(uri, durationUs);
    }
  }

  /**
   * The state of the given ads ID to resume playback at the given {@link AdPlaybackState}.
   *
   * <p>This state object can be bundled and unbundled while preserving an {@link
   * AdPlaybackState#adsId ads ID} of type {@link String}.
   */
  public static class AdsResumptionState {

    private final AdPlaybackState adPlaybackState;

    /** The ads ID */
    public final String adsId;

    /**
     * Creates a new instance.
     *
     * @param adsId The ads ID of the playback state.
     * @param adPlaybackState The {@link AdPlaybackState} with the given {@code adsId}.
     * @throws IllegalArgumentException Thrown if the passed in adsId is not equal to {@link
     *     AdPlaybackState#adsId}.
     */
    public AdsResumptionState(String adsId, AdPlaybackState adPlaybackState) {
      checkArgument(adsId.equals(adPlaybackState.adsId));
      this.adsId = adsId;
      this.adPlaybackState = adPlaybackState;
    }

    @Override
    public boolean equals(@Nullable Object o) {
      if (!(o instanceof AdsResumptionState)) {
        return false;
      }
      AdsResumptionState adsResumptionState = (AdsResumptionState) o;
      return Objects.equals(adsId, adsResumptionState.adsId)
          && Objects.equals(adPlaybackState, adsResumptionState.adPlaybackState);
    }

    @Override
    public int hashCode() {
      return Objects.hash(adsId, adPlaybackState);
    }

    private static final String FIELD_ADS_ID = Util.intToStringMaxRadix(0);
    private static final String FIELD_AD_PLAYBACK_STATE = Util.intToStringMaxRadix(1);

    public Bundle toBundle() {
      Bundle bundle = new Bundle();
      bundle.putString(FIELD_ADS_ID, adsId);
      bundle.putBundle(
          FIELD_AD_PLAYBACK_STATE, adPlaybackState.toBundle(MediaLibraryInfo.INTERFACE_VERSION));
      return bundle;
    }

    public static AdsResumptionState fromBundle(Bundle bundle) {
      String adsId = checkNotNull(bundle.getString(FIELD_ADS_ID));
      AdPlaybackState adPlaybackState =
          AdPlaybackState.fromBundle(
                  checkNotNull(bundle.getBundle(FIELD_AD_PLAYBACK_STATE)),
                  MediaLibraryInfo.INTERFACE_VERSION)
              .withAdsId(adsId);
      return new AdsResumptionState(adsId, adPlaybackState);
    }
  }

  /**
   * A {@link MediaSource.Factory} to create a media source to play HLS streams with interstitials.
   */
  public static final class AdsMediaSourceFactory implements MediaSource.Factory {

    private final MediaSource.Factory mediaSourceFactory;
    private final AdViewProvider adViewProvider;
    private final HlsInterstitialsAdsLoader adsLoader;

    /**
     * Creates an instance with a {@link DefaultMediaSourceFactory}.
     *
     * @param adsLoader The {@link HlsInterstitialsAdsLoader}.
     * @param adViewProvider Provider of views for the ad UI.
     * @param context The {@link Context}.
     */
    public AdsMediaSourceFactory(
        HlsInterstitialsAdsLoader adsLoader, AdViewProvider adViewProvider, Context context) {
      this(adsLoader, context, /* mediaSourceFactory= */ null, adViewProvider);
    }

    /**
     * Creates an instance with a custom {@link MediaSource.Factory}.
     *
     * @param adsLoader The {@link HlsInterstitialsAdsLoader}.
     * @param adViewProvider Provider of views for the ad UI.
     * @param mediaSourceFactory The {@link MediaSource.Factory} used to create content and ad media
     *     sources.
     * @throws IllegalStateException If the provided {@linkplain MediaSource.Factory media source
     *     factory} doesn't support content type {@link C#CONTENT_TYPE_HLS}.
     */
    public AdsMediaSourceFactory(
        HlsInterstitialsAdsLoader adsLoader,
        AdViewProvider adViewProvider,
        MediaSource.Factory mediaSourceFactory) {
      this(adsLoader, /* context= */ null, mediaSourceFactory, adViewProvider);
    }

    private AdsMediaSourceFactory(
        HlsInterstitialsAdsLoader adsLoader,
        @Nullable Context context,
        MediaSource.@Nullable Factory mediaSourceFactory,
        AdViewProvider adViewProvider) {
      checkArgument(context != null || mediaSourceFactory != null);
      this.adsLoader = adsLoader;
      this.mediaSourceFactory =
          mediaSourceFactory != null
              ? mediaSourceFactory
              : new HlsMediaSource.Factory(new DefaultDataSource.Factory(checkNotNull(context)));
      this.adViewProvider = adViewProvider;
      boolean supportsHls = false;
      for (int supportedType : this.mediaSourceFactory.getSupportedTypes()) {
        if (supportedType == C.CONTENT_TYPE_HLS) {
          supportsHls = true;
          break;
        }
      }
      checkState(supportsHls);
    }

    @Override
    public @C.ContentType int[] getSupportedTypes() {
      return new int[] {C.CONTENT_TYPE_HLS};
    }

    @Override
    @CanIgnoreReturnValue
    public AdsMediaSourceFactory setDrmSessionManagerProvider(
        DrmSessionManagerProvider drmSessionManagerProvider) {
      mediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider);
      return this;
    }

    @Override
    @CanIgnoreReturnValue
    public AdsMediaSourceFactory setLoadErrorHandlingPolicy(
        LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
      mediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy);
      return this;
    }

    @Override
    public MediaSource createMediaSource(MediaItem mediaItem) {
      checkNotNull(mediaItem.localConfiguration);
      MediaSource contentMediaSource = mediaSourceFactory.createMediaSource(mediaItem);
      if (mediaItem.localConfiguration.adsConfiguration == null) {
        return contentMediaSource;
      } else if (!(mediaItem.localConfiguration.adsConfiguration.adsId instanceof String)) {
        throw new IllegalArgumentException(
            "Please use an AdsConfiguration with an adsId of type String when using"
                + " HlsInterstitialsAdsLoader");
      }
      return new AdsMediaSource(
          contentMediaSource,
          new DataSpec(mediaItem.localConfiguration.adsConfiguration.adTagUri), // unused
          checkNotNull(mediaItem.localConfiguration.adsConfiguration.adsId),
          mediaSourceFactory,
          adsLoader,
          adViewProvider,
          /* useLazyContentSourcePreparation= */ false,
          /* useAdMediaSourceClipping= */ true);
    }
  }

  /** A listener to be notified of events emitted by the ads loader. */
  public interface Listener {

    /**
     * Called when the ads loader was started for the given HLS media item and ads ID.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adViewProvider {@linkplain AdViewProvider Provider} of views for the ad UI.
     */
    default void onStart(MediaItem mediaItem, Object adsId, AdViewProvider adViewProvider) {
      // Do nothing.
    }

    /**
     * Called when the timeline of the content media source has changed. The {@link HlsManifest} of
     * the content source can be accessed through {@link Window#manifest}.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param hlsContentTimeline The latest {@link Timeline}.
     */
    default void onContentTimelineChanged(
        MediaItem mediaItem, Object adsId, Timeline hlsContentTimeline) {
      // Do nothing.
    }

    /**
     * Called when the asset list has been started to load for the given ad.
     *
     * @param mediaItem The {@link MediaItem} with which the {@linkplain MediaSource content media
     *     source} was created.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group of the ad period.
     * @param adIndexInAdGroup The index of the ad in the ad group of the ad period.
     */
    default void onAssetListLoadStarted(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      // Do nothing.
    }

    /**
     * Called when an asset list has completed to load for the given ad.
     *
     * @param mediaItem The {@link MediaItem} with which the {@linkplain MediaSource content media
     *     source} was created.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group of the ad period.
     * @param adIndexInAdGroup The index of the ad in the ad group of the ad period.
     * @param assetList The {@link AssetList} for which loading has completed.
     * @param rawAssetListJson The raw JSON response received from the server.
     */
    default void onAssetListLoadCompleted(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        AssetList assetList,
        JSONObject rawAssetListJson) {
      // Do nothing.
    }

    /**
     * Called when an asset list has failed to load for the given ad.
     *
     * @param mediaItem The {@link MediaItem} with which the {@linkplain MediaSource content media
     *     source} was created.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group of the ad period.
     * @param adIndexInAdGroup The index of the ad in the ad group of the ad period.
     * @param ioException The exception, may be null if cancelled.
     * @param cancelled Whether the load was cancelled.
     */
    default void onAssetListLoadFailed(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        @Nullable IOException ioException,
        boolean cancelled) {
      // Do nothing.
    }

    /**
     * Called when preparation of an ad period has completed successfully.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     */
    default void onPrepareCompleted(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      // Do nothing.
    }

    /**
     * Called when preparation of an ad period failed.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     * @param exception The {@link IOException} thrown when preparing.
     */
    default void onPrepareError(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        IOException exception) {
      // Do nothing.
    }

    /**
     * Called when playback of the given ad period has started.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     */
    default void onAdStarted(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      // Do nothing.
    }

    /**
     * Called when {@link Metadata} is emitted by the player during an ad period of an active HLS
     * media item.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     * @param metadata The emitted {@link Metadata}.
     */
    default void onMetadata(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        Metadata metadata) {
      // Do nothing.
    }

    /**
     * Called when an ad period was skipped and transitioned to the following ad or the content
     * period.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     */
    default void onAdSkipped(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      // Do nothing.
    }

    /**
     * Called when an ad period has completed playback and transitioned to the following ad or the
     * content period.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adGroupIndex The index of the ad group in the ad media source.
     * @param adIndexInAdGroup The index of the ad in the ad group.
     */
    default void onAdCompleted(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      // Do nothing.
    }

    /**
     * Called when the ads loader was stopped for the given HLS media item.
     *
     * @param mediaItem The {@link MediaItem} of the content media source.
     * @param adsId The ads identifier (see {@link AdsConfiguration#adsId}).
     * @param adPlaybackState The {@link AdPlaybackState} after the ad media source was released.
     */
    default void onStop(MediaItem mediaItem, Object adsId, AdPlaybackState adPlaybackState) {
      // Do nothing.
    }
  }

  private static final String TAG = "HlsInterstitiaAdsLoader";
  private static final int TARGET_DURATION_MULTIPLIER = 3;

  private final DataSource.Factory dataSourceFactory;
  private final PlayerListener playerListener;
  private final AdsMediaSourceSessionManager adsMediaSourceSessionManager;
  private final Map<Object, AdPlaybackState> resumptionStates;
  private final List<Listener> listeners;
  private final Handler handler;
  private final Window scratchWindow;
  private final Period scratchPeriod;

  private @Nullable ExoPlayer player;
  private @Nullable Loader loader;
  private @Nullable HlsAdSession loadingSession;
  private boolean isReleased;
  private @Nullable PlayerMessage pendingAssetListResolutionMessage;
  private @Nullable Object pendingAssetListResolutionAdsId;

  /**
   * Creates an instance with a {@link DefaultDataSource.Factory} to read HLS X-ASSET-LIST JSON
   * objects.
   *
   * @param context The context.
   */
  public HlsInterstitialsAdsLoader(Context context) {
    this(new DefaultDataSource.Factory(context));
  }

  /**
   * Creates an instance.
   *
   * @param dataSourceFactory The data source factory to read HLS X-ASSET-LIST JSON objects.
   */
  public HlsInterstitialsAdsLoader(DataSource.Factory dataSourceFactory) {
    this.dataSourceFactory = dataSourceFactory;
    playerListener = new PlayerListener();
    adsMediaSourceSessionManager = new AdsMediaSourceSessionManager();
    resumptionStates = new HashMap<>();
    listeners = new ArrayList<>();
    handler = new Handler(checkNotNull(Looper.myLooper()));
    scratchWindow = new Window();
    scratchPeriod = new Period();
  }

  /** Adds a {@link Listener}. */
  public void addListener(Listener listener) {
    listeners.add(listener);
  }

  /** Removes a {@link Listener}. */
  public void removeListener(Listener listener) {
    listeners.remove(listener);
  }

  // Implementation of AdsLoader methods

  /**
   * {@inheritDoc}
   *
   * @throws IllegalStateException If an app is attempting to set a new player instance after {@link
   *     #release} was called or while {@linkplain AdsMediaSource ads media sources} started by the
   *     old player are still active, an {@link IllegalStateException} is thrown. Release the old
   *     player first, or remove all ads media sources from it before setting another player
   *     instance.
   */
  @Override
  public void setPlayer(@Nullable Player player) {
    checkState(!isReleased);
    checkArgument(player == null || player instanceof ExoPlayer);
    if (Objects.equals(this.player, player)) {
      return;
    }
    @Nullable Player localPlayer = this.player;
    if (localPlayer != null) {
      if (!adsMediaSourceSessionManager.isIdle()) {
        localPlayer.removeListener(playerListener);
      }
      cancelPendingAssetListResolutionMessage();
    }
    // Check that the ads loader was created on the app looper of the player.
    checkState(player == null || player.getApplicationLooper() == handler.getLooper());
    checkState(player == null || adsMediaSourceSessionManager.isIdle());
    this.player = (ExoPlayer) player;
  }

  @Override
  public void setSupportedContentTypes(@C.ContentType int... contentTypes) {
    for (int contentType : contentTypes) {
      if (contentType == C.CONTENT_TYPE_HLS) {
        return;
      }
    }
    throw new IllegalArgumentException();
  }

  /**
   * Returns the resumption states of the currently active {@link AdsMediaSource ads media sources}.
   *
   * <p>Call this method to get the resumption states before releasing the player and {@linkplain
   * #addAdResumptionState(AdsResumptionState) resume at the same state later}.
   *
   * <p>Live streams and streams with an {@linkplain AdsMediaSource#getAdsId() ads ID} that are not
   * of type string are ignored and are not included in the returned list of ad resumption state.
   *
   * <p>See {@link Listener#onStop(MediaItem, Object, AdPlaybackState)} and {@link
   * #addAdResumptionState(Object, AdPlaybackState)} also.
   */
  public ImmutableList<AdsResumptionState> getAdsResumptionStates() {
    ImmutableList.Builder<AdsResumptionState> resumptionStatesBuilder =
        new ImmutableList.Builder<>();
    for (HlsAdSession session : adsMediaSourceSessionManager.getSessions()) {
      AdPlaybackState adPlaybackState = session.adPlaybackState;
      if (adPlaybackState.equals(AdPlaybackState.NONE)) {
        continue;
      }
      boolean isLiveStream = adPlaybackState.endsWithLivePostrollPlaceHolder();
      if (!isLiveStream && adPlaybackState.adsId instanceof String) {
        resumptionStatesBuilder.add(
            new AdsResumptionState((String) adPlaybackState.adsId, adPlaybackState));
      } else {
        Log.i(
            TAG,
            isLiveStream
                ? "getAdsResumptionStates(): ignoring active ad playback state of live stream."
                    + " adsId="
                    + adPlaybackState.adsId
                : "getAdsResumptionStates(): ignoring active ad playback state when creating"
                    + " resumption states. `adsId` is not of type String: "
                    + castNonNull(adPlaybackState.adsId).getClass());
      }
    }
    return resumptionStatesBuilder.build();
  }

  /**
   * Adds the given {@link AdsResumptionState} to resume playback of the {@link AdsMediaSource} with
   * {@linkplain AdsMediaSource#getAdsId() ads ID} at the provided ad playback state.
   *
   * <p>If added while the given ads ID is active, the resumption state is ignored. The resumption
   * state for a given ads ID must be added before {@link #start(AdsMediaSource, DataSpec, Object,
   * AdViewProvider, EventListener)} or after {@link #stop(AdsMediaSource, EventListener)} is called
   * for that ads ID.
   *
   * @param adsResumptionState The state to resume with.
   * @throws IllegalArgumentException Thrown if the ad playback state {@linkplain
   *     AdPlaybackState#endsWithLivePostrollPlaceHolder() ends with a live placeholder}.
   */
  public void addAdResumptionState(AdsResumptionState adsResumptionState) {
    addAdResumptionState(adsResumptionState.adsId, adsResumptionState.adPlaybackState);
  }

  /**
   * Adds the given {@link AdPlaybackState} to resume playback of the {@link AdsMediaSource} with
   * {@linkplain AdsMediaSource#getAdsId() ads ID} at the provided ad playback state.
   *
   * <p>If added while the given ads ID is active, the resumption state is ignored. The resumption
   * state for a given ads ID must be added before {@link #start(AdsMediaSource, DataSpec, Object,
   * AdViewProvider, EventListener)} or after {@link #stop(AdsMediaSource, EventListener)} is called
   * for that ads ID.
   *
   * @param adsId The ads ID identifying the {@link AdsMediaSource} to resume with the given state.
   * @param adPlaybackState The state to resume with.
   * @throws IllegalArgumentException Thrown if the ad playback state {@linkplain
   *     AdPlaybackState#endsWithLivePostrollPlaceHolder() ends with a live placeholder}.
   */
  public void addAdResumptionState(Object adsId, AdPlaybackState adPlaybackState) {
    checkArgument(!adPlaybackState.endsWithLivePostrollPlaceHolder());
    if (!adsMediaSourceSessionManager.isStartedContentMediaSource(adsId)) {
      resumptionStates.put(
          adsId,
          Objects.equals(adPlaybackState.adsId, adsId)
              ? adPlaybackState
              : adPlaybackState.withAdsId(adsId));
    } else {
      Log.w(
          TAG,
          "Attempting to add an ad resumption state for an adsId that is currently active. adsId="
              + adsId);
    }
  }

  /**
   * Removes the {@link AdsResumptionState} for the given ads ID, or null if there is no active ad
   * playback state for the given ads ID.
   *
   * @param adsId The ads ID for which to remove the resumption state.
   * @return The removed resumption state or null.
   */
  public boolean removeAdResumptionState(Object adsId) {
    return resumptionStates.remove(adsId) != null;
  }

  /** Clears all ad resumptions states. */
  public void clearAllAdResumptionStates() {
    resumptionStates.clear();
  }

  /**
   * Skips the ad currently being played.
   *
   * <p>Does nothing if no ad is playing or the ad is not managed by this ads loader.
   */
  public void skipCurrentAd() {
    checkNotNull(this.player);
    if (!player.isPlayingAd()) {
      return;
    }
    setWithSkippedAd(player.getCurrentAdGroupIndex(), player.getCurrentAdIndexInAdGroup());
  }

  /**
   * Skips the ad group of the ad currently being played.
   *
   * <p>Does nothing if no ad is playing or the ad is not managed by this ads loader.
   */
  public void skipCurrentAdGroup() {
    checkNotNull(this.player);
    if (!player.isPlayingAd()) {
      return;
    }
    setWithSkippedAdGroup(player.getCurrentAdGroupIndex());
  }

  /**
   * Sets the given ad to {@link AdPlaybackState#AD_STATE_SKIPPED}.
   *
   * <p>Ads that are already in state {@link AdPlaybackState#AD_STATE_PLAYED}, {@link
   * AdPlaybackState#AD_STATE_SKIPPED} or {@link AdPlaybackState#AD_STATE_ERROR} are left unchanged.
   *
   * @param adGroupIndex The index of the ad group in the ad playback state.
   * @param adIndexInAdGroup The index of the ad in the ad group in the ad playback state.
   * @throws IllegalArgumentException if there is no ad group or ad available for the given indices.
   * @throws IllegalStateException if called when the player {@linkplain #setPlayer(Player) is not
   *     set}.
   */
  public void setWithSkippedAd(int adGroupIndex, int adIndexInAdGroup) {
    checkState(this.player != null);
    AdPlaybackState adPlaybackState = getAdPlaybackState();
    if (adPlaybackState != null) {
      checkArgument(isValidAdGroupIndex(adPlaybackState, adGroupIndex));
      AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
      checkArgument(adIndexInAdGroup >= 0 && adIndexInAdGroup < adGroup.count);
      if (adGroup.states[adIndexInAdGroup] == AD_STATE_PLAYED
          || adGroup.states[adIndexInAdGroup] == AD_STATE_ERROR) {
        Log.w(
            TAG,
            "ignoring request to set ad for state AD_STATE_SKIPPED for played or failed ad "
                + "at adGroupIndex="
                + adGroupIndex
                + ", adIndexInAgGroup="
                + adIndexInAdGroup);
        return;
      }
      if (adGroup.states[adIndexInAdGroup] != AD_STATE_SKIPPED) {
        adPlaybackState = adPlaybackState.withSkippedAd(adGroupIndex, adIndexInAdGroup);
        putAndNotifyAdPlaybackStateUpdate(checkNotNull(adPlaybackState.adsId), adPlaybackState);
        removeUnresolvedAssetListOfAdGroup(adPlaybackState, adGroup);
      }
    }
  }

  /**
   * Sets the given ad group to {@link AdPlaybackState#AD_STATE_SKIPPED}.
   *
   * <p>Ads that are already in state {@link AdPlaybackState#AD_STATE_PLAYED}, {@link
   * AdPlaybackState#AD_STATE_SKIPPED} or {@link AdPlaybackState#AD_STATE_ERROR} are left unchanged.
   *
   * @param adGroupIndex The index of the ad group in the ad playback state.
   * @throws IllegalArgumentException if there is no ad group available for the given index.
   * @throws IllegalStateException if called when the player {@linkplain #setPlayer(Player) is not
   *     set}.
   */
  public void setWithSkippedAdGroup(int adGroupIndex) {
    setWithSkippedAdGroup(adGroupIndex, /* contentResumeOffsetUs= */ C.TIME_UNSET);
  }

  /**
   * Skips the ad group as in {@link #setWithSkippedAdGroup(int)} and overrides its content resume
   * offset in the same ad playback state update.
   *
   * <p>An offset of zero targets the start of the ad group. When skipping a playing ad, the player
   * may resume at a later requested content position. For live streams, the target should be within
   * the available live window.
   *
   * @param adGroupIndex The index of the ad group in the ad playback state.
   * @param contentResumeOffsetUs The signed offset in microseconds from the start of the ad group
   *     at which to resume content, or {@link C#TIME_UNSET} to keep the current offset.
   * @throws IllegalArgumentException if there is no ad group available for the given index.
   * @throws IllegalStateException if called when the player {@linkplain #setPlayer(Player) is not
   *     set}.
   */
  public void setWithSkippedAdGroup(int adGroupIndex, long contentResumeOffsetUs) {
    checkState(this.player != null);
    AdPlaybackState adPlaybackState = getAdPlaybackState();
    if (adPlaybackState != null) {
      checkArgument(isValidAdGroupIndex(adPlaybackState, adGroupIndex));
      adPlaybackState = adPlaybackState.withSkippedAdGroup(adGroupIndex);
      if (contentResumeOffsetUs != C.TIME_UNSET) {
        HlsAdSession session =
            adsMediaSourceSessionManager.getSession(checkNotNull(adPlaybackState.adsId));
        if (session != null) {
          // Prevent a pending snap-in from changing the explicit offset on playlist refresh.
          session.removePendingSnapInResolutions(adGroupIndex);
        }
        adPlaybackState =
            adPlaybackState.withContentResumeOffsetUs(adGroupIndex, contentResumeOffsetUs);
      }
      AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
      putAndNotifyAdPlaybackStateUpdate(checkNotNull(adPlaybackState.adsId), adPlaybackState);
      removeUnresolvedAssetListOfAdGroup(adPlaybackState, adGroup);
    }
  }

  /**
   * Sets the given ad to {@link AdPlaybackState#AD_STATE_AVAILABLE}.
   *
   * @param adGroupIndex The index of the ad group in the ad playback state.
   * @param adIndexInAdGroup The index of the ad in the ad group in the ad playback state.
   * @param mediaItem The optional media item. If not set the same ad media item is played again.
   * @throws IllegalArgumentException if there is no ad group or ad available for the given indices
   *     or if the provided {@link MediaItem} is not an HLS media item.
   * @throws IllegalStateException if the media item that was passed in is null, and the given ad
   *     doesn't have a media item set already, or if called when the player {@linkplain
   *     #setPlayer(Player) is not set}.
   */
  public void setWithAvailableAdMediaItem(
      int adGroupIndex, int adIndexInAdGroup, @Nullable MediaItem mediaItem) {
    checkState(this.player != null);
    if (mediaItem != null) {
      checkArgument(isHlsMediaItem(mediaItem));
    }
    AdPlaybackState adPlaybackState = getAdPlaybackState();
    if (adPlaybackState != null) {
      checkArgument(isValidAdGroupIndex(adPlaybackState, adGroupIndex));
      AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
      checkArgument(adIndexInAdGroup >= 0 && adIndexInAdGroup < adGroup.count);
      if (mediaItem == null) {
        mediaItem = adGroup.mediaItems[adIndexInAdGroup];
        checkState(mediaItem != null);
      }
      if (adGroup.states[adIndexInAdGroup] != AD_STATE_AVAILABLE) {
        adPlaybackState =
            adPlaybackState.withAvailableAdMediaItem(adGroupIndex, adIndexInAdGroup, mediaItem);
        putAndNotifyAdPlaybackStateUpdate(checkNotNull(adPlaybackState.adsId), adPlaybackState);
        removeUnresolvedAssetListOfAdGroup(adPlaybackState, adGroup);
      }
    }
  }

  /**
   * Sets the given ad group to {@link AdPlaybackState#AD_STATE_AVAILABLE}. Ads that are in state
   * {@link AdPlaybackState#AD_STATE_UNAVAILABLE} or {@link AdPlaybackState#AD_STATE_ERROR} are left
   * unchanged.
   *
   * @param adGroupIndex The index of the ad group in the ad playback state.
   * @throws IllegalArgumentException if there is no ad group available for the given index.
   * @throws IllegalStateException if called when the player {@linkplain #setPlayer(Player) is not
   *     set} or if any ad in the group doesn't have a media item for the ad stream assigned.
   */
  public void setWithAvailableAdGroup(int adGroupIndex) {
    checkState(this.player != null);
    AdPlaybackState adPlaybackState = getAdPlaybackState();
    if (adPlaybackState != null) {
      checkArgument(isValidAdGroupIndex(adPlaybackState, adGroupIndex));
      AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
      for (int adIndexInAdGroup = 0; adIndexInAdGroup < adGroup.states.length; adIndexInAdGroup++) {
        if ((adGroup.states[adIndexInAdGroup] == AD_STATE_PLAYED
                || adGroup.states[adIndexInAdGroup] == AD_STATE_SKIPPED)
            && adGroup.mediaItems[adIndexInAdGroup] != null) {
          @Nullable MediaItem mediaItem = adGroup.mediaItems[adIndexInAdGroup];
          checkState(mediaItem != null);
          adPlaybackState =
              adPlaybackState.withAvailableAdMediaItem(adGroupIndex, adIndexInAdGroup, mediaItem);
        }
      }
      putAndNotifyAdPlaybackStateUpdate(checkNotNull(adPlaybackState.adsId), adPlaybackState);
      removeUnresolvedAssetListOfAdGroup(adPlaybackState, adGroup);
    }
  }

  /**
   * Resets the ad group corresponding to the given ad group to make the asset list available for
   * scheduling for resolution again.
   *
   * <p>All ads previously contained in the group are removed and the ad group is reset to a single
   * {@linkplain AdPlaybackState#AD_STATE_UNAVAILABLE unavailable} ad with the media item removed.
   * When the asset list is resolved, the ad group is re-populated according to the asset list
   * content.
   *
   * <p>If {@link #release()} has been called, no ad playback state for the given ads ID is found,
   * or the ad group index points to an ad group that corresponds to an interstitials without an
   * asset list URI, then calling this method is a no-op and returns {@code false}.
   *
   * <p>All ads in the ad group must be either in state {@link AdPlaybackState#AD_STATE_PLAYED},
   * {@link AdPlaybackState#AD_STATE_SKIPPED} or {@link AdPlaybackState#AD_STATE_ERROR} or calling
   * this method is a no-op and returns {@code false}.
   *
   * @param adsId The ads ID of the content source.
   * @param adGroupIndex The ad group index.
   * @return true if an asset list has been made available for resolution, false means a no-op.
   */
  @CanIgnoreReturnValue
  public boolean setWithAssetListReset(Object adsId, int adGroupIndex) {
    if (isReleased) {
      return false;
    }
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    if (session == null
        || session.adPlaybackState.equals(AdPlaybackState.NONE)
        || !isValidAdGroupIndex(session.adPlaybackState, adGroupIndex)) {
      Log.w(
          TAG,
          "no ad playback state or ad group found for ads ID "
              + adsId
              + " with adGroupIndex="
              + adGroupIndex);
      return false;
    }
    AdPlaybackState adPlaybackState = session.adPlaybackState;
    AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
    Interstitial interstitial = getAssetListInterstitial(adsId, checkNotNull(adGroup.ids[0]));
    return interstitial != null
        && validateAdGroupForReset(interstitial, adGroup)
        && setWithAssetListReset(interstitial, adGroupIndex, session);
  }

  private boolean setWithAssetListReset(
      Interstitial interstitial, int adGroupIndex, HlsAdSession session) {
    if (adGroupIndex == C.INDEX_UNSET) {
      return false;
    }
    Player player = checkNotNull(this.player);
    MediaItem currentMediaItem = checkNotNull(player.getCurrentMediaItem());
    AdPlaybackState adPlaybackState = session.adPlaybackState;
    // Reset to a single unavailable ad.
    adPlaybackState =
        adPlaybackState
            .withRemovedAdsAfterIndex(/* adGroupIndex= */ adGroupIndex, /* adIndexInAdGroup= */ 0)
            .withUnavailableAdGroup(adGroupIndex);
    AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
    HlsMediaPlaylist lastProcessedPlaylist = session.lastProcessedPlaylist;
    // Add the unresolved asset list data to be scheduled on demand
    session.addUnresolvedAssetList(
        interstitial,
        adGroupIndex,
        /* adIndexInAdGroup= */ 0,
        adGroup.timeUs,
        checkNotNull(lastProcessedPlaylist).targetDurationUs);
    session.removePendingSnapInResolution(adGroupIndex, interstitial);
    putAndNotifyAdPlaybackStateUpdate(session.adsId, adPlaybackState);

    AdsConfiguration currentAdsConfiguration =
        checkNotNull(currentMediaItem.localConfiguration).adsConfiguration;
    if (currentAdsConfiguration != null
        && Objects.equals(session.adsId, currentAdsConfiguration.adsId)) {
      // If the reset ad group is part of the current content it may be immediately scheduled.
      Timeline currentTimeline = player.getCurrentTimeline();
      int currentMediaItemIndex = player.getCurrentMediaItemIndex();
      long positionInFirstPeriodUs =
          currentTimeline.getWindow(currentMediaItemIndex, scratchWindow).positionInFirstPeriodUs;
      maybeExecuteOrSetNextAssetListResolutionMessage(
          session.adsId,
          currentTimeline,
          currentMediaItemIndex,
          positionInFirstPeriodUs,
          msToUs(player.getContentPosition()));
    }
    return true;
  }

  /**
   * Resets the ad group corresponding to the given interstitial ID to make the asset list available
   * for scheduling for resolution again.
   *
   * <p>See {@link #setWithAssetListReset(Object, int)} for more info.
   *
   * @param adsId The ads ID of the content source.
   * @param interstitialsId The ID of the interstitial ID to be reset.
   * @return true if an asset list has been made available for resolution, false means a no-op.
   */
  @CanIgnoreReturnValue
  public boolean setWithAssetListReset(Object adsId, String interstitialsId) {
    if (isReleased) {
      return false;
    }
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    if (session == null || session.adPlaybackState.equals(AdPlaybackState.NONE)) {
      Log.w(TAG, "no ad playback state found for ads ID " + adsId);
      return false;
    }
    AdPlaybackState adPlaybackState = session.adPlaybackState;
    Interstitial interstitial = getAssetListInterstitial(adsId, interstitialsId);
    if (interstitial == null) {
      Log.w(TAG, "asset list interstitial with ID '" + interstitialsId + "' not found");
      return false;
    }
    int adGroupIndex = C.INDEX_UNSET;
    for (int i = adPlaybackState.removedAdGroupCount; i < adPlaybackState.adGroupCount; i++) {
      int adIndexInAdGroup = adPlaybackState.getAdGroup(i).getIndexOfAdId(interstitial.id);
      if (adIndexInAdGroup != C.INDEX_UNSET) {
        AdGroup adGroup = adPlaybackState.getAdGroup(i);
        if (!validateAdGroupForReset(interstitial, adGroup)) {
          return false;
        }
        // Found a valid ad group for reset.
        adGroupIndex = i;
        break;
      }
    }
    return setWithAssetListReset(interstitial, adGroupIndex, session);
  }

  /**
   * Asynchronously resets an ad group to make the asset list available for resolution again.
   *
   * <p>The reset logic is posted as a new event to the looper of the calling thread. This ensures
   * that the reset is executed after the current looper iteration completes and after other {@link
   * Player.Listener} components (like the ad loader itself) have finished applying their changes to
   * the {@link AdPlaybackState}.
   *
   * <p>For example, if an app wants to reactivate an interstitial immediately after it has finished
   * playback, an asynchronous call ensures that the internal ad playback state update — marking the
   * ad as {@linkplain AdPlaybackState#AD_STATE_PLAYED played} — has been processed by the ad loader
   * before this method validates that the ad group is in a resettable state.
   *
   * <p>See {@link #setWithAssetListReset(Object, int)} for requirements and details on how the
   * {@link AdPlaybackState} is modified.
   *
   * @param adsId The ads ID of the content source.
   * @param adGroupIndex The ad group index.
   * @return A {@link ListenableFuture} that completes with {@code true} if the asset list was made
   *     available for resolution, or {@code false} if the operation was a no-op.
   */
  @CanIgnoreReturnValue
  public ListenableFuture<Boolean> setWithAssetListResetAsync(Object adsId, int adGroupIndex) {
    return postResetTask(() -> setWithAssetListReset(adsId, adGroupIndex));
  }

  /**
   * Asynchronously resets an ad group corresponding to the given interstitial ID to make the asset
   * list available for resolution again.
   *
   * <p>The reset logic is posted as a new event to the looper of the calling thread. This ensures
   * that the reset is executed after the current looper iteration completes and after other {@link
   * Player.Listener} components (like the ad loader itself) have finished applying their changes to
   * the {@link AdPlaybackState}.
   *
   * <p>For example, if an app wants to reactivate an interstitial immediately after it has finished
   * playback, an asynchronous call ensures that the internal ad playback state update — marking the
   * ad as {@linkplain AdPlaybackState#AD_STATE_PLAYED played} — has been processed by the ad loader
   * before this method validates that the ad group is in a resettable state.
   *
   * <p>See {@link #setWithAssetListReset(Object, String)} for requirements and details on how the
   * {@link AdPlaybackState} is modified.
   *
   * @param adsId The ads ID of the content source.
   * @param interstitialsId The ID of the interstitial ID to be reset.
   * @return A {@link ListenableFuture} that completes with {@code true} if the asset list was made
   *     available for resolution, or {@code false} if the operation was a no-op.
   */
  @CanIgnoreReturnValue
  public ListenableFuture<Boolean> setWithAssetListResetAsync(
      Object adsId, String interstitialsId) {
    return postResetTask(() -> setWithAssetListReset(adsId, interstitialsId));
  }

  private ListenableFuture<Boolean> postResetTask(Supplier<Boolean> resetAction) {
    SettableFuture<Boolean> future = SettableFuture.create();
    Runnable resetTask =
        () -> {
          try {
            future.set(resetAction.get());
          } catch (RuntimeException e) {
            future.setException(e);
          }
        };

    handler.post(resetTask);

    future.addListener(
        () -> {
          if (future.isCancelled()) {
            handler.removeCallbacks(resetTask);
          }
        },
        directExecutor());

    return future;
  }

  private boolean validateAdGroupForReset(Interstitial interstitial, AdGroup adGroup) {
    // validate that the ad group is in a state that can be reset.
    for (int i = 0; i < adGroup.count; i++) {
      if (!interstitial.id.equals(adGroup.ids[i])) {
        Log.w(TAG, "only ad groups populated by a single interstitial can be reset");
        return false;
      } else if (adGroup.states[i] == AD_STATE_UNAVAILABLE
          || adGroup.states[i] == AD_STATE_AVAILABLE) {
        Log.w(TAG, "an ad group with playable ads can't be reset");
        // Asset list wasn't resolved yet and is still waiting for being resolved.
        return false;
      }
    }
    return true;
  }

  private static boolean isValidAdGroupIndex(AdPlaybackState adPlaybackState, int adGroupIndex) {
    return adGroupIndex >= adPlaybackState.removedAdGroupCount
        && adGroupIndex < adPlaybackState.adGroupCount
        && !adPlaybackState.isLivePostrollPlaceholder(adGroupIndex);
  }

  private void removeUnresolvedAssetListOfAdGroup(
      AdPlaybackState adPlaybackState, AdGroup adGroup) {
    checkArgument(adPlaybackState.adsId != null);
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adPlaybackState.adsId);
    if (session != null) {
      // remove unresolved asset list when the user manually manipulates the ad group.
      session.removeUnresolvedAssetList(adGroup.timeUs);
    }
  }

  private @Nullable AdPlaybackState getAdPlaybackState() {
    if (player == null) {
      return null;
    }
    Player player = this.player;
    Timeline timeline = player.getCurrentTimeline();
    if (timeline.isEmpty()) {
      return null;
    }
    int periodIndex = player.getCurrentPeriodIndex();
    @Nullable Object adsId = timeline.getPeriod(periodIndex, scratchPeriod).adPlaybackState.adsId;
    HlsAdSession session = adsId != null ? adsMediaSourceSessionManager.getSession(adsId) : null;
    return session != null ? session.adPlaybackState : null;
  }

  @Override
  public void start(
      AdsMediaSource adsMediaSource,
      DataSpec adTagDataSpec,
      Object adsId,
      AdViewProvider adViewProvider,
      EventListener eventListener) {
    if (isReleased) {
      // Run without ads after release to not interrupt playback.
      eventListener.onAdPlaybackState(new AdPlaybackState(adsId));
      return;
    }
    if (adsMediaSourceSessionManager.isStartedContentMediaSource(adsId)) {
      throw new IllegalStateException(
          "media item with adsId='"
              + adsId
              + "' already started. Make sure adsIds are unique within the same playlist.");
    }
    if (adsMediaSourceSessionManager.isIdle()) {
      // Set the player listener when the first ad starts.
      checkNotNull(player, "setPlayer(Player) needs to be called").addListener(playerListener);
    }
    adsMediaSourceSessionManager.startContentSource(
        adsId, adsMediaSource.getMediaItem(), eventListener);
    MediaItem mediaItem = adsMediaSource.getMediaItem();
    if (isHlsMediaItem(mediaItem)) {
      if (adsId instanceof String && resumptionStates.containsKey(adsId)) {
        // Use resumption playback state. Interstitials arriving with the timeline are ignored.
        putAndNotifyAdPlaybackStateUpdate(adsId, checkNotNull(resumptionStates.remove(adsId)));
      } else {
        // Mark with NONE and wait for the timeline to get interstitials from the HLS playlist.
        HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
        if (session != null) {
          session.adPlaybackState = AdPlaybackState.NONE;
        }
      }
      notifyListeners(listener -> listener.onStart(mediaItem, adsId, adViewProvider));
    } else {
      Log.w(TAG, "Unsupported media item. Playing without ads for adsId=" + adsId);
      putAndNotifyAdPlaybackStateUpdate(adsId, new AdPlaybackState(adsId));
      adsMediaSourceSessionManager.addUnsupportedContentMediaSource(adsId);
    }
  }

  @Override
  public boolean handleContentTimelineChanged(AdsMediaSource adsMediaSource, Timeline timeline) {
    Object adsId = adsMediaSource.getAdsId();
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    if (isReleased) {
      if (session != null && session.eventListener != null) {
        EventListener eventListener = session.eventListener;
        AdPlaybackState adPlaybackState =
            checkNotNull(adsMediaSourceSessionManager.stopContentSource(adsId));
        if (adPlaybackState.equals(AdPlaybackState.NONE)) {
          // Play without ads after release to not interrupt playback.
          eventListener.onAdPlaybackState(new AdPlaybackState(adsId));
        }
      }
      return false;
    }

    AdPlaybackState adPlaybackState = checkNotNull(session).adPlaybackState;
    if (!adPlaybackState.equals(AdPlaybackState.NONE)
        && !adPlaybackState.endsWithLivePostrollPlaceHolder()) {
      // Multiple VOD timeline updates not supported. Set the last published timeline and return.
      return false;
    }

    if (adPlaybackState.equals(AdPlaybackState.NONE)) {
      // Setup initial ad playback state for VOD or live.
      adPlaybackState = new AdPlaybackState(adsId);
      if (isLiveMediaItem(adsMediaSource.getMediaItem(), timeline)) {
        adPlaybackState =
            adPlaybackState.withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false);
      }
    }

    timeline.getWindow(/* windowIndex= */ 0, scratchWindow);
    if (scratchWindow.manifest instanceof HlsManifest) {
      HlsMediaPlaylist mediaPlaylist = ((HlsManifest) scratchWindow.manifest).mediaPlaylist;
      session.lastProcessedPlaylist = mediaPlaylist;
      session.lastContentTimeline = timeline;
      boolean isLive = scratchWindow.isLive();
      long windowPositionInFirstPeriodUs = scratchWindow.positionInFirstPeriodUs;
      long windowDefaultPositionUs = scratchWindow.defaultPositionUs;
      long windowDurationUs = scratchWindow.durationUs;
      MediaItem windowMediaItem = scratchWindow.mediaItem;
      int assetListCount = session.unresolvedAssetLists.size();
      adPlaybackState =
          isLive
              ? mapInterstitialsForLive(
                  mediaPlaylist,
                  adPlaybackState,
                  session,
                  windowPositionInFirstPeriodUs,
                  windowDefaultPositionUs)
              : mapInterstitialsForVod(
                  mediaPlaylist,
                  adPlaybackState,
                  session,
                  windowDurationUs,
                  windowPositionInFirstPeriodUs,
                  windowDefaultPositionUs);
      boolean hasNewAssetLists = assetListCount != session.unresolvedAssetLists.size();
      if (isLive
          && !session.unresolvedAssetLists.isEmpty()
          && session.unresolvedAssetLists.firstKey() < windowPositionInFirstPeriodUs) {
        adPlaybackState =
            session.pruneUnresolvedAssetListsBefore(
                getMinReachableLiveAdGroupTimeUs(
                    adsId, adPlaybackState, windowPositionInFirstPeriodUs),
                adPlaybackState);
      }
      Player player = this.player;
      if (hasNewAssetLists
          && player != null
          && Objects.equals(windowMediaItem, player.getCurrentMediaItem())) {
        // Check whether an asset list needs to be loaded.
        int currentPublicPeriodIndex = player.getCurrentPeriodIndex();
        long contentPositionUs = msToUs(player.getContentPosition());
        player.getCurrentTimeline().getPeriod(currentPublicPeriodIndex, scratchPeriod);
        long publicPositionInFirstPeriod = -scratchPeriod.positionInWindowUs;
        if (scratchPeriod.isPlaceholder) {
          if (contentPositionUs >= windowDurationUs) {
            contentPositionUs = windowDurationUs - 1;
          }
          long startPositionUs = isLive ? windowDefaultPositionUs : contentPositionUs;
          int adGroupIndex =
              adPlaybackState.getAdGroupIndexForPositionUs(
                  startPositionUs, isLive ? C.TIME_UNSET : windowDurationUs);
          // If there is an ad before or at the start position, the player starts playing the ad.
          contentPositionUs =
              adGroupIndex != C.INDEX_UNSET
                  ? adPlaybackState.getAdGroup(adGroupIndex).timeUs
                  : startPositionUs;
          publicPositionInFirstPeriod = windowPositionInFirstPeriodUs;
        }
        maybeExecuteOrSetNextAssetListResolutionMessage(
            adsId, timeline, /* windowIndex= */ 0, publicPositionInFirstPeriod, contentPositionUs);
      }
    }
    boolean adPlaybackStateUpdated = putAndNotifyAdPlaybackStateUpdate(adsId, adPlaybackState);
    if (!adsMediaSourceSessionManager.isUnsupportedContentMediaSource(adsId)) {
      notifyListeners(listener ->
          listener.onContentTimelineChanged(adsMediaSource.getMediaItem(), adsId, timeline));
    }
    return adPlaybackStateUpdated;
  }

  @Override
  public void handlePrepareComplete(
      AdsMediaSource adsMediaSource, int adGroupIndex, int adIndexInAdGroup) {
    Object adsId = adsMediaSource.getAdsId();
    if (!isReleased && !adsMediaSourceSessionManager.isUnsupportedContentMediaSource(adsId)) {
      notifyListeners(listener ->
          listener.onPrepareCompleted(
              adsMediaSource.getMediaItem(), adsId, adGroupIndex, adIndexInAdGroup));
    }
  }

  @Override
  public void handlePrepareError(
      AdsMediaSource adsMediaSource,
      int adGroupIndex,
      int adIndexInAdGroup,
      IOException exception) {
    Object adsId = adsMediaSource.getAdsId();
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    AdPlaybackState adPlaybackState =
        checkNotNull(session).adPlaybackState.withAdLoadError(adGroupIndex, adIndexInAdGroup);
    putAndNotifyAdPlaybackStateUpdate(adsId, adPlaybackState);
    if (!isReleased && !adsMediaSourceSessionManager.isUnsupportedContentMediaSource(adsId)) {
      notifyListeners(listener ->
          listener.onPrepareError(
              adsMediaSource.getMediaItem(), adsId, adGroupIndex, adIndexInAdGroup, exception));
    }
  }

  @Override
  public void stop(AdsMediaSource adsMediaSource, EventListener eventListener) {
    Object adsId = adsMediaSource.getAdsId();
    boolean isStarted = adsMediaSourceSessionManager.isStartedContentMediaSource(adsId);
    checkState(isStarted || isReleased);
    boolean wasUnsupportedSource =
        adsMediaSourceSessionManager.isUnsupportedContentMediaSource(adsId);
    @Nullable HlsAdSession stoppedSession = adsMediaSourceSessionManager.getSession(adsId);
    boolean wasLoadingSession = stoppedSession != null && stoppedSession == loadingSession;
    @Nullable AdPlaybackState adPlaybackState =
        adsMediaSourceSessionManager.stopContentSource(adsId);
    @Nullable Player player = this.player;
    if (adsMediaSourceSessionManager.isIdle()) {
      if (player != null) {
        player.removeListener(playerListener);
        if (isReleased) {
          this.player = null;
        }
      }
      cancelPendingAssetListResolutionMessage();
      releaseLoader();
    } else {
      if (adsId.equals(pendingAssetListResolutionAdsId)) {
        cancelPendingAssetListResolutionMessage();
      }
      if (wasLoadingSession
          || (loader != null
              && !loader.isLoading()
              && !adsMediaSourceSessionManager.hasUnresolvedAssetLists())) {
        releaseLoader();
      }
    }
    if (!isReleased && !wasUnsupportedSource) {
      if (adPlaybackState != null
          && adsId instanceof String
          && resumptionStates.containsKey(adsId)) {
        // Update the resumption state in case the user has added one.
        resumptionStates.put(adsId, adPlaybackState);
      }
      notifyListeners(listener ->
          listener.onStop(
              adsMediaSource.getMediaItem(),
              adsMediaSource.getAdsId(),
              checkNotNull(adPlaybackState)));
    }
    if (!isReleased
        && pendingAssetListResolutionMessage == null
        && (loader == null || !loader.isLoading())
        && adsMediaSourceSessionManager.hasUnresolvedAssetLists()) {
      maybeContinueAssetResolution();
    }
    resetTimelineScratchObjects();
  }

  @Override
  public void release() {
    // Note: Do not clear active resources as media sources still may have references to the loader
    // and we need to ensure sources can complete playback.
    isReleased = true;
    if (adsMediaSourceSessionManager.isIdle()) {
      player = null;
    }
    clearAllAdResumptionStates();
    cancelPendingAssetListResolutionMessage();
    releaseLoader();
    resetTimelineScratchObjects();
  }

  /**
   * Returns whether {@link #release()} has been called.
   *
   * @return True if {@link #release()} has been called, false otherwise.
   */
  public boolean isReleased() {
    return isReleased;
  }

  // private methods

  private void startLoadingAssetList(HlsAdSession session, AssetListData assetListData) {
    cancelPendingAssetListResolutionMessage();
    loadingSession = session;
    getLoader()
        .startLoading(
            new ParsingLoadable.Builder<>(
                    dataSourceFactory.createDataSource(),
                    checkNotNull(assetListData.interstitial.assetListUri),
                    C.DATA_TYPE_AD,
                    new AssetListParser())
                .build(),
            new LoaderCallback(session, assetListData),
            /* defaultMinRetryCount= */ 1);
    notifyListeners(listener ->
        listener.onAssetListLoadStarted(
            assetListData.mediaItem,
            assetListData.adsId,
            assetListData.adGroupIndex,
            assetListData.adIndexInAdGroup));
  }

  private void maybeContinueAssetResolution() {
    @Nullable ExoPlayer player = this.player;
    if (isReleased || player == null || player.getPlaybackState() == STATE_IDLE) {
      return;
    }
    Timeline currentTimeline = player.getCurrentTimeline();
    if (currentTimeline.isEmpty()) {
      return;
    }
    int currentMediaItemIndex = player.getCurrentMediaItemIndex();
    currentTimeline.getWindow(currentMediaItemIndex, scratchWindow);
    currentTimeline.getPeriod(scratchWindow.firstPeriodIndex, scratchPeriod);
    @Nullable HlsAdSession currentSession =
        scratchPeriod.adPlaybackState.adsId != null
            ? adsMediaSourceSessionManager.getSession(scratchPeriod.adPlaybackState.adsId)
            : scratchPeriod.isPlaceholder
                ? adsMediaSourceSessionManager.getSessionForMediaItem(scratchWindow.mediaItem)
                : null;
    if (currentSession == null) {
      return;
    }
    Timeline resolutionTimeline = currentTimeline;
    int resolutionWindowIndex = currentMediaItemIndex;
    boolean wasPlaceholder = scratchPeriod.isPlaceholder;
    if (wasPlaceholder) {
      @Nullable Timeline lastContentTimeline = currentSession.lastContentTimeline;
      if (lastContentTimeline == null) {
        return;
      }
      resolutionTimeline = lastContentTimeline;
      resolutionWindowIndex = 0;
      lastContentTimeline.getWindow(/* windowIndex= */ 0, scratchWindow);
      lastContentTimeline.getPeriod(scratchWindow.firstPeriodIndex, scratchPeriod);
    }
    long positionInFirstPeriodUs = scratchWindow.positionInFirstPeriodUs;
    boolean isLive = scratchWindow.isLive();
    long periodDurationUs = isLive ? C.TIME_UNSET : scratchPeriod.durationUs;
    long contentPositionUs = msToUs(player.getContentPosition());
    if (wasPlaceholder) {
      if (isLive) {
        contentPositionUs = scratchWindow.defaultPositionUs;
      } else {
        contentPositionUs =
            Util.constrainValue(
                contentPositionUs, /* min= */ 0L, /* max= */ max(0L, scratchWindow.durationUs - 1));
      }
    }
    long currentPeriodPositionUs = positionInFirstPeriodUs + contentPositionUs;
    int activeAdGroupIndex =
        currentSession.adPlaybackState.getAdGroupIndexForPositionUs(
            currentPeriodPositionUs, periodDurationUs);
    if (activeAdGroupIndex != C.INDEX_UNSET) {
      long adGroupTimeUs = currentSession.adPlaybackState.getAdGroup(activeAdGroupIndex).timeUs;
      if (currentSession.unresolvedAssetLists.containsKey(adGroupTimeUs)) {
        contentPositionUs = adGroupTimeUs - positionInFirstPeriodUs;
      }
    }
    maybeExecuteOrSetNextAssetListResolutionMessage(
        currentSession.adsId,
        resolutionTimeline,
        resolutionWindowIndex,
        positionInFirstPeriodUs,
        contentPositionUs);
  }

  private void maybeExecuteOrSetNextAssetListResolutionMessage(
      Object adsId,
      Timeline contentTimeline,
      int windowIndex,
      long positionInFirstPeriodUs,
      long windowPositionUs) {
    if (isReleased || (loader != null && loader.isLoading())) {
      return;
    }
    cancelPendingAssetListResolutionMessage();
    contentTimeline.getWindow(windowIndex, scratchWindow);
    long windowDurationUs = scratchWindow.durationUs;
    int firstPeriodIndex = scratchWindow.firstPeriodIndex;
    MediaItem windowMediaItem = scratchWindow.mediaItem;
    long currentPeriodPositionUs = positionInFirstPeriodUs + windowPositionUs;
    RunnableAtPosition nextAssetResolution = getNextAssetResolution(adsId, currentPeriodPositionUs);
    if (nextAssetResolution == null) {
      return;
    }

    long resolutionStartTimeUs =
        nextAssetResolution.adStartTimeUs != Long.MAX_VALUE
            ? nextAssetResolution.adStartTimeUs
            : positionInFirstPeriodUs + windowDurationUs;
    // Load 3 times the target duration before the ad starts.
    resolutionStartTimeUs =
        max(
            currentPeriodPositionUs,
            resolutionStartTimeUs
                - (TARGET_DURATION_MULTIPLIER * nextAssetResolution.targetDurationUs));
    if (resolutionStartTimeUs - currentPeriodPositionUs < 200_000L) {
      // Start loading immediately.
      nextAssetResolution.run();
    } else {
      long messagePositionUs = resolutionStartTimeUs - positionInFirstPeriodUs;
      HlsAdSession session = checkNotNull(adsMediaSourceSessionManager.getSession(adsId));
      AdPlaybackState adPlaybackState = session.adPlaybackState;
      long periodDurationUs = contentTimeline.getPeriod(firstPeriodIndex, scratchPeriod).durationUs;
      int adGroupIndexForResolutionStartTime =
          adPlaybackState.getAdGroupIndexForPositionUs(resolutionStartTimeUs, periodDurationUs);
      if (adGroupIndexForResolutionStartTime != C.INDEX_UNSET) {
        AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndexForResolutionStartTime);
        long resumePositionOfPreviousAd = adGroup.timeUs + adGroup.contentResumeOffsetUs;
        // Ensure playback does not skip over the message position due to the content resume offset.
        messagePositionUs =
            max(messagePositionUs, resumePositionOfPreviousAd - positionInFirstPeriodUs);
      }
      pendingAssetListResolutionAdsId = adsId;
      pendingAssetListResolutionMessage =
          checkNotNull(player)
              .createMessage((messageType, message) -> {
                pendingAssetListResolutionMessage = null;
                pendingAssetListResolutionAdsId = null;
                nextAssetResolution.run();
              })
              .setPayload(windowMediaItem)
              .setLooper(checkNotNull(Looper.myLooper()))
              .setPosition(max(usToMs(messagePositionUs), 0));
      pendingAssetListResolutionMessage.send();
    }
  }

  private @Nullable RunnableAtPosition getNextAssetResolution(Object adsId, long periodPositionUs) {
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    if (session == null) {
      return null;
    }
    AssetListData assetListData = session.getNextUnresolvedAssetListData(periodPositionUs);
    if (assetListData != null) {
      return new RunnableAtPosition(
          /* adStartTimeUs= */ assetListData.adGroupTimeUs,
          assetListData.targetDurationUs,
          () -> {
            AssetListData resolvedAssetListData =
                session.removeUnresolvedAssetList(assetListData.adGroupTimeUs);
            if (resolvedAssetListData != null) {
              startLoadingAssetList(session, assetListData);
            } else {
              maybeContinueAssetResolution();
            }
          });
    }
    return null;
  }

  private void cancelPendingAssetListResolutionMessage() {
    if (pendingAssetListResolutionMessage != null) {
      pendingAssetListResolutionMessage.cancel();
      pendingAssetListResolutionMessage = null;
    }
    pendingAssetListResolutionAdsId = null;
  }

  private long getUnresolvedAssetListWindowPositionForContentPositionUs(
      long contentPositionUs, Timeline timeline, int periodIndex) {
    timeline.getPeriod(periodIndex, scratchPeriod);
    long periodPositionUs = contentPositionUs - scratchPeriod.positionInWindowUs;
    AdPlaybackState adPlaybackState = scratchPeriod.adPlaybackState;
    int periodWindowIndex = scratchPeriod.windowIndex;
    if (adPlaybackState.adsId == null) {
      return C.TIME_UNSET;
    }
    int adGroupIndex = adPlaybackState.getAdGroupIndexForPositionUs(periodPositionUs, C.TIME_UNSET);
    if (adGroupIndex != C.INDEX_UNSET) {
      // Seek adjustment will snap to a playable ad behind the seek position.
      AdPlaybackState.AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
      HlsAdSession session = adsMediaSourceSessionManager.getSession(adPlaybackState.adsId);
      if (session != null && session.unresolvedAssetLists.containsKey(adGroup.timeUs)) {
        return adGroup.timeUs
            - timeline.getWindow(periodWindowIndex, scratchWindow).positionInFirstPeriodUs;
      }
    }
    return C.TIME_UNSET;
  }

  private void notifyListeners(Consumer<Listener> callable) {
    for (int i = 0; i < listeners.size(); i++) {
      callable.accept(listeners.get(i));
    }
  }

  private Loader getLoader() {
    if (loader == null) {
      loader = new Loader("HLS-interstitials");
    }
    return loader;
  }

  private void releaseLoader() {
    loadingSession = null;
    @Nullable Loader loader = this.loader;
    if (loader != null) {
      this.loader = null;
      loader.release();
    }
  }

  private long getMinReachableLiveAdGroupTimeUs(
      Object adsId, AdPlaybackState adPlaybackState, long windowPositionInFirstPeriodUs) {
    @Nullable Player currentPlayer = this.player;
    if (currentPlayer == null) {
      return Long.MIN_VALUE;
    }
    Timeline currentTimeline = currentPlayer.getCurrentTimeline();
    if (currentTimeline.isEmpty()) {
      return Long.MIN_VALUE;
    }
    currentTimeline.getPeriod(currentPlayer.getCurrentPeriodIndex(), scratchPeriod);
    if (!adsId.equals(scratchPeriod.adPlaybackState.adsId)) {
      return Long.MIN_VALUE;
    }
    long minReachablePositionUs = windowPositionInFirstPeriodUs;
    if (currentPlayer.isPlayingAd()) {
      AdGroup playingAdGroup = adPlaybackState.getAdGroup(currentPlayer.getCurrentAdGroupIndex());
      long playingAdReachableTimeUs =
          Util.addWithOverflowDefault(
              playingAdGroup.timeUs,
              min(0L, playingAdGroup.contentResumeOffsetUs),
              /* overflowResult= */ Long.MIN_VALUE);
      minReachablePositionUs = min(minReachablePositionUs, playingAdReachableTimeUs);
    } else {
      long contentPositionMs = currentPlayer.getContentPosition();
      long currentPeriodPositionUs = msToUs(contentPositionMs) - scratchPeriod.positionInWindowUs;
      if (contentPositionMs <= 0) {
        // Account for sub-millisecond truncation toward zero in getContentPosition().
        currentPeriodPositionUs -= msToUs(1) - 1;
      }
      minReachablePositionUs = min(minReachablePositionUs, currentPeriodPositionUs);
    }
    for (int i = adPlaybackState.adGroupCount - 2; i >= adPlaybackState.removedAdGroupCount; i--) {
      AdGroup adGroup = adPlaybackState.getAdGroup(i);
      if (adGroup.timeUs > minReachablePositionUs) {
        if (adGroup.hasUnplayedAds() && adGroup.contentResumeOffsetUs < 0) {
          minReachablePositionUs =
              min(
                  minReachablePositionUs,
                  Util.addWithOverflowDefault(
                      adGroup.timeUs,
                      adGroup.contentResumeOffsetUs,
                      /* overflowResult= */ Long.MIN_VALUE));
        }
      } else {
        if (adGroup.hasUnplayedAds()) {
          minReachablePositionUs =
              Util.addWithOverflowDefault(
                  adGroup.timeUs,
                  min(0L, adGroup.contentResumeOffsetUs),
                  /* overflowResult= */ Long.MIN_VALUE);
        }
        if (!adGroup.hasUnplayedAds() || adGroup.contentResumeOffsetUs >= 0) {
          break;
        }
      }
    }
    return minReachablePositionUs;
  }

  private void resetTimelineScratchObjects() {
    scratchWindow.set(
        Window.SINGLE_WINDOW_UID,
        /* mediaItem= */ null,
        /* manifest= */ null,
        /* presentationStartTimeMs= */ C.TIME_UNSET,
        /* windowStartTimeMs= */ C.TIME_UNSET,
        /* elapsedRealtimeEpochOffsetMs= */ C.TIME_UNSET,
        /* isSeekable= */ false,
        /* isDynamic= */ false,
        /* liveConfiguration= */ null,
        /* defaultPositionUs= */ 0,
        /* durationUs= */ C.TIME_UNSET,
        /* firstPeriodIndex= */ 0,
        /* lastPeriodIndex= */ 0,
        /* positionInFirstPeriodUs= */ 0);
    scratchPeriod.set(
        /* id= */ null,
        /* uid= */ null,
        /* windowIndex= */ 0,
        /* durationUs= */ C.TIME_UNSET,
        /* positionInWindowUs= */ 0,
        AdPlaybackState.NONE,
        /* isPlaceholder= */ false,
        /* originalDurationUs= */ C.TIME_UNSET);
  }

  private boolean putAndNotifyAdPlaybackStateUpdate(Object adsId, AdPlaybackState adPlaybackState) {
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    if (session != null) {
      AdPlaybackState oldAdPlaybackState = session.adPlaybackState;
      session.adPlaybackState = adPlaybackState;
      if (!adPlaybackState.equals(oldAdPlaybackState)) {
        if (session.eventListener != null) {
          session.eventListener.onAdPlaybackState(adPlaybackState);
          return true;
        } else {
          adsMediaSourceSessionManager.stopContentSource(adsId);
        }
      }
    }
    return false;
  }

  private void notifyAssetResolutionFailed(
      HlsAdSession session, int adGroupIndex, int adIndexInAdGroup) {
    AdPlaybackState adPlaybackState = session.adPlaybackState;
    if (adPlaybackState.getAdGroup(adGroupIndex).states[adIndexInAdGroup] == AD_STATE_UNAVAILABLE) {
      putAndNotifyAdPlaybackStateUpdate(
          session.adsId, adPlaybackState.withAdLoadError(adGroupIndex, adIndexInAdGroup));
    }
  }

  private boolean isLiveMediaItem(MediaItem mediaItem, Timeline timeline) {
    int windowIndex = timeline.getFirstWindowIndex(/* shuffleModeEnabled= */ false);
    while (windowIndex != C.INDEX_UNSET) {
      timeline.getWindow(windowIndex, scratchWindow);
      if (scratchWindow.mediaItem.equals(mediaItem)) {
        return scratchWindow.isLive();
      }
      windowIndex =
          timeline.getNextWindowIndex(
              windowIndex, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ false);
    }
    return false;
  }

  private static boolean isHlsMediaItem(MediaItem mediaItem) {
    LocalConfiguration localConfiguration = checkNotNull(mediaItem.localConfiguration);
    return Objects.equals(localConfiguration.mimeType, MimeTypes.APPLICATION_M3U8)
        || Util.inferContentType(localConfiguration.uri) == C.CONTENT_TYPE_HLS;
  }

  private AdPlaybackState mapInterstitialsForLive(
      HlsMediaPlaylist mediaPlaylist,
      AdPlaybackState adPlaybackState,
      HlsAdSession session,
      long windowPositionInFirstPeriodUs,
      long windowDefaultPositionUs) {
    LongSparseArray<List<Interstitial>> interstitials =
        filterAndSortWithResolvedStartPositions(
            mediaPlaylist.interstitials,
            session,
            mediaPlaylist,
            windowDefaultPositionUs,
            /* isLive= */ true);
    for (int i = 0; i < interstitials.size(); i++) {
      long startDateUnixUs = interstitials.keyAt(i);
      List<Interstitial> interstitialsAtSameStartTime = interstitials.get(startDateUnixUs);
      for (int j = 0; j < interstitialsAtSameStartTime.size(); j++) {
        Interstitial interstitial = interstitialsAtSameStartTime.get(j);
        long positionInPlaylistWindowUs = startDateUnixUs - mediaPlaylist.startTimeUs;
        if (positionInPlaylistWindowUs < 0
            || mediaPlaylist.durationUs
                    + (TARGET_DURATION_MULTIPLIER * mediaPlaylist.targetDurationUs)
                < positionInPlaylistWindowUs) {
          // Ignore when behind the window including C.TIME_UNSET and C.TIME_END_OF_SOURCE.
          // When far in the future before the window, we wait until the window advances.
          continue;
        }
        long timeUs = windowPositionInFirstPeriodUs + positionInPlaylistWindowUs;
        int insertionIndex = adPlaybackState.adGroupCount - 1;
        boolean isNewAdGroup = true;
        for (int adGroupIndex = adPlaybackState.adGroupCount - 2; // skip live placeholder
            adGroupIndex >= adPlaybackState.removedAdGroupCount;
            adGroupIndex--) {
          AdPlaybackState.AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
          if (adGroup.timeUs == timeUs) {
            // Insert interstitials into or update in existing group.
            insertionIndex = adGroupIndex;
            isNewAdGroup = false;
            break;
          } else if (adGroup.timeUs < timeUs) {
            // Insert at index after group behind interstitial.
            insertionIndex = adGroupIndex + 1;
            break;
          }
          // Interstitial is behind the ad group. Possible insertion index.
          insertionIndex = adGroupIndex;
        }
        if (isNewAdGroup) {
          if (insertionIndex < getLowestValidAdGroupInsertionIndex(adPlaybackState)) {
            Log.w(
                TAG,
                "Skipping insertion of interstitial attempted to be inserted behind an already"
                    + " initialized ad group.");
            continue;
          }
          adPlaybackState = adPlaybackState.withNewAdGroup(insertionIndex, timeUs);
        }
        adPlaybackState =
            insertOrUpdateInterstitialInAdGroup(
                mediaPlaylist,
                interstitial,
                adPlaybackState,
                /* adGroupIndex= */ insertionIndex,
                mediaPlaylist.targetDurationUs,
                session);
        session.insertedInterstitialIds.add(interstitial.id);
      }
    }
    return maybeResolvePendingSnapInResolutions(adPlaybackState, mediaPlaylist, session);
  }

  private AdPlaybackState maybeResolvePendingSnapInResolutions(
      AdPlaybackState adPlaybackState, HlsMediaPlaylist mediaPlaylist, HlsAdSession session) {
    long endOfPlaylistUs = mediaPlaylist.startTimeUs + mediaPlaylist.durationUs;
    NavigableMap<Long, PendingSnapInResolution> headMap =
        session.pendingSnapInResolutions.headMap(endOfPlaylistUs, /* inclusive= */ true);
    if (headMap.isEmpty()) {
      return adPlaybackState;
    }
    Iterator<Map.Entry<Long, PendingSnapInResolution>> iterator = headMap.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<Long, PendingSnapInResolution> entry = iterator.next();
      PendingSnapInResolution pendingSnapInResolution = entry.getValue();
      // The head map is expected to have very few entries only. No need to care about the
      // overhead here.
      Interstitial interstitial =
          getInterstitialById(mediaPlaylist, pendingSnapInResolution.interstitialId);
      if (interstitial != null) {
        // Once the asset list duration is set, use it instead of what's in the playlist.
        long adDurationsUs =
            pendingSnapInResolution.assetListDurationUs != C.TIME_UNSET
                ? pendingSnapInResolution.assetListDurationUs
                : resolveInterstitialDurationUs(interstitial, /* defaultDurationUs= */ 0);
        // Resolve the resume offset according to the snap position of the segment start.
        long resolvedResumeOffsetUs =
            resolveInterstitialResumeOffsetUs(
                interstitial, /* defaultDurationUs= */ adDurationsUs, mediaPlaylist);
        AdGroup adGroup = adPlaybackState.getAdGroup(pendingSnapInResolution.adGroupIndex);
        // The content resume offset that was used before resolving the actual offset.
        long oldResumeOffsetIncrementUs =
            interstitial.resumeOffsetUs != C.TIME_UNSET
                ? interstitial.resumeOffsetUs
                : resolveInterstitialFallbackResumeOffsetUs(interstitial, adDurationsUs);
        // Recalculate the resume offset of the group in case the interstitial offset has changed.
        long correctedAdGroupContentResumeOffsetUs =
            adGroup.contentResumeOffsetUs - oldResumeOffsetIncrementUs + resolvedResumeOffsetUs;
        adPlaybackState =
            adPlaybackState.withContentResumeOffsetUs(
                pendingSnapInResolution.adGroupIndex, correctedAdGroupContentResumeOffsetUs);
      }
      iterator.remove();
    }
    return adPlaybackState;
  }

  private LongSparseArray<List<Interstitial>> filterAndSortWithResolvedStartPositions(
      ImmutableList<Interstitial> interstitials,
      HlsAdSession session,
      HlsMediaPlaylist mediaPlaylist,
      long windowDefaultPositionUs,
      boolean isLive) {
    LongSparseArray<List<Interstitial>> filteredInterstitials = new LongSparseArray<>();
    for (int i = 0; i < interstitials.size(); i++) {
      Interstitial interstitial = interstitials.get(i);
      if (session.insertedInterstitialIds.contains(interstitial.id)
          || (isLive && interstitial.cue.contains(CUE_TRIGGER_POST))) {
        continue;
      }
      long resolvedStartTimeUs =
          resolveInterstitialStartTimeUs(interstitial, mediaPlaylist, windowDefaultPositionUs);
      List<Interstitial> interstitialsAtSameStartTime =
          filteredInterstitials.indexOfKey(resolvedStartTimeUs) < 0
              ? new ArrayList<>()
              : filteredInterstitials.get(resolvedStartTimeUs);
      filteredInterstitials.put(resolvedStartTimeUs, interstitialsAtSameStartTime);
      interstitialsAtSameStartTime.add(interstitial);
    }
    return filteredInterstitials;
  }

  private AdPlaybackState mapInterstitialsForVod(
      HlsMediaPlaylist mediaPlaylist,
      AdPlaybackState adPlaybackState,
      HlsAdSession session,
      long windowDurationUs,
      long windowPositionInFirstPeriodUs,
      long defaultPositionUs) {
    checkArgument(adPlaybackState.adGroupCount == adPlaybackState.removedAdGroupCount);
    LongSparseArray<List<Interstitial>> interstitials =
        filterAndSortWithResolvedStartPositions(
            mediaPlaylist.interstitials,
            session,
            mediaPlaylist,
            windowPositionInFirstPeriodUs,
            /* isLive= */ false);
    long clippedWindowStartTimeUs = mediaPlaylist.startTimeUs + windowPositionInFirstPeriodUs;
    long clippedWindowEndTimeUs = clippedWindowStartTimeUs + windowDurationUs;
    for (int i = 0; i < interstitials.size(); i++) {
      long startDateUnixUs = interstitials.keyAt(i);
      List<Interstitial> interstitialsAtSameStartTime = interstitials.get(startDateUnixUs);
      for (int j = 0; j < interstitialsAtSameStartTime.size(); j++) {
        Interstitial interstitial = interstitialsAtSameStartTime.get(j);
        long interstitialStartTimeUs =
            resolveInterstitialStartTimeUs(interstitial, mediaPlaylist, defaultPositionUs);
        if (interstitialStartTimeUs < clippedWindowStartTimeUs
            && interstitial.cue.contains(CUE_TRIGGER_PRE)) {
          // Declared pre roll: move to the start of the clipped window.
          interstitialStartTimeUs = clippedWindowStartTimeUs;
        } else if (interstitialStartTimeUs > clippedWindowEndTimeUs
            && interstitial.cue.contains(CUE_TRIGGER_POST)) {
          // Declared post roll: move to the end of the clipped window.
          interstitialStartTimeUs = clippedWindowEndTimeUs;
        } else if (interstitialStartTimeUs < clippedWindowStartTimeUs
            || clippedWindowEndTimeUs < interstitialStartTimeUs) {
          // Ignore interstitials before or after the window that are not explicit pre or post
          // rolls.
          continue;
        }
        long timeUs =
            clippedWindowEndTimeUs == interstitialStartTimeUs
                ? C.TIME_END_OF_SOURCE
                : interstitialStartTimeUs - mediaPlaylist.startTimeUs;
        int adGroupIndex =
            adPlaybackState.getAdGroupIndexForPositionUs(timeUs, mediaPlaylist.durationUs);
        if (adGroupIndex == C.INDEX_UNSET) {
          // There is no ad group before or at the interstitials position.
          adGroupIndex = adPlaybackState.removedAdGroupCount;
          adPlaybackState =
              adPlaybackState.withNewAdGroup(adPlaybackState.removedAdGroupCount, timeUs);
        } else if (adPlaybackState.getAdGroup(adGroupIndex).timeUs != timeUs) {
          // There is an ad group before the interstitial. Insert after that index.
          adGroupIndex++;
          adPlaybackState = adPlaybackState.withNewAdGroup(adGroupIndex, timeUs);
        }
        adPlaybackState =
            insertOrUpdateInterstitialInAdGroup(
                mediaPlaylist,
                interstitial,
                adPlaybackState,
                adGroupIndex,
                mediaPlaylist.targetDurationUs,
                session);
        session.insertedInterstitialIds.add(interstitial.id);
      }
    }
    return adPlaybackState;
  }

  private AdPlaybackState insertOrUpdateInterstitialInAdGroup(
      HlsMediaPlaylist mediaPlaylist,
      Interstitial interstitial,
      AdPlaybackState adPlaybackState,
      int adGroupIndex,
      long playlistTargetDurationUs,
      HlsAdSession session) {
    AdPlaybackState.AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
    int adIndexInAdGroup = adGroup.getIndexOfAdId(interstitial.id);
    if (adIndexInAdGroup != C.INDEX_UNSET) {
      // Interstitial already inserted. Updating not yet supported.
      return adPlaybackState;
    }

    // Append to the end of the group.
    adIndexInAdGroup = max(adGroup.count, 0);
    // Append duration of new interstitial into existing ad durations.
    long interstitialDurationUs =
        resolveInterstitialDurationUs(interstitial, /* defaultDurationUs= */ C.TIME_UNSET);
    long[] adDurations;
    if (adIndexInAdGroup == 0) {
      adDurations = new long[1];
    } else {
      long[] previousDurations = adGroup.durationsUs;
      adDurations = new long[previousDurations.length + 1];
      System.arraycopy(previousDurations, 0, adDurations, 0, previousDurations.length);
    }
    adDurations[adDurations.length - 1] = interstitial.playoutLimitUs;
    long resumeOffsetIncrementUs =
        getResumeOffsetUsOrDeferSnapInResolution(
            interstitial,
            interstitialDurationUs,
            /* isAssetListDuration= */ false,
            adGroupIndex,
            mediaPlaylist,
            session);
    long resumeOffsetUs = max(adGroup.contentResumeOffsetUs, 0) + resumeOffsetIncrementUs;
    adPlaybackState =
        adPlaybackState
            .withAdCount(adGroupIndex, adIndexInAdGroup + 1)
            .withAdId(adGroupIndex, adIndexInAdGroup, interstitial.id)
            .withAdDurationsUs(adGroupIndex, adDurations)
            .withContentResumeOffsetUs(adGroupIndex, resumeOffsetUs);
    if (interstitial.skipControlDurationUs != C.TIME_UNSET
        || interstitial.skipControlOffsetUs != C.TIME_UNSET
        || interstitial.skipControlLabelId != null) {
      // if any of the skip control properties is set, then we consider the interstitials as
      // skippable by applying the default values of the other properties defined in the spec.
      adPlaybackState =
          adPlaybackState.withAdSkipInfo(
              adGroupIndex,
              adIndexInAdGroup,
              new SkipInfo(
                  interstitial.skipControlOffsetUs,
                  interstitial.skipControlDurationUs,
                  interstitial.skipControlLabelId));
    }

    if (interstitial.assetUri != null) {
      adPlaybackState =
          adPlaybackState.withAvailableAdMediaItem(
              adGroupIndex,
              adIndexInAdGroup,
              new MediaItem.Builder()
                  .setUri(interstitial.assetUri)
                  .setMimeType(MimeTypes.APPLICATION_M3U8)
                  .build());
    } else {
      session.addUnresolvedAssetList(
          interstitial, adGroupIndex, adIndexInAdGroup, adGroup.timeUs, playlistTargetDurationUs);
    }
    return adPlaybackState;
  }

  /**
   * Returns the content resume offset in microseconds for a given interstitial or defers the
   * calculation if the interstitial needs to snap into a segment that is not yet in the playlist.
   *
   * <p>The {@link #maybeResolvePendingSnapInResolutions} method will handle deferred resolutions
   * when the timeline updates with a playlist containing the snap-in segment.
   *
   * @param interstitial The {@link Interstitial}.
   * @param interstitialDurationUs The resolved duration of the interstitial or {@link C#TIME_UNSET}
   *     if unknown.
   * @param isAssetListDuration Whether {@code interstitialDurationUs} was resolved from an asset
   *     list.
   * @param adGroupIndex The index of the ad group.
   * @param mediaPlaylist The current {@link HlsMediaPlaylist}.
   * @param session The {@link HlsAdSession}.
   * @return The content resume offset in microseconds.
   */
  private long getResumeOffsetUsOrDeferSnapInResolution(
      Interstitial interstitial,
      long interstitialDurationUs,
      boolean isAssetListDuration,
      int adGroupIndex,
      HlsMediaPlaylist mediaPlaylist,
      HlsAdSession session) {
    if (interstitial.resumeOffsetUs != C.TIME_UNSET) {
      return interstitial.resumeOffsetUs;
    }
    long resumeOffsetUs =
        resolveInterstitialFallbackResumeOffsetUs(interstitial, interstitialDurationUs);
    if (interstitial.snapTypes.contains(SNAP_TYPE_IN)) {
      long resumeTimeUs = interstitial.startDateUnixUs + resumeOffsetUs;
      if (resumeTimeUs < mediaPlaylist.startTimeUs + mediaPlaylist.durationUs) {
        resumeOffsetUs =
            resolveInterstitialResumeOffsetUs(interstitial, interstitialDurationUs, mediaPlaylist);
      } else {
        // The segment at which to resume is not yet in the playlist. Deferring offset calculation.
        session.addPendingSnapInResolution(
            resumeTimeUs,
            adGroupIndex,
            interstitial,
            /* assetListDurationUs= */ isAssetListDuration ? interstitialDurationUs : C.TIME_UNSET);
      }
    }
    return resumeOffsetUs;
  }

  private static int getLowestValidAdGroupInsertionIndex(AdPlaybackState adPlaybackState) {
    for (int adGroupIndex = adPlaybackState.adGroupCount - 1;
        adGroupIndex >= adPlaybackState.removedAdGroupCount;
        adGroupIndex--) {
      for (@AdPlaybackState.AdState int state : adPlaybackState.getAdGroup(adGroupIndex).states) {
        if (state != AD_STATE_UNAVAILABLE) {
          return adGroupIndex + 1;
        }
      }
    }
    // All ad groups unavailable.
    return adPlaybackState.removedAdGroupCount;
  }

  private static long resolveInterstitialDurationUs(
      Interstitial interstitial, long defaultDurationUs) {
    if (interstitial.durationUs != C.TIME_UNSET) {
      return interstitial.durationUs;
    } else if (interstitial.endDateUnixUs != C.TIME_UNSET) {
      return interstitial.endDateUnixUs - interstitial.startDateUnixUs;
    } else if (interstitial.plannedDurationUs != C.TIME_UNSET) {
      return interstitial.plannedDurationUs;
    }
    return defaultDurationUs;
  }

  /**
   * Resolves the fallback content resume offset in microseconds when {@code X-RESUME-OFFSET} is not
   * present on the {@link Interstitial} (see RFC 8216bis-22, Appendix D.2).
   */
  private static long resolveInterstitialFallbackResumeOffsetUs(
      Interstitial interstitial, long interstitialDurationUs) {
    if (interstitialDurationUs == C.TIME_UNSET) {
      // Total duration of the interstitial is unknown; X-PLAYOUT-LIMIT is an upper bound on playout
      // time rather than the interstitial duration, so default to 0L.
      return 0L;
    }
    if (interstitial.playoutLimitUs != C.TIME_UNSET) {
      // RFC 8216bis-22, Appendix D.2: If X-RESUME-OFFSET is not present and X-PLAYOUT-LIMIT is less
      // than the total duration of the interstitial, the resumption offset is the playout limit.
      return min(interstitialDurationUs, interstitial.playoutLimitUs);
    }
    // RFC 8216bis-22, Appendix D.2: If X-RESUME-OFFSET is not present, its value is the duration
    // of the interstitial.
    return interstitialDurationUs;
  }

  private static long resolveInterstitialStartTimeUs(
      Interstitial interstitial, HlsMediaPlaylist mediaPlaylist, long defaultPositionUs) {
    if (interstitial.cue.contains(CUE_TRIGGER_PRE)) {
      return mediaPlaylist.startTimeUs + defaultPositionUs;
    } else if (interstitial.cue.contains(CUE_TRIGGER_POST)) {
      return mediaPlaylist.startTimeUs + mediaPlaylist.durationUs;
    } else if (interstitial.snapTypes.contains(SNAP_TYPE_OUT)) {
      return getClosestSegmentBoundaryUs(interstitial.startDateUnixUs, mediaPlaylist);
    } else {
      return interstitial.startDateUnixUs;
    }
  }

  private static long resolveInterstitialResumeOffsetUs(
      Interstitial interstitial, long defaultDurationUs, HlsMediaPlaylist mediaPlaylist) {
    long fallbackResumeOffsetUs =
        resolveInterstitialFallbackResumeOffsetUs(interstitial, defaultDurationUs);
    if (interstitial.snapTypes.contains(SNAP_TYPE_IN)) {
      long resumeOffsetUs =
          interstitial.resumeOffsetUs != C.TIME_UNSET
              ? interstitial.resumeOffsetUs
              : fallbackResumeOffsetUs;
      long startTimeUs =
          interstitial.snapTypes.contains(SNAP_TYPE_OUT)
              ? getClosestSegmentBoundaryUs(interstitial.startDateUnixUs, mediaPlaylist)
              : interstitial.startDateUnixUs;
      return max(
          0L,
          getClosestSegmentBoundaryUs(startTimeUs + resumeOffsetUs, mediaPlaylist) - startTimeUs);
    } else {
      return interstitial.resumeOffsetUs != C.TIME_UNSET
          ? interstitial.resumeOffsetUs
          : fallbackResumeOffsetUs;
    }
  }

  @VisibleForTesting
  /* package */ @Nullable Interstitial getAssetListInterstitial(Object adsId, String id) {
    HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
    HlsMediaPlaylist lastProcessedPlaylist = session != null ? session.lastProcessedPlaylist : null;
    if (lastProcessedPlaylist == null) {
      return null;
    }
    Interstitial interstitial = getInterstitialById(lastProcessedPlaylist, id);
    return interstitial != null && interstitial.assetListUri != null ? interstitial : null;
  }

  private static @Nullable Interstitial getInterstitialById(
      HlsMediaPlaylist mediaPlaylist, String interstitialId) {
    for (int i = 0; i < mediaPlaylist.interstitials.size(); i++) {
      Interstitial interstitial = mediaPlaylist.interstitials.get(i);
      if (interstitial.id.equals(interstitialId)) {
        return interstitial;
      }
    }
    return null;
  }

  @VisibleForTesting
  /* package */ static long getClosestSegmentBoundaryUs(
      long unixTimeUs, HlsMediaPlaylist mediaPlaylist) {
    long positionInPlaylistUs = unixTimeUs - mediaPlaylist.startTimeUs;
    if (positionInPlaylistUs <= 0 || mediaPlaylist.segments.isEmpty()) {
      return mediaPlaylist.startTimeUs;
    } else if (positionInPlaylistUs >= mediaPlaylist.durationUs) {
      return mediaPlaylist.startTimeUs + mediaPlaylist.durationUs;
    }

    // Binary search to find the segment containing or closest to the position
    int left = 0;
    int right = mediaPlaylist.segments.size() - 1;
    int closestIndex = 0;

    while (left <= right) {
      int mid = left + (right - left) / 2;
      HlsMediaPlaylist.Segment midSegment = mediaPlaylist.segments.get(mid);
      long segmentStart = midSegment.relativeStartTimeUs;
      long segmentEnd = segmentStart + midSegment.durationUs;

      if (positionInPlaylistUs >= segmentStart && positionInPlaylistUs <= segmentEnd) {
        // Position is within this segment
        closestIndex = mid;
        break;
      } else if (positionInPlaylistUs < segmentStart) {
        closestIndex = mid;
        right = mid - 1;
      } else {
        closestIndex = mid;
        left = mid + 1;
      }
    }

    HlsMediaPlaylist.Segment segment = mediaPlaylist.segments.get(closestIndex);
    return positionInPlaylistUs - segment.relativeStartTimeUs
            < abs(positionInPlaylistUs - (segment.relativeStartTimeUs + segment.durationUs))
        ? mediaPlaylist.startTimeUs + segment.relativeStartTimeUs
        : mediaPlaylist.startTimeUs + segment.relativeStartTimeUs + segment.durationUs;
  }

  private class PlayerListener implements Player.Listener {

    @Override
    public void onMetadata(Metadata metadata) {
      postOrRun(handler, () -> handleMetadataInternal(metadata));
    }

    private void handleMetadataInternal(Metadata metadata) {
      @Nullable Player player = HlsInterstitialsAdsLoader.this.player;
      if (player == null || !player.isPlayingAd()) {
        return;
      }
      player.getCurrentTimeline().getPeriod(player.getCurrentPeriodIndex(), scratchPeriod);
      @Nullable Object adsId = scratchPeriod.adPlaybackState.adsId;
      if (adsId == null) {
        return;
      }
      HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
      if (session == null) {
        return;
      }
      MediaItem currentMediaItem = checkNotNull(player.getCurrentMediaItem());
      int currentAdGroupIndex = player.getCurrentAdGroupIndex();
      int currentAdIndexInAdGroup = player.getCurrentAdIndexInAdGroup();
      notifyListeners(listener ->
          listener.onMetadata(
              currentMediaItem, adsId, currentAdGroupIndex, currentAdIndexInAdGroup, metadata));
    }

    @Override
    public void onTimelineChanged(Timeline timeline, @Player.TimelineChangeReason int reason) {
      postOrRun(
          handler,
          () -> {
            if (timeline.isEmpty()) {
              cancelPendingAssetListResolutionMessage();
            }
          });
    }

    @Override
    public void onPositionDiscontinuity(
        Player.PositionInfo oldPosition,
        Player.PositionInfo newPosition,
        @Player.DiscontinuityReason int reason) {
      postOrRun(
          handler,
          () -> {
            if (player == null
                || oldPosition.mediaItem == null
                || newPosition.mediaItem == null
                || reason == DISCONTINUITY_REASON_REMOVE
                || reason == DISCONTINUITY_REASON_SILENCE_SKIP
                || reason == DISCONTINUITY_REASON_INTERNAL) {
              cancelPendingAssetListResolutionMessage();
              return;
            }
            Timeline currentTimeline = player.getCurrentTimeline();
            currentTimeline.getPeriod(newPosition.periodIndex, scratchPeriod);
            AdPlaybackState adPlaybackState = scratchPeriod.adPlaybackState;
            @Nullable Object adsId = adPlaybackState.adsId;
            if (adsId == null) {
              cancelPendingAssetListResolutionMessage();
              return;
            }
            HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
            if (session == null) {
              // Currently playing a period without ads, or an ad period not managed by this ads
              // loader.
              cancelPendingAssetListResolutionMessage();
              return;
            }
            if (reason == DISCONTINUITY_REASON_AUTO_TRANSITION) {
              if (oldPosition.adGroupIndex != C.INDEX_UNSET) {
                markAdAsPlayedAndNotifyListeners(
                    oldPosition.mediaItem,
                    adsId,
                    oldPosition.adGroupIndex,
                    oldPosition.adIndexInAdGroup);
              }
              if (newPosition.adIndexInAdGroup != C.INDEX_UNSET) {
                if (session.awaitingFirstAdToStart) {
                  session.awaitingFirstAdToStart = false;
                }
                notifyListeners(listener ->
                    listener.onAdStarted(
                        checkNotNull(newPosition.mediaItem),
                        adsId,
                        newPosition.adGroupIndex,
                        newPosition.adIndexInAdGroup));
              }
            } else if (reason == DISCONTINUITY_REASON_SEEK
                || reason == DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
              long positionInFirstPeriodUs = -scratchPeriod.positionInWindowUs;
              long windowPositionUs = msToUs(newPosition.contentPositionMs);
              long assetListWindowPositionUs =
                  getUnresolvedAssetListWindowPositionForContentPositionUs(
                      windowPositionUs, currentTimeline, newPosition.periodIndex);
              maybeExecuteOrSetNextAssetListResolutionMessage(
                  adsId,
                  currentTimeline,
                  newPosition.mediaItemIndex,
                  positionInFirstPeriodUs,
                  assetListWindowPositionUs != C.TIME_UNSET
                      ? assetListWindowPositionUs
                      : windowPositionUs);
              if (oldPosition.adIndexInAdGroup == C.INDEX_UNSET
                  && newPosition.adIndexInAdGroup != C.INDEX_UNSET) {
                // An ad started after the user sought beyond an ad cue point.
                notifyListeners(listener ->
                    listener.onAdStarted(
                        checkNotNull(newPosition.mediaItem),
                        adsId,
                        newPosition.adGroupIndex,
                        newPosition.adIndexInAdGroup));
              }
            } else if (oldPosition.adGroupIndex != C.INDEX_UNSET
                && reason == DISCONTINUITY_REASON_SKIP) {
              notifyListeners(listener ->
                  listener.onAdSkipped(
                      checkNotNull(oldPosition.mediaItem),
                      adsId,
                      oldPosition.adGroupIndex,
                      oldPosition.adIndexInAdGroup));
            }
          });
    }

    @Override
    public void onPlaybackStateChanged(@Player.State int playbackState) {
      postOrRun(
          handler,
          () -> {
            Player player = HlsInterstitialsAdsLoader.this.player;
            if (playbackState != Player.STATE_READY || player == null || !player.isPlayingAd()) {
              return;
            }
            player.getCurrentTimeline().getPeriod(player.getCurrentPeriodIndex(), scratchPeriod);
            @Nullable Object adsId = scratchPeriod.adPlaybackState.adsId;
            if (adsId != null) {
              HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
              if (session != null && session.awaitingFirstAdToStart) {
                session.awaitingFirstAdToStart = false;
                notifyListeners(listener ->
                    listener.onAdStarted(
                        checkNotNull(player.getCurrentMediaItem()),
                        adsId,
                        player.getCurrentAdGroupIndex(),
                        player.getCurrentAdIndexInAdGroup()));
              }
            }
          });
    }

    private void markAdAsPlayedAndNotifyListeners(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      HlsAdSession session = adsMediaSourceSessionManager.getSession(adsId);
      if (session != null) {
        AdPlaybackState adPlaybackState = session.adPlaybackState;
        if (adPlaybackState.getAdGroup(adGroupIndex).states[adIndexInAdGroup]
            == AD_STATE_AVAILABLE) {
          adPlaybackState = adPlaybackState.withPlayedAd(adGroupIndex, adIndexInAdGroup);
          putAndNotifyAdPlaybackStateUpdate(adsId, adPlaybackState);
          notifyListeners(
              listener -> listener.onAdCompleted(mediaItem, adsId, adGroupIndex, adIndexInAdGroup));
        }
      }
    }
  }

  /** A session for each media source that was started to play ads with this ads loader. */
  /* package */ static final class HlsAdSession {

    @VisibleForTesting /* package */ final TreeMap<Long, AssetListData> unresolvedAssetLists;

    @VisibleForTesting
    /* package */ final TreeMap<Long, PendingSnapInResolution> pendingSnapInResolutions;

    private final Object adsId;
    private final Set<String> insertedInterstitialIds;
    private final MediaItem contentMediaItem;
    private final @Nullable EventListener eventListener;

    private AdPlaybackState adPlaybackState;
    private @Nullable HlsMediaPlaylist lastProcessedPlaylist;
    private @Nullable Timeline lastContentTimeline;
    private boolean awaitingFirstAdToStart;

    /* package */ HlsAdSession(
        Object adsId, MediaItem contentMediaItem, @Nullable EventListener eventListener) {
      this.adsId = adsId;
      this.contentMediaItem = contentMediaItem;
      this.eventListener = eventListener;
      insertedInterstitialIds = new HashSet<>();
      unresolvedAssetLists = new TreeMap<>();
      pendingSnapInResolutions = new TreeMap<>();
      adPlaybackState = AdPlaybackState.NONE;
      awaitingFirstAdToStart = true;
    }

    /* package */ @Nullable AssetListData getNextUnresolvedAssetListData(long periodPositionUs) {
      Map.Entry<Long, AssetListData> entry = unresolvedAssetLists.ceilingEntry(periodPositionUs);
      return entry != null ? entry.getValue() : null;
    }

    /* package */ void addUnresolvedAssetList(
        Interstitial interstitial,
        int adGroupIndex,
        int adIndexInAdGroup,
        long adGroupTimeUs,
        long playlistTargetDurationUs) {
      long adGroupInsertionTimeUs =
          adGroupTimeUs != C.TIME_END_OF_SOURCE ? adGroupTimeUs : Long.MAX_VALUE;
      unresolvedAssetLists.put(
          adGroupInsertionTimeUs,
          new AssetListData(
              contentMediaItem,
              adsId,
              interstitial,
              adGroupIndex,
              adIndexInAdGroup,
              adGroupInsertionTimeUs,
              playlistTargetDurationUs));
    }

    @CanIgnoreReturnValue
    /* package */ @Nullable AssetListData removeUnresolvedAssetList(long adGroupTimeUs) {
      long adGroupInsertionTimeUs =
          adGroupTimeUs == C.TIME_END_OF_SOURCE ? Long.MAX_VALUE : adGroupTimeUs;
      return unresolvedAssetLists.remove(adGroupInsertionTimeUs);
    }

    private AdPlaybackState pruneUnresolvedAssetListsBefore(
        long minPeriodPositionUs, AdPlaybackState adPlaybackState) {
      if (unresolvedAssetLists.firstKey() >= minPeriodPositionUs) {
        return adPlaybackState;
      }
      NavigableMap<Long, AssetListData> toPrune =
          unresolvedAssetLists.headMap(minPeriodPositionUs, /* inclusive= */ false);
      for (AssetListData assetListData : toPrune.values()) {
        int adGroupIndex = assetListData.adGroupIndex;
        while (adPlaybackState.getAdGroup(adGroupIndex).timeUs != assetListData.adGroupTimeUs) {
          adGroupIndex++;
        }
        AdGroup adGroup = adPlaybackState.getAdGroup(adGroupIndex);
        for (int adIndex = 0; adIndex < adGroup.states.length; adIndex++) {
          if (adGroup.states[adIndex] == AD_STATE_UNAVAILABLE) {
            adPlaybackState = adPlaybackState.withSkippedAd(adGroupIndex, adIndex);
          }
        }
      }
      toPrune.clear();
      return adPlaybackState;
    }

    /**
     * Adds a pending snap-in resolution by making sure that there are no duplicates for the same
     * interstitial.
     *
     * <p>Note that the same interstitial may have a different {@code resumeTimeUs} when the
     * duration is different. This can be the case for the same interstitial when calculating the
     * resume time and the duration in the asset list is different than the duration in the
     * playlist.
     *
     * @param resumeTimeUs The estimated resumption time of the interstitials that is used to snap
     *     to the corresponding nearest segment boundary.
     * @param adGroupIndex The index of the ad group.
     * @param interstitial The interstitial.
     * @param assetListDurationUs The sum of resolved asset list durations, or {@link C#TIME_UNSET}
     *     if not yet resolved.
     */
    @VisibleForTesting
    /* package */ void addPendingSnapInResolution(
        long resumeTimeUs, int adGroupIndex, Interstitial interstitial, long assetListDurationUs) {
      removePendingSnapInResolution(adGroupIndex, interstitial);
      pendingSnapInResolutions.put(
          resumeTimeUs,
          new PendingSnapInResolution(adGroupIndex, interstitial.id, assetListDurationUs));
    }

    /* package */ void removePendingSnapInResolutions(int adGroupIndex) {
      pendingSnapInResolutions
          .values()
          .removeIf(resolution -> resolution.adGroupIndex == adGroupIndex);
    }

    @CanIgnoreReturnValue
    private boolean removePendingSnapInResolution(int adGroupIndex, Interstitial interstitial) {
      // Linear iteration is fine to search for duplicates as we expect very few items in the map.
      Iterator<Map.Entry<Long, PendingSnapInResolution>> iterator =
          pendingSnapInResolutions.entrySet().iterator();
      while (iterator.hasNext()) {
        PendingSnapInResolution entry = iterator.next().getValue();
        if (entry.adGroupIndex == adGroupIndex
            && Objects.equals(entry.interstitialId, interstitial.id)) {
          iterator.remove();
          return true;
        }
      }
      return false;
    }
  }

  /** A manager that manages active sessions of media sources that play ads. */
  @VisibleForTesting
  /* package */ static final class AdsMediaSourceSessionManager {
    private final Map<Object, HlsAdSession> activeSessions;
    private final Set<Object> unsupportedAdsIds;

    /** Creates a new instance */
    public AdsMediaSourceSessionManager() {
      activeSessions = new HashMap<>();
      unsupportedAdsIds = new HashSet<>();
    }

    public @Nullable HlsAdSession getSession(Object adsId) {
      return activeSessions.get(adsId);
    }

    public @Nullable HlsAdSession getSessionForMediaItem(MediaItem mediaItem) {
      @Nullable HlsAdSession matchingSession = null;
      for (HlsAdSession session : activeSessions.values()) {
        if (session.contentMediaItem.equals(mediaItem)) {
          if (matchingSession != null) {
            return null;
          }
          matchingSession = session;
        }
      }
      return matchingSession;
    }

    public Collection<HlsAdSession> getSessions() {
      return activeSessions.values();
    }

    /** Returns whether the holder is idle with no {@link EventListener} registered. */
    public boolean isIdle() {
      return activeSessions.isEmpty();
    }

    /** Returns whether any active session still has unresolved asset lists. */
    public boolean hasUnresolvedAssetLists() {
      for (HlsAdSession session : activeSessions.values()) {
        if (!session.unresolvedAssetLists.isEmpty()) {
          return true;
        }
      }
      return false;
    }

    /** Start a content source for the given ads ID. */
    public void startContentSource(
        Object adsId, MediaItem contentMediaItem, EventListener listener) {
      HlsAdSession session = activeSessions.get(adsId);
      if (session != null) {
        throw new IllegalStateException("session of adsId already started. adsId=" + adsId);
      }
      session = new HlsAdSession(adsId, contentMediaItem, listener);
      activeSessions.put(adsId, session);
    }

    /** Returns whether the content source with the given ads ID is started. */
    public boolean isStartedContentMediaSource(Object adsId) {
      return activeSessions.containsKey(adsId);
    }

    /** Adds an ads ID of a content source that was started but is not supported. */
    public void addUnsupportedContentMediaSource(Object adsId) {
      unsupportedAdsIds.add(adsId);
    }

    /** Whether the given ads ID was started and considered unsupported. */
    public boolean isUnsupportedContentMediaSource(Object adsId) {
      return unsupportedAdsIds.contains(adsId);
    }

    /**
     * Stops calling the {@link EventListener} and clears all ad data for the given ads ID.
     *
     * @param adsId The ads ID.
     * @return The {@link AdPlaybackState} for the given ads ID.
     */
    @CanIgnoreReturnValue
    public @Nullable AdPlaybackState stopContentSource(Object adsId) {
      HlsAdSession session = activeSessions.remove(adsId);
      unsupportedAdsIds.remove(adsId);
      return session != null ? session.adPlaybackState : null;
    }
  }

  private class LoaderCallback
      implements Loader.Callback<ParsingLoadable<Pair<AssetList, JSONObject>>> {

    private final HlsAdSession session;
    private final AssetListData assetListData;

    /** Creates an instance. */
    public LoaderCallback(HlsAdSession session, AssetListData assetListData) {
      this.session = session;
      this.assetListData = assetListData;
    }

    @Override
    public void onLoadCompleted(
        ParsingLoadable<Pair<AssetList, JSONObject>> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs) {
      postOrRun(
          handler,
          () -> {
            loadingSession = null;
            AdPlaybackState adPlaybackState = session.adPlaybackState;
            // Validate there was no manual change to the ad since we started loading.
            boolean isAdUnavailable =
                adPlaybackState.getAdGroup(assetListData.adGroupIndex)
                        .states[assetListData.adIndexInAdGroup]
                    == AD_STATE_UNAVAILABLE;
            Pair<AssetList, JSONObject> result = checkNotNull(loadable.getResult());
            @Nullable AssetList assetList = result.first;
            if (!isAdUnavailable) {
              // The ad was manipulated manually since the asset loading was started. Ignore asset
              // list and make sure the next asset list is scheduled for loading (if any).
              maybeContinueAssetResolution();
              notifyListeners(listener ->
                  listener.onAssetListLoadFailed(
                      assetListData.mediaItem,
                      assetListData.adsId,
                      assetListData.adGroupIndex,
                      assetListData.adIndexInAdGroup,
                      /* ioException= */ null,
                      /* cancelled= */ true));
              return;
            } else if (assetList == null || assetList.assets.isEmpty()) {
              // Mark the ad as failed and schedule the next asset list for loading (if any).
              handleAssetResolutionFailed(
                  new IOException("empty asset list"), /* cancelled= */ false);
              return;
            }
            AdPlaybackState.AdGroup adGroup =
                checkNotNull(adPlaybackState).getAdGroup(assetListData.adGroupIndex);
            int oldAdCount = adGroup.count;
            long sumOfAssetListAdDurationUs = 0L;
            if (assetList.assets.size() > 1) {
              // expanding to multiple ads
              adPlaybackState =
                  adPlaybackState.withAdCount(
                      assetListData.adGroupIndex, oldAdCount + assetList.assets.size() - 1);
              // Re-fetch ad group after ad count changed
              adGroup = adPlaybackState.getAdGroup(assetListData.adGroupIndex);
            }
            int adIndex = assetListData.adIndexInAdGroup;
            long[] newDurationsUs = adGroup.durationsUs.clone();
            long remainingPlayoutLimitUs = assetListData.interstitial.playoutLimitUs;
            for (int i = 0; i < assetList.assets.size(); i++) {
              Asset asset = assetList.assets.get(i);
              if (i > 0) {
                // TODO: b/570090695 - Support expanding an asset list when other interstitials are
                // already in the same AdGroup without interleaving ads.
                adIndex = oldAdCount + i - 1;
              }
              long adDurationUs = asset.durationUs;
              if (remainingPlayoutLimitUs != C.TIME_UNSET) {
                adDurationUs = min(adDurationUs, remainingPlayoutLimitUs);
                remainingPlayoutLimitUs = max(0L, remainingPlayoutLimitUs - adDurationUs);
              }
              newDurationsUs[adIndex] = adDurationUs;
              sumOfAssetListAdDurationUs += asset.durationUs;
              MediaItem mediaItem =
                  new MediaItem.Builder()
                      .setUri(asset.uri)
                      .setMimeType(MimeTypes.APPLICATION_M3U8)
                      .build();
              // Set the interstitial ID to track the origin of the ad.
              adPlaybackState =
                  adPlaybackState
                      .withAvailableAdMediaItem(assetListData.adGroupIndex, adIndex, mediaItem)
                      .withAdId(assetListData.adGroupIndex, adIndex, assetListData.interstitial.id);
              if (adDurationUs == 0L) {
                adPlaybackState =
                    adPlaybackState.withSkippedAd(assetListData.adGroupIndex, adIndex);
              }
              if (assetList.skipInfo != null) {
                adPlaybackState =
                    adPlaybackState.withAdSkipInfo(
                        assetListData.adGroupIndex, adIndex, assetList.skipInfo);
              }
            }
            adPlaybackState =
                adPlaybackState.withAdDurationsUs(assetListData.adGroupIndex, newDurationsUs);
            HlsMediaPlaylist lastProcessedPlaylist = checkNotNull(session.lastProcessedPlaylist);
            long unresolvedInterstitialDurationUs =
                resolveInterstitialDurationUs(
                    assetListData.interstitial, /* defaultDurationUs= */ C.TIME_UNSET);
            boolean hadPendingSnapInResolution =
                session.removePendingSnapInResolution(
                    assetListData.adGroupIndex, assetListData.interstitial);
            long oldResumeOffsetIncrementUs;
            if (assetListData.interstitial.resumeOffsetUs != C.TIME_UNSET) {
              oldResumeOffsetIncrementUs = assetListData.interstitial.resumeOffsetUs;
            } else if (hadPendingSnapInResolution) {
              oldResumeOffsetIncrementUs =
                  resolveInterstitialFallbackResumeOffsetUs(
                      assetListData.interstitial, unresolvedInterstitialDurationUs);
            } else {
              oldResumeOffsetIncrementUs =
                  resolveInterstitialResumeOffsetUs(
                      assetListData.interstitial,
                      unresolvedInterstitialDurationUs,
                      lastProcessedPlaylist);
            }
            long resolvedResumeOffsetUs =
                getResumeOffsetUsOrDeferSnapInResolution(
                    assetListData.interstitial,
                    sumOfAssetListAdDurationUs,
                    /* isAssetListDuration= */ true,
                    assetListData.adGroupIndex,
                    lastProcessedPlaylist,
                    session);
            long correctedAdGroupContentResumeOffsetUs =
                max(0L, adGroup.contentResumeOffsetUs - oldResumeOffsetIncrementUs)
                    + resolvedResumeOffsetUs;
            adPlaybackState =
                adPlaybackState.withContentResumeOffsetUs(
                    assetListData.adGroupIndex, correctedAdGroupContentResumeOffsetUs);
            putAndNotifyAdPlaybackStateUpdate(assetListData.adsId, adPlaybackState);
            notifyListeners(listener ->
                listener.onAssetListLoadCompleted(
                    assetListData.mediaItem,
                    assetListData.adsId,
                    assetListData.adGroupIndex,
                    assetListData.adIndexInAdGroup,
                    assetList,
                    /* rawAssetListJson= */ result.second));
            maybeContinueAssetResolution();
          });
    }

    @Override
    public void onLoadCanceled(
        ParsingLoadable<Pair<AssetList, JSONObject>> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        boolean released) {
      postOrRun(
          handler, () -> handleAssetResolutionFailed(/* error= */ null, /* cancelled= */ true));
    }

    @Override
    public Loader.LoadErrorAction onLoadError(
        ParsingLoadable<Pair<AssetList, JSONObject>> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        IOException error,
        int errorCount) {
      postOrRun(handler, () -> handleAssetResolutionFailed(error, /* cancelled= */ false));
      return Loader.DONT_RETRY;
    }

    private void handleAssetResolutionFailed(@Nullable IOException error, boolean cancelled) {
      loadingSession = null;
      if (adsMediaSourceSessionManager.getSession(assetListData.adsId) != session) {
        return;
      }
      notifyAssetResolutionFailed(
          session, assetListData.adGroupIndex, assetListData.adIndexInAdGroup);
      if (!isReleased) {
        notifyListeners(listener ->
            listener.onAssetListLoadFailed(
                assetListData.mediaItem,
                assetListData.adsId,
                assetListData.adGroupIndex,
                assetListData.adIndexInAdGroup,
                error,
                cancelled));
        maybeContinueAssetResolution();
      }
    }
  }

  private static class RunnableAtPosition implements Runnable {
    public final long adStartTimeUs;
    private final long targetDurationUs;
    private final Runnable runnable;

    /** Creates an instance. */
    public RunnableAtPosition(long adStartTimeUs, long targetDurationUs, Runnable runnable) {
      this.adStartTimeUs = adStartTimeUs;
      this.targetDurationUs = targetDurationUs;
      this.runnable = runnable;
    }

    @Override
    public void run() {
      runnable.run();
    }
  }

  /* package */ static class AssetListData {
    private final MediaItem mediaItem;
    private final Object adsId;
    private final int adGroupIndex;
    private final int adIndexInAdGroup;
    private final long adGroupTimeUs;
    private final long targetDurationUs;
    private final Interstitial interstitial;

    /** Create an instance. */
    public AssetListData(
        MediaItem mediaItem,
        Object adsId,
        Interstitial interstitial,
        int adGroupIndex,
        int adIndexInAdGroup,
        long adGroupTimeUs,
        long targetDurationUs) {
      checkArgument(interstitial.assetListUri != null);
      this.mediaItem = mediaItem;
      this.adsId = adsId;
      this.adGroupIndex = adGroupIndex;
      this.adIndexInAdGroup = adIndexInAdGroup;
      this.adGroupTimeUs = adGroupTimeUs;
      this.targetDurationUs = targetDurationUs;
      this.interstitial = interstitial;
    }

    @Override
    public boolean equals(@Nullable Object o) {
      if (!(o instanceof AssetListData)) {
        return false;
      }
      AssetListData that = (AssetListData) o;
      return adGroupIndex == that.adGroupIndex
          && adIndexInAdGroup == that.adIndexInAdGroup
          && targetDurationUs == that.targetDurationUs
          && adGroupTimeUs == that.adGroupTimeUs
          && Objects.equals(mediaItem, that.mediaItem)
          && Objects.equals(adsId, that.adsId)
          && Objects.equals(interstitial, that.interstitial);
    }

    @Override
    public int hashCode() {
      int result = mediaItem.hashCode();
      result = 31 * result + adsId.hashCode();
      result = 31 * result + interstitial.hashCode();
      result = 31 * result + adGroupIndex;
      result = 31 * result + adIndexInAdGroup;
      result = (int) (31L * result + adGroupTimeUs);
      result = (int) (31L * result + targetDurationUs);
      return result;
    }
  }

  @VisibleForTesting
  /* package */ static class PendingSnapInResolution {

    private final int adGroupIndex;
    private final String interstitialId;
    private final long assetListDurationUs;

    /* package */ PendingSnapInResolution(
        int adGroupIndex, String interstitialId, long assetListDurationUs) {
      this.adGroupIndex = adGroupIndex;
      this.interstitialId = interstitialId;
      this.assetListDurationUs = assetListDurationUs;
    }
  }
}
