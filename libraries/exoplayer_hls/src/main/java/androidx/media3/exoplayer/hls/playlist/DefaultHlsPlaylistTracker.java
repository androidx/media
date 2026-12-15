/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.exoplayer.hls.playlist;

import static androidx.media3.common.util.Util.castNonNull;
import static androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.FALLBACK_TYPE_LOCATION;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.max;

import android.net.Uri;
import android.os.Handler;
import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.hls.HlsContentSteeringTracker;
import androidx.media3.exoplayer.hls.HlsDataSourceFactory;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Part;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.RenditionReport;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Segment;
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist.ContentSteeringInfo;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSourceEventListener.EventDispatcher;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.CmcdConfiguration;
import androidx.media3.exoplayer.upstream.CmcdData;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.upstream.Loader.LoadErrorAction;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import androidx.media3.exoplayer.util.ReleasableExecutor;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;

/** Default implementation for {@link HlsPlaylistTracker}. */
@SuppressWarnings("nullness") // TODO: b/78934030 - Add missing nullness checks to this class.
@UnstableApi
public final class DefaultHlsPlaylistTracker
    implements HlsPlaylistTracker, Loader.Callback<ParsingLoadable<HlsPlaylist>> {

  /** Factory for {@link DefaultHlsPlaylistTracker} instances. */
  public static final Factory FACTORY = DefaultHlsPlaylistTracker::new;

  /**
   * Default coefficient applied on the target duration of a playlist to determine the amount of
   * time after which an unchanging playlist is considered stuck.
   */
  public static final double DEFAULT_PLAYLIST_STUCK_TARGET_DURATION_COEFFICIENT = 3.5;

  private final HlsDataSourceFactory dataSourceFactory;
  private final HlsPlaylistParserFactory playlistParserFactory;
  private final LoadErrorHandlingPolicy loadErrorHandlingPolicy;
  private final HashMap<Uri, RedundantGroupBundle> redundantGroupBundles;
  private final CopyOnWriteArrayList<PlaylistEventListener> listeners;
  private final double playlistStuckTargetDurationCoefficient;
  private final @Nullable CmcdConfiguration cmcdConfiguration;
  private final @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier;

  private @Nullable EventDispatcher eventDispatcher;
  private @Nullable Loader initialPlaylistLoader;
  private @Nullable Handler playlistRefreshHandler;
  private @Nullable PrimaryPlaylistListener primaryPlaylistListener;
  private @Nullable BandwidthMeter bandwidthMeter;
  private @Nullable HlsMultivariantPlaylist multivariantPlaylist;
  private @Nullable ParserException redundantGroupListCreationError;
  private @Nullable HlsContentSteeringTracker contentSteeringTracker;
  private @Nullable ImmutableList<HlsRedundantGroup> variantRedundantGroups;
  private @Nullable ImmutableList<HlsRedundantGroup> videoRedundantGroups;
  private @Nullable ImmutableList<HlsRedundantGroup> audioRedundantGroups;
  private @Nullable ImmutableList<HlsRedundantGroup> subtitleRedundantGroups;

  private @Nullable Uri primaryMediaPlaylistUrl;
  private @Nullable HlsMediaPlaylist primaryMediaPlaylistSnapshot;
  private @Nullable Uri pendingPrimaryMediaPlaylistUrl;
  private boolean isLive;
  private long initialStartTimeUs;

  /**
   * Creates an instance.
   *
   * @param dataSourceFactory A factory for {@link DataSource} instances.
   * @param loadErrorHandlingPolicy The {@link LoadErrorHandlingPolicy}.
   * @param playlistParserFactory An {@link HlsPlaylistParserFactory}.
   * @param cmcdConfiguration The {@link CmcdConfiguration}.
   * @param downloadExecutorSupplier A supplier for a {@link ReleasableExecutor} that is used for
   *     loading the playlist.
   */
  public DefaultHlsPlaylistTracker(
      HlsDataSourceFactory dataSourceFactory,
      LoadErrorHandlingPolicy loadErrorHandlingPolicy,
      HlsPlaylistParserFactory playlistParserFactory,
      @Nullable CmcdConfiguration cmcdConfiguration,
      @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier) {
    this(
        dataSourceFactory,
        loadErrorHandlingPolicy,
        playlistParserFactory,
        cmcdConfiguration,
        DEFAULT_PLAYLIST_STUCK_TARGET_DURATION_COEFFICIENT,
        downloadExecutorSupplier);
  }

  /**
   * Creates an instance.
   *
   * @param dataSourceFactory A factory for {@link DataSource} instances.
   * @param loadErrorHandlingPolicy The {@link LoadErrorHandlingPolicy}.
   * @param playlistParserFactory An {@link HlsPlaylistParserFactory}.
   * @param cmcdConfiguration The {@link CmcdConfiguration}.
   * @param playlistStuckTargetDurationCoefficient A coefficient to apply to the target duration of
   *     media playlists in order to determine that a non-changing playlist is stuck. Once a
   *     playlist is deemed stuck, a {@link PlaylistStuckException} is thrown via {@link
   *     #maybeThrowPlaylistRefreshError(Uri)}.
   * @param downloadExecutorSupplier A supplier for a {@link ReleasableExecutor} that is used for
   *     loading the playlist.
   */
  public DefaultHlsPlaylistTracker(
      HlsDataSourceFactory dataSourceFactory,
      LoadErrorHandlingPolicy loadErrorHandlingPolicy,
      HlsPlaylistParserFactory playlistParserFactory,
      @Nullable CmcdConfiguration cmcdConfiguration,
      double playlistStuckTargetDurationCoefficient,
      @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier) {
    this.dataSourceFactory = dataSourceFactory;
    this.playlistParserFactory = playlistParserFactory;
    this.loadErrorHandlingPolicy = loadErrorHandlingPolicy;
    this.cmcdConfiguration = cmcdConfiguration;
    this.playlistStuckTargetDurationCoefficient = playlistStuckTargetDurationCoefficient;
    this.downloadExecutorSupplier = downloadExecutorSupplier;
    listeners = new CopyOnWriteArrayList<>();
    redundantGroupBundles = new HashMap<>();
    initialStartTimeUs = C.TIME_UNSET;
  }

  // HlsPlaylistTracker implementation.

  @Override
  public void start(
      Uri initialPlaylistUri,
      EventDispatcher eventDispatcher,
      PrimaryPlaylistListener primaryPlaylistListener,
      BandwidthMeter bandwidthMeter) {
    this.playlistRefreshHandler = Util.createHandlerForCurrentLooper();
    this.eventDispatcher = eventDispatcher;
    this.primaryPlaylistListener = primaryPlaylistListener;
    this.bandwidthMeter = bandwidthMeter;
    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(initialPlaylistUri)
            .setFlags(DataSpec.FLAG_ALLOW_GZIP)
            .build();
    if (cmcdConfiguration != null) {
      CmcdData cmcdData =
          new CmcdData.Factory(cmcdConfiguration, CmcdData.STREAMING_FORMAT_HLS)
              .setObjectType(CmcdData.OBJECT_TYPE_MANIFEST)
              .createCmcdData();
      dataSpec = cmcdData.addToDataSpec(dataSpec);
    }
    ParsingLoadable<HlsPlaylist> multivariantPlaylistLoadable =
        new ParsingLoadable.Builder<>(
                dataSourceFactory.createDataSource(C.DATA_TYPE_MANIFEST),
                dataSpec,
                C.DATA_TYPE_MANIFEST,
                playlistParserFactory.createPlaylistParser())
            .build();
    checkState(initialPlaylistLoader == null);
    initialPlaylistLoader =
        downloadExecutorSupplier != null
            ? new Loader(downloadExecutorSupplier.get())
            : new Loader("DefaultHlsPlaylistTracker:MultivariantPlaylist");
    initialPlaylistLoader.startLoading(
        multivariantPlaylistLoadable,
        this,
        loadErrorHandlingPolicy.getMinimumLoadableRetryCount(multivariantPlaylistLoadable.type));
  }

  @Override
  public void stop() {
    primaryMediaPlaylistUrl = null;
    primaryMediaPlaylistSnapshot = null;
    multivariantPlaylist = null;
    if (contentSteeringTracker != null) {
      contentSteeringTracker.release();
    }
    variantRedundantGroups = null;
    videoRedundantGroups = null;
    audioRedundantGroups = null;
    subtitleRedundantGroups = null;
    redundantGroupListCreationError = null;
    initialStartTimeUs = C.TIME_UNSET;
    initialPlaylistLoader.release();
    initialPlaylistLoader = null;
    for (RedundantGroupBundle bundle : ImmutableSet.copyOf(redundantGroupBundles.values())) {
      bundle.release();
    }
    playlistRefreshHandler.removeCallbacksAndMessages(null);
    playlistRefreshHandler = null;
    bandwidthMeter = null;
    redundantGroupBundles.clear();
  }

  @Override
  public void addListener(PlaylistEventListener listener) {
    checkNotNull(listener);
    listeners.add(listener);
  }

  @Override
  public void removeListener(PlaylistEventListener listener) {
    listeners.remove(listener);
  }

  @Override
  public @Nullable HlsMultivariantPlaylist getMultivariantPlaylist() {
    return multivariantPlaylist;
  }

  @Override
  public @Nullable HlsMediaPlaylist getPlaylistSnapshot(Uri url, boolean isForPlayback) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(url);
    if (bundle == null) {
      return null;
    }
    @Nullable HlsMediaPlaylist snapshot = bundle.getPlaylistSnapshot(url);
    if (snapshot != null && isForPlayback) {
      maybeSetPrimaryUrl(url, /* shouldDeferUpdatingPrimaryUrl= */ false);
      maybeActivateForPlayback(url);
    }
    return snapshot;
  }

  @Override
  public long getInitialStartTimeUs() {
    return initialStartTimeUs;
  }

  @Override
  public boolean isSnapshotValid(Uri url) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(url);
    if (bundle == null) {
      return false;
    }
    return bundle.isSnapshotValid(url);
  }

  @Override
  public void maybeThrowPrimaryPlaylistRefreshError() throws IOException {
    if (initialPlaylistLoader != null) {
      initialPlaylistLoader.maybeThrowError();
    }
    if (redundantGroupListCreationError != null) {
      throw redundantGroupListCreationError;
    }
    if (primaryMediaPlaylistUrl != null) {
      maybeThrowPlaylistRefreshError(primaryMediaPlaylistUrl);
    }
  }

  @Override
  public void maybeThrowPlaylistRefreshError(Uri url) throws IOException {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(url);
    if (bundle != null) {
      bundle.maybeThrowPlaylistRefreshError(url);
    }
  }

  @Override
  public void refreshPlaylist(Uri url) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(url);
    if (bundle != null) {
      bundle.loadPlaylist(url, /* allowDeliveryDirectives= */ true);
    }
  }

  @Override
  public boolean isLive() {
    return isLive;
  }

  @Override
  public boolean excludeMediaPlaylist(Uri playlistUrl, long exclusionDurationMs) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(playlistUrl);
    if (bundle != null) {
      return bundle.excludePlaylist(
          playlistUrl, exclusionDurationMs, /* forcedNewPathwayId= */ null);
    }
    return false;
  }

  @Override
  public boolean isExcluded(Uri playlistUrl, long nowMs) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(playlistUrl);
    if (bundle != null) {
      return bundle.isExcluded(playlistUrl, nowMs);
    }
    return false;
  }

  @Override
  public boolean isExcluded(HlsRedundantGroup redundantGroup, long nowMs) {
    @Nullable RedundantGroupBundle bundle =
        redundantGroupBundles.get(redundantGroup.getCurrentPlaylistUrl());
    if (bundle != null) {
      return bundle.isExcluded(nowMs);
    }
    return false;
  }

  @Override
  public void deactivatePlaylistForPlayback(Uri url) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(url);
    if (bundle != null) {
      bundle.setActiveForPlayback(url, /* activeForPlayback= */ false);
    }
  }

  @Override
  public @Nullable HlsRedundantGroup getRedundantGroup(Uri playlistUrl) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(playlistUrl);
    if (bundle != null) {
      return bundle.redundantGroup;
    }
    return null;
  }

  @Override
  public @Nullable HlsContentSteeringTracker getContentSteeringTracker() {
    return contentSteeringTracker;
  }

  @Override
  public @Nullable ImmutableList<HlsRedundantGroup> getRedundantGroups(
      @HlsRedundantGroup.Type int type) {
    switch (type) {
      case HlsRedundantGroup.VARIANT:
        return variantRedundantGroups;
      case HlsRedundantGroup.VIDEO_RENDITION:
        return videoRedundantGroups;
      case HlsRedundantGroup.AUDIO_RENDITION:
        return audioRedundantGroups;
      case HlsRedundantGroup.SUBTITLE_RENDITION:
        return subtitleRedundantGroups;
      default:
        return null;
    }
  }

  // Loader.Callback implementation.

  @Override
  public void onLoadStarted(
      ParsingLoadable<HlsPlaylist> loadable,
      long elapsedRealtimeMs,
      long loadDurationMs,
      int retryCount) {
    LoadEventInfo.Builder loadEventInfo =
        new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs);
    if (retryCount != 0) {
      loadEventInfo
          .setUri(loadable.getUri())
          .setResponseHeaders(loadable.getResponseHeaders())
          .setLoadDurationMs(loadDurationMs)
          .setBytesLoaded(loadable.bytesLoaded());
    }
    eventDispatcher.loadStarted(loadEventInfo.build(), loadable.type, retryCount);
  }

  @Override
  public void onLoadCompleted(
      ParsingLoadable<HlsPlaylist> loadable, long elapsedRealtimeMs, long loadDurationMs) {
    HlsPlaylist result = loadable.getResult();
    HlsMultivariantPlaylist multivariantPlaylist;
    boolean isMediaPlaylist = result instanceof HlsMediaPlaylist;
    if (isMediaPlaylist) {
      multivariantPlaylist =
          HlsMultivariantPlaylist.createSingleVariantMultivariantPlaylist(result.baseUri);
    } else /* result instanceof HlsMultivariantPlaylist */ {
      multivariantPlaylist = (HlsMultivariantPlaylist) result;
    }
    this.multivariantPlaylist = multivariantPlaylist;
    HlsRedundantGroup.Factory redundantGroupFactory =
        new HlsRedundantGroup.Factory(multivariantPlaylist);
    try {
      this.variantRedundantGroups = redundantGroupFactory.createVariantRedundantGroupList();
      this.videoRedundantGroups =
          redundantGroupFactory.createRenditionRedundantGroupList(
              HlsRedundantGroup.VIDEO_RENDITION);
      this.audioRedundantGroups =
          redundantGroupFactory.createRenditionRedundantGroupList(
              HlsRedundantGroup.AUDIO_RENDITION);
      this.subtitleRedundantGroups =
          redundantGroupFactory.createRenditionRedundantGroupList(
              HlsRedundantGroup.SUBTITLE_RENDITION);
    } catch (ParserException e) {
      redundantGroupListCreationError = e;
      return;
    }
    if (this.multivariantPlaylist.contentSteeringInfo != null) {
      ContentSteeringInfo contentSteeringInfo = this.multivariantPlaylist.contentSteeringInfo;
      contentSteeringTracker =
          new HlsContentSteeringTracker(
              dataSourceFactory,
              downloadExecutorSupplier,
              this,
              new ContentSteeringCallback(),
              checkNotNull(bandwidthMeter),
              SystemClock.DEFAULT);
      @Nullable String initialPathwayId = contentSteeringInfo.pathwayId;

      ImmutableList<String> initialPathwayIds =
          initialPathwayId != null ? ImmutableList.of(initialPathwayId) : ImmutableList.of();
      contentSteeringTracker.start(
          contentSteeringInfo.serverUri, initialPathwayIds, eventDispatcher);
    }
    HlsRedundantGroup primaryRedundantGroup = variantRedundantGroups.get(0);
    primaryMediaPlaylistUrl = primaryRedundantGroup.getCurrentPlaylistUrl();
    // Add a temporary playlist listener for loading the first primary playlist.
    listeners.add(new FirstPrimaryMediaPlaylistListener());
    createBundles();
    LoadEventInfo loadEventInfo =
        new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
            .setUri(loadable.getUri())
            .setResponseHeaders(loadable.getResponseHeaders())
            .setLoadDurationMs(loadDurationMs)
            .setBytesLoaded(loadable.bytesLoaded())
            .build();
    RedundantGroupBundle primaryRedundantGroupBundle =
        checkNotNull(redundantGroupBundles.get(primaryMediaPlaylistUrl));
    if (isMediaPlaylist) {
      // We don't need to load the playlist again. We can use the same result.
      primaryRedundantGroupBundle.processLoadedPlaylist(
          loadable.getUri(), (HlsMediaPlaylist) result, loadEventInfo);
    } else {
      primaryRedundantGroupBundle.loadPlaylist(
          primaryMediaPlaylistUrl, /* allowDeliveryDirectives= */ false);
    }
    loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
    eventDispatcher.loadCompleted(loadEventInfo, C.DATA_TYPE_MANIFEST);
  }

  @Override
  public void onLoadCanceled(
      ParsingLoadable<HlsPlaylist> loadable,
      long elapsedRealtimeMs,
      long loadDurationMs,
      boolean released) {
    LoadEventInfo loadEventInfo =
        new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
            .setUri(loadable.getUri())
            .setResponseHeaders(loadable.getResponseHeaders())
            .setLoadDurationMs(loadDurationMs)
            .setBytesLoaded(loadable.bytesLoaded())
            .build();
    loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
    eventDispatcher.loadCanceled(loadEventInfo, C.DATA_TYPE_MANIFEST);
  }

  @Override
  public LoadErrorAction onLoadError(
      ParsingLoadable<HlsPlaylist> loadable,
      long elapsedRealtimeMs,
      long loadDurationMs,
      IOException error,
      int errorCount) {
    LoadEventInfo loadEventInfo =
        new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
            .setUri(loadable.getUri())
            .setResponseHeaders(loadable.getResponseHeaders())
            .setLoadDurationMs(loadDurationMs)
            .setBytesLoaded(loadable.bytesLoaded())
            .build();
    MediaLoadData mediaLoadData = new MediaLoadData(loadable.type);
    long retryDelayMs =
        errorCount > loadErrorHandlingPolicy.getMinimumLoadableRetryCount(loadable.type)
            ? C.TIME_UNSET
            : loadErrorHandlingPolicy.getRetryDelayMsFor(
                new LoadErrorInfo(loadEventInfo, mediaLoadData, error, errorCount));
    boolean isFatal = retryDelayMs == C.TIME_UNSET;
    eventDispatcher.loadError(loadEventInfo, loadable.type, error, isFatal);
    if (isFatal) {
      loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
    }
    return isFatal
        ? Loader.DONT_RETRY_FATAL
        : Loader.createRetryAction(/* resetErrorCount= */ false, retryDelayMs);
  }

  // Internal methods.

  private void maybeSetPrimaryUrl(Uri url, boolean shouldDeferUpdatingPrimaryUrl) {
    if (url.equals(primaryMediaPlaylistUrl)
        || !isVariantUrl(url)
        || (primaryMediaPlaylistSnapshot != null && primaryMediaPlaylistSnapshot.hasEndTag)) {
      // Ignore if the primary media playlist URL is unchanged, if the media playlist is not
      // referenced directly by a variant, or if the last primary snapshot contains an end tag.
      return;
    }
    RedundantGroupBundle redundantGroupBundle = checkNotNull(redundantGroupBundles.get(url));
    @Nullable HlsMediaPlaylist newPrimarySnapshot = redundantGroupBundle.getPlaylistSnapshot(url);
    boolean newPrimarySnapshotAvailableAndFinal =
        newPrimarySnapshot != null && newPrimarySnapshot.hasEndTag;
    if (!newPrimarySnapshotAvailableAndFinal && shouldDeferUpdatingPrimaryUrl) {
      // If the snapshot of the new primary media playlist is unavailable or stale, and
      // shouldDeferUpdatingPrimaryUrl is true, we trigger the loading of the new primary media
      // playlist snapshot and mark the change of primary media playlist url as pending.
      redundantGroupBundle.loadPlaylist(url, getRequestUriForPrimaryChange(url));
      pendingPrimaryMediaPlaylistUrl = url;
      return;
    }
    primaryMediaPlaylistUrl = url;
    if (newPrimarySnapshotAvailableAndFinal) {
      primaryMediaPlaylistSnapshot = newPrimarySnapshot;
      primaryPlaylistListener.onPrimaryPlaylistRefreshed(newPrimarySnapshot);
    } else {
      // The snapshot for the new primary media playlist URL may be stale. Defer updating the
      // primary snapshot until after we've refreshed it.
      redundantGroupBundle.loadPlaylist(url, getRequestUriForPrimaryChange(url));
    }
  }

  private void maybeActivateForPlayback(Uri url) {
    RedundantGroupBundle redundantGroupBundle = checkNotNull(redundantGroupBundles.get(url));
    if (redundantGroupBundle.isActiveForPlayback(url)) {
      return;
    }
    redundantGroupBundle.setActiveForPlayback(url, true);
    @Nullable HlsMediaPlaylist playlistSnapshot = redundantGroupBundle.getPlaylistSnapshot(url);
    if (playlistSnapshot == null || !playlistSnapshot.hasEndTag) {
      // For playlist that doesn't contain an end tag, we should trigger another load for it, as
      // the snapshot for it may be stale and it can keep refreshing as an active playlist.
      redundantGroupBundle.loadPlaylist(url, true);
    }
  }

  private Uri getRequestUriForPrimaryChange(Uri newPrimaryPlaylistUri) {
    if (primaryMediaPlaylistSnapshot != null
        && primaryMediaPlaylistSnapshot.serverControl.canBlockReload) {
      @Nullable RenditionReport renditionReport =
          primaryMediaPlaylistSnapshot.renditionReports.get(newPrimaryPlaylistUri);
      if (renditionReport != null) {
        Uri.Builder uriBuilder = newPrimaryPlaylistUri.buildUpon();
        uriBuilder.appendQueryParameter(
            MediaPlaylistBundle.BLOCK_MSN_PARAM, String.valueOf(renditionReport.lastMediaSequence));
        if (renditionReport.lastPartIndex != C.INDEX_UNSET) {
          uriBuilder.appendQueryParameter(
              MediaPlaylistBundle.BLOCK_PART_PARAM, String.valueOf(renditionReport.lastPartIndex));
        }
        return uriBuilder.build();
      }
    }
    return newPrimaryPlaylistUri;
  }

  /**
   * Returns whether any of the variants in the multivariant playlist have the specified playlist
   * URL.
   */
  private boolean isVariantUrl(Uri playlistUrl) {
    @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(playlistUrl);
    if (bundle != null) {
      return bundle.isVariantRedundantGroup;
    }
    return false;
  }

  private void createBundles() {
    createBundles(variantRedundantGroups, /* forVariantRedundantGroups= */ true);
    createBundles(videoRedundantGroups, /* forVariantRedundantGroups= */ false);
    createBundles(audioRedundantGroups, /* forVariantRedundantGroups= */ false);
    createBundles(subtitleRedundantGroups, /* forVariantRedundantGroups= */ false);
  }

  private void createBundles(
      List<HlsRedundantGroup> redundantGroups, boolean forVariantRedundantGroups) {
    for (int i = 0; i < redundantGroups.size(); i++) {
      HlsRedundantGroup redundantGroup = redundantGroups.get(i);
      RedundantGroupBundle redundantGroupBundle =
          new RedundantGroupBundle(redundantGroup, forVariantRedundantGroups);
      for (Uri playlistUrl : redundantGroup.getAllPlaylistUrls()) {
        redundantGroupBundles.put(playlistUrl, redundantGroupBundle);
      }
    }
  }

  /**
   * Called by the bundles when a snapshot changes.
   *
   * @param url The url of the playlist.
   * @param newSnapshot The new snapshot.
   */
  private void onPlaylistUpdated(Uri url, HlsMediaPlaylist newSnapshot) {
    if (url.equals(pendingPrimaryMediaPlaylistUrl)) {
      primaryMediaPlaylistUrl = url;
      pendingPrimaryMediaPlaylistUrl = null;
    }
    if (url.equals(primaryMediaPlaylistUrl)) {
      if (primaryMediaPlaylistSnapshot == null) {
        // This is the first primary url snapshot.
        isLive = !newSnapshot.hasEndTag;
        initialStartTimeUs = newSnapshot.startTimeUs;
      }
      primaryMediaPlaylistSnapshot = newSnapshot;
      primaryPlaylistListener.onPrimaryPlaylistRefreshed(newSnapshot);
    }
    for (PlaylistEventListener listener : listeners) {
      listener.onPlaylistChanged();
    }
  }

  private boolean notifyPlaylistError(
      Uri playlistUrl, LoadErrorInfo loadErrorInfo, boolean forceRetry) {
    boolean anyExclusionFailed = false;
    for (PlaylistEventListener listener : listeners) {
      anyExclusionFailed |= !listener.onPlaylistError(playlistUrl, loadErrorInfo, forceRetry);
    }
    return anyExclusionFailed;
  }

  private HlsMediaPlaylist getLatestPlaylistSnapshot(
      @Nullable HlsMediaPlaylist oldPlaylist, HlsMediaPlaylist loadedPlaylist) {
    if (!loadedPlaylist.isNewerThan(oldPlaylist)) {
      if (loadedPlaylist.hasEndTag) {
        // If the loaded playlist has an end tag but is not newer than the old playlist then we have
        // an inconsistent state. This is typically caused by the server incorrectly resetting the
        // media sequence when appending the end tag. We resolve this case as best we can by
        // returning the old playlist with the end tag appended.
        return oldPlaylist.copyWithEndTag();
      } else {
        return oldPlaylist;
      }
    }
    int discontinuitySequence = getLoadedPlaylistDiscontinuitySequence(oldPlaylist, loadedPlaylist);
    if (loadedPlaylist.hasProgramDateTime) {
      return loadedPlaylist.copyWith(
          loadedPlaylist.startTimeUs, discontinuitySequence, /* hasProgramDateTime= */ true);
    }
    long startTimeUs = C.TIME_UNSET;
    boolean hasProgramDateTime = false;
    if (oldPlaylist != null) {
      startTimeUs = oldPlaylist.getAdjustedStartTimeUs(loadedPlaylist.mediaSequence);
      if (startTimeUs != C.TIME_UNSET) {
        hasProgramDateTime = oldPlaylist.hasProgramDateTime;
      }
    }
    if (startTimeUs == C.TIME_UNSET) {
      // No segments overlap or adjoin. Keep startTimeUs aligned with the primary playlist
      // (matching existing disjoint-gap behavior so primary and non-primary playlists stay aligned
      // regardless of refresh order), and clear hasProgramDateTime if this playlist itself jumped
      // across a gap without #EXT-X-PROGRAM-DATE-TIME.
      if (primaryMediaPlaylistSnapshot != null) {
        startTimeUs = primaryMediaPlaylistSnapshot.startTimeUs;
        boolean isLiveDisjointGap =
            oldPlaylist != null
                && (oldPlaylist == primaryMediaPlaylistSnapshot
                    || oldPlaylist.getEndTimeUs() >= primaryMediaPlaylistSnapshot.startTimeUs);
        hasProgramDateTime = !isLiveDisjointGap && primaryMediaPlaylistSnapshot.hasProgramDateTime;
      } else {
        startTimeUs = 0;
      }
    }
    return loadedPlaylist.copyWith(startTimeUs, discontinuitySequence, hasProgramDateTime);
  }

  private int getLoadedPlaylistDiscontinuitySequence(
      @Nullable HlsMediaPlaylist oldPlaylist, HlsMediaPlaylist loadedPlaylist) {
    if (loadedPlaylist.hasDiscontinuitySequence) {
      return loadedPlaylist.discontinuitySequence;
    }
    // TODO: Improve cross-playlist discontinuity adjustment.
    int primaryUrlDiscontinuitySequence =
        primaryMediaPlaylistSnapshot != null
            ? primaryMediaPlaylistSnapshot.discontinuitySequence
            : 0;
    if (oldPlaylist == null) {
      return primaryUrlDiscontinuitySequence;
    }
    Segment firstOldOverlappingSegment = getFirstOldOverlappingSegment(oldPlaylist, loadedPlaylist);
    if (firstOldOverlappingSegment != null) {
      return oldPlaylist.discontinuitySequence
          + firstOldOverlappingSegment.relativeDiscontinuitySequence
          - loadedPlaylist.segments.get(0).relativeDiscontinuitySequence;
    }
    return primaryUrlDiscontinuitySequence;
  }

  private static @Nullable Segment getFirstOldOverlappingSegment(
      HlsMediaPlaylist oldPlaylist, HlsMediaPlaylist loadedPlaylist) {
    if (loadedPlaylist.segments.isEmpty()) {
      return null;
    }
    long mediaSequenceOffset = loadedPlaylist.mediaSequence - oldPlaylist.mediaSequence;
    List<Segment> oldSegments = oldPlaylist.segments;
    return mediaSequenceOffset >= 0 && mediaSequenceOffset < oldSegments.size()
        ? oldSegments.get((int) mediaSequenceOffset)
        : null;
  }

  /** Holds all information related to a {@link HlsRedundantGroup}. */
  private final class RedundantGroupBundle {

    private final HlsRedundantGroup redundantGroup;
    private final Map<Uri, MediaPlaylistBundle> playlistBundles;
    private final boolean isVariantRedundantGroup;

    private RedundantGroupBundle(
        HlsRedundantGroup redundantGroup, boolean isVariantRedundantGroup) {
      this.redundantGroup = redundantGroup;
      this.playlistBundles = createMediaPlaylistBundles(redundantGroup);
      this.isVariantRedundantGroup = isVariantRedundantGroup;
    }

    private Map<Uri, MediaPlaylistBundle> createMediaPlaylistBundles(
        HlsRedundantGroup redundantGroup) {
      HashMap<Uri, MediaPlaylistBundle> playlistBundles = new HashMap<>();
      for (String pathwayId : redundantGroup.getAllPathwayIds()) {
        Uri url = checkNotNull(redundantGroup.getPlaylistUrl(pathwayId));
        MediaPlaylistBundle bundle = new MediaPlaylistBundle(url, pathwayId);
        playlistBundles.put(url, bundle);
      }
      return playlistBundles;
    }

    private void addPlaylistUrl(String pathwayId, Uri playlistUrl) {
      redundantGroup.put(pathwayId, playlistUrl);
      @Nullable MediaPlaylistBundle bundle = playlistBundles.get(playlistUrl);
      if (bundle == null) {
        playlistBundles.put(playlistUrl, new MediaPlaylistBundle(playlistUrl, pathwayId));
      } else {
        bundle.pathwayIds.add(pathwayId);
      }
    }

    private @Nullable HlsMediaPlaylist getPlaylistSnapshot(Uri playlistUrl) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      return playlistBundle.getPlaylistSnapshot();
    }

    private boolean isSnapshotValid(Uri playlistUrl) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      return playlistBundle.isSnapshotValid();
    }

    private void loadPlaylist(Uri playlistUrl, boolean allowDeliveryDirectives) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.loadPlaylist(allowDeliveryDirectives);
    }

    private void loadPlaylist(Uri playlistUrl, Uri requestUri) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.loadPlaylistInternal(requestUri);
    }

    private void processLoadedPlaylist(
        Uri playlistUrl, HlsMediaPlaylist loadedPlaylist, LoadEventInfo loadEventInfo) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.processLoadedPlaylist(loadedPlaylist, loadEventInfo);
    }

    private void maybeThrowPlaylistRefreshError(Uri playlistUrl) throws IOException {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.maybeThrowPlaylistRefreshError();
    }

    private boolean isActiveForPlayback(Uri playlistUrl) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      return playlistBundle.isActiveForPlayback();
    }

    private void setActiveForPlayback(Uri playlistUrl, boolean activeForPlayback) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.setActiveForPlayback(activeForPlayback);
    }

    private boolean isExcluded(Uri playlistUrl, long nowMs) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      return nowMs <= playlistBundle.excludeUntilMs;
    }

    private boolean isExcluded(long nowMs) {
      boolean isExcluded = true;
      for (MediaPlaylistBundle mediaPlaylistBundle : playlistBundles.values()) {
        isExcluded &= (nowMs <= mediaPlaylistBundle.excludeUntilMs);
      }
      return isExcluded;
    }

    /**
     * Excludes the playlist.
     *
     * @param playlistUrl The URL of the playlist.
     * @param excludeDurationMs The number of milliseconds for which the playlist should be
     *     excluded.
     * @param forcedNewPathwayId The new pathway ID that should be forced to switch to after the
     *     exclusion, or {@code null} if not specified.
     * @return Whether exclusion was successful.
     */
    private boolean excludePlaylist(
        Uri playlistUrl, long excludeDurationMs, @Nullable String forcedNewPathwayId) {
      checkState(playlistBundles.containsKey(playlistUrl));
      MediaPlaylistBundle playlistBundle = checkNotNull(playlistBundles.get(playlistUrl));
      playlistBundle.excludePlaylist(excludeDurationMs);
      boolean shouldAttemptToSwitchPathway =
          contentSteeringTracker == null
              || !contentSteeringTracker.isActive()
              || forcedNewPathwayId != null;
      if (shouldAttemptToSwitchPathway
          && switchPathway(forcedNewPathwayId, /* shouldDeferUpdatingPrimaryUrl= */ false)) {
        return true;
      }
      // Otherwise, we may need to select new primary url in across all redundantGroups.
      return (primaryMediaPlaylistUrl != null && !playlistUrl.equals(primaryMediaPlaylistUrl))
          || maybeSelectNewPrimaryUrl();
    }

    private boolean maybeSelectNewPrimaryUrl() {
      ImmutableList<HlsRedundantGroup> redundantGroups = variantRedundantGroups;
      long currentTimeMs = SystemClock.DEFAULT.elapsedRealtime();
      for (int i = 0; i < redundantGroups.size(); i++) {
        HlsRedundantGroup redundantGroup = redundantGroups.get(i);
        Uri playlistUrl = redundantGroup.getCurrentPlaylistUrl();
        RedundantGroupBundle bundle = checkNotNull(redundantGroupBundles.get(playlistUrl));
        if (!bundle.isExcluded(playlistUrl, currentTimeMs)) {
          primaryMediaPlaylistUrl = playlistUrl;
          bundle.loadPlaylist(playlistUrl, getRequestUriForPrimaryChange(playlistUrl));
          return true;
        }
      }
      return false;
    }

    /**
     * Switches the pathway for the corresponding {@link HlsRedundantGroup}.
     *
     * @param forcedNewPathwayId The new pathway ID that should be forced to switch to, or {@code
     *     null} if the corresponding {@link HlsRedundantGroup} can switch to any pathway whose
     *     playlist URL is not excluded.
     * @param shouldDeferUpdatingPrimaryUrl Whether the update of primary url should be deferred.
     * @return Whether the switching was successful.
     */
    private boolean switchPathway(
        @Nullable String forcedNewPathwayId, boolean shouldDeferUpdatingPrimaryUrl) {
      long currentTimeMs = SystemClock.DEFAULT.elapsedRealtime();
      @Nullable String newPathwayId = null;
      if (forcedNewPathwayId != null) {
        newPathwayId = forcedNewPathwayId;
        for (MediaPlaylistBundle bundle : playlistBundles.values()) {
          if (bundle.pathwayIds.contains(newPathwayId)) {
            // Reset the excludeUntilMs for the playlist whose corresponding pathwayId is the
            // forced chosen one.
            bundle.excludeUntilMs = 0;
          }
        }
      } else {
        for (MediaPlaylistBundle bundle : playlistBundles.values()) {
          if (!bundle.pathwayIds.contains(redundantGroup.getCurrentPathwayId())
              && currentTimeMs > bundle.excludeUntilMs) {
            newPathwayId = bundle.pathwayIds.iterator().next();
            break;
          }
        }
      }
      if (newPathwayId != null) {
        Uri oldPlaylistUrl = redundantGroup.getCurrentPlaylistUrl();
        redundantGroup.setCurrentPathwayId(newPathwayId);
        Uri newPlaylistUrl = redundantGroup.getCurrentPlaylistUrl();
        if (!oldPlaylistUrl.equals(newPlaylistUrl)) {
          if (oldPlaylistUrl.equals(primaryMediaPlaylistUrl)) {
            maybeSetPrimaryUrl(newPlaylistUrl, shouldDeferUpdatingPrimaryUrl);
          }
          MediaPlaylistBundle oldPlaylistBundle = checkNotNull(playlistBundles.get(oldPlaylistUrl));
          if (oldPlaylistBundle.isActiveForPlayback()) {
            oldPlaylistBundle.setActiveForPlayback(false);
            maybeActivateForPlayback(newPlaylistUrl);
          }
        }
        return true;
      }
      return false;
    }

    private void release() {
      for (MediaPlaylistBundle bundle : playlistBundles.values()) {
        bundle.release();
      }
    }
  }

  /** Holds all information related to a specific Media Playlist. */
  private final class MediaPlaylistBundle implements Loader.Callback<ParsingLoadable<HlsPlaylist>> {

    private static final String BLOCK_MSN_PARAM = "_HLS_msn";
    private static final String BLOCK_PART_PARAM = "_HLS_part";
    private static final String SKIP_PARAM = "_HLS_skip";

    private final Uri playlistUrl;
    private final Set<String> pathwayIds;
    private final Loader mediaPlaylistLoader;
    private final DataSource mediaPlaylistDataSource;

    private @Nullable HlsMediaPlaylist playlistSnapshot;
    private long lastSnapshotLoadMs;
    private long lastSnapshotChangeMs;
    private long earliestNextLoadTimeMs;
    private long excludeUntilMs;
    private boolean loadPending;
    private @Nullable IOException playlistError;
    private boolean activeForPlayback;

    private MediaPlaylistBundle(Uri playlistUrl, String pathwayId) {
      this.playlistUrl = playlistUrl;
      this.pathwayIds = new HashSet<>();
      pathwayIds.add(pathwayId);
      mediaPlaylistLoader =
          downloadExecutorSupplier != null
              ? new Loader(downloadExecutorSupplier.get())
              : new Loader("DefaultHlsPlaylistTracker:MediaPlaylist");
      mediaPlaylistDataSource = dataSourceFactory.createDataSource(C.DATA_TYPE_MANIFEST);
    }

    public @Nullable HlsMediaPlaylist getPlaylistSnapshot() {
      return playlistSnapshot;
    }

    public boolean isSnapshotValid() {
      if (playlistSnapshot == null) {
        return false;
      }
      long currentTimeMs = SystemClock.DEFAULT.elapsedRealtime();
      long snapshotValidityDurationMs = max(30000, Util.usToMs(playlistSnapshot.durationUs));
      return playlistSnapshot.hasEndTag
          || playlistSnapshot.playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_EVENT
          || playlistSnapshot.playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_VOD
          || lastSnapshotLoadMs + snapshotValidityDurationMs > currentTimeMs;
    }

    public void loadPlaylist(boolean allowDeliveryDirectives) {
      loadPlaylistInternal(allowDeliveryDirectives ? getMediaPlaylistUriForReload() : playlistUrl);
    }

    public void maybeThrowPlaylistRefreshError() throws IOException {
      mediaPlaylistLoader.maybeThrowError();
      if (playlistError != null) {
        throw playlistError;
      }
    }

    public boolean isActiveForPlayback() {
      return activeForPlayback;
    }

    public void setActiveForPlayback(boolean activeForPlayback) {
      this.activeForPlayback = activeForPlayback;
    }

    public void release() {
      mediaPlaylistLoader.release();
    }

    // Loader.Callback implementation.

    @Override
    public void onLoadStarted(
        ParsingLoadable<HlsPlaylist> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        int retryCount) {
      LoadEventInfo.Builder loadEventInfo =
          new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
              .setSteeredPathwayId(loadable.steeredPathwayId);
      if (retryCount != 0) {
        loadEventInfo
            .setUri(loadable.getUri())
            .setResponseHeaders(loadable.getResponseHeaders())
            .setLoadDurationMs(loadDurationMs)
            .setBytesLoaded(loadable.bytesLoaded());
      }
      eventDispatcher.loadStarted(loadEventInfo.build(), loadable.type, retryCount);
    }

    @Override
    public void onLoadCompleted(
        ParsingLoadable<HlsPlaylist> loadable, long elapsedRealtimeMs, long loadDurationMs) {
      @Nullable HlsPlaylist result = loadable.getResult();
      LoadEventInfo loadEventInfo =
          new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
              .setUri(loadable.getUri())
              .setSteeredPathwayId(loadable.steeredPathwayId)
              .setResponseHeaders(loadable.getResponseHeaders())
              .setLoadDurationMs(loadDurationMs)
              .setBytesLoaded(loadable.bytesLoaded())
              .build();
      if (result instanceof HlsMediaPlaylist) {
        processLoadedPlaylist((HlsMediaPlaylist) result, loadEventInfo);
        eventDispatcher.loadCompleted(loadEventInfo, C.DATA_TYPE_MANIFEST);
      } else {
        playlistError =
            ParserException.createForMalformedManifest(
                "Loaded playlist has unexpected type.", /* cause= */ null);
        eventDispatcher.loadError(
            loadEventInfo, C.DATA_TYPE_MANIFEST, playlistError, /* wasCanceled= */ true);
      }
      loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
    }

    @Override
    public void onLoadCanceled(
        ParsingLoadable<HlsPlaylist> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        boolean released) {
      LoadEventInfo loadEventInfo =
          new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
              .setUri(loadable.getUri())
              .setSteeredPathwayId(loadable.steeredPathwayId)
              .setResponseHeaders(loadable.getResponseHeaders())
              .setLoadDurationMs(loadDurationMs)
              .setBytesLoaded(loadable.bytesLoaded())
              .build();
      loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
      eventDispatcher.loadCanceled(loadEventInfo, C.DATA_TYPE_MANIFEST);
    }

    @Override
    public LoadErrorAction onLoadError(
        ParsingLoadable<HlsPlaylist> loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        IOException error,
        int errorCount) {
      LoadEventInfo loadEventInfo =
          new LoadEventInfo.Builder(loadable.loadTaskId, loadable.dataSpec, elapsedRealtimeMs)
              .setUri(loadable.getUri())
              .setSteeredPathwayId(loadable.steeredPathwayId)
              .setResponseHeaders(loadable.getResponseHeaders())
              .setLoadDurationMs(loadDurationMs)
              .setBytesLoaded(loadable.bytesLoaded())
              .build();
      boolean isBlockingRequest = loadable.getUri().getQueryParameter(BLOCK_MSN_PARAM) != null;
      boolean deltaUpdateFailed = error instanceof HlsPlaylistParser.DeltaUpdateException;
      if (isBlockingRequest || deltaUpdateFailed) {
        int responseCode = Integer.MAX_VALUE;
        if (error instanceof HttpDataSource.InvalidResponseCodeException) {
          responseCode = ((HttpDataSource.InvalidResponseCodeException) error).responseCode;
        }
        if (deltaUpdateFailed || responseCode == 400 || responseCode == 503) {
          // Intercept failed delta updates and blocking requests producing a Bad Request (400) and
          // Service Unavailable (503). In such cases, force a full, non-blocking request (see RFC
          // 8216, section 6.2.5.2 and 6.3.7).
          earliestNextLoadTimeMs = SystemClock.DEFAULT.elapsedRealtime();
          loadPlaylist(/* allowDeliveryDirectives= */ false);
          castNonNull(eventDispatcher)
              .loadError(loadEventInfo, loadable.type, error, /* wasCanceled= */ true);
          return Loader.DONT_RETRY;
        }
      }
      MediaLoadData mediaLoadData = new MediaLoadData(loadable.type);
      LoadErrorInfo loadErrorInfo =
          new LoadErrorInfo(loadEventInfo, mediaLoadData, error, errorCount);
      boolean exclusionFailed =
          notifyPlaylistError(playlistUrl, loadErrorInfo, /* forceRetry= */ false);
      LoadErrorAction loadErrorAction;
      if (exclusionFailed) {
        long retryDelay =
            errorCount > loadErrorHandlingPolicy.getMinimumLoadableRetryCount(loadable.type)
                ? C.TIME_UNSET
                : loadErrorHandlingPolicy.getRetryDelayMsFor(loadErrorInfo);
        loadErrorAction =
            retryDelay != C.TIME_UNSET
                ? Loader.createRetryAction(false, retryDelay)
                : Loader.DONT_RETRY_FATAL;
      } else {
        loadErrorAction = Loader.DONT_RETRY;
      }

      boolean wasCanceled = !loadErrorAction.isRetry();
      eventDispatcher.loadError(loadEventInfo, loadable.type, error, wasCanceled);
      if (wasCanceled) {
        loadErrorHandlingPolicy.onLoadTaskConcluded(loadable.loadTaskId);
      }
      return loadErrorAction;
    }

    // Internal methods.

    private void loadPlaylistInternal(Uri playlistRequestUri) {
      excludeUntilMs = 0;
      if (loadPending || mediaPlaylistLoader.isLoading() || mediaPlaylistLoader.hasFatalError()) {
        // Load already pending, in progress, or a fatal error has been encountered. Do nothing.
        return;
      }
      long currentTimeMs = SystemClock.DEFAULT.elapsedRealtime();
      if (currentTimeMs < earliestNextLoadTimeMs) {
        loadPending = true;
        playlistRefreshHandler.postDelayed(
            () -> {
              loadPending = false;
              if (playlistUrl.equals(primaryMediaPlaylistUrl) || isActiveForPlayback()) {
                loadPlaylistImmediately(playlistRequestUri);
              }
            },
            earliestNextLoadTimeMs - currentTimeMs);
      } else {
        loadPlaylistImmediately(playlistRequestUri);
      }
    }

    private void loadPlaylistImmediately(Uri playlistRequestUri) {
      ParsingLoadable.Parser<HlsPlaylist> mediaPlaylistParser =
          playlistParserFactory.createPlaylistParser(multivariantPlaylist, playlistSnapshot);
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(playlistRequestUri)
              .setFlags(DataSpec.FLAG_ALLOW_GZIP)
              .build();
      if (cmcdConfiguration != null) {
        CmcdData.Factory cmcdDataFactory =
            new CmcdData.Factory(cmcdConfiguration, CmcdData.STREAMING_FORMAT_HLS)
                .setObjectType(CmcdData.OBJECT_TYPE_MANIFEST);
        if (primaryMediaPlaylistSnapshot != null) {
          cmcdDataFactory.setIsLive(!primaryMediaPlaylistSnapshot.hasEndTag);
        }
        dataSpec = cmcdDataFactory.createCmcdData().addToDataSpec(dataSpec);
      }
      ParsingLoadable<HlsPlaylist> mediaPlaylistLoadable =
          new ParsingLoadable.Builder<HlsPlaylist>(
                  mediaPlaylistDataSource, dataSpec, C.DATA_TYPE_MANIFEST, mediaPlaylistParser)
              .setSteeredPathwayId(getReportedPathwayId())
              .build();
      mediaPlaylistLoader.startLoading(
          mediaPlaylistLoadable,
          /* callback= */ this,
          loadErrorHandlingPolicy.getMinimumLoadableRetryCount(mediaPlaylistLoadable.type));
    }

    private void processLoadedPlaylist(
        HlsMediaPlaylist loadedPlaylist, LoadEventInfo loadEventInfo) {
      @Nullable HlsMediaPlaylist oldPlaylist = playlistSnapshot;
      long currentTimeMs = SystemClock.DEFAULT.elapsedRealtime();
      lastSnapshotLoadMs = currentTimeMs;
      playlistSnapshot = getLatestPlaylistSnapshot(oldPlaylist, loadedPlaylist);
      if (playlistSnapshot != oldPlaylist) {
        playlistError = null;
        lastSnapshotChangeMs = currentTimeMs;
        onPlaylistUpdated(playlistUrl, playlistSnapshot);
      } else if (!playlistSnapshot.hasEndTag) {
        boolean forceRetry = false;
        @Nullable IOException playlistError = null;
        if (loadedPlaylist.mediaSequence + loadedPlaylist.segments.size()
            < playlistSnapshot.mediaSequence) {
          // TODO: Allow customization of playlist resets handling.
          // The media sequence jumped backwards. The server has probably reset. We do not try
          // excluding in this case.
          forceRetry = true;
          playlistError = new PlaylistResetException(playlistUrl);
        } else if (currentTimeMs - lastSnapshotChangeMs
            > Util.usToMs(playlistSnapshot.targetDurationUs)
                * playlistStuckTargetDurationCoefficient) {
          // TODO: Allow customization of stuck playlists handling.
          playlistError = new PlaylistStuckException(playlistUrl);
        }
        if (playlistError != null) {
          this.playlistError = playlistError;
          notifyPlaylistError(
              playlistUrl,
              new LoadErrorInfo(
                  loadEventInfo,
                  new MediaLoadData(C.DATA_TYPE_MANIFEST),
                  playlistError,
                  /* errorCount= */ 1),
              forceRetry);
        }
      }
      long durationUntilNextLoadUs = 0L;
      if (!playlistSnapshot.serverControl.canBlockReload) {
        // If blocking requests are not supported, do not allow the playlist to load again within
        // the target duration if we obtained a new snapshot, or half the target duration otherwise.
        durationUntilNextLoadUs =
            playlistSnapshot != oldPlaylist
                ? playlistSnapshot.targetDurationUs
                : (playlistSnapshot.targetDurationUs / 2);
      } else if (playlistSnapshot == oldPlaylist) {
        // To prevent infinite requests when the server responds with CAN-BLOCK-RELOAD=YES but does
        // not actually block until the playlist updates, wait for half the target duration before
        // retrying.
        durationUntilNextLoadUs =
            playlistSnapshot.partTargetDurationUs != C.TIME_UNSET
                ? playlistSnapshot.partTargetDurationUs / 2
                : playlistSnapshot.targetDurationUs / 2;
      }
      earliestNextLoadTimeMs =
          currentTimeMs + Util.usToMs(durationUntilNextLoadUs) - loadEventInfo.loadDurationMs;
      // Schedule a load if this is the primary or playback playlist and it doesn't have an end tag.
      // Else the next load will be scheduled when refreshPlaylist is called, or when this playlist
      // becomes the primary or active for playback.
      if (!playlistSnapshot.hasEndTag
          && (playlistUrl.equals(primaryMediaPlaylistUrl) || activeForPlayback)) {
        loadPlaylistInternal(getMediaPlaylistUriForReload());
      }
    }

    private Uri getMediaPlaylistUriForReload() {
      if (playlistSnapshot == null
          || (playlistSnapshot.serverControl.skipUntilUs == C.TIME_UNSET
              && !playlistSnapshot.serverControl.canBlockReload)) {
        return playlistUrl;
      }
      Uri.Builder uriBuilder = playlistUrl.buildUpon();
      if (playlistSnapshot.serverControl.canBlockReload) {
        long targetMediaSequence =
            playlistSnapshot.mediaSequence + playlistSnapshot.segments.size();
        uriBuilder.appendQueryParameter(BLOCK_MSN_PARAM, String.valueOf(targetMediaSequence));
        if (playlistSnapshot.partTargetDurationUs != C.TIME_UNSET) {
          List<Part> trailingParts = playlistSnapshot.trailingParts;
          int targetPartIndex = trailingParts.size();
          if (!trailingParts.isEmpty() && Iterables.getLast(trailingParts).isPreload) {
            // Ignore the preload part.
            targetPartIndex--;
          }
          uriBuilder.appendQueryParameter(BLOCK_PART_PARAM, String.valueOf(targetPartIndex));
        }
      }
      if (playlistSnapshot.serverControl.skipUntilUs != C.TIME_UNSET) {
        uriBuilder.appendQueryParameter(
            SKIP_PARAM, playlistSnapshot.serverControl.canSkipDateRanges ? "v2" : "YES");
      }
      return uriBuilder.build();
    }

    /**
     * Excludes the playlist.
     *
     * @param exclusionDurationMs The number of milliseconds for which the playlist should be
     *     excluded.
     */
    private void excludePlaylist(long exclusionDurationMs) {
      excludeUntilMs = SystemClock.DEFAULT.elapsedRealtime() + exclusionDurationMs;
    }

    private @Nullable String getReportedPathwayId() {
      if (contentSteeringTracker == null || !contentSteeringTracker.isActive()) {
        return null;
      }
      @Nullable RedundantGroupBundle bundle = redundantGroupBundles.get(playlistUrl);
      if (bundle != null) {
        String currentPathwayId = bundle.redundantGroup.getCurrentPathwayId();
        if (pathwayIds.contains(currentPathwayId)) {
          return currentPathwayId;
        }
      }
      // If the current pathway ID is not associated with this URL, we fall back to reporting the
      // first available pathway ID. This is a heuristic for rare cases where multiple pathways
      // might map to the same URL.
      return Iterables.getFirst(pathwayIds, null);
    }
  }

  /**
   * Takes care of handling load errors of the first media playlist and applies exclusion according
   * to the {@link LoadErrorHandlingPolicy} before the first media period has been created and
   * prepared.
   */
  private class FirstPrimaryMediaPlaylistListener implements PlaylistEventListener {

    @Override
    public void onPlaylistChanged() {
      // Remove the temporary playlist listener that is waiting for the first playlist only.
      listeners.remove(this);
    }

    @Override
    public boolean onPlaylistError(Uri url, LoadErrorInfo loadErrorInfo, boolean forceRetry) {
      if (primaryMediaPlaylistSnapshot == null) {
        boolean contentSteeringActive =
            contentSteeringTracker != null && contentSteeringTracker.isActive();
        LoadErrorHandlingPolicy.FallbackOptions fallbackOptions =
            createFallbackOptions(url, contentSteeringActive);
        LoadErrorHandlingPolicy.@Nullable FallbackSelection fallbackSelection =
            loadErrorHandlingPolicy.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
        if (fallbackSelection != null) {
          if (contentSteeringActive && fallbackSelection.type == FALLBACK_TYPE_LOCATION) {
            return checkNotNull(contentSteeringTracker)
                .excludeCurrentPathway(fallbackSelection.exclusionDurationMs);
          }
          @Nullable RedundantGroupBundle redundantGroupBundle = redundantGroupBundles.get(url);
          if (redundantGroupBundle != null) {
            return redundantGroupBundle.excludePlaylist(
                url, fallbackSelection.exclusionDurationMs, null);
          }
        }
      }
      return false;
    }

    // Create FallbackOptions for primary media playlist.
    private LoadErrorHandlingPolicy.FallbackOptions createFallbackOptions(
        Uri playlistUrl, boolean contentSteeringActive) {
      long nowMs = SystemClock.DEFAULT.elapsedRealtime();
      RedundantGroupBundle redundantGroupBundle =
          checkNotNull(redundantGroupBundles.get(playlistUrl));
      HlsRedundantGroup currentVariantRedundantGroup = redundantGroupBundle.redundantGroup;
      // The numberOfLocations is the number of pathways (urls) in the current variant redundant
      // group.
      int numberOfLocations = currentVariantRedundantGroup.size();
      int numberOfExcludedLocations = 0;
      for (Uri url : currentVariantRedundantGroup.getAllPlaylistUrls()) {
        if (isExcluded(url, nowMs)) {
          // The numberOfExcludedLocations is the number of pathways (urls) that are excluded in the
          // current variant redundant group.
          numberOfExcludedLocations++;
        }
      }
      // The numberOfTracks is the number of variant redundant groups.
      int numberOfTracks = variantRedundantGroups.size();
      int numberOfExcludedTracks = 0;
      for (HlsRedundantGroup variantRedundantGroup : variantRedundantGroups) {
        boolean isExcluded;
        if (contentSteeringActive) {
          isExcluded = isExcluded(variantRedundantGroup.getCurrentPlaylistUrl(), nowMs);
        } else {
          // The numberOfExcludedTracks is the number of variant redundant groups that the urls from
          // all locations are excluded.
          isExcluded = isExcluded(variantRedundantGroup, nowMs);
        }
        if (isExcluded) {
          numberOfExcludedTracks++;
        }
      }
      return new LoadErrorHandlingPolicy.FallbackOptions(
          numberOfLocations,
          numberOfExcludedLocations,
          numberOfTracks,
          numberOfExcludedTracks,
          contentSteeringActive);
    }
  }

  private class ContentSteeringCallback implements HlsContentSteeringTracker.Callback {

    @Override
    public void onCurrentPathwayUpdated(
        String currentPathwayId,
        @Nullable String previousPathwayId,
        long previousPathwayExcludeDurationMs) {
      // Defer updating primary url on pathway change if we haven't loaded the first primary
      // playlist yet, so that the playlist of the old pathway can still be propagated to the
      // client, who doesn't have to wait extra time for the playlist of the new pathway.
      boolean shouldDeferUpdatingPrimaryUrl =
          (previousPathwayExcludeDurationMs == C.TIME_UNSET
              && primaryMediaPlaylistSnapshot == null);
      for (RedundantGroupBundle redundantGroupBundle :
          ImmutableSet.copyOf(redundantGroupBundles.values())) {
        @Nullable Uri currentPlaylistUrlToExclude =
            previousPathwayExcludeDurationMs != C.TIME_UNSET
                ? redundantGroupBundle.redundantGroup.getCurrentPlaylistUrl()
                : null;
        if (currentPlaylistUrlToExclude == null) {
          boolean unusedSwitchResult =
              redundantGroupBundle.switchPathway(currentPathwayId, shouldDeferUpdatingPrimaryUrl);
        } else {
          boolean unusedExcludeResult =
              redundantGroupBundle.excludePlaylist(
                  currentPlaylistUrlToExclude, previousPathwayExcludeDurationMs, currentPathwayId);
        }
      }
    }

    @Override
    public void onNewPathwayAvailable(
        String newPathwayId,
        String basePathwayId,
        ImmutableList<Uri> newUris,
        ImmutableList<Uri> baseUris) {
      checkState(newUris.size() == baseUris.size());
      for (int i = 0; i < newUris.size(); i++) {
        RedundantGroupBundle redundantGroupBundle =
            checkNotNull(redundantGroupBundles.get(baseUris.get(i)));
        Uri newPlaylistUrl = newUris.get(i);
        redundantGroupBundle.addPlaylistUrl(newPathwayId, newPlaylistUrl);
        redundantGroupBundles.put(newPlaylistUrl, redundantGroupBundle);
      }
    }
  }
}
