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

import static androidx.media3.test.utils.robolectric.RobolectricUtil.DEFAULT_TIMEOUT_MS;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.createRobolectricConditionVariable;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.lang.Math.abs;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Pair;
import androidx.annotation.GuardedBy;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceUtil;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.SimpleRankingDataComparator;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.FakeAudioRenderer;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMediaSourceFactory;
import androidx.media3.test.utils.FakeRenderer;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.media3.test.utils.InMemoryDatabaseRule;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.base.Function;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit test for {@link DefaultPreloadManager}. */
@RunWith(RobolectricTestParameterInjector.class)
public class DefaultPreloadManagerTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule();
  @Rule public final InMemoryDatabaseRule cacheRule = InMemoryDatabaseRule.create();
  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @BindFlag(Flags.FLAG_STOP_PREEMPTED_PRELOADING)
  @TestParameter
  private boolean isStopPreemptedPreloadingEnabled;

  private static final int SMALL_LOADING_CHECK_INTERVAL_BYTES = 32;
  private static final int TARGET_BUFFER_BYTES_FOR_PRELOAD =
      DefaultLoadControl.DEFAULT_MIN_BUFFER_SIZE;
  private static final String CACHED_ASSET_URI = "asset:///media/mp4/long_1080p_lowbitrate.mp4";

  private Context context;

  @Mock
  private TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
      mockTargetPreloadStatusControl;

  private LoadControl loadControl;
  private RenderersFactory renderersFactory;
  private HandlerThread preloadThread;
  private Cache cache;
  private Set<String> removedCacheKeys;
  private @Nullable DefaultPreloadManager preloadManager;
  private boolean expectCachedContentClearedOnTearDown;

  @Before
  public void setUp() throws Exception {
    expectCachedContentClearedOnTearDown = true;
    SimpleCache simpleCache = cacheRule.createSimpleCache();
    removedCacheKeys = Collections.synchronizedSet(new HashSet<>());
    cache =
        (Cache)
            Proxy.newProxyInstance(
                Cache.class.getClassLoader(),
                new Class<?>[] {Cache.class},
                (proxy, method, args) -> {
                  try {
                    Object result = method.invoke(simpleCache, args);
                    if (method.getName().equals("removeResource")
                        && args != null
                        && args.length == 1
                        && args[0] instanceof String) {
                      removedCacheKeys.add((String) args[0]);
                    }
                    return result;
                  } catch (InvocationTargetException e) {
                    throw e.getTargetException();
                  }
                });
    context = ApplicationProvider.getApplicationContext();
    renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener),
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener)
            };
    loadControl =
        new DefaultLoadControl.Builder()
            .setPlayerTargetBufferBytes(PlayerId.PRELOAD.name, TARGET_BUFFER_BYTES_FOR_PRELOAD)
            .build();
    preloadThread = new HandlerThread("DefaultPreloadManagerTest");
    preloadThread.start();
  }

  @After
  public void tearDown() throws Exception {
    try {
      @Nullable Looper preCacheLooper = null;
      if (preloadManager != null) {
        preCacheLooper = preloadManager.getPreCacheLooper();
        preloadManager.release();
        preloadManager = null;
      }
      if (preCacheLooper != null) {
        Looper looperToWaitFor = preCacheLooper;
        runMainLooperUntil(() -> !looperToWaitFor.getThread().isAlive());
      }
      if (expectCachedContentClearedOnTearDown) {
        runMainLooperUntil(() -> cache.getKeys().isEmpty());
      }
    } finally {
      shadowOf(preloadThread.getLooper()).idle();
      preloadThread.quit();
    }
  }

  @Test
  public void builder_setBandwidthMeterNoOp_builds() {
    preloadManager =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setBandwidthMeter(BandwidthMeter.NO_OP)
            .build();
  }

  @Test
  public void buildDefaultPreloadManager_useInjectedCustomSimpleRankingDataComparator() {
    when(mockTargetPreloadStatusControl.getTargetPreloadStatus(anyInt()))
        .thenReturn(DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED);
    SimpleRankingDataComparator customSimpleRankingDataComparator =
        spy(new SimpleRankingDataComparator());
    preloadManager =
        new DefaultPreloadManager.Builder(
                context, customSimpleRankingDataComparator, mockTargetPreloadStatusControl)
            .build();
    preloadManager.addMediaItems(
        ImmutableList.of(
            MediaItem.fromUri("http://exoplayer.dev/video1"),
            MediaItem.fromUri("http://exoplayer.dev/video2")),
        ImmutableList.of(0, 1));

    verify(customSimpleRankingDataComparator, atLeastOnce()).compare(anyInt(), anyInt());
  }

  @Test
  public void add_byMediaItems_getCorrectCountAndSources() {
    preloadManager =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();

    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);

    assertThat(preloadManager.getSourceCount()).isEqualTo(2);
    assertThat(preloadManager.getMediaSource(mediaItem1).getMediaItem()).isEqualTo(mediaItem1);
    assertThat(preloadManager.getMediaSource(mediaItem2).getMediaItem()).isEqualTo(mediaItem2);
  }

  @Test
  public void add_byMediaSources_getCorrectCountAndSources() {
    preloadManager =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    MediaSource mediaSourceToAdd1 = defaultMediaSourceFactory.createMediaSource(mediaItem1);
    MediaSource mediaSourceToAdd2 = defaultMediaSourceFactory.createMediaSource(mediaItem2);

    preloadManager.add(mediaSourceToAdd1, /* rankingData= */ 1);
    preloadManager.add(mediaSourceToAdd2, /* rankingData= */ 2);

    assertThat(preloadManager.getSourceCount()).isEqualTo(2);
    assertThat(preloadManager.getMediaSource(mediaItem1).getMediaItem()).isEqualTo(mediaItem1);
    assertThat(preloadManager.getMediaSource(mediaItem2).getMediaItem()).isEqualTo(mediaItem2);
  }

  @Test
  public void addMediaItems_inconsistentListSizes_throwsIllegalArgumentException() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(/* durationMs= */ 100L);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            preloadManager.addMediaItems(
                ImmutableList.of(mediaItem0, mediaItem1), ImmutableList.of(0)));
  }

  @Test
  public void addMediaItems_sourcesPreloadedToTargetStatusInOrder() throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  /* durationMs= */ 100L);
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();

    preloadManager.addMediaItems(
        ImmutableList.of(mediaItem0, mediaItem1, mediaItem2), ImmutableList.of(0, 1, 2));
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 2).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2)
        .inOrder();
  }

  @Test
  public void addMediaSources_inconsistentListSizes_throwsIllegalArgumentException() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(/* durationMs= */ 100L);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    MediaSource mediaSourceToAdd0 = defaultMediaSourceFactory.createMediaSource(mediaItem0);
    MediaSource mediaSourceToAdd1 = defaultMediaSourceFactory.createMediaSource(mediaItem1);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            preloadManager.addMediaSources(
                ImmutableList.of(mediaSourceToAdd0, mediaSourceToAdd1), ImmutableList.of(0)));
  }

  @Test
  public void addMediaSources_sourcesPreloadedToTargetStatusInOrder() throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  /* durationMs= */ 100L);
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    MediaSource mediaSourceToAdd0 = defaultMediaSourceFactory.createMediaSource(mediaItem0);
    MediaSource mediaSourceToAdd1 = defaultMediaSourceFactory.createMediaSource(mediaItem1);
    MediaSource mediaSourceToAdd2 = defaultMediaSourceFactory.createMediaSource(mediaItem2);

    preloadManager.addMediaSources(
        ImmutableList.of(mediaSourceToAdd0, mediaSourceToAdd1, mediaSourceToAdd2),
        ImmutableList.of(0, 1, 2));
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 2).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2)
        .inOrder();
  }

  @Test
  public void getMediaSourceForMediaItemNotAdded() {
    preloadManager =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setMediaId("mediaId1")
            .setUri("http://exoplayer.dev/video1")
            .build();

    @Nullable MediaSource mediaSource = preloadManager.getMediaSource(mediaItem);

    assertThat(mediaSource).isNull();
  }

  @Test
  public void invalidate_withoutSettingCurrentPlayingIndex_sourcesPreloadedToTargetStatusInOrder()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    AtomicInteger currentPlayingItemIndex = new AtomicInteger();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              if (abs(rankingData - currentPlayingItemIndex.get()) == 1) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                    /* durationMs= */ 100L);
              } else {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
              }
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 2).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2)
        .inOrder();
  }

  @Test
  public void invalidate_sourceHandedOverToPlayerDuringPreloading_continuesPreloadingNextSource()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    FakeMediaSourceFactory fakeMediaSourceFactory = new FakeMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder.setMediaId("mediaId0").setUri("http://exoplayer.dev/video0").build();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    FakeMediaSource wrappedMediaSource0 = fakeMediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource0.setAllowPreparation(false);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    FakeMediaSource wrappedMediaSource1 = fakeMediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource1.setAllowPreparation(false);
    preloadManager.invalidate();
    assertThat(targetPreloadStatusControlCallStates).containsExactly(0);

    PreloadMediaSource preloadMediaSource0 =
        (PreloadMediaSource) preloadManager.getMediaSource(mediaItem0);
    Handler playbackHandler = new Handler(preloadThread.getLooper());
    playbackHandler.post(() ->
        checkNotNull(preloadMediaSource0)
            .prepareSource(
                (source, timeline) -> {},
                PlayerId.UNSET,
                DefaultBandwidthMeter.getSingletonInstance(context)));
    wrappedMediaSource0.setAllowPreparation(true);
    wrappedMediaSource1.setAllowPreparation(true);
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem1);
  }

  @Test
  public void invalidate_provideNotToPreloadTargetPreloadStatus_sourcesSkippedForPreload()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return (rankingData == 0)
                  ? DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
                  : DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem1);
  }

  @Test
  public void invalidate_sourceHasPreloadException_continuesPreloadingNextSource()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    IOException causeException = new IOException("Failed to refresh source info");
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder.setMediaId("mediaId0").setUri("http://exoplayer.dev/video0").build();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaSource.Factory mediaSourceFactory =
        new MediaSource.Factory() {
          @Override
          public MediaSource.Factory setDrmSessionManagerProvider(
              DrmSessionManagerProvider drmSessionManagerProvider) {
            return this;
          }

          @Override
          public MediaSource.Factory setLoadErrorHandlingPolicy(
              LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
            return this;
          }

          @Override
          public @C.ContentType int[] getSupportedTypes() {
            return new int[0];
          }

          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            FakeMediaSource mediaSource =
                new FakeMediaSource() {
                  @Override
                  public MediaItem getMediaItem() {
                    return mediaItem;
                  }
                };
            if (mediaItem.equals(mediaItem0)) {
              mediaSource =
                  new FakeMediaSource() {
                    @Override
                    public void maybeThrowSourceInfoRefreshError() throws IOException {
                      throw causeException;
                    }

                    @Override
                    public MediaItem getMediaItem() {
                      return mediaItem;
                    }
                  };
              mediaSource.setAllowPreparation(false);
            }
            return mediaSource;
          }
        };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1).inOrder();
    assertThat(Iterables.getOnlyElement(preloadManagerListener.onErrorPreloadExceptionRecords))
        .hasCauseThat()
        .isEqualTo(causeException);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem1);
  }

  @Test
  public void invalidate_setsNonDefaultStartPosition_sourcesPreloadedFromStartPosition()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    // Set a large value for start position and a small value for duration.
    long startPositionMs = 1_000L;
    long durationMs = 1L;
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  startPositionMs, durationMs);
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
                new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()))
            .setContinueLoadingCheckIntervalBytes(SMALL_LOADING_CHECK_INTERVAL_BYTES);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/long_1080p_lowbitrate.mp4"))
            .build();
    preloadManager.add(mediaItem, /* rankingData= */ 0);

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    MediaSource preloadedMediaSource = preloadManager.getMediaSource(mediaItem);
    AtomicReference<MediaPeriod> preloadedMediaPeriodReference = new AtomicReference<>();
    simulatePlayerPrepareSource(
        preloadedMediaSource, startPositionMs, preloadedMediaPeriodReference);
    runMainLooperUntil(() -> preloadedMediaPeriodReference.get() != null);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem);
    // The getBufferedPositionUs() for the preloaded period should reach at least
    // startPositionMs + durationMs, which mostly results from the large startPositionMs value.
    assertThat(preloadedMediaPeriodReference.get().getBufferedPositionUs())
        .isAtLeast(Util.msToUs(1001L));
  }

  @Test
  public void invalidateThenRelease_doNotPreloadNextSource() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    ArrayList<String> preparedMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          return new FakeMediaSource() {
            @Override
            public synchronized void prepareSourceInternal(
                @Nullable TransferListener mediaTransferListener) {
              preparedMediaId.add(mediaItem.mediaId);
              super.prepareSourceInternal(mediaTransferListener);
            }

            @Override
            public MediaItem getMediaItem() {
              return mediaItem;
            }
          };
        });
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    MediaItem mediaItem3 =
        mediaItemBuilder.setMediaId("mediaId3").setUri("http://exoplayer.dev/video3").build();
    AtomicBoolean releasedOnFirstItemCompleted = new AtomicBoolean();
    preloadManager.addListener(
        new PreloadManagerListener() {
          @Override
          public void onCompleted(MediaItem mediaItem) {
            if (mediaItem.equals(mediaItem1)) {
              // When the first item completes and DefaultPreloadManager is about to advance to the
              // second item, release it.
              checkNotNull(preloadManager).release();
              preloadManager = null;
              releasedOnFirstItemCompleted.set(true);
              shadowOf(preloadThread.getLooper()).idle();
            }
          }
        });
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);

    // Call `invalidate()` and then call `release()` in `PreloadManagerListener.onCompleted()` to
    // simulate the situation that the preload manager is released during the transition of the
    // sources.
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    // The preload of second media source shouldn't start as the preload manager has already been
    // released.
    assertThat(releasedOnFirstItemCompleted.get()).isTrue();
    assertThat(preparedMediaId).containsExactly("mediaId1");
  }

  @Test
  public void
      invalidate_cachingWithoutCacheNorCustomMediaSourceFactoryConfigured_throwsException() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .build();

    MediaItem mediaItem =
        MediaItem.fromUri("asset://android_asset/media/mp4/long_1080p_lowbitrate.mp4");
    preloadManager.add(mediaItem, /* rankingData= */ 0);

    assertThrows(NullPointerException.class, preloadManager::invalidate);
  }

  @Test
  public void invalidate_cachingWithCacheConfigured_mediaItemPreCachedSuccessfully()
      throws Exception {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .setCache(cache)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId0")
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId1")
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId2")
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);

    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2)
        .inOrder();
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
    assertThat(cache.getCachedBytes("mediaId1", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
    assertThat(cache.getCachedBytes("mediaId2", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void invalidate_cachingOneItemAndLoadingTheOthers_mediaItemCachedOrLoadedSuccessfully()
      throws Exception {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                    /* durationMs= */ 100L);
              } else if (rankingData == 1) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
              } else {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* durationMs= */ C.TIME_UNSET);
              }
            };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .setCache(cache)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId0")
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId1")
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
            .setCustomCacheKey("mediaId2")
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2)
        .inOrder();
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
    assertThat(cache.getCachedBytes("mediaId1", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
    assertThat(cache.getCachedBytes("mediaId2", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void setCurrentPlayingIndex_sourcesPreloadedToTargetStatusInOrder() throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    AtomicInteger currentPlayingItemIndex = new AtomicInteger();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              if (abs(rankingData - currentPlayingItemIndex.get()) == 1) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                    /* durationMs= */ 100L);
              } else {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
              }
            };
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);

    preloadManager.setCurrentPlayingIndex(2);
    currentPlayingItemIndex.set(2);
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(2, 1, 0).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem2, mediaItem1, mediaItem0)
        .inOrder();
  }

  @Test
  public void setCurrentPlayingIndexAgain_preloadRespectsLatestOrdering() throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    FakeMediaSourceFactory fakeMediaSourceFactory = new FakeMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder.setMediaId("mediaId0").setUri("http://exoplayer.dev/video0").build();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    FakeMediaSource wrappedMediaSource0 = fakeMediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource0.setAllowPreparation(false);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    FakeMediaSource wrappedMediaSource1 = fakeMediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource1.setAllowPreparation(false);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    FakeMediaSource wrappedMediaSource2 = fakeMediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource2.setAllowPreparation(false);

    preloadManager.setCurrentPlayingIndex(0);
    wrappedMediaSource0.setAllowPreparation(true);
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem0);

    targetPreloadStatusControlCallStates.clear();
    preloadManagerListener.reset();

    preloadManager.setCurrentPlayingIndex(2);
    // Simulate the delay of the preparation of wrappedMediaSource1, which was triggered at the
    // first call of invalidate(). This is expected to result in nothing, as the whole flow of
    // preloading should respect the priority order triggered by the latest call of invalidate(),
    // which will be verified by the order of items in
    // preloadManagerListener.onCompletedMediaItemRecords.
    wrappedMediaSource1.setAllowPreparation(true);
    wrappedMediaSource2.setAllowPreparation(true);
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 3);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(2, 1, 0).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem2, mediaItem1, mediaItem0)
        .inOrder();
  }

  @Ignore("Flaky b/521328147")
  @Test
  public void setCurrentPlayingIndexAgain_clearsLowPrioritySourceWhenLoadingUnableToContinue()
      throws Exception {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    AtomicInteger currentPlayingItemIndex = new AtomicInteger();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              if (abs(rankingData - currentPlayingItemIndex.get()) <= 2) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                    /* durationMs= */ 100L);
              } else {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
            };
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem3 =
        mediaItemBuilder
            .setMediaId("mediaId3")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaSource.Factory underlyingMediaSourceFactory =
        new ProgressiveMediaSource.Factory(
                new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()))
            .setContinueLoadingCheckIntervalBytes(SMALL_LOADING_CHECK_INTERVAL_BYTES);
    MediaSource.Factory mediaSourceFactory = mock(MediaSource.Factory.class);
    AtomicReference<MediaSource> mediaSource0 = new AtomicReference<>();
    when(mediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          if (mediaItem.equals(mediaItem0)) {
            MediaSource mediaSource =
                mock(
                    MediaSource.class,
                    delegatesTo(underlyingMediaSourceFactory.createMediaSource(mediaItem0)));
            mediaSource0.set(mediaSource);
            return mediaSource;
          } else {
            return underlyingMediaSourceFactory.createMediaSource(mediaItem);
          }
        });
    DefaultAllocator allocator = new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE);
    LoadControl loadControl = mock(LoadControl.class);
    when(loadControl.shouldContinueLoading(any())).thenReturn(true);
    when(loadControl.getAllocator(PlayerId.PRELOAD)).thenReturn(allocator);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .setClock(clock)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.addMediaItems(
        ImmutableList.of(mediaItem0, mediaItem1, mediaItem2, mediaItem3),
        /* rankingDataList= */ ImmutableList.of(0, 1, 2, 3));

    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.size() == 4;
    });
    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 2, 3).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1, mediaItem2, mediaItem3);

    targetPreloadStatusControlCallStates.clear();
    preloadManagerListener.reset();
    AtomicInteger shouldContinueLoadingCount = new AtomicInteger();
    when(loadControl.shouldContinueLoading(any()))
        .thenAnswer(invocation -> shouldContinueLoadingCount.getAndIncrement() > 3);

    currentPlayingItemIndex.set(4);
    preloadManager.setCurrentPlayingIndex(4);
    shadowOf(preloadThread.getLooper()).idle();
    for (int i = 0; i <= 3; i++) {
      int expectedMinimumCount = i + 1;
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return shouldContinueLoadingCount.get() >= expectedMinimumCount;
      });
      clock.advanceTime(1000);
    }
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.size() == 4;
    });

    // The period of mediaItem0 got cleared once to make room for preloading higher priority item,
    // thus when it preloads again, there is no period to reuse, and a new period should be created.
    verify(mediaSource0.get(), times(2)).createPeriod(any(), any(), anyLong());
    assertThat(targetPreloadStatusControlCallStates).containsExactly(3, 2, 1, 0).inOrder();
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem3, mediaItem2, mediaItem1, mediaItem0)
        .inOrder();
  }

  @Test
  public void setCurrentPlayingIndexAgain_clearsDeprioritizedSources() throws Exception {
    final AtomicInteger currentPlayingIndex = new AtomicInteger();
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              if (abs(rankingData - currentPlayingIndex.get()) <= 2) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              } else if (abs(rankingData - currentPlayingIndex.get()) == 3) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    ArrayList<String> releasedPreloadingPeriodMediaIds = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
              new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
          return new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
            @Override
            protected MediaPeriod createMediaPeriod(
                MediaPeriodId id,
                TrackGroupArray trackGroupArray,
                Allocator allocator,
                MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                DrmSessionManager drmSessionManager,
                DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                @Nullable TransferListener transferListener) {
              return new FakeMediaPeriod(
                  trackGroupArray,
                  allocator,
                  FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                  mediaSourceEventDispatcher) {
                @Override
                public void release() {
                  releasedPreloadingPeriodMediaIds.add(mediaItem.mediaId);
                }
              };
            }
          };
        });
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder
            .setMediaId("mediaId0")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem1 =
        mediaItemBuilder
            .setMediaId("mediaId1")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem2 =
        mediaItemBuilder
            .setMediaId("mediaId2")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem3 =
        mediaItemBuilder
            .setMediaId("mediaId3")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    MediaItem mediaItem4 =
        mediaItemBuilder
            .setMediaId("mediaId4")
            .setUri(Uri.parse("asset://android_asset/media/mp4/sample.mp4"))
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    preloadManager.add(mediaItem4, /* rankingData= */ 4);

    currentPlayingIndex.set(0);
    preloadManager.setCurrentPlayingIndex(0);
    runMainLooperUntil(() -> targetPreloadStatusControlCallStates.size() == 5);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 2, 3, 4).inOrder();
    assertThat(releasedPreloadingPeriodMediaIds).isEmpty();

    targetPreloadStatusControlCallStates.clear();
    // Simulate that preloadMediaSource4 is using by the player.
    PreloadMediaSource preloadMediaSource4 =
        (PreloadMediaSource) preloadManager.getMediaSource(mediaItem4);
    Handler playbackHandler = new Handler(preloadThread.getLooper());
    playbackHandler.post(() ->
        checkNotNull(preloadMediaSource4)
            .prepareSource(
                (source, timeline) -> {},
                PlayerId.UNSET,
                DefaultBandwidthMeter.getSingletonInstance(context)));
    shadowOf(preloadThread.getLooper()).idle();

    currentPlayingIndex.set(4);
    preloadManager.setCurrentPlayingIndex(4);
    runMainLooperUntil(() -> releasedPreloadingPeriodMediaIds.size() == 2);

    assertThat(targetPreloadStatusControlCallStates).containsExactly(4, 3, 2, 1, 0).inOrder();
    // The sources for mediaItem4, mediaItem3 and mediaItem2 either got used by the player or
    // preload more after the second invalidate() call because their priorities increased. Thus the
    // sources got cleared are the ones for mediaItem1 and mediaItem0 due to their decreased
    // priorities.
    assertThat(releasedPreloadingPeriodMediaIds).containsExactly("mediaId1", "mediaId0");
  }

  @Test
  public void invalidate_downgradeToTracksSelected_clearsLoadedPeriodWhenFlagEnabled(
      @TestParameter boolean clearPreloadPeriodOnDowngradeEnabled) throws Exception {
    if (clearPreloadPeriodOnDowngradeEnabled) {
      Flags.enableFlag(Flags.FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE);
    } else {
      Flags.disableFlag(Flags.FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE);
    }
    AtomicReference<DefaultPreloadManager.PreloadStatus> targetStatus =
        new AtomicReference<>(
            DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(/* durationMs= */ 100L));
    AtomicInteger releasedPeriodCount = new AtomicInteger();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setMediaId("mediaId0")
            .setUri("http://exoplayer.dev/video0")
            .build();
    FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
        new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
    FakeMediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
          @Override
          public void releasePeriod(MediaPeriod mediaPeriod) {
            super.releasePeriod(mediaPeriod);
            releasedPeriodCount.incrementAndGet();
          }
        };
    preloadManager =
        new DefaultPreloadManager.Builder(context, rankingData -> targetStatus.get())
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.add(mediaSource, /* rankingData= */ 0);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    preloadManagerListener.onCompletedMediaItemRecords.clear();

    targetStatus.set(DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);

    assertThat(releasedPeriodCount.get()).isEqualTo(clearPreloadPeriodOnDowngradeEnabled ? 1 : 0);
    assertThat(mediaSource.getCreatedMediaPeriods())
        .hasSize(clearPreloadPeriodOnDowngradeEnabled ? 2 : 1);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem);
  }

  @Test
  public void invalidate_alreadyAtTracksSelected_preservesPreparedPeriod() throws Exception {
    Flags.enableFlag(Flags.FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE);
    AtomicInteger releasedPeriodCount = new AtomicInteger();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setMediaId("mediaId0")
            .setUri("http://exoplayer.dev/video0")
            .build();
    FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
        new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
    FakeMediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
          @Override
          public void releasePeriod(MediaPeriod mediaPeriod) {
            super.releasePeriod(mediaPeriod);
            releasedPeriodCount.incrementAndGet();
          }
        };
    preloadManager =
        new DefaultPreloadManager.Builder(
                context,
                rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.add(mediaSource, /* rankingData= */ 0);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    preloadManagerListener.onCompletedMediaItemRecords.clear();

    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);

    assertThat(releasedPeriodCount.get()).isEqualTo(0);
    assertThat(mediaSource.getCreatedMediaPeriods()).hasSize(1);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem);
  }

  @Test
  public void remove_byMediaItems_correspondingHeldSourceRemovedAndReleased() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          return new FakeMediaSource() {
            @Override
            public MediaItem getMediaItem() {
              return mediaItem;
            }

            @Override
            protected void releaseSourceInternal() {
              internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
              super.releaseSourceInternal();
            }
          };
        });
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();

    boolean mediaItem1Removed = preloadManager.remove(mediaItem1);
    boolean mediaItem2Removed = preloadManager.remove(mediaItem2);
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(mediaItem1Removed).isTrue();
    assertThat(mediaItem2Removed).isFalse();
    assertThat(preloadManager.getSourceCount()).isEqualTo(0);
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1");
  }

  @Test
  public void onMediaSourceUpdated_replacesMediaSource_releasesReplacedMediaSource() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    FakeMediaSourceFactory fakeMediaSourceFactory = new FakeMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder().setMediaId("mediaId").setUri("http://exoplayer.dev/video").build();
    preloadManager.add(mediaItem, /* rankingData= */ 1);
    FakeMediaSource originalSource = fakeMediaSourceFactory.getLastCreatedSource();
    originalSource.setAllowPreparation(false);
    preloadManager.invalidate();
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();
    MediaItem updatedItem =
        new MediaItem.Builder().setMediaId("updated").setUri("http://exoplayer.dev/video2").build();
    PreloadMediaSource updatedMediaSource =
        (PreloadMediaSource)
            preloadManager
                .createMediaSourceHolder(updatedItem, /* mediaSource= */ null, /* rankingData= */ 2)
                .getMediaSource();

    preloadManager.onMediaSourceUpdated(mediaItem, updatedMediaSource);
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(preloadManager.getMediaSource(mediaItem)).isSameInstanceAs(updatedMediaSource);
    originalSource.assertReleased();
  }

  @Test
  public void remove_afterOnMediaSourceUpdated_releasesUpdatedMediaSource() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    FakeMediaSourceFactory fakeMediaSourceFactory = new FakeMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder().setMediaId("mediaId").setUri("http://exoplayer.dev/video").build();
    preloadManager.add(mediaItem, /* rankingData= */ 1);
    FakeMediaSource originalSource = fakeMediaSourceFactory.getLastCreatedSource();
    originalSource.setAllowPreparation(false);
    preloadManager.invalidate();
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();
    MediaItem updatedItem =
        new MediaItem.Builder().setMediaId("updated").setUri("http://exoplayer.dev/video2").build();
    PreloadMediaSource updatedMediaSource =
        (PreloadMediaSource)
            preloadManager
                .createMediaSourceHolder(updatedItem, /* mediaSource= */ null, /* rankingData= */ 2)
                .getMediaSource();
    FakeMediaSource updatedFakeSource = fakeMediaSourceFactory.getLastCreatedSource();
    updatedFakeSource.setAllowPreparation(false);
    updatedMediaSource.preload(/* startPositionUs= */ 0);
    shadowOf(preloadThread.getLooper()).idle();
    preloadManager.onMediaSourceUpdated(mediaItem, updatedMediaSource);
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    boolean removed = preloadManager.remove(mediaItem);
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(removed).isTrue();
    originalSource.assertReleased();
    updatedFakeSource.assertReleased();
  }

  @Test
  public void onMediaSourceUpdated_notPreloading_releasesUpdatedMediaSource() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
    FakeMediaSourceFactory fakeMediaSourceFactory = new FakeMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder().setMediaId("mediaId").setUri("http://exoplayer.dev/video").build();
    preloadManager.add(mediaItem, /* rankingData= */ 1);
    preloadManager.invalidate();
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();
    MediaItem updatedItem =
        new MediaItem.Builder().setMediaId("updated").setUri("http://exoplayer.dev/video2").build();
    PreloadMediaSource updatedMediaSource =
        (PreloadMediaSource)
            preloadManager
                .createMediaSourceHolder(updatedItem, /* mediaSource= */ null, /* rankingData= */ 2)
                .getMediaSource();
    FakeMediaSource updatedFakeSource = fakeMediaSourceFactory.getLastCreatedSource();
    updatedFakeSource.setAllowPreparation(false);
    updatedMediaSource.preload(/* startPositionUs= */ 0);
    shadowOf(preloadThread.getLooper()).idle();

    preloadManager.onMediaSourceUpdated(mediaItem, updatedMediaSource);
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(preloadManager.getMediaSource(mediaItem)).isNotSameInstanceAs(updatedMediaSource);
    updatedFakeSource.assertReleased();
  }

  @Test
  public void remove_byMediaSources_heldSourceRemovedAndReleased() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          return new FakeMediaSource() {
            @Override
            public MediaItem getMediaItem() {
              return mediaItem;
            }

            @Override
            protected void releaseSourceInternal() {
              internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
              super.releaseSourceInternal();
            }
          };
        });
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    MediaSource mediaSource1 = preloadManager.getMediaSource(mediaItem1);
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    MediaSource mediaSource2 = defaultMediaSourceFactory.createMediaSource(mediaItem1);
    MediaSource mediaSource3 = defaultMediaSourceFactory.createMediaSource(mediaItem2);

    boolean mediaSource1Removed = preloadManager.remove(mediaSource1);
    boolean mediaSource2Removed = preloadManager.remove(mediaSource2);
    boolean mediaSource3Removed = preloadManager.remove(mediaSource3);
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(mediaSource1Removed).isTrue();
    assertThat(mediaSource2Removed).isFalse();
    assertThat(mediaSource3Removed).isFalse();
    assertThat(preloadManager.getSourceCount()).isEqualTo(0);
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1");
  }

  @Test
  public void removeMediaItems_correspondingHeldSourceRemovedAndReleased() {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder.setMediaId("mediaId0").setUri("http://exoplayer.dev/video0").build();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    MediaItem mediaItem3 =
        mediaItemBuilder.setMediaId("mediaId3").setUri("http://exoplayer.dev/video3").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          FakeMediaSource fakeMediaSource =
              new FakeMediaSource() {
                @Override
                public MediaItem getMediaItem() {
                  return mediaItem;
                }

                @Override
                protected void releaseSourceInternal() {
                  internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
                  super.releaseSourceInternal();
                }
              };
          if (mediaItem.mediaId.equals("mediaId1")) {
            // Set `allowPreparation` for mediaItem1 to false intentionally so that we can
            // control the timing to call preloadManager.removeMediaItems() later.
            fakeMediaSource.setAllowPreparation(false);
          }
          return fakeMediaSource;
        });
    preloadManager.addMediaItems(
        ImmutableList.of(mediaItem0, mediaItem1, mediaItem2, mediaItem3),
        /* rankingDataList= */ ImmutableList.of(0, 1, 2, 3));
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    // While mediaItem1 is being preloaded, call preloadManager.removeMediaItems().
    preloadManager.removeMediaItems(ImmutableList.of(mediaItem1, mediaItem2));
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(preloadManager.getSourceCount()).isEqualTo(2);
    // The preload manager attempted to preload mediaItem0, mediaItem1 and mediaItem3, but not
    // mediaItem2 as it was removed before preload manager started to preload it.
    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 3).inOrder();
    // The preload manager didn't continue preloading mediaItem1 as it was removed while preload
    // manager was preloading it.
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem3);
    // At the point that mediaItem2 got removed from the preload manager, it hasn't been preloaded
    // yet, thus its releaseSourceInternal() wouldn't be called.
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1");
  }

  @Test
  public void removeMediaSources_correspondingHeldSourceRemovedAndReleased() {
    ArrayList<Integer> targetPreloadStatusControlCallStates = new ArrayList<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              targetPreloadStatusControlCallStates.add(rankingData);
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
            };
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem0 =
        mediaItemBuilder.setMediaId("mediaId0").setUri("http://exoplayer.dev/video0").build();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    MediaItem mediaItem3 =
        mediaItemBuilder.setMediaId("mediaId3").setUri("http://exoplayer.dev/video3").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          FakeMediaSource fakeMediaSource =
              new FakeMediaSource() {
                @Override
                public MediaItem getMediaItem() {
                  return mediaItem;
                }

                @Override
                protected void releaseSourceInternal() {
                  internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
                  super.releaseSourceInternal();
                }
              };
          if (mediaItem.mediaId.equals("mediaId1")) {
            // Set `allowPreparation` for mediaItem1 to false intentionally so that we can
            // control the timing to call preloadManager.removeMediaItems() later.
            fakeMediaSource.setAllowPreparation(false);
          }
          return fakeMediaSource;
        });
    preloadManager.addMediaItems(
        ImmutableList.of(mediaItem0, mediaItem1, mediaItem2, mediaItem3),
        /* rankingDataList= */ ImmutableList.of(0, 1, 2, 3));
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();
    MediaSource mediaSource1ToRemove = checkNotNull(preloadManager.getMediaSource(mediaItem1));
    MediaSource mediaSource2ToRemove = checkNotNull(preloadManager.getMediaSource(mediaItem2));

    // While mediaItem1 is being preloaded, call preloadManager.removeMediaItems().
    preloadManager.removeMediaSources(ImmutableList.of(mediaSource1ToRemove, mediaSource2ToRemove));
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(preloadManager.getSourceCount()).isEqualTo(2);
    // The preload manager attempted to preload mediaItem0, mediaItem1 and mediaItem3, but not
    // mediaItem2 as it was removed before preload manager started to preload it.
    assertThat(targetPreloadStatusControlCallStates).containsExactly(0, 1, 3).inOrder();
    // The preload manager didn't continue preloading mediaItem1 as it was removed while preload
    // manager was preloading it.
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem3);
    // At the point that mediaSource2ToRemove (mediaItem2) got removed from the preload manager,
    // it hasn't been preloaded yet, thus its releaseSourceInternal() wouldn't be called.
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1");
  }

  @Test
  public void reset_returnZeroCount_sourcesButNotRendererCapabilitiesListReleased() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    List<FakeRenderer> underlyingRenderers = new ArrayList<>();
    RenderersFactory renderersFactory =
        (eventHandler,
            videoRendererEventListener,
            audioRendererEventListener,
            textRendererOutput,
            metadataRendererOutput) -> {
          FakeRenderer fakeVideoRenderer =
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  videoRendererEventListener);
          underlyingRenderers.add(fakeVideoRenderer);
          FakeRenderer fakeAudioRenderer =
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  audioRendererEventListener);
          underlyingRenderers.add(fakeAudioRenderer);
          return underlyingRenderers.toArray(new Renderer[2]);
        };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          return new FakeMediaSource() {
            @Override
            public MediaItem getMediaItem() {
              return mediaItem;
            }

            @Override
            protected void releaseSourceInternal() {
              internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
              super.releaseSourceInternal();
            }
          };
        });
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    preloadManager.reset();
    shadowOf(preloadThread.getLooper()).idle();

    assertThat(preloadManager.getSourceCount()).isEqualTo(0);
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1", "mediaId2");
    for (FakeRenderer renderer : underlyingRenderers) {
      assertThat(renderer.isReleased).isFalse();
    }
  }

  @Test
  public void release_returnZeroCount_sourcesAndRendererCapabilitiesListReleased() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED;
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    List<FakeRenderer> underlyingRenderers = new ArrayList<>();
    RenderersFactory renderersFactory =
        (eventHandler,
            videoRendererEventListener,
            audioRendererEventListener,
            textRendererOutput,
            metadataRendererOutput) -> {
          FakeRenderer fakeVideoRenderer =
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  videoRendererEventListener);
          underlyingRenderers.add(fakeVideoRenderer);
          FakeRenderer fakeAudioRenderer =
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  audioRendererEventListener);
          underlyingRenderers.add(fakeAudioRenderer);
          return underlyingRenderers.toArray(new Renderer[2]);
        };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(mockMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    MediaItem.Builder mediaItemBuilder = new MediaItem.Builder();
    MediaItem mediaItem1 =
        mediaItemBuilder.setMediaId("mediaId1").setUri("http://exoplayer.dev/video1").build();
    MediaItem mediaItem2 =
        mediaItemBuilder.setMediaId("mediaId2").setUri("http://exoplayer.dev/video2").build();
    ArrayList<String> internalSourceToReleaseReferenceByMediaId = new ArrayList<>();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaItem mediaItem = invocation.getArgument(0);
          return new FakeMediaSource() {
            @Override
            public MediaItem getMediaItem() {
              return mediaItem;
            }

            @Override
            protected void releaseSourceInternal() {
              internalSourceToReleaseReferenceByMediaId.add(mediaItem.mediaId);
              super.releaseSourceInternal();
            }
          };
        });
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.invalidate();
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();

    preloadManager.release();
    shadowOf(preloadThread.getLooper()).idle();
    int sourceCountAfterRelease = preloadManager.getSourceCount();
    preloadManager = null;

    assertThat(sourceCountAfterRelease).isEqualTo(0);
    assertThat(internalSourceToReleaseReferenceByMediaId).containsExactly("mediaId1", "mediaId2");
    for (FakeRenderer renderer : underlyingRenderers) {
      assertThat(renderer.isReleased).isTrue();
    }
  }

  @Test
  public void setRemoveCachedContentOnSourceRelease_afterBuild_throwsIllegalStateException() {
    DefaultPreloadManager.Builder preloadManagerBuilder =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .setCache(cache);
    preloadManager = preloadManagerBuilder.build();

    assertThrows(
        IllegalStateException.class,
        () -> preloadManagerBuilder.setRemoveCachedContentOnSourceRelease(false));
  }

  @Test
  public void
      setRemoveCachedContentOnSourceRelease_afterBuildExoPlayer_throwsIllegalStateException() {
    DefaultPreloadManager.Builder preloadManagerBuilder =
        new DefaultPreloadManager.Builder(context, mockTargetPreloadStatusControl)
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(loadControl)
            .setCache(cache);
    ExoPlayer player = preloadManagerBuilder.buildExoPlayer();

    try {
      assertThrows(
          IllegalStateException.class,
          () -> preloadManagerBuilder.setRemoveCachedContentOnSourceRelease(false));
    } finally {
      player.release();
    }
  }

  @Test
  public void setRemoveCachedContentOnSourceRelease_trueAfterFalse_removesCachedContent()
      throws Exception {
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerBuilderWithCache()
            .setRemoveCachedContentOnSourceRelease(false)
            .setRemoveCachedContentOnSourceRelease(true)
            .build();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);

    boolean removed = preloadManager.remove(mediaItem);
    runMainLooperUntil(() ->
        cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET) == 0);

    assertThat(removed).isTrue();
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
  }

  @Test
  public void remove_cachingWithDefaultRemoveCachedContentOnSourceRelease_removesCachedContent()
      throws Exception {
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager = createPreloadManagerBuilderWithCache().build();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);

    boolean removed = preloadManager.remove(mediaItem);
    runMainLooperUntil(() ->
        cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET) == 0);

    assertThat(removed).isTrue();
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
  }

  @Test
  public void reset_cachingWithDefaultRemoveCachedContentOnSourceRelease_removesCachedContent()
      throws Exception {
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager = createPreloadManagerBuilderWithCache().build();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);

    preloadManager.reset();
    runMainLooperUntil(() ->
        cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET) == 0);

    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
  }

  @Test
  public void release_cachingWithDefaultRemoveCachedContentOnSourceRelease_removesCachedContent()
      throws Exception {
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager = createPreloadManagerBuilderWithCache().build();
    preloadManager.addListener(preloadManagerListener);
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
    // Block preCacheLooper so the queued cleanup task depends on quitSafely() when release() runs.
    ConditionVariable preCacheThreadBlocked = createRobolectricConditionVariable();
    ConditionVariable allowPreCacheThreadToProceed = new ConditionVariable();
    assertThat(
            new Handler(preCacheLooper)
                .post(() -> {
                  preCacheThreadBlocked.open();
                  allowPreCacheThreadToProceed.blockUninterruptible();
                }))
        .isTrue();

    try {
      assertThat(preCacheThreadBlocked.block(DEFAULT_TIMEOUT_MS)).isTrue();
      preloadManager.release();
      preloadManager = null;
    } finally {
      allowPreCacheThreadToProceed.open();
    }
    runMainLooperUntil(() -> !preCacheLooper.getThread().isAlive());
    runMainLooperUntil(() ->
        cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET) == 0);

    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(0);
  }

  @Test
  public void remove_cachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
      throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    boolean removed = preloadManager.remove(mediaItem);
    drainPreCacheLooper(preCacheLooper);

    assertThat(removed).isTrue();
    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void reset_cachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
      throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    preloadManager.reset();
    drainPreCacheLooper(preCacheLooper);

    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void
      remove_byMediaSourceAndCachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
          throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    MediaSource mediaSource = checkNotNull(preloadManager.getMediaSource(mediaItem));
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    boolean removed = preloadManager.remove(mediaSource);
    drainPreCacheLooper(preCacheLooper);

    assertThat(removed).isTrue();
    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void
      removeMediaItems_cachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
          throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    preloadManager.removeMediaItems(ImmutableList.of(mediaItem));
    drainPreCacheLooper(preCacheLooper);

    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void
      removeMediaSources_cachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
          throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    MediaSource mediaSource = checkNotNull(preloadManager.getMediaSource(mediaItem));
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    preloadManager.removeMediaSources(ImmutableList.of(mediaSource));
    drainPreCacheLooper(preCacheLooper);

    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void release_cachingWithRemoveCachedContentOnSourceReleaseFalse_retainsCachedContent()
      throws Exception {
    AtomicInteger dataSourceCreationCount = new AtomicInteger();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager =
        createPreloadManagerWithCache(
            preloadManagerListener,
            /* removeCachedContentOnSourceRelease= */ false,
            dataSourceCreationCount);
    expectCachedContentClearedOnTearDown = false;
    Looper preCacheLooper = checkNotNull(preloadManager.getPreCacheLooper());
    MediaItem mediaItem = createMediaItemWithCustomCacheKey("mediaId0");
    preloadManager.add(mediaItem, /* rankingData= */ 0);
    preloadManager.invalidate();
    runMainLooperUntil(() -> preloadManagerListener.onCompletedMediaItemRecords.size() == 1);
    long expectedCachedBytes = getContentLength("asset:///media/mp4/sample.mp4");
    int dataSourceCreationCountBeforeRelease = dataSourceCreationCount.get();

    preloadManager.release();
    preloadManager = null;
    runMainLooperUntil(() -> !preCacheLooper.getThread().isAlive());

    assertThat(dataSourceCreationCount.get()).isEqualTo(dataSourceCreationCountBeforeRelease);
    assertThat(cache.getCachedBytes("mediaId0", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
        .isEqualTo(expectedCachedBytes);
  }

  @Test
  public void setCurrentPlayingIndex_preCachingToNotPreloaded_stopsPreCaching() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(0);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (currentPlayingIndex.get() == 0 && rankingData == 1) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
              }
              if (abs(rankingData - currentPlayingIndex.get()) == 1) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    CapturingExecutor cachingExecutor = new CapturingExecutor();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setCache(cache)
            .setCachingExecutor(cachingExecutor)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem1 = createCachedMediaItem("mediaId1");
    MediaItem mediaItem2 = createCachedMediaItem("mediaId2");
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return cachingExecutor.getCapturedTask() != null;
      });
      shadowOf(Looper.getMainLooper()).idle();
      long cachedBytesBeforeStop =
          cache.getCachedBytes("mediaId1", /* position= */ 0, /* length= */ C.LENGTH_UNSET);
      currentPlayingIndex.set(1);

      preloadManager.setCurrentPlayingIndex(1);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return checkNotNull(cachingExecutor.getCapturedTask()).isCancelled()
            && preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem2);
      });
      RunnableFuture<?> downloadTask = checkNotNull(cachingExecutor.getCapturedTask());
      downloadTask.run();

      assertThat(downloadTask.isCancelled()).isTrue();
      assertThat(cachedBytesBeforeStop).isLessThan(getContentLength(CACHED_ASSET_URI));
      assertThat(cache.getCachedBytes("mediaId1", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
          .isEqualTo(cachedBytesBeforeStop);
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem2);
    } finally {
      releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId1");
    }
  }

  @Test
  public void setCurrentPlayingIndex_preCachingToTracksSelected_preloads() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(0);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (abs(rankingData - currentPlayingIndex.get()) == 1) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              if (abs(rankingData - currentPlayingIndex.get()) == 2) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    CapturingExecutor cachingExecutor = new CapturingExecutor();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setCache(cache)
            .setCachingExecutor(cachingExecutor)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem2 = createCachedMediaItem("mediaId2");
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return cachingExecutor.getCapturedTask() != null;
      });
      shadowOf(Looper.getMainLooper()).idle();
      long cachedBytesBeforeStop =
          cache.getCachedBytes("mediaId2", /* position= */ 0, /* length= */ C.LENGTH_UNSET);
      currentPlayingIndex.set(1);

      preloadManager.setCurrentPlayingIndex(1);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return checkNotNull(cachingExecutor.getCapturedTask()).isCancelled()
            && preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem2);
      });
      RunnableFuture<?> downloadTask = checkNotNull(cachingExecutor.getCapturedTask());
      downloadTask.run();

      assertThat(downloadTask.isCancelled()).isTrue();
      assertThat(cachedBytesBeforeStop).isLessThan(getContentLength(CACHED_ASSET_URI));
      assertThat(cache.getCachedBytes("mediaId2", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
          .isEqualTo(cachedBytesBeforeStop);
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem2);
    } finally {
      releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId2");
    }
  }

  @Test
  public void setCurrentPlayingIndex_preCachingPreemptedByHigher_stopsCaching() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(2);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 3) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
              }
              if (currentPlayingIndex.get() == 0 && rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    CapturingExecutor cachingExecutor = new CapturingExecutor();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setCache(cache)
            .setCachingExecutor(cachingExecutor)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = createCachedMediaItem("mediaId0");
    MediaItem mediaItem3 = createCachedMediaItem("mediaId3");
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(2);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return cachingExecutor.getCapturedTask() != null;
      });
      shadowOf(Looper.getMainLooper()).idle();
      RunnableFuture<?> preCacheTaskBeforePreempt = checkNotNull(cachingExecutor.getCapturedTask());
      long cachedBytesBeforePreempt =
          cache.getCachedBytes("mediaId3", /* position= */ 0, /* length= */ C.LENGTH_UNSET);
      shadowOf(preloadThread.getLooper()).pause();
      currentPlayingIndex.set(0);

      preloadManager.setCurrentPlayingIndex(0);
      if (isStopPreemptedPreloadingEnabled) {
        runMainLooperUntil(preCacheTaskBeforePreempt::isCancelled);
      } else {
        shadowOf(Looper.getMainLooper()).idle();
      }
      preCacheTaskBeforePreempt.run();

      assertThat(preCacheTaskBeforePreempt.isCancelled())
          .isEqualTo(isStopPreemptedPreloadingEnabled);
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).isEmpty();
      assertThat(cachedBytesBeforePreempt).isLessThan(getContentLength(CACHED_ASSET_URI));
      if (isStopPreemptedPreloadingEnabled) {
        assertThat(
                cache.getCachedBytes("mediaId3", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
            .isEqualTo(cachedBytesBeforePreempt);
      } else {
        assertThat(
                cache.getCachedBytes("mediaId3", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
            .isEqualTo(getContentLength(CACHED_ASSET_URI));
      }
    } finally {
      releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId3");
    }
  }

  @Test
  public void setCurrentPlayingIndex_preCachingPreempted_resumesCaching() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(2);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 3) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
              }
              if (currentPlayingIndex.get() == 0 && rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    CapturingExecutor cachingExecutor = new CapturingExecutor();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setCache(cache)
            .setCachingExecutor(cachingExecutor)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = createCachedMediaItem("mediaId0");
    MediaItem mediaItem3 = createCachedMediaItem("mediaId3");
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(2);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return cachingExecutor.getCapturedTask() != null;
      });
      RunnableFuture<?> preCacheTaskBeforePreempt = checkNotNull(cachingExecutor.getCapturedTask());
      shadowOf(preloadThread.getLooper()).pause();
      currentPlayingIndex.set(0);
      preloadManager.setCurrentPlayingIndex(0);
      if (isStopPreemptedPreloadingEnabled) {
        runMainLooperUntil(preCacheTaskBeforePreempt::isCancelled);
      } else {
        shadowOf(Looper.getMainLooper()).idle();
      }

      shadowOf(preloadThread.getLooper()).unPause();
      int expectedTaskCount = isStopPreemptedPreloadingEnabled ? 2 : 1;
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem0)
            && cachingExecutor.getCapturedTaskCount() == expectedTaskCount;
      });
      checkNotNull(cachingExecutor.getCapturedTask()).run();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
      });

      assertThat(preloadManagerListener.onCompletedMediaItemRecords)
          .containsExactly(mediaItem0, mediaItem3)
          .inOrder();
      assertThat(cache.getCachedBytes("mediaId3", /* position= */ 0, /* length= */ C.LENGTH_UNSET))
          .isEqualTo(getContentLength(CACHED_ASSET_URI));
      assertThat(cachingExecutor.getCapturedTaskCount()).isEqualTo(expectedTaskCount);
    } finally {
      releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId3");
    }
  }

  @Test
  public void setCurrentPlayingIndex_preloadingPreempted_stopsPreloading() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(2);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 3) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              if (currentPlayingIndex.get() == 0 && rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    DeferredPrepareMediaSourceFactory fakeMediaSourceFactory =
        new DeferredPrepareMediaSourceFactory();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = new MediaItem.Builder().setMediaId("mediaId0").build();
    MediaItem mediaItem3 = new MediaItem.Builder().setMediaId("mediaId3").build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(2);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return fakeMediaSourceFactory.item3PeriodRef.get() != null;
      });
      currentPlayingIndex.set(0);

      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return fakeMediaSourceFactory.item0PeriodRef.get() != null;
      });
      checkNotNull(fakeMediaSourceFactory.item3PeriodRef.get()).setPreparationComplete();
      shadowOf(preloadThread.getLooper()).idle();
      shadowOf(Looper.getMainLooper()).idle();

      assertThat(fakeMediaSourceFactory.item3SelectTracksCalled.get())
          .isEqualTo(!isStopPreemptedPreloadingEnabled);
      assertThat(fakeMediaSourceFactory.releasedMediaIds).doesNotContain("mediaId3");
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).isEmpty();
    } finally {
      preloadManager.release();
      shadowOf(preloadThread.getLooper()).idle();
    }
  }

  @Test
  public void setCurrentPlayingIndex_preloadingPreempted_resumesPreloading() throws Exception {
    AtomicInteger currentPlayingIndex = new AtomicInteger(2);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 3) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              if (currentPlayingIndex.get() == 0 && rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    DeferredPrepareMediaSourceFactory fakeMediaSourceFactory =
        new DeferredPrepareMediaSourceFactory();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = new MediaItem.Builder().setMediaId("mediaId0").build();
    MediaItem mediaItem3 = new MediaItem.Builder().setMediaId("mediaId3").build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(2);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return fakeMediaSourceFactory.item3PeriodRef.get() != null;
      });
      currentPlayingIndex.set(0);
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return fakeMediaSourceFactory.item0PeriodRef.get() != null;
      });
      checkNotNull(fakeMediaSourceFactory.item3PeriodRef.get()).setPreparationComplete();
      shadowOf(preloadThread.getLooper()).idle();
      shadowOf(Looper.getMainLooper()).idle();

      checkNotNull(fakeMediaSourceFactory.item0PeriodRef.get()).setPreparationComplete();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
      });

      assertThat(preloadManagerListener.onCompletedMediaItemRecords)
          .containsExactly(mediaItem0, mediaItem3)
          .inOrder();
      assertThat(fakeMediaSourceFactory.item3CreatePeriodCount.get()).isEqualTo(1);
      assertThat(fakeMediaSourceFactory.item3SelectTracksCalled.get()).isTrue();
      assertThat(fakeMediaSourceFactory.releasedMediaIds).doesNotContain("mediaId3");
    } finally {
      preloadManager.release();
      shadowOf(preloadThread.getLooper()).idle();
    }
  }

  @Test
  public void invalidate_samePreCachingItemAfterSkipped_keepsCaching() throws Exception {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 1) {
                return DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
            };
    CapturingExecutor cachingExecutor = new CapturingExecutor();
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setCache(cache)
            .setCachingExecutor(cachingExecutor)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = createCachedMediaItem("mediaId0");
    MediaItem mediaItem1 = createCachedMediaItem("mediaId1");
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return cachingExecutor.getCapturedTask() != null;
      });
      RunnableFuture<?> downloadTask = checkNotNull(cachingExecutor.getCapturedTask());

      preloadManager.invalidate();
      shadowOf(preloadThread.getLooper()).idle();
      shadowOf(Looper.getMainLooper()).idle();
      downloadTask.run();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem1);
      });

      assertThat(downloadTask.isCancelled()).isFalse();
      assertThat(cachingExecutor.getCapturedTaskCount()).isEqualTo(1);
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem1);
    } finally {
      releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId1");
    }
  }

  private enum ReentrantCall {
    INVALIDATE,
    SET_CURRENT_PLAYING_INDEX_DIFFERENT,
    SET_CURRENT_PLAYING_INDEX_SAME,
    COMPARATOR_SET_CURRENT_PLAYING_INDEX,
    ADD_MEDIA_ITEM,
    ADD_MEDIA_ITEMS,
    ADD_MEDIA_SOURCE,
    ADD_MEDIA_SOURCES,
    REMOVE_MEDIA_ITEM,
    REMOVE_MEDIA_ITEMS,
    REMOVE_MEDIA_SOURCE,
    REMOVE_MEDIA_SOURCES,
    RESET,
    RELEASE,
    ADD_LISTENER,
    REMOVE_LISTENER,
    CLEAR_LISTENERS
  }

  @Test
  public void getTargetPreloadStatus_reentrantMutation_throws(@TestParameter ReentrantCall call) {
    SimpleRankingDataComparator rankingDataComparator = new SimpleRankingDataComparator();
    TestPreloadManagerListener listener = new TestPreloadManagerListener();
    MediaItem existingMediaItem = createSampleMediaItem("mediaId0");
    MediaItem newMediaItem = createSampleMediaItem("mediaId1");
    MediaSource newMediaSource = new FakeMediaSourceFactory().createMediaSource(newMediaItem);
    AtomicReference<@Nullable MediaSource> existingMediaSourceRef = new AtomicReference<>();
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              DefaultPreloadManager manager = checkNotNull(preloadManager);
              MediaSource existingMediaSource = checkNotNull(existingMediaSourceRef.get());
              switch (call) {
                case INVALIDATE:
                  manager.invalidate();
                  break;
                case SET_CURRENT_PLAYING_INDEX_DIFFERENT:
                  manager.setCurrentPlayingIndex(1);
                  break;
                case SET_CURRENT_PLAYING_INDEX_SAME:
                  manager.setCurrentPlayingIndex(0);
                  break;
                case COMPARATOR_SET_CURRENT_PLAYING_INDEX:
                  rankingDataComparator.setCurrentPlayingIndex(1);
                  break;
                case ADD_MEDIA_ITEM:
                  manager.add(newMediaItem, /* rankingData= */ 1);
                  break;
                case ADD_MEDIA_ITEMS:
                  manager.addMediaItems(ImmutableList.of(newMediaItem), ImmutableList.of(1));
                  break;
                case ADD_MEDIA_SOURCE:
                  manager.add(newMediaSource, /* rankingData= */ 1);
                  break;
                case ADD_MEDIA_SOURCES:
                  manager.addMediaSources(ImmutableList.of(newMediaSource), ImmutableList.of(1));
                  break;
                case REMOVE_MEDIA_ITEM:
                  boolean unusedRemovedItem = manager.remove(existingMediaItem);
                  break;
                case REMOVE_MEDIA_ITEMS:
                  manager.removeMediaItems(ImmutableList.of(existingMediaItem));
                  break;
                case REMOVE_MEDIA_SOURCE:
                  boolean unusedRemovedSource = manager.remove(existingMediaSource);
                  break;
                case REMOVE_MEDIA_SOURCES:
                  manager.removeMediaSources(ImmutableList.of(existingMediaSource));
                  break;
                case RESET:
                  manager.reset();
                  break;
                case RELEASE:
                  manager.release();
                  break;
                case ADD_LISTENER:
                  manager.addListener(new TestPreloadManagerListener());
                  break;
                case REMOVE_LISTENER:
                  manager.removeListener(listener);
                  break;
                case CLEAR_LISTENERS:
                  manager.clearListeners();
                  break;
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    preloadManager =
        new DefaultPreloadManager.Builder(
                context, rankingDataComparator, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    preloadManager.addListener(listener);
    preloadManager.add(existingMediaItem, /* rankingData= */ 0);
    existingMediaSourceRef.set(preloadManager.getMediaSource(existingMediaItem));

    assertThrows(
        IllegalStateException.class, () -> checkNotNull(preloadManager).setCurrentPlayingIndex(0));

    assertThat(rankingDataComparator.getCurrentPlayingIndex())
        .isEqualTo(call == ReentrantCall.COMPARATOR_SET_CURRENT_PLAYING_INDEX ? 1 : 0);
    assertThat(preloadManager.getSourceCount()).isEqualTo(1);
    assertThat(preloadManager.getMediaSource(existingMediaItem))
        .isSameInstanceAs(existingMediaSourceRef.get());
  }

  @Test
  public void getTargetPreloadStatus_reentrantAfterSkip_throwsIllegalStateException() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 0) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
              }
              checkNotNull(preloadManager).invalidate();
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    preloadManager.add(createSampleMediaItem("mediaId0"), /* rankingData= */ 0);
    preloadManager.add(createSampleMediaItem("mediaId1"), /* rankingData= */ 1);

    assertThrows(
        IllegalStateException.class, () -> checkNotNull(preloadManager).setCurrentPlayingIndex(0));
  }

  @Test
  public void getTargetPreloadStatus_queryingManager_succeeds() throws Exception {
    AtomicInteger observedSourceCount = new AtomicInteger();
    AtomicReference<@Nullable MediaSource> observedMediaSource = new AtomicReference<>();
    MediaItem mediaItem0 = createSampleMediaItem("mediaId0");
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              DefaultPreloadManager manager = checkNotNull(preloadManager);
              observedSourceCount.set(manager.getSourceCount());
              observedMediaSource.set(manager.getMediaSource(mediaItem0));
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.add(mediaItem0, /* rankingData= */ 0);

    preloadManager.setCurrentPlayingIndex(0);
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem0);
    });

    assertThat(observedSourceCount.get()).isEqualTo(1);
    assertThat(observedMediaSource.get())
        .isSameInstanceAs(preloadManager.getMediaSource(mediaItem0));
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem0);
  }

  @Test
  public void getTargetPreloadStatus_addListenerOnOtherThread_succeeds() throws Exception {
    AtomicReference<@Nullable Throwable> otherThreadError = new AtomicReference<>();
    TestPreloadManagerListener addedListener = new TestPreloadManagerListener();
    MediaItem mediaItem0 = createSampleMediaItem("mediaId0");
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              Thread otherThread =
                  new Thread(() -> {
                    try {
                      checkNotNull(preloadManager).addListener(addedListener);
                    } catch (Throwable t) {
                      otherThreadError.set(t);
                    }
                  });
              otherThread.start();
              try {
                otherThread.join();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                otherThreadError.set(e);
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);

    preloadManager.setCurrentPlayingIndex(0);
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return otherThreadError.get() != null
          || addedListener.onCompletedMediaItemRecords.contains(mediaItem0);
    });

    assertThat(otherThreadError.get()).isNull();
    assertThat(addedListener.onCompletedMediaItemRecords).containsExactly(mediaItem0);
  }

  @Test
  public void getTargetPreloadStatus_reentrantThrown_stopsPreemptedAndRecovers() throws Exception {
    AtomicBoolean triggerReentrantInvalidate = new AtomicBoolean(false);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (triggerReentrantInvalidate.get() && rankingData == 0) {
                triggerReentrantInvalidate.set(false);
                checkNotNull(preloadManager).invalidate();
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    DeferredPrepareMediaSourceFactory fakeMediaSourceFactory =
        new DeferredPrepareMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = new MediaItem.Builder().setMediaId("mediaId0").build();
    MediaItem mediaItem3 = new MediaItem.Builder().setMediaId("mediaId3").build();
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    preloadManager.setCurrentPlayingIndex(3);
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return fakeMediaSourceFactory.item3PeriodRef.get() != null;
    });
    triggerReentrantInvalidate.set(true);

    assertThrows(
        IllegalStateException.class, () -> checkNotNull(preloadManager).setCurrentPlayingIndex(0));
    checkNotNull(fakeMediaSourceFactory.item3PeriodRef.get()).setPreparationComplete();
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Looper.getMainLooper()).idle();
    boolean item3SelectedTracksAfterThrownInvalidate =
        fakeMediaSourceFactory.item3SelectTracksCalled.get();
    preloadManager.invalidate();
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return fakeMediaSourceFactory.item0PeriodRef.get() != null;
    });
    checkNotNull(fakeMediaSourceFactory.item0PeriodRef.get()).setPreparationComplete();
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
    });

    assertThat(item3SelectedTracksAfterThrownInvalidate)
        .isEqualTo(!isStopPreemptedPreloadingEnabled);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem3)
        .inOrder();
  }

  @Test
  public void getTargetPreloadStatus_reentrantThrownSameSource_stopsAndRecovers() throws Exception {
    AtomicBoolean triggerReentrantInvalidate = new AtomicBoolean(false);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (triggerReentrantInvalidate.get() && rankingData == 3) {
                triggerReentrantInvalidate.set(false);
                checkNotNull(preloadManager).invalidate();
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    DeferredPrepareMediaSourceFactory fakeMediaSourceFactory =
        new DeferredPrepareMediaSourceFactory();
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem3 = new MediaItem.Builder().setMediaId("mediaId3").build();
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    preloadManager.setCurrentPlayingIndex(3);
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return fakeMediaSourceFactory.item3PeriodRef.get() != null;
    });
    triggerReentrantInvalidate.set(true);

    assertThrows(IllegalStateException.class, preloadManager::invalidate);
    checkNotNull(fakeMediaSourceFactory.item3PeriodRef.get()).setPreparationComplete();
    shadowOf(preloadThread.getLooper()).idle();
    shadowOf(Looper.getMainLooper()).idle();
    boolean item3SelectedTracksAfterThrownInvalidate =
        fakeMediaSourceFactory.item3SelectTracksCalled.get();
    preloadManager.invalidate();
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem3);
    });

    assertThat(item3SelectedTracksAfterThrownInvalidate)
        .isEqualTo(!isStopPreemptedPreloadingEnabled);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords).containsExactly(mediaItem3);
  }

  @Test
  public void getTargetPreloadStatus_reentrantCaught_continuesPreloading() throws Exception {
    AtomicBoolean triggerReentrantCalls = new AtomicBoolean(true);
    AtomicInteger caughtExceptions = new AtomicInteger();
    AtomicInteger statusQueriesForItem1 = new AtomicInteger();
    MediaItem mediaItem0 = createSampleMediaItem("mediaId0");
    MediaItem mediaItem1 = createSampleMediaItem("mediaId1");
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 1) {
                statusQueriesForItem1.incrementAndGet();
              }
              if (triggerReentrantCalls.getAndSet(false)) {
                DefaultPreloadManager manager = checkNotNull(preloadManager);
                try {
                  manager.setCurrentPlayingIndex(1);
                } catch (IllegalStateException expected) {
                  caughtExceptions.incrementAndGet();
                }
                try {
                  boolean unused = manager.remove(mediaItem0);
                } catch (IllegalStateException expected) {
                  caughtExceptions.incrementAndGet();
                }
              }
              return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED;
            };
    preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(
                createMediaSourceFactorySupplier(new FakeMediaSourceFactory()))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    preloadManager.add(mediaItem0, /* rankingData= */ 0);
    preloadManager.add(mediaItem1, /* rankingData= */ 1);

    preloadManager.setCurrentPlayingIndex(0);
    runMainLooperUntil(() -> {
      shadowOf(preloadThread.getLooper()).idle();
      return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
    });
    int queriesBeforeIndexChange = statusQueriesForItem1.get();
    preloadManager.setCurrentPlayingIndex(1);

    assertThat(caughtExceptions.get()).isEqualTo(2);
    assertThat(preloadManager.getSourceCount()).isEqualTo(2);
    assertThat(preloadManagerListener.onCompletedMediaItemRecords)
        .containsExactly(mediaItem0, mediaItem1)
        .inOrder();
    assertThat(statusQueriesForItem1.get()).isEqualTo(queriesBeforeIndexChange + 1);
  }

  @Test
  public void invalidate_unableToContinueSwitchedToCaching_keepsLowest() throws Exception {
    assertUnableToContinueAfterStageSwitchKeepsLowest(
        DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
            /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET),
        /* expectMediaItem1Cleared= */ true);
  }

  @Test
  public void invalidate_unableToContinueSwitchedToPrepared_keepsLowest() throws Exception {
    assertUnableToContinueAfterStageSwitchKeepsLowest(
        DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED,
        /* expectMediaItem1Cleared= */ true);
  }

  @Test
  public void invalidate_unableToContinueSwitchedToTracksSelected_keepsLowest() throws Exception {
    assertUnableToContinueAfterStageSwitchKeepsLowest(
        DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED,
        /* expectMediaItem1Cleared= */ false);
  }

  private void assertUnableToContinueAfterStageSwitchKeepsLowest(
      DefaultPreloadManager.PreloadStatus switchedTargetStatus, boolean expectMediaItem1Cleared)
      throws Exception {
    boolean isSwitchToCaching =
        switchedTargetStatus.stage
            == DefaultPreloadManager.PreloadStatus.STAGE_SPECIFIED_RANGE_CACHED;
    AtomicBoolean preloadMediaItem1 = new AtomicBoolean(false);
    AtomicBoolean switchedMediaItem1 = new AtomicBoolean(false);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 1) {
                if (switchedMediaItem1.get()) {
                  return switchedTargetStatus;
                }
                if (!preloadMediaItem1.get()) {
                  return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
                }
              }
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  /* durationMs= */ 100L);
            };
    AtomicBoolean blockAllContinueLoading = new AtomicBoolean(false);
    AtomicInteger blockedContinueLoadingCalls = new AtomicInteger();
    AtomicInteger shouldContinueLoadingCallsAfterSwitch = new AtomicInteger();
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            if (switchedMediaItem1.get()) {
              shouldContinueLoadingCallsAfterSwitch.incrementAndGet();
            }
            if (blockAllContinueLoading.get()) {
              blockedContinueLoadingCalls.incrementAndGet();
              return false;
            }
            return super.shouldContinueLoading(parameters);
          }
        };
    FakeClock clock = new FakeClock(/* initialTimeMs= */ 0);
    @Nullable CapturingExecutor cachingExecutor =
        isSwitchToCaching ? new CapturingExecutor() : null;
    List<String> releasedPreloadingPeriodMediaIds = Collections.synchronizedList(new ArrayList<>());
    MediaSource.Factory fakeMediaSourceFactory =
        createFakeMediaSourceFactory(releasedPreloadingPeriodMediaIds);
    DefaultPreloadManager.Builder preloadManagerBuilder =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(customLoadControl)
            .setClock(clock);
    if (cachingExecutor != null) {
      preloadManagerBuilder.setCache(cache).setCachingExecutor(cachingExecutor);
    }
    DefaultPreloadManager preloadManager = preloadManagerBuilder.build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem1 =
        isSwitchToCaching ? createCachedMediaItem("mediaId1") : createSampleMediaItem("mediaId1");
    MediaItem mediaItem2 =
        isSwitchToCaching ? createCachedMediaItem("mediaId2") : createSampleMediaItem("mediaId2");
    MediaItem mediaItem3 =
        isSwitchToCaching ? createCachedMediaItem("mediaId3") : createSampleMediaItem("mediaId3");
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
      });
      preloadMediaItem1.set(true);
      blockAllContinueLoading.set(true);
      preloadManager.invalidate();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return releasedPreloadingPeriodMediaIds.contains("mediaId3");
      });
      exhaustContinueLoadingRetries(clock, blockedContinueLoadingCalls);
      preloadManager.remove(mediaItem3);
      shadowOf(Looper.getMainLooper()).idle();
      shadowOf(preloadThread.getLooper()).idle();
      releasedPreloadingPeriodMediaIds.clear();
      preloadManagerListener.reset();
      shadowOf(preloadThread.getLooper()).pause();
      clock.advanceTime(100);
      switchedMediaItem1.set(true);

      preloadManager.invalidate();
      shadowOf(preloadThread.getLooper()).unPause();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        boolean switchProcessed =
            cachingExecutor != null
                ? cachingExecutor.getCapturedTask() != null
                : preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem1);
        return switchProcessed
            && (!expectMediaItem1Cleared || releasedPreloadingPeriodMediaIds.contains("mediaId1"));
      });

      assertThat(shouldContinueLoadingCallsAfterSwitch.get()).isGreaterThan(0);
      if (expectMediaItem1Cleared) {
        assertThat(releasedPreloadingPeriodMediaIds).containsExactly("mediaId1");
      } else {
        assertThat(releasedPreloadingPeriodMediaIds).isEmpty();
      }
    } finally {
      shadowOf(preloadThread.getLooper()).unPause();
      if (cachingExecutor != null) {
        releasePreloadManagerAndWaitForCaching(preloadManager, cachingExecutor, "mediaId1");
      } else {
        preloadManager.release();
        shadowOf(Looper.getMainLooper()).idle();
        shadowOf(preloadThread.getLooper()).idle();
      }
    }
  }

  @Test
  public void invalidate_unableToContinuePreparingTracksSelected_clearsLowest() throws Exception {
    AtomicBoolean preloadMediaItem1 = new AtomicBoolean(false);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 1) {
                return preloadMediaItem1.get()
                    ? DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_TRACKS_SELECTED
                    : DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
              }
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  /* durationMs= */ 100L);
            };
    AtomicBoolean blockContinueLoading = new AtomicBoolean(false);
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            if (blockContinueLoading.get()) {
              return false;
            }
            return super.shouldContinueLoading(parameters);
          }
        };
    FakeClock clock = new FakeClock(/* initialTimeMs= */ 0);
    List<String> releasedPreloadingPeriodMediaIds = Collections.synchronizedList(new ArrayList<>());
    MediaSource.Factory fakeMediaSourceFactory =
        createMediaSourceFactory(mediaItem -> {
          FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
              new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
          return new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
            @Override
            protected MediaPeriod createMediaPeriod(
                MediaPeriodId id,
                TrackGroupArray trackGroupArray,
                Allocator allocator,
                MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                DrmSessionManager drmSessionManager,
                DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                @Nullable TransferListener transferListener) {
              if (!mediaItem.mediaId.equals("mediaId1")) {
                return super.createMediaPeriod(
                    id,
                    trackGroupArray,
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    transferListener);
              }
              return new FakeMediaPeriod(
                  trackGroupArray,
                  allocator,
                  FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                  mediaSourceEventDispatcher,
                  drmSessionManager,
                  drmEventDispatcher,
                  /* deferOnPrepared= */ true) {
                @Override
                public synchronized void prepare(Callback callback, long positionUs) {
                  super.prepare(callback, positionUs);
                  callback.onContinueLoadingRequested(this);
                }

                @Override
                public boolean continueLoading(LoadingInfo loadingInfo) {
                  setPreparationComplete();
                  return true;
                }
              };
            }

            @Override
            public void releasePeriod(MediaPeriod mediaPeriod) {
              super.releasePeriod(mediaPeriod);
              releasedPreloadingPeriodMediaIds.add(mediaItem.mediaId);
              if (mediaItem.mediaId.equals("mediaId3")) {
                blockContinueLoading.set(false);
              }
            }
          };
        });
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(customLoadControl)
            .setClock(clock)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem1 = createSampleMediaItem("mediaId1");
    MediaItem mediaItem2 = createSampleMediaItem("mediaId2");
    MediaItem mediaItem3 = createSampleMediaItem("mediaId3");
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
      });
      preloadManagerListener.reset();
      preloadMediaItem1.set(true);
      blockContinueLoading.set(true);

      preloadManager.invalidate();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return releasedPreloadingPeriodMediaIds.contains("mediaId3");
      });
      clock.advanceTime(100);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem1);
      });

      assertThat(releasedPreloadingPeriodMediaIds).containsExactly("mediaId3");
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).contains(mediaItem1);
    } finally {
      preloadManager.release();
      shadowOf(Looper.getMainLooper()).idle();
      shadowOf(preloadThread.getLooper()).idle();
    }
  }

  @Test
  public void remove_beforeUnableToContinue_clearsNextLowestItem() throws Exception {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(/* durationMs= */ 100L);
    AtomicBoolean blockNextContinueLoading = new AtomicBoolean(false);
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            if (blockNextContinueLoading.getAndSet(false)) {
              return false;
            }
            return super.shouldContinueLoading(parameters);
          }
        };
    FakeClock clock = new FakeClock(/* initialTimeMs= */ 0);
    List<String> releasedPreloadingPeriodMediaIds = Collections.synchronizedList(new ArrayList<>());
    MediaSource.Factory fakeMediaSourceFactory =
        createFakeMediaSourceFactory(releasedPreloadingPeriodMediaIds);
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(customLoadControl)
            .setClock(clock)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = createSampleMediaItem("mediaId0");
    MediaItem mediaItem1 = createSampleMediaItem("mediaId1");
    MediaItem mediaItem2 = createSampleMediaItem("mediaId2");
    MediaItem mediaItem3 = createSampleMediaItem("mediaId3");
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 3;
      });
      preloadManager.add(mediaItem0, /* rankingData= */ 0);
      preloadManagerListener.reset();
      blockNextContinueLoading.set(true);
      shadowOf(preloadThread.getLooper()).pause();

      preloadManager.invalidate();
      boolean removed = preloadManager.remove(mediaItem3);
      shadowOf(preloadThread.getLooper()).unPause();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return releasedPreloadingPeriodMediaIds.size() == 2;
      });
      ImmutableList<String> releasedBeforeRetry =
          ImmutableList.copyOf(releasedPreloadingPeriodMediaIds);
      ImmutableList<MediaItem> completedBeforeRetry =
          ImmutableList.copyOf(preloadManagerListener.onCompletedMediaItemRecords);
      clock.advanceTime(1000);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 3;
      });

      assertThat(removed).isTrue();
      assertThat(completedBeforeRetry).isEmpty();
      assertThat(releasedBeforeRetry).containsExactly("mediaId3", "mediaId2");
      assertThat(preloadManagerListener.onCompletedMediaItemRecords)
          .containsExactly(mediaItem0, mediaItem1, mediaItem2)
          .inOrder();
    } finally {
      shadowOf(preloadThread.getLooper()).unPause();
      preloadManager.release();
      shadowOf(Looper.getMainLooper()).idle();
      shadowOf(preloadThread.getLooper()).idle();
    }
  }

  @Test
  public void invalidate_queuedUnableToContinueFromStaleItem_doesNotClear() throws Exception {
    AtomicBoolean preloadMediaItem1 = new AtomicBoolean(false);
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData -> {
              if (rankingData == 1 && !preloadMediaItem1.get()) {
                return DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED;
              }
              return DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(
                  /* durationMs= */ 100L);
            };
    AtomicBoolean blockAllContinueLoading = new AtomicBoolean(false);
    AtomicBoolean blockNextContinueLoading = new AtomicBoolean(false);
    AtomicInteger blockedContinueLoadingCalls = new AtomicInteger();
    AtomicReference<@Nullable String> blockedMediaIdAfterInvalidate = new AtomicReference<>();
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            if (blockAllContinueLoading.get()) {
              blockedContinueLoadingCalls.incrementAndGet();
              return false;
            }
            if (blockNextContinueLoading.getAndSet(false)) {
              blockedContinueLoadingCalls.incrementAndGet();
              blockedMediaIdAfterInvalidate.set(
                  parameters.timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window())
                      .mediaItem
                      .mediaId);
              return false;
            }
            return super.shouldContinueLoading(parameters);
          }
        };
    FakeClock clock = new FakeClock(/* initialTimeMs= */ 0);
    List<String> releasedPreloadingPeriodMediaIds = Collections.synchronizedList(new ArrayList<>());
    MediaSource.Factory fakeMediaSourceFactory =
        createFakeMediaSourceFactory(releasedPreloadingPeriodMediaIds);
    DefaultPreloadManager preloadManager =
        new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
            .setMediaSourceFactorySupplier(createMediaSourceFactorySupplier(fakeMediaSourceFactory))
            .setRenderersFactory(renderersFactory)
            .setPreloadLooper(preloadThread.getLooper())
            .setLoadControl(customLoadControl)
            .setClock(clock)
            .build();
    TestPreloadManagerListener preloadManagerListener = new TestPreloadManagerListener();
    preloadManager.addListener(preloadManagerListener);
    MediaItem mediaItem0 = createSampleMediaItem("mediaId0");
    MediaItem mediaItem1 = createSampleMediaItem("mediaId1");
    MediaItem mediaItem2 = createSampleMediaItem("mediaId2");
    MediaItem mediaItem3 = createSampleMediaItem("mediaId3");
    preloadManager.add(mediaItem1, /* rankingData= */ 1);
    preloadManager.add(mediaItem2, /* rankingData= */ 2);
    preloadManager.add(mediaItem3, /* rankingData= */ 3);
    try {
      preloadManager.setCurrentPlayingIndex(0);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.size() == 2;
      });
      preloadMediaItem1.set(true);
      blockAllContinueLoading.set(true);
      preloadManager.invalidate();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return releasedPreloadingPeriodMediaIds.contains("mediaId3");
      });
      exhaustContinueLoadingRetries(clock, blockedContinueLoadingCalls);
      preloadManager.remove(mediaItem3);
      shadowOf(Looper.getMainLooper()).idle();
      shadowOf(preloadThread.getLooper()).idle();
      releasedPreloadingPeriodMediaIds.clear();
      preloadManagerListener.reset();
      shadowOf(preloadThread.getLooper()).pause();
      clock.advanceTime(100);
      blockAllContinueLoading.set(false);
      blockNextContinueLoading.set(true);

      preloadManager.add(mediaItem0, /* rankingData= */ 0);
      preloadManager.invalidate();
      shadowOf(preloadThread.getLooper()).unPause();
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return preloadManagerListener.onCompletedMediaItemRecords.contains(mediaItem0);
      });

      assertThat(blockedMediaIdAfterInvalidate.get()).isEqualTo("mediaId1");
      assertThat(releasedPreloadingPeriodMediaIds).isEmpty();
      assertThat(preloadManagerListener.onCompletedMediaItemRecords).contains(mediaItem0);
    } finally {
      shadowOf(preloadThread.getLooper()).unPause();
      preloadManager.release();
      shadowOf(Looper.getMainLooper()).idle();
      shadowOf(preloadThread.getLooper()).idle();
    }
  }

  private void simulatePlayerPrepareSource(
      MediaSource mediaSource,
      long startPositionMs,
      AtomicReference<MediaPeriod> preloadedMediaPeriodReference) {
    MediaPeriod.Callback mediaPeriodCallback =
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            preloadedMediaPeriodReference.set(mediaPeriod);
            shadowOf(preloadThread.getLooper()).idle();
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        };
    MediaSource.MediaSourceCaller mediaSourceCaller =
        (source, timeline) -> {
          Pair<Object, Long> periodPosition =
              timeline.getPeriodPositionUs(
                  new Timeline.Window(),
                  new Timeline.Period(),
                  /* windowIndex= */ 0,
                  /* windowPositionUs= */ Util.msToUs(startPositionMs));
          MediaPeriod mediaPeriod =
              source.createPeriod(
                  new MediaSource.MediaPeriodId(periodPosition.first),
                  loadControl.getAllocator(PlayerId.UNSET),
                  periodPosition.second);
          mediaPeriod.prepare(mediaPeriodCallback, periodPosition.second);
          shadowOf(preloadThread.getLooper()).idle();
        };
    Handler preloadHandler = Util.createHandler(preloadThread.getLooper(), /* callback= */ null);
    preloadHandler.post(() ->
        mediaSource.prepareSource(
            mediaSourceCaller,
            PlayerId.UNSET,
            DefaultBandwidthMeter.getSingletonInstance(
                ApplicationProvider.getApplicationContext())));
    shadowOf(preloadThread.getLooper()).idle();
  }

  private static long getContentLength(String assetUrlString) throws IOException {
    AssetDataSource dataSource = new AssetDataSource(ApplicationProvider.getApplicationContext());
    byte[] data;
    try {
      dataSource.open(new DataSpec(Uri.parse(assetUrlString)));
      data = DataSourceUtil.readToEnd(dataSource);
    } finally {
      dataSource.close();
    }
    return data.length;
  }

  private DefaultPreloadManager createPreloadManagerWithCache(
      PreloadManagerListener preloadManagerListener,
      boolean removeCachedContentOnSourceRelease,
      AtomicInteger dataSourceCreationCount) {
    DataSource.Factory baseDataSourceFactory = new DefaultDataSource.Factory(context);
    DefaultPreloadManager manager =
        createPreloadManagerBuilderWithCache()
            .setRemoveCachedContentOnSourceRelease(removeCachedContentOnSourceRelease)
            .setDataSourceFactory(() -> {
              // PreCacheHelper.release(true) synchronously constructs a ProgressiveDownloader
              // on preCacheLooper, which calls createDataSource() in its constructor. Tracking
              // invocations deterministically detects whether cache removal was triggered
              // without racing against the async removal thread.
              dataSourceCreationCount.incrementAndGet();
              return baseDataSourceFactory.createDataSource();
            })
            .build();
    manager.addListener(preloadManagerListener);
    return manager;
  }

  private DefaultPreloadManager.Builder createPreloadManagerBuilderWithCache() {
    TargetPreloadStatusControl<Integer, DefaultPreloadManager.PreloadStatus>
        targetPreloadStatusControl =
            rankingData ->
                DefaultPreloadManager.PreloadStatus.specifiedRangeCached(
                    /* startPositionMs= */ 0, /* durationMs= */ C.TIME_UNSET);
    return new DefaultPreloadManager.Builder(context, targetPreloadStatusControl)
        .setRenderersFactory(renderersFactory)
        .setPreloadLooper(preloadThread.getLooper())
        .setLoadControl(loadControl)
        .setCache(cache);
  }

  private static MediaItem createMediaItemWithCustomCacheKey(String mediaId) {
    return new MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
        .setCustomCacheKey(mediaId)
        .build();
  }

  private static void drainPreCacheLooper(Looper preCacheLooper) throws InterruptedException {
    CountDownLatch taskCompleted = new CountDownLatch(1);
    assertThat(new Handler(preCacheLooper).post(taskCompleted::countDown)).isTrue();
    assertThat(taskCompleted.await(DEFAULT_TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  private static MediaSourceFactorySupplier createMediaSourceFactorySupplier(
      MediaSource.Factory mediaSourceFactory) {
    return new MediaSourceFactorySupplier() {
      @Override
      public MediaSourceFactorySupplier setCache(@Nullable Cache cache) {
        return this;
      }

      @Override
      public MediaSourceFactorySupplier setDataSourceFactory(
          DataSource.@Nullable Factory dataSourceFactory) {
        return this;
      }

      @Override
      public MediaSource.Factory get() {
        return mediaSourceFactory;
      }
    };
  }

  private static MediaItem createSampleMediaItem(String mediaId) {
    return new MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(Uri.parse("asset:///media/mp4/sample.mp4"))
        .build();
  }

  private static MediaItem createCachedMediaItem(String mediaId) {
    return new MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(Uri.parse(CACHED_ASSET_URI))
        .setCustomCacheKey(mediaId)
        .build();
  }

  private void releasePreloadManagerAndWaitForCaching(
      DefaultPreloadManager preloadManager, CapturingExecutor cachingExecutor, String cachedMediaId)
      throws Exception {
    shadowOf(preloadThread.getLooper()).unPause();
    preloadManager.reset();
    runMainLooperUntil(cachingExecutor::areAllCapturedTasksDone);
    if (cachingExecutor.getCapturedTaskCount() > 0) {
      runMainLooperUntil(
          () -> removedCacheKeys.contains(cachedMediaId) && cache.getKeys().isEmpty());
    }
    preloadManager.release();
    shadowOf(Looper.getMainLooper()).idle();
    shadowOf(preloadThread.getLooper()).idle();
  }

  private void exhaustContinueLoadingRetries(
      FakeClock clock, AtomicInteger blockedContinueLoadingCalls) throws Exception {
    for (int i = 0; i < 10; i++) {
      int callsBefore = blockedContinueLoadingCalls.get();
      clock.advanceTime(100);
      runMainLooperUntil(() -> {
        shadowOf(preloadThread.getLooper()).idle();
        return blockedContinueLoadingCalls.get() > callsBefore;
      });
    }
  }

  private static MediaSource.Factory createMediaSourceFactory(
      Function<MediaItem, MediaSource> createMediaSourceFunction) {
    return new MediaSource.Factory() {
      @Override
      public MediaSource.Factory setDrmSessionManagerProvider(
          DrmSessionManagerProvider drmSessionManagerProvider) {
        return this;
      }

      @Override
      public MediaSource.Factory setLoadErrorHandlingPolicy(
          LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
        return this;
      }

      @Override
      public @C.ContentType int[] getSupportedTypes() {
        return new int[] {C.CONTENT_TYPE_OTHER};
      }

      @Override
      public MediaSource createMediaSource(MediaItem mediaItem) {
        return createMediaSourceFunction.apply(mediaItem);
      }
    };
  }

  private static final class DeferredPrepareMediaSourceFactory implements MediaSource.Factory {

    public final AtomicReference<@Nullable FakeMediaPeriod> item0PeriodRef =
        new AtomicReference<>();
    public final AtomicReference<@Nullable FakeMediaPeriod> item3PeriodRef =
        new AtomicReference<>();
    public final AtomicInteger item3CreatePeriodCount = new AtomicInteger();
    public final AtomicBoolean item3SelectTracksCalled = new AtomicBoolean();
    public final List<String> releasedMediaIds = Collections.synchronizedList(new ArrayList<>());

    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(
        DrmSessionManagerProvider drmSessionManagerProvider) {
      return this;
    }

    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(
        LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
      return this;
    }

    @Override
    public @C.ContentType int[] getSupportedTypes() {
      return new int[] {C.CONTENT_TYPE_OTHER};
    }

    @Override
    public MediaSource createMediaSource(MediaItem mediaItem) {
      FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
          new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
      return new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
        @Override
        protected MediaPeriod createMediaPeriod(
            MediaPeriodId id,
            TrackGroupArray trackGroupArray,
            Allocator allocator,
            MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
            DrmSessionManager drmSessionManager,
            DrmSessionEventListener.EventDispatcher drmEventDispatcher,
            @Nullable TransferListener transferListener) {
          FakeMediaPeriod mediaPeriod =
              new FakeMediaPeriod(
                  trackGroupArray,
                  allocator,
                  FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                  mediaSourceEventDispatcher,
                  drmSessionManager,
                  drmEventDispatcher,
                  /* deferOnPrepared= */ true) {
                @Override
                public long selectTracks(
                    @Nullable ExoTrackSelection[] selections,
                    boolean[] mayRetainStreamFlags,
                    @Nullable SampleStream[] streams,
                    boolean[] streamResetFlags,
                    long positionUs) {
                  if (mediaItem.mediaId.equals("mediaId3")) {
                    item3SelectTracksCalled.set(true);
                  }
                  return super.selectTracks(
                      selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs);
                }
              };
          if (mediaItem.mediaId.equals("mediaId0")) {
            item0PeriodRef.set(mediaPeriod);
          } else if (mediaItem.mediaId.equals("mediaId3")) {
            item3CreatePeriodCount.incrementAndGet();
            item3PeriodRef.set(mediaPeriod);
          }
          return mediaPeriod;
        }

        @Override
        public void releasePeriod(MediaPeriod mediaPeriod) {
          super.releasePeriod(mediaPeriod);
          releasedMediaIds.add(mediaItem.mediaId);
        }
      };
    }
  }

  private static MediaSource.Factory createFakeMediaSourceFactory(List<String> releasedMediaIds) {
    return createMediaSourceFactory(mediaItem -> {
      FakeTimeline.TimelineWindowDefinition timelineWindowDefinition =
          new FakeTimeline.TimelineWindowDefinition.Builder().setMediaItem(mediaItem).build();
      return new FakeMediaSource(new FakeTimeline(timelineWindowDefinition)) {
        @Override
        public void releasePeriod(MediaPeriod mediaPeriod) {
          super.releasePeriod(mediaPeriod);
          releasedMediaIds.add(mediaItem.mediaId);
        }
      };
    });
  }

  private static class TestPreloadManagerListener implements PreloadManagerListener {

    public final List<MediaItem> onCompletedMediaItemRecords;
    public final List<PreloadException> onErrorPreloadExceptionRecords;

    public TestPreloadManagerListener() {
      onCompletedMediaItemRecords = new ArrayList<>();
      onErrorPreloadExceptionRecords = new ArrayList<>();
    }

    @Override
    public void onCompleted(MediaItem mediaItem) {
      onCompletedMediaItemRecords.add(mediaItem);
    }

    @Override
    public void onError(PreloadException exception) {
      onErrorPreloadExceptionRecords.add(exception);
    }

    public void reset() {
      onCompletedMediaItemRecords.clear();
      onErrorPreloadExceptionRecords.clear();
    }
  }

  private static final class CapturingExecutor implements Executor {

    @GuardedBy("this")
    private final List<RunnableFuture<?>> capturedTasks = new ArrayList<>();

    @Override
    public synchronized void execute(Runnable command) {
      capturedTasks.add((RunnableFuture<?>) command);
    }

    private synchronized @Nullable RunnableFuture<?> getCapturedTask() {
      return capturedTasks.isEmpty() ? null : Iterables.getLast(capturedTasks);
    }

    private synchronized int getCapturedTaskCount() {
      return capturedTasks.size();
    }

    private synchronized boolean areAllCapturedTasksDone() {
      for (RunnableFuture<?> task : capturedTasks) {
        if (!task.isDone()) {
          return false;
        }
      }
      return true;
    }
  }
}
