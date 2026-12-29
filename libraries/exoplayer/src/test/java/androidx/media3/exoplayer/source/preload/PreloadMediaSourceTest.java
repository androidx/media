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

import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.net.Uri;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Timeline;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectorResult;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.test.utils.FakeAudioRenderer;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMediaSourceFactory;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTrackSelector;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

/** Unit test for {@link PreloadMediaSource}. */
@RunWith(AndroidJUnit4.class)
public final class PreloadMediaSourceTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  private static final int LOADING_CHECK_INTERVAL_BYTES = 1024;
  private static final int TARGET_PRELOAD_DURATION_US = 10000;
  private static final int LARGE_TARGET_BUFFER_BYTES_FOR_PRELOAD = Integer.MAX_VALUE;
  private static final int SMALL_TARGET_BUFFER_BYTES_FOR_PRELOAD = 1024;
  private static final Format VIDEO_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_H264)
          .setAverageBitrate(800_000)
          .setWidth(1280)
          .setHeight(720)
          .build();

  private LoadControl loadControl;
  private BandwidthMeter bandwidthMeter;
  private RenderersFactory renderersFactory;
  private MediaItem mediaItem;
  @Mock private PreloadMediaSource.PreloadControl mockPreloadControl;
  private @Nullable PreloadMediaSource preloadMediaSource;

  @Before
  public void setUp() {
    loadControl =
        mock(
            LoadControl.class,
            delegatesTo(
                new DefaultLoadControl.Builder()
                    .setPlayerTargetBufferBytes(
                        PlayerId.PRELOAD.name, LARGE_TARGET_BUFFER_BYTES_FOR_PRELOAD)
                    .build()));
    bandwidthMeter =
        new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext()).build();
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
    mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.parse("asset://android_asset/media/mp4/long_1080p_lowbitrate.mp4"))
            .build();
    when(mockPreloadControl.onSourcePrepared(any())).thenReturn(true);
    when(mockPreloadControl.onTracksSelected(any())).thenReturn(true);
    when(mockPreloadControl.onContinueLoadingRequested(any(), anyLong())).thenReturn(true);
  }

  @After
  public void tearDown() {
    if (preloadMediaSource != null) {
      preloadMediaSource.releasePreloadMediaSource();
    }
  }

  @Test
  public void factory_withNoOpBandwidthMeter_createsMediaSource() {
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, BandwidthMeter.NO_OP);
    PreloadMediaSource.Factory factory =
        new PreloadMediaSource.Factory(
            new FakeMediaSourceFactory(),
            mockPreloadControl,
            trackSelector,
            BandwidthMeter.NO_OP,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());

    preloadMediaSource = factory.createMediaSource(mediaItem);

    assertThat(preloadMediaSource.getMediaItem()).isEqualTo(mediaItem);
  }

  @Test
  public void preload_loadPeriodToTargetPreloadPosition() throws Exception {
    AtomicBoolean preloadTerminated = new AtomicBoolean();
    when(mockPreloadControl.onContinueLoadingRequested(any(), anyLong()))
        .thenAnswer(invocation -> {
          long bufferedDurationUs = invocation.getArgument(1);
          if (bufferedDurationUs >= TARGET_PRELOAD_DURATION_US) {
            preloadTerminated.set(true);
            return false;
          }
          return true;
        });
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    mediaSourceFactory.setContinueLoadingCheckIntervalBytes(LOADING_CHECK_INTERVAL_BYTES);
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(preloadTerminated::get);

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, atLeastOnce())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void preload_stopWhenTracksSelectedByPreloadControl() throws Exception {
    AtomicBoolean preloadTerminated = new AtomicBoolean();
    when(mockPreloadControl.onTracksSelected(any()))
        .thenAnswer(invocation -> {
          preloadTerminated.set(true);
          return false;
        });
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    mediaSourceFactory.setContinueLoadingCheckIntervalBytes(LOADING_CHECK_INTERVAL_BYTES);
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(preloadTerminated::get);

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void preload_stopWhenSourcePreparedByPreloadControl() throws Exception {
    AtomicBoolean preloadTerminated = new AtomicBoolean();
    when(mockPreloadControl.onSourcePrepared(any()))
        .thenAnswer(invocation -> {
          preloadTerminated.set(true);
          return false;
        });
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(preloadTerminated::get);

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void preload_whileSourceIsAccessedByExternalCaller_notProceedWithPreloading() {
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            new FakeMediaSourceFactory(),
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    MediaSource.MediaSourceCaller externalCaller = mock(MediaSource.MediaSourceCaller.class);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(externalCaller).onSourceInfoRefreshed(eq(preloadMediaSource), any());
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, atLeastOnce()).onUsedByPlayer(eq(preloadMediaSource));
  }

  @Test
  public void preload_loadToTheEndOfSource() throws Exception {
    AtomicBoolean preloadTerminated = new AtomicBoolean();
    doAnswer(invocation -> {
          preloadTerminated.set(true);
          return null;
        })
        .when(mockPreloadControl)
        .onLoadedToTheEndOfSource(any());
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    mediaSourceFactory.setContinueLoadingCheckIntervalBytes(LOADING_CHECK_INTERVAL_BYTES);
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(preloadTerminated::get);

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    // In fact, PreloadControl.onContinueLoadingRequested is not necessarily to be called if the
    // LOADING_CHECK_INTERVAL_BYTES set for the ProgressiveMediaSource.Factory is large
    // enough to have the media load to the end in one round. However, since we explicitly
    // set with a small value below, we will still expect this method to be called for at
    // least once.
    verify(mockPreloadControl, atLeastOnce())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl).onLoadedToTheEndOfSource(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void preload_withSmallTargetBufferBytesThreshold_onLoadingUnableToContinueCalled()
      throws Exception {
    AtomicBoolean preloadTerminated = new AtomicBoolean();
    doAnswer(invocation -> {
          preloadTerminated.set(true);
          return false;
        })
        .when(mockPreloadControl)
        .onLoadingUnableToContinue(any());
    ProgressiveMediaSource.Factory mediaSourceFactory =
        new ProgressiveMediaSource.Factory(
            new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
    mediaSourceFactory.setContinueLoadingCheckIntervalBytes(LOADING_CHECK_INTERVAL_BYTES);
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    LoadControl loadControl =
        mock(
            LoadControl.class,
            delegatesTo(
                new DefaultLoadControl.Builder()
                    .setPlayerTargetBufferBytes(
                        PlayerId.PRELOAD.name, SMALL_TARGET_BUFFER_BYTES_FOR_PRELOAD)
                    .build()));
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);

    runMainLooperUntil(preloadTerminated::get);
    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    // In fact, PreloadControl.onContinueLoadingRequested is not necessarily to be called if the
    // LOADING_CHECK_INTERVAL_BYTES set for the ProgressiveMediaSource.Factory is large
    // enough to have the media load to the end in one round. However, since we explicitly
    // set with a small value below, we will still expect this method to be called for at
    // least once.
    verify(mockPreloadControl, atLeastOnce())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, atLeastOnce()).onLoadingUnableToContinue(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void preload_sourceInfoRefreshErrorThrows_onPreloadErrorCalled() throws TimeoutException {
    AtomicReference<PreloadException> preloadExceptionReference = new AtomicReference<>();
    IOException causeException = new IOException("Failed to refresh source info");
    doAnswer(invocation -> {
          PreloadException preloadException = invocation.getArgument(0);
          preloadExceptionReference.set(preloadException);
          return null;
        })
        .when(mockPreloadControl)
        .onPreloadError(any(), any());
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
            return new FakeMediaSource(/* timeline= */ null) {
              @Override
              public void maybeThrowSourceInfoRefreshError() throws IOException {
                throw causeException;
              }
            };
          }
        };
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(() -> preloadExceptionReference.get() != null);

    assertThat(preloadExceptionReference.get()).hasCauseThat().isEqualTo(causeException);
    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onPreloadError(any(), eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
  }

  @Test
  public void preload_calledMultipleTimes_loadControlOnPreparedCalledOnce() {
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            new FakeMediaSourceFactory(),
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.preload(/* startPositionUs= */ 1000L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.releasePreloadMediaSource();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(loadControl).onReleased(PlayerId.PRELOAD);
    preloadMediaSource = null; // Prevent double release in tearDown
  }

  @Test
  public void preload_periodPrepareErrorThrows_onPreloadErrorCalled() throws TimeoutException {
    AtomicReference<PreloadException> preloadExceptionReference = new AtomicReference<>();
    IOException causeException = new IOException("Failed to prepare the period");
    doAnswer(invocation -> {
          PreloadException preloadException = invocation.getArgument(0);
          preloadExceptionReference.set(preloadException);
          return null;
        })
        .when(mockPreloadControl)
        .onPreloadError(any(), any());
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
            return new FakeMediaSource() {
              @Override
              public MediaPeriod createPeriod(
                  MediaPeriodId id, Allocator allocator, long startPositionUs) {
                return new FakeMediaPeriod(
                    TrackGroupArray.EMPTY,
                    allocator,
                    startPositionUs,
                    new MediaSourceEventListener.EventDispatcher()) {
                  @Override
                  public synchronized void prepare(Callback callback, long positionUs) {
                    // Do nothing to simulate that something wrong happens and onPrepared will not
                    // be called.
                  }

                  @Override
                  public void maybeThrowPrepareError() throws IOException {
                    throw causeException;
                  }
                };
              }
            };
          }
        };
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(() -> preloadExceptionReference.get() != null);

    assertThat(preloadExceptionReference.get()).hasCauseThat().isEqualTo(causeException);
    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onPreloadError(any(), eq(preloadMediaSource));
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
  }

  @Test
  public void preload_sampleStreamErrorThrows_onPreloadErrorCalled() throws TimeoutException {
    AtomicReference<PreloadException> preloadExceptionReference = new AtomicReference<>();
    IOException causeException = new IOException("Failed to read the data");
    doAnswer(invocation -> {
          PreloadException preloadException = invocation.getArgument(0);
          preloadExceptionReference.set(preloadException);
          return null;
        })
        .when(mockPreloadControl)
        .onPreloadError(any(), any());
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
            Format videoFormat =
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_H264)
                    .setAverageBitrate(800_000)
                    .setWidth(1280)
                    .setHeight(720)
                    .build();
            return new FakeMediaSource(new FakeTimeline(), videoFormat) {
              @Override
              public MediaPeriod createMediaPeriod(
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
                    /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ false) {
                  @Override
                  protected FakeSampleStream createSampleStream(
                      Allocator allocator,
                      MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                      DrmSessionManager drmSessionManager,
                      DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                      Format initialFormat,
                      List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
                    return new FakeSampleStream(
                        allocator,
                        mediaSourceEventDispatcher,
                        drmSessionManager,
                        drmEventDispatcher,
                        initialFormat,
                        fakeSampleStreamItems) {
                      @Override
                      public void maybeThrowError() throws IOException {
                        throw causeException;
                      }
                    };
                  }
                };
              }
            };
          }
        };
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    runMainLooperUntil(() -> preloadExceptionReference.get() != null);

    assertThat(preloadExceptionReference.get()).hasCauseThat().isEqualTo(causeException);
    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl).onPreloadError(any(), eq(preloadMediaSource));
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(eq(preloadMediaSource));
  }

  @Test
  public void prepareSourceNotOnPreloadThread_beforePreloadCalled_throwsIllegalStateException() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            new FakeMediaSourceFactory(),
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            preloadThread.getLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    assertThrows(
        IllegalStateException.class,
        () ->
            preloadMediaSource.prepareSource(
                (source, timeline) -> {}, PlayerId.UNSET, bandwidthMeter));

    preloadThread.quit();
  }

  @Test
  public void prepareSourceNotOnPreloadThread_afterPreloadCalled_throwsIllegalStateException() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            new FakeMediaSourceFactory(),
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            preloadThread.getLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    preloadMediaSource.preload(/* startPositionUs= */ C.TIME_UNSET);
    shadowOf(preloadThread.getLooper()).idle();

    assertThrows(
        IllegalStateException.class,
        () ->
            preloadMediaSource.prepareSource(
                mock(MediaSource.MediaSourceCaller.class), PlayerId.UNSET, bandwidthMeter));

    preloadThread.quit();
  }

  @Test
  public void
      prepareSource_beforeSourceInfoRefreshedForPreloading_onlyInvokeExternalCallerOnSourceInfoRefreshed() {
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    FakeMediaSource wrappedMediaSource = mediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource.setAllowPreparation(false);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    MediaSource.MediaSourceCaller externalCaller = mock(MediaSource.MediaSourceCaller.class);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    wrappedMediaSource.setAllowPreparation(true);
    shadowOf(Looper.getMainLooper()).idle();

    verify(externalCaller).onSourceInfoRefreshed(eq(preloadMediaSource), any());
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl).onUsedByPlayer(eq(preloadMediaSource));
  }

  @Test
  public void prepareSource_afterPreload_immediatelyInvokeExternalCallerOnSourceInfoRefreshed() {
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    MediaSource.MediaSourceCaller externalCaller = mock(MediaSource.MediaSourceCaller.class);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);

    verify(externalCaller).onSourceInfoRefreshed(eq(preloadMediaSource), any());
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl).onUsedByPlayer(eq(preloadMediaSource));
  }

  @Test
  public void prepareSource_afterPreloadAndUpdateMediaItem_emitsUpdatedItem() {
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    mediaSourceFactory.getLastCreatedSource().setCanUpdateMediaItems(true);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    MediaItem updatedItem1 = mediaItem.buildUpon().setTag("updatedTag1").build();
    MediaItem updatedItem2 = mediaItem.buildUpon().setTag("updatedTag2").build();

    preloadMediaSource.updateMediaItem(updatedItem1);
    preloadMediaSource.updateMediaItem(updatedItem2);
    AtomicReference<Timeline> emittedTimelineRef = new AtomicReference<>();
    MediaSource.MediaSourceCaller externalCaller =
        (source, timeline) -> emittedTimelineRef.set(timeline);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);

    Timeline.Window window =
        checkNotNull(emittedTimelineRef.get())
            .getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem2);
    preloadMediaSource.releaseSource(externalCaller);
  }

  @Test
  public void prepareSource_afterUpdateAndReleaseWhilePreloaded_emitsUpdatedItem() {
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    mediaSourceFactory.getLastCreatedSource().setCanUpdateMediaItems(true);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    MediaSource.MediaSourceCaller firstCaller = (source, timeline) -> {};
    preloadMediaSource.prepareSource(firstCaller, PlayerId.UNSET, bandwidthMeter);
    MediaItem updatedItem = mediaItem.buildUpon().setTag("updatedTag").build();

    preloadMediaSource.updateMediaItem(updatedItem);
    preloadMediaSource.releaseSource(firstCaller);
    AtomicReference<Timeline> emittedTimelineRef = new AtomicReference<>();
    MediaSource.MediaSourceCaller secondCaller =
        (source, timeline) -> emittedTimelineRef.set(timeline);
    preloadMediaSource.prepareSource(secondCaller, PlayerId.UNSET, bandwidthMeter);

    Timeline.Window window =
        checkNotNull(emittedTimelineRef.get())
            .getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem);
    preloadMediaSource.releaseSource(secondCaller);
  }

  @Test
  public void updateMediaItem_beforePreloadTracksSelected_updatesLoadControlTimeline() {
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    FakeMediaSource wrappedMediaSource = mediaSourceFactory.getLastCreatedSource();
    wrappedMediaSource.setCanUpdateMediaItems(true);
    wrappedMediaSource.setPeriodDefersOnPreparedCallback(true);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    FakeMediaPeriod preloadingPeriod =
        (FakeMediaPeriod) checkNotNull(wrappedMediaSource.getLastCreatedActiveMediaPeriod());
    MediaItem updatedItem = mediaItem.buildUpon().setTag("updatedTag").build();

    preloadMediaSource.updateMediaItem(updatedItem);
    preloadingPeriod.setPreparationComplete();
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<LoadControl.Parameters> parametersCaptor =
        ArgumentCaptor.forClass(LoadControl.Parameters.class);
    verify(loadControl).onTracksSelected(parametersCaptor.capture(), any(), any());
    Timeline.Window window =
        parametersCaptor.getValue().timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem);
  }

  @Test
  public void updateMediaItem_notOnPreloadThread_throwsIllegalStateException() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    FakeMediaSourceFactory mediaSourceFactory = new FakeMediaSourceFactory();
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            preloadThread.getLooper());
    PreloadMediaSource preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    this.preloadMediaSource = preloadMediaSource;
    mediaSourceFactory.getLastCreatedSource().setCanUpdateMediaItems(true);
    preloadMediaSource.preload(/* startPositionUs= */ C.TIME_UNSET);
    shadowOf(preloadThread.getLooper()).idle();
    MediaItem updatedItem = mediaItem.buildUpon().setTag("updatedTag").build();

    assertThrows(
        IllegalStateException.class, () -> preloadMediaSource.updateMediaItem(updatedItem));

    preloadThread.quit();
  }

  @Test
  public void createPeriodWithSameMediaPeriodIdAndStartPosition_returnExistingPeriod()
      throws Exception {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline());
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          doAnswer(createPeriodInvocation -> {
                MediaPeriod mediaPeriod = mock(MediaPeriod.class);
                doAnswer(prepareInvocation -> {
                      MediaPeriod.Callback callback = prepareInvocation.getArgument(0);
                      callback.onPrepared(mediaPeriod);
                      return null;
                    })
                    .when(mediaPeriod)
                    .prepare(any(), anyLong());
                return mediaPeriod;
              })
              .when(mockMediaSource)
              .createPeriod(any(), any(), anyLong());
          return mockMediaSource;
        });
    TrackSelector mockTrackSelector = mock(TrackSelector.class);
    when(mockTrackSelector.selectTracks(any(), any(), any(), any()))
        .thenReturn(
            new TrackSelectorResult(
                new RendererConfiguration[0],
                new ExoTrackSelection[0],
                Tracks.EMPTY,
                /* info= */ null));
    mockTrackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            mockTrackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    AtomicReference<Timeline> externalCallerSourceInfoTimelineReference = new AtomicReference<>();
    MediaSource.MediaSourceCaller externalCaller =
        (source, timeline) -> externalCallerSourceInfoTimelineReference.set(timeline);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    Pair<Object, Long> periodPosition =
        externalCallerSourceInfoTimelineReference
            .get()
            .getPeriodPositionUs(
                new Timeline.Window(),
                new Timeline.Period(),
                /* windowIndex= */ 0,
                /* windowPositionUs= */ 0L);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(periodPosition.first);
    preloadMediaSource.createPeriod(
        mediaPeriodId, loadControl.getAllocator(PlayerId.UNSET), periodPosition.second);

    verify(internalSourceReference.get()).createPeriod(any(), any(), anyLong());
  }

  @Test
  public void createPeriodWithSameMediaPeriodIdAndDifferentStartPosition_returnNewPeriod()
      throws Exception {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline());
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          doAnswer(createPeriodInvocation -> {
                MediaPeriod mediaPeriod = mock(MediaPeriod.class);
                doAnswer(prepareInvocation -> {
                      MediaPeriod.Callback callback = prepareInvocation.getArgument(0);
                      callback.onPrepared(mediaPeriod);
                      return null;
                    })
                    .when(mediaPeriod)
                    .prepare(any(), anyLong());
                return mediaPeriod;
              })
              .when(mockMediaSource)
              .createPeriod(any(), any(), anyLong());
          return mockMediaSource;
        });
    TrackSelector mockTrackSelector = mock(TrackSelector.class);
    when(mockTrackSelector.selectTracks(any(), any(), any(), any()))
        .thenReturn(
            new TrackSelectorResult(
                new RendererConfiguration[0],
                new ExoTrackSelection[0],
                Tracks.EMPTY,
                /* info= */ null));
    mockTrackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            mockTrackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    AtomicReference<Timeline> externalCallerSourceInfoTimelineReference = new AtomicReference<>();
    MediaSource.MediaSourceCaller externalCaller =
        (source, timeline) -> externalCallerSourceInfoTimelineReference.set(timeline);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    // Create a period from different position.
    Pair<Object, Long> periodPosition =
        externalCallerSourceInfoTimelineReference
            .get()
            .getPeriodPositionUs(
                new Timeline.Window(),
                new Timeline.Period(),
                /* windowIndex= */ 0,
                /* windowPositionUs= */ 1L);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(periodPosition.first);
    preloadMediaSource.createPeriod(
        mediaPeriodId, loadControl.getAllocator(PlayerId.UNSET), periodPosition.second);

    verify(internalSourceReference.get(), times(2)).createPeriod(any(), any(), anyLong());
  }

  @Test
  public void clear_preloadingPeriodReleased() {
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    AtomicBoolean preloadingMediaPeriodReleased = new AtomicBoolean();
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenReturn(
            new FakeMediaSource() {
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
                    preloadingMediaPeriodReleased.set(true);
                  }
                };
              }
            });
    TrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    preloadMediaSource.clear();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(preloadingMediaPeriodReleased.get()).isTrue();
  }

  @Test
  public void clear_whenContentPeriodJustPrepared_preloadTerminatesWithoutException() {
    AtomicReference<FakeMediaPeriod> fakeMediaPeriodReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenReturn(
            new FakeMediaSource() {
              @Override
              protected MediaPeriod createMediaPeriod(
                  MediaPeriodId id,
                  TrackGroupArray trackGroupArray,
                  Allocator allocator,
                  MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  @Nullable TransferListener transferListener) {
                FakeMediaPeriod fakeMediaPeriod =
                    new FakeMediaPeriod(
                        trackGroupArray,
                        allocator,
                        FakeTimeline.TimelineWindowDefinition
                            .DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                        mediaSourceEventDispatcher,
                        DrmSessionManager.DRM_UNSUPPORTED,
                        new DrmSessionEventListener.EventDispatcher(),
                        /* deferOnPrepared= */ true);
                fakeMediaPeriodReference.set(fakeMediaPeriod);
                return fakeMediaPeriod;
              }
            });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    fakeMediaPeriodReference.get().setPreparationComplete();
    preloadMediaSource.clear();
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
  }

  @Test
  public void
      clear_whenContentPeriodJustRequestedContinueLoading_preloadTerminatesWithoutException() {
    AtomicReference<MediaPeriod.Callback> capturedCallback = new AtomicReference<>();
    AtomicReference<FakeMediaPeriod> fakeMediaPeriodReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenReturn(
            new FakeMediaSource() {
              @Override
              protected MediaPeriod createMediaPeriod(
                  MediaPeriodId id,
                  TrackGroupArray trackGroupArray,
                  Allocator allocator,
                  MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  @Nullable TransferListener transferListener) {
                FakeMediaPeriod fakeMediaPeriod =
                    new FakeMediaPeriod(
                        trackGroupArray,
                        allocator,
                        FakeTimeline.TimelineWindowDefinition
                            .DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                        mediaSourceEventDispatcher) {
                      @Override
                      public synchronized void prepare(Callback callback, long positionUs) {
                        capturedCallback.set(callback);
                        super.prepare(callback, positionUs);
                      }
                    };
                fakeMediaPeriodReference.set(fakeMediaPeriod);
                return fakeMediaPeriod;
              }
            });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    capturedCallback.get().onContinueLoadingRequested(fakeMediaPeriodReference.get());
    preloadMediaSource.clear();
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
  }

  @Test
  public void stop_immediatelyAfterPreloadOnPreloadLooper_doesNotStartPreloading() {
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
  }

  @Test
  public void stop_immediatelyAfterPreloadFromAnotherThread_doesNotStartPreloading() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    try {
      shadowOf(preloadThread.getLooper()).pause();
      preloadMediaSource =
          createPreloadMediaSourceFactory(preloadThread.getLooper()).createMediaSource(mediaItem);

      preloadMediaSource.preload(/* startPositionUs= */ 0L);
      preloadMediaSource.stop();
      shadowOf(preloadThread.getLooper()).unPause();
      shadowOf(preloadThread.getLooper()).idle();

      verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
      verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
      verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    } finally {
      releaseAndQuitPreloadThread(preloadThread);
    }
  }

  @Test
  public void clear_immediatelyAfterPreloadOnPreloadLooper_doesNotStartPreloading() {
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(mediaItem);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    preloadMediaSource.clear();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
  }

  @Test
  public void clear_immediatelyAfterPreloadFromAnotherThread_doesNotStartPreloading() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    try {
      shadowOf(preloadThread.getLooper()).pause();
      preloadMediaSource =
          createPreloadMediaSourceFactory(preloadThread.getLooper()).createMediaSource(mediaItem);

      preloadMediaSource.preload(/* startPositionUs= */ 0L);
      preloadMediaSource.clear();
      shadowOf(preloadThread.getLooper()).unPause();
      shadowOf(preloadThread.getLooper()).idle();

      verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
      verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
      verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    } finally {
      releaseAndQuitPreloadThread(preloadThread);
    }
  }

  @Test
  public void preload_afterReleasePreloadMediaSource_doesNotStartPreloading() {
    PreloadMediaSource source = createPreloadMediaSourceFactory().createMediaSource(mediaItem);
    source.releasePreloadMediaSource();
    shadowOf(Looper.getMainLooper()).idle();

    source.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(eq(source));
    verify(mockPreloadControl, never()).onTracksSelected(eq(source));
  }

  @Test
  public void stop_duringLoading_suppressesCallbacksWithoutReleasingPeriod() {
    FakeClock fakeClock = new FakeClock(/* isAutoAdvancing= */ false);
    RecordingFakeMediaSource fakeMediaSource = new RecordingFakeMediaSource();
    preloadMediaSource =
        createPreloadMediaSourceFactory(
                new DefaultTrackSelector(ApplicationProvider.getApplicationContext()),
                loadControl,
                Util.getCurrentOrMainLooper())
            .setClock(fakeClock)
            .createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    clearInvocations(mockPreloadControl);
    fakeMediaSource.streamError = new IOException("Stream error");

    preloadMediaSource.stop();
    checkNotNull(fakeMediaSource.capturedCallback.get())
        .onContinueLoadingRequested(checkNotNull(fakeMediaSource.mediaPeriod.get()));
    fakeClock.advanceTime(200);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(fakeMediaSource.periodReleased.get()).isFalse();
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void stop_onPreloadLooperWithQueuedPeriodCallback_suppressesCallbacks() {
    RecordingFakeMediaSource fakeMediaSource = new RecordingFakeMediaSource();
    preloadMediaSource =
        createPreloadMediaSourceFactory(
                new DefaultTrackSelector(ApplicationProvider.getApplicationContext()),
                loadControl,
                Util.getCurrentOrMainLooper())
            .createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    clearInvocations(mockPreloadControl);
    checkNotNull(fakeMediaSource.capturedCallback.get())
        .onContinueLoadingRequested(checkNotNull(fakeMediaSource.mediaPeriod.get()));

    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(fakeMediaSource.periodReleased.get()).isFalse();
    verify(mockPreloadControl, never())
        .onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
  }

  @Test
  public void preload_afterStopDuringPeriodPreparation_reusesPeriodAndResumesPreparation() {
    FakeClock fakeClock = new FakeClock(/* isAutoAdvancing= */ false);
    DeferredPrepareFakeMediaSource fakeMediaSource = new DeferredPrepareFakeMediaSource();
    preloadMediaSource =
        createPreloadMediaSourceFactory().setClock(fakeClock).createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    fakeMediaSource.prepareError = new IOException("Prepare error");
    fakeClock.advanceTime(200);
    shadowOf(Looper.getMainLooper()).idle();
    fakeMediaSource.prepareError = null;

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(fakeMediaSource.createPeriodCount.get()).isEqualTo(1);
    assertThat(fakeMediaSource.periodReleased.get()).isFalse();
    assertThat(fakeMediaSource.continueLoadingCalled.get()).isTrue();
    verify(mockPreloadControl, times(2)).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void createPeriod_afterStopDuringPreparation_reusesAndResumesPeriod() {
    DeferredPrepareFakeMediaSource fakeMediaSource = new DeferredPrepareFakeMediaSource();
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    AtomicReference<Timeline> playerTimelineRef = new AtomicReference<>();
    AtomicBoolean playerPeriodPrepared = new AtomicBoolean();
    MediaPeriod.Callback playerCallback =
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            playerPeriodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            source.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0L).build());
          }
        };

    preloadMediaSource.prepareSource(
        (source, timeline) -> playerTimelineRef.set(timeline), PlayerId.UNSET, bandwidthMeter);
    Pair<Object, Long> periodPosition =
        checkNotNull(playerTimelineRef.get())
            .getPeriodPositionUs(
                new Timeline.Window(),
                new Timeline.Period(),
                /* windowIndex= */ 0,
                /* windowPositionUs= */ 0L);
    MediaPeriod playerMediaPeriod =
        preloadMediaSource.createPeriod(
            new MediaSource.MediaPeriodId(periodPosition.first),
            loadControl.getAllocator(PlayerId.UNSET),
            periodPosition.second);
    playerMediaPeriod.prepare(playerCallback, periodPosition.second);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(fakeMediaSource.createPeriodCount.get()).isEqualTo(1);
    assertThat(fakeMediaSource.periodReleased.get()).isFalse();
    assertThat(playerPeriodPrepared.get()).isTrue();
    verify(mockPreloadControl).onUsedByPlayer(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void clear_fromAnotherThreadBehindInFlightStopPreloading_releasesPeriod() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    try {
      when(mockPreloadControl.onContinueLoadingRequested(any(), anyLong())).thenReturn(false);
      RecordingFakeMediaSource fakeMediaSource = new RecordingFakeMediaSource();
      preloadMediaSource =
          createPreloadMediaSourceFactory(
                  new DefaultTrackSelector(ApplicationProvider.getApplicationContext()),
                  loadControl,
                  preloadThread.getLooper())
              .createMediaSource(fakeMediaSource);
      preloadMediaSource.preload(/* startPositionUs= */ 0L);
      shadowOf(preloadThread.getLooper()).idle();
      shadowOf(preloadThread.getLooper()).pause();
      checkNotNull(fakeMediaSource.capturedCallback.get())
          .onContinueLoadingRequested(checkNotNull(fakeMediaSource.mediaPeriod.get()));

      preloadMediaSource.clear();
      shadowOf(preloadThread.getLooper()).unPause();
      shadowOf(preloadThread.getLooper()).idle();

      verify(mockPreloadControl).onContinueLoadingRequested(eq(preloadMediaSource), anyLong());
      assertThat(fakeMediaSource.periodReleased.get()).isTrue();
    } finally {
      releaseAndQuitPreloadThread(preloadThread);
    }
  }

  @Test
  public void preload_differentPositionAfterStoppedPeriodError_replacesPeriod() {
    FakeClock fakeClock = new FakeClock(/* isAutoAdvancing= */ false);
    AtomicInteger createPeriodCount = new AtomicInteger();
    AtomicBoolean firstPeriodReleased = new AtomicBoolean();
    AtomicBoolean throwErrorOnFirstPeriod = new AtomicBoolean();
    IOException prepareException = new IOException("Prepare error on first period");
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource() {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            int periodIndex = createPeriodCount.incrementAndGet();
            if (periodIndex == 1) {
              return new FakeMediaPeriod(
                  trackGroupArray,
                  allocator,
                  FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                  mediaSourceEventDispatcher,
                  drmSessionManager,
                  drmEventDispatcher,
                  /* deferOnPrepared= */ true) {
                @Override
                public void maybeThrowPrepareError() throws IOException {
                  if (throwErrorOnFirstPeriod.get()) {
                    throw prepareException;
                  }
                }

                @Override
                public void release() {
                  super.release();
                  firstPeriodReleased.set(true);
                }
              };
            }
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher);
          }
        };
    preloadMediaSource =
        createPreloadMediaSourceFactory().setClock(fakeClock).createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    throwErrorOnFirstPeriod.set(true);

    preloadMediaSource.preload(/* startPositionUs= */ 1_000L);
    fakeClock.advanceTime(200);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(createPeriodCount.get()).isEqualTo(2);
    assertThat(firstPeriodReleased.get()).isTrue();
    verify(mockPreloadControl, times(2)).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onPreloadError(any(), eq(preloadMediaSource));
  }

  @Test
  public void prepareSource_whilePreloadQueued_cancelsQueuedPreload() {
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(mediaItem);
    MediaSource.MediaSourceCaller caller = (source, timeline) -> {};
    try {
      preloadMediaSource.preload(/* startPositionUs= */ 0L);

      preloadMediaSource.prepareSource(caller, PlayerId.UNSET, bandwidthMeter);
      shadowOf(Looper.getMainLooper()).idle();

      verify(mockPreloadControl, times(1)).onUsedByPlayer(eq(preloadMediaSource));
      verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
      verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
    } finally {
      preloadMediaSource.releaseSource(caller);
    }
  }

  @Test
  public void prepareAndReleaseSource_whilePreloadQueued_doesNotStartPreload() {
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(mediaItem);
    MediaSource.MediaSourceCaller caller = (source, timeline) -> {};

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    preloadMediaSource.prepareSource(caller, PlayerId.UNSET, bandwidthMeter);
    preloadMediaSource.releaseSource(caller);
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockPreloadControl, times(1)).onUsedByPlayer(eq(preloadMediaSource));
    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
  }

  @Test
  public void releasePreloadMediaSource_immediatelyAfterPreload_cancelsPreload() {
    PreloadMediaSource source = createPreloadMediaSourceFactory().createMediaSource(mediaItem);

    source.preload(/* startPositionUs= */ 0L);
    source.releasePreloadMediaSource();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(eq(source));
    verify(mockPreloadControl, never()).onTracksSelected(eq(source));
  }

  @Test
  public void stop_beforeSourceInfoRefreshed_suppressesOnSourcePrepared() {
    FakeMediaSource fakeMediaSource = new FakeMediaSource(/* timeline= */ null);
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    fakeMediaSource.setNewSourceInfo(new FakeTimeline());
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockPreloadControl, never()).onSourcePrepared(eq(preloadMediaSource));
  }

  @Test
  public void preload_afterStopBeforeSourceInfoRefreshed_notifiesOnSourcePrepared() {
    FakeMediaSource fakeMediaSource = new FakeMediaSource(/* timeline= */ null);
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    fakeMediaSource.setNewSourceInfo(new FakeTimeline());
    shadowOf(Looper.getMainLooper()).idle();

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
  }

  @Test
  public void preload_afterStopDuringLoading_reusesPeriodAndCompletes() {
    AtomicInteger createPeriodCount = new AtomicInteger();
    AtomicBoolean allowContinueLoading = new AtomicBoolean(false);
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource() {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            createPeriodCount.incrementAndGet();
            return super.createMediaPeriod(
                id,
                trackGroupArray,
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                transferListener);
          }
        };
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(Parameters parameters) {
            return allowContinueLoading.get();
          }
        };
    preloadMediaSource =
        createPreloadMediaSourceFactory(
                new FakeTrackSelector(), customLoadControl, Util.getCurrentOrMainLooper())
            .createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    allowContinueLoading.set(true);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(createPeriodCount.get()).isEqualTo(1);
    verify(mockPreloadControl, times(2)).onTracksSelected(eq(preloadMediaSource));
    verify(mockPreloadControl).onLoadedToTheEndOfSource(eq(preloadMediaSource));
  }

  @Test
  public void preload_calledTwiceBeforeRunning_coalescesToLatestPosition() {
    List<Long> createdStartPositionsUs = new ArrayList<>();
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource() {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            createdStartPositionsUs.add(startPositionUs);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(fakeMediaSource);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    preloadMediaSource.preload(/* startPositionUs= */ 1_000L);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(createdStartPositionsUs)
        .containsExactly(
            FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                + 1_000L);
    verify(mockPreloadControl, times(1)).onSourcePrepared(eq(preloadMediaSource));
    verify(mockPreloadControl, times(1)).onTracksSelected(eq(preloadMediaSource));
  }

  @Test
  public void preload_immediatelyAfterStopFromAnotherThread_startsPreloading() {
    HandlerThread preloadThread = new HandlerThread("preload");
    preloadThread.start();
    try {
      shadowOf(preloadThread.getLooper()).pause();
      preloadMediaSource =
          createPreloadMediaSourceFactory(preloadThread.getLooper()).createMediaSource(mediaItem);

      preloadMediaSource.stop();
      preloadMediaSource.preload(/* startPositionUs= */ 0L);
      shadowOf(preloadThread.getLooper()).unPause();
      shadowOf(preloadThread.getLooper()).idle();

      verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
      verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    } finally {
      releaseAndQuitPreloadThread(preloadThread);
    }
  }

  @Test
  public void onContinueLoadingRequested_queuedBeforeOnPrepared_selectsTracksFirst() {
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource() {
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
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public synchronized void prepare(Callback callback, long positionUs) {
                callback.onContinueLoadingRequested(this);
                super.prepare(callback, positionUs);
              }
            };
          }
        };
    preloadMediaSource = createPreloadMediaSourceFactory().createMediaSource(fakeMediaSource);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();

    InOrder inOrder = inOrder(mockPreloadControl);
    inOrder.verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    inOrder.verify(mockPreloadControl).onTracksSelected(eq(preloadMediaSource));
    inOrder.verify(mockPreloadControl).onLoadedToTheEndOfSource(eq(preloadMediaSource));
  }

  @Test
  public void onContinueLoadingRequested_twoQueuedWhileBlocked_callsUnableToContinueOnce() {
    HandlerWrapper preloadHandler =
        SystemClock.DEFAULT.createHandler(Looper.getMainLooper(), /* callback= */ null);
    AtomicBoolean allowContinueLoading = new AtomicBoolean(true);
    AtomicInteger blockedContinueLoadingChecks = new AtomicInteger();
    AtomicReference<MediaPeriod> wrappedPeriodRef = new AtomicReference<>();
    AtomicReference<MediaPeriod.Callback> periodCallbackRef = new AtomicReference<>();
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource(new FakeTimeline(), VIDEO_FORMAT) {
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
                /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public synchronized void prepare(Callback callback, long positionUs) {
                wrappedPeriodRef.set(this);
                periodCallbackRef.set(callback);
                super.prepare(callback, positionUs);
              }

              @Override
              public long getBufferedPositionUs() {
                return FakeTimeline.TimelineWindowDefinition
                    .DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US;
              }
            };
          }
        };
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(Parameters parameters) {
            if (!allowContinueLoading.get()) {
              blockedContinueLoadingChecks.incrementAndGet();
              return false;
            }
            return true;
          }
        };
    preloadMediaSource =
        createPreloadMediaSourceFactory(
                new FakeTrackSelector(), customLoadControl, Looper.getMainLooper())
            .createMediaSource(fakeMediaSource);
    when(mockPreloadControl.onLoadingUnableToContinue(eq(preloadMediaSource)))
        .thenAnswer(invocation -> {
          preloadHandler.post(() -> allowContinueLoading.set(true));
          return true;
        });
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    allowContinueLoading.set(false);
    MediaPeriod.Callback periodCallback = checkNotNull(periodCallbackRef.get());
    MediaPeriod wrappedPeriod = checkNotNull(wrappedPeriodRef.get());

    periodCallback.onContinueLoadingRequested(wrappedPeriod);
    periodCallback.onContinueLoadingRequested(wrappedPeriod);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(blockedContinueLoadingChecks.get()).isEqualTo(2);
    verify(mockPreloadControl, times(1)).onLoadingUnableToContinue(eq(preloadMediaSource));
  }

  @Test
  public void preload_afterStopWhenLoadedToEnd_completesWithoutLoading() {
    AtomicInteger continueLoadingCount =
        preloadAfterStopWithBufferedPosition(
            /* postStopBufferedPositionUs= */ C.TIME_END_OF_SOURCE);

    assertThat(continueLoadingCount.get()).isEqualTo(1);
    verify(mockPreloadControl).onLoadedToTheEndOfSource(eq(preloadMediaSource));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(any());
  }

  @Test
  public void preload_afterStopWhenTargetBuffered_completesWithoutLoading() {
    long windowOffsetUs =
        FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US;
    when(mockPreloadControl.onContinueLoadingRequested(any(), anyLong()))
        .thenAnswer(invocation -> (long) invocation.getArgument(1) < TARGET_PRELOAD_DURATION_US);

    AtomicInteger continueLoadingCount =
        preloadAfterStopWithBufferedPosition(windowOffsetUs + TARGET_PRELOAD_DURATION_US);

    assertThat(continueLoadingCount.get()).isEqualTo(1);
    verify(mockPreloadControl)
        .onContinueLoadingRequested(eq(preloadMediaSource), eq((long) TARGET_PRELOAD_DURATION_US));
    verify(mockPreloadControl, never()).onLoadingUnableToContinue(any());
    verify(mockPreloadControl, never()).onLoadedToTheEndOfSource(any());
  }

  @Test
  public void releaseSourceByAllExternalCallers_preloadNotCalledBefore_releaseInternalSource() {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline(1));
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          when(mockMediaSource.createPeriod(any(), any(), anyLong()))
              .thenReturn(mock(MediaPeriod.class));
          return mockMediaSource;
        });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    AtomicBoolean externalCallerSourceInfoRefreshedCalled = new AtomicBoolean();
    MediaSource.MediaSourceCaller externalCaller =
        (source, timeline) -> externalCallerSourceInfoRefreshedCalled.set(true);
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    preloadMediaSource.releaseSource(externalCaller);
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(loadControl, never()).onReleased(PlayerId.PRELOAD);
    verify(mockPreloadControl, never()).onSourcePrepared(any());
    assertThat(externalCallerSourceInfoRefreshedCalled.get()).isTrue();
    MediaSource internalSource = internalSourceReference.get();
    assertThat(internalSource).isNotNull();
    verify(internalSource).releaseSource(any());
  }

  @Test
  public void releaseSourceByAllExternalCallers_stillPreloading_notReleaseInternalSource() {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline(1));
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          when(mockMediaSource.createPeriod(any(), any(), anyLong()))
              .thenReturn(mock(MediaPeriod.class));
          return mockMediaSource;
        });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    MediaSource.MediaSourceCaller externalCaller = mock(MediaSource.MediaSourceCaller.class);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    preloadMediaSource.releaseSource(externalCaller);

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(loadControl, never()).onReleased(PlayerId.PRELOAD);
    verify(externalCaller).onSourceInfoRefreshed(eq(preloadMediaSource), any());
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    MediaSource internalSource = internalSourceReference.get();
    assertThat(internalSource).isNotNull();
    verify(internalSource, never()).releaseSource(any());
  }

  @Test
  public void
      releaseSourceNotByAllExternalCallers_preloadNotCalledBefore_notReleaseInternalSource() {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline(1));
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          when(mockMediaSource.createPeriod(any(), any(), anyLong()))
              .thenReturn(mock(MediaPeriod.class));
          return mockMediaSource;
        });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    AtomicBoolean externalCaller1SourceInfoRefreshedCalled = new AtomicBoolean();
    AtomicBoolean externalCaller2SourceInfoRefreshedCalled = new AtomicBoolean();
    MediaSource.MediaSourceCaller externalCaller1 =
        (source, timeline) -> externalCaller1SourceInfoRefreshedCalled.set(true);
    MediaSource.MediaSourceCaller externalCaller2 =
        (source, timeline) -> externalCaller2SourceInfoRefreshedCalled.set(true);
    preloadMediaSource.prepareSource(externalCaller1, PlayerId.UNSET, bandwidthMeter);
    preloadMediaSource.prepareSource(externalCaller2, PlayerId.UNSET, bandwidthMeter);
    // Only releaseSource by externalCaller1.
    preloadMediaSource.releaseSource(externalCaller1);

    verify(loadControl, never()).onPrepared(PlayerId.PRELOAD);
    verify(loadControl, never()).onReleased(PlayerId.PRELOAD);
    assertThat(externalCaller1SourceInfoRefreshedCalled.get()).isTrue();
    assertThat(externalCaller2SourceInfoRefreshedCalled.get()).isTrue();
    MediaSource internalSource = internalSourceReference.get();
    assertThat(internalSource).isNotNull();
    verify(internalSource, never()).releaseSource(any());
  }

  @Test
  public void releasePreloadMediaSource_notUsedByExternalCallers_releaseInternalSource() {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline(1));
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          when(mockMediaSource.createPeriod(any(), any(), anyLong()))
              .thenReturn(mock(MediaPeriod.class));
          return mockMediaSource;
        });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.releasePreloadMediaSource();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(loadControl).onReleased(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    MediaSource internalSource = internalSourceReference.get();
    assertThat(internalSource).isNotNull();
    verify(internalSource).releaseSource(any());
  }

  @Test
  public void releasePreloadMediaSource_stillUsedByExternalCallers_releaseInternalSource() {
    AtomicReference<MediaSource> internalSourceReference = new AtomicReference<>();
    MediaSource.Factory mockMediaSourceFactory = mock(MediaSource.Factory.class);
    when(mockMediaSourceFactory.createMediaSource(any()))
        .thenAnswer(invocation -> {
          MediaSource mockMediaSource = mock(MediaSource.class);
          internalSourceReference.set(mockMediaSource);
          doAnswer(prepareSourceInvocation -> {
                MediaSource.MediaSourceCaller caller = prepareSourceInvocation.getArgument(0);
                caller.onSourceInfoRefreshed(mockMediaSource, new FakeTimeline(1));
                return null;
              })
              .when(mockMediaSource)
              .prepareSource(any(), any(), any(BandwidthMeter.class));
          when(mockMediaSource.createPeriod(any(), any(), anyLong()))
              .thenReturn(mock(MediaPeriod.class));
          return mockMediaSource;
        });
    TrackSelector trackSelector = new FakeTrackSelector();
    trackSelector.init(unused -> {}, bandwidthMeter);
    PreloadMediaSource.Factory preloadMediaSourceFactory =
        new PreloadMediaSource.Factory(
            mockMediaSourceFactory,
            mockPreloadControl,
            trackSelector,
            bandwidthMeter,
            getRendererCapabilities(renderersFactory),
            loadControl,
            Util.getCurrentOrMainLooper());
    preloadMediaSource = preloadMediaSourceFactory.createMediaSource(mediaItem);
    MediaSource.MediaSourceCaller externalCaller = mock(MediaSource.MediaSourceCaller.class);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.prepareSource(externalCaller, PlayerId.UNSET, bandwidthMeter);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.releasePreloadMediaSource();
    shadowOf(Looper.getMainLooper()).idle();

    verify(loadControl).onPrepared(PlayerId.PRELOAD);
    verify(loadControl).onReleased(PlayerId.PRELOAD);
    verify(mockPreloadControl).onSourcePrepared(eq(preloadMediaSource));
    verify(externalCaller).onSourceInfoRefreshed(eq(preloadMediaSource), any());
    MediaSource internalSource = internalSourceReference.get();
    assertThat(internalSource).isNotNull();
    verify(internalSource, times(0)).releaseSource(any());
  }

  private PreloadMediaSource.Factory createPreloadMediaSourceFactory() {
    return createPreloadMediaSourceFactory(Util.getCurrentOrMainLooper());
  }

  private PreloadMediaSource.Factory createPreloadMediaSourceFactory(Looper preloadLooper) {
    return createPreloadMediaSourceFactory(new FakeTrackSelector(), loadControl, preloadLooper);
  }

  private PreloadMediaSource.Factory createPreloadMediaSourceFactory(
      TrackSelector trackSelector, LoadControl loadControl, Looper preloadLooper) {
    trackSelector.init(unused -> {}, bandwidthMeter);
    return new PreloadMediaSource.Factory(
        new FakeMediaSourceFactory(),
        mockPreloadControl,
        trackSelector,
        bandwidthMeter,
        getRendererCapabilities(renderersFactory),
        loadControl,
        preloadLooper);
  }

  private void releaseAndQuitPreloadThread(HandlerThread preloadThread) {
    shadowOf(preloadThread.getLooper()).unPause();
    if (preloadMediaSource != null) {
      preloadMediaSource.releasePreloadMediaSource();
      shadowOf(preloadThread.getLooper()).idle();
      preloadMediaSource = null;
    }
    preloadThread.quit();
  }

  private AtomicInteger preloadAfterStopWithBufferedPosition(long postStopBufferedPositionUs) {
    AtomicLong bufferedPositionUs =
        new AtomicLong(
            FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US);
    AtomicInteger continueLoadingCount = new AtomicInteger();
    AtomicBoolean allowContinueLoading = new AtomicBoolean(true);
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource(new FakeTimeline(), VIDEO_FORMAT) {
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
                /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public long getBufferedPositionUs() {
                return bufferedPositionUs.get();
              }

              @Override
              public boolean continueLoading(LoadingInfo loadingInfo) {
                continueLoadingCount.incrementAndGet();
                return true;
              }
            };
          }
        };
    LoadControl customLoadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(Parameters parameters) {
            return allowContinueLoading.get();
          }
        };
    preloadMediaSource =
        createPreloadMediaSourceFactory(
                new FakeTrackSelector(), customLoadControl, Util.getCurrentOrMainLooper())
            .createMediaSource(fakeMediaSource);
    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    preloadMediaSource.stop();
    shadowOf(Looper.getMainLooper()).idle();
    bufferedPositionUs.set(postStopBufferedPositionUs);
    allowContinueLoading.set(false);

    preloadMediaSource.preload(/* startPositionUs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    return continueLoadingCount;
  }

  private static RendererCapabilities[] getRendererCapabilities(RenderersFactory renderersFactory) {
    Renderer[] renderers =
        renderersFactory.createRenderers(
            Util.createHandlerForCurrentLooper(),
            mock(VideoRendererEventListener.class),
            mock(AudioRendererEventListener.class),
            mock(TextOutput.class),
            mock(MetadataOutput.class));
    RendererCapabilities[] rendererCapabilities = new RendererCapabilities[renderers.length];
    for (int i = 0; i < renderers.length; i++) {
      rendererCapabilities[i] = renderers[i].getCapabilities();
    }
    return rendererCapabilities;
  }

  private static final class RecordingFakeMediaSource extends FakeMediaSource {

    public final AtomicBoolean periodReleased = new AtomicBoolean();
    public final AtomicReference<MediaPeriod.@Nullable Callback> capturedCallback =
        new AtomicReference<>();
    public final AtomicReference<@Nullable FakeMediaPeriod> mediaPeriod = new AtomicReference<>();
    public volatile @Nullable IOException streamError;

    private RecordingFakeMediaSource() {
      super(new FakeTimeline(), VIDEO_FORMAT);
    }

    @Override
    protected MediaPeriod createMediaPeriod(
        MediaPeriodId id,
        TrackGroupArray trackGroupArray,
        Allocator allocator,
        MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
        DrmSessionManager drmSessionManager,
        DrmSessionEventListener.EventDispatcher drmEventDispatcher,
        @Nullable TransferListener transferListener) {
      FakeMediaPeriod fakeMediaPeriod =
          new FakeMediaPeriod(
              trackGroupArray,
              allocator,
              /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
              mediaSourceEventDispatcher,
              drmSessionManager,
              drmEventDispatcher,
              /* deferOnPrepared= */ false) {
            @Override
            public synchronized void prepare(Callback callback, long positionUs) {
              capturedCallback.set(callback);
              super.prepare(callback, positionUs);
            }

            @Override
            protected FakeSampleStream createSampleStream(
                Allocator allocator,
                MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                DrmSessionManager drmSessionManager,
                DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                Format initialFormat,
                List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
              return new FakeSampleStream(
                  allocator,
                  mediaSourceEventDispatcher,
                  drmSessionManager,
                  drmEventDispatcher,
                  initialFormat,
                  fakeSampleStreamItems) {
                @Override
                public void maybeThrowError() throws IOException {
                  IOException error = streamError;
                  if (error != null) {
                    throw error;
                  }
                  super.maybeThrowError();
                }
              };
            }

            @Override
            public void release() {
              super.release();
              periodReleased.set(true);
            }
          };
      mediaPeriod.set(fakeMediaPeriod);
      return fakeMediaPeriod;
    }
  }

  private static final class DeferredPrepareFakeMediaSource extends FakeMediaSource {

    public final AtomicInteger createPeriodCount = new AtomicInteger();
    public final AtomicBoolean periodReleased = new AtomicBoolean();
    public final AtomicBoolean continueLoadingCalled = new AtomicBoolean();
    public volatile @Nullable IOException prepareError;

    @Override
    protected MediaPeriod createMediaPeriod(
        MediaPeriodId id,
        TrackGroupArray trackGroupArray,
        Allocator allocator,
        MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
        DrmSessionManager drmSessionManager,
        DrmSessionEventListener.EventDispatcher drmEventDispatcher,
        @Nullable TransferListener transferListener) {
      createPeriodCount.incrementAndGet();
      return new FakeMediaPeriod(
          trackGroupArray,
          allocator,
          FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
          mediaSourceEventDispatcher,
          drmSessionManager,
          drmEventDispatcher,
          /* deferOnPrepared= */ true) {
        @Override
        public boolean continueLoading(LoadingInfo loadingInfo) {
          continueLoadingCalled.set(true);
          setPreparationComplete();
          return true;
        }

        @Override
        public void maybeThrowPrepareError() throws IOException {
          IOException error = prepareError;
          if (error != null) {
            throw error;
          }
          super.maybeThrowPrepareError();
        }

        @Override
        public void release() {
          super.release();
          periodReleased.set(true);
        }
      };
    }
  }
}
