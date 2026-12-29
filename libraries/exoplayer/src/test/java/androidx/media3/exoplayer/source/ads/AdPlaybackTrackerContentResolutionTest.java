/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.exoplayer.source.ads;

import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.ADS_ID;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createAdsMediaSource;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createContentMediaItem;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createDefaultAdMediaSourceFactory;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createVodContentTimeline;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.Futures.immediateFailedFuture;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.net.Uri;
import android.os.HandlerThread;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.datasource.DataSpec;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

/**
 * Unit tests for {@link AdsLoader} and {@link AdPlaybackTracker} content {@link MediaItem}
 * resolution.
 */
@RunWith(AndroidJUnit4.class)
public final class AdPlaybackTrackerContentResolutionTest {

  private static final Uri SGAI_URI = Uri.parse("sgai://dai.google.com/live?format=hls&assetKey=k");

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  @Mock private AdPlaybackTracker.SdkBridge mockSdkBridge;

  private AdViewProvider adViewProvider;
  private AdPlaybackTracker adPlaybackTracker;
  private @Nullable AdPlaybackTracker standaloneTracker;

  @Before
  public void setUp() {
    adViewProvider = () -> null;
    adPlaybackTracker = new AdPlaybackTracker(mockSdkBridge);
  }

  @After
  public void tearDown() {
    if (standaloneTracker != null) {
      standaloneTracker.release();
    }
    adPlaybackTracker.release();
  }

  @Test
  public void resolveContentMediaItem_noOverrides_returnsOriginalMediaItem() throws Exception {
    AdsLoader defaultAdsLoader = createMinimalAdsLoader();
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            createVodContentTimeline(),
            createDefaultAdMediaSourceFactory(),
            defaultAdsLoader,
            adViewProvider,
            ADS_ID);

    ListenableFuture<MediaItem> future =
        defaultAdsLoader.resolveContentMediaItem(
            adsMediaSource, originalMediaItem, ADS_ID, adViewProvider);

    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isSameInstanceAs(originalMediaItem);
  }

  @Test
  public void resolveContentMediaItem_defaultBridge_returnsOriginalMediaItem() throws Exception {
    standaloneTracker = new AdPlaybackTracker(new AdPlaybackTracker.SdkBridge() {});
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);

    ListenableFuture<MediaItem> future =
        standaloneTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isSameInstanceAs(originalMediaItem);
  }

  @Test
  public void resolveContentMediaItem_withSdkBridge_delegatesToBridge() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    SettableFuture<MediaItem> bridgeFuture = SettableFuture.create();
    when(mockSdkBridge.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider))
        .thenReturn(bridgeFuture);

    ListenableFuture<MediaItem> returnedFuture =
        adPlaybackTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    assertThat(returnedFuture).isSameInstanceAs(bridgeFuture);
    verify(mockSdkBridge).resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void resolveContentMediaItem_canceled_propagatesToBridgeFuture() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    SettableFuture<MediaItem> bridgeFuture = SettableFuture.create();
    AtomicBoolean cancellationListenerNotified = new AtomicBoolean();
    bridgeFuture.addListener(
        () -> cancellationListenerNotified.set(bridgeFuture.isCancelled()), directExecutor());
    standaloneTracker =
        new AdPlaybackTracker(
            new AdPlaybackTracker.SdkBridge() {
              @Override
              public ListenableFuture<MediaItem> resolveContentMediaItem(
                  Object adsId, MediaItem mediaItem, AdViewProvider viewProvider) {
                return bridgeFuture;
              }
            });
    ListenableFuture<MediaItem> future =
        standaloneTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    boolean canceled = future.cancel(/* mayInterruptIfRunning= */ true);

    assertThat(canceled).isTrue();
    assertThat(future.isCancelled()).isTrue();
    assertThat(bridgeFuture.isCancelled()).isTrue();
    assertThat(cancellationListenerNotified.get()).isTrue();
  }

  @Test
  public void resolveContentMediaItem_nullArguments_throwsNullPointerException() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);

    assertThrows(
        NullPointerException.class,
        () ->
            adPlaybackTracker.resolveContentMediaItem(
                /* adsId= */ null, originalMediaItem, adViewProvider));
    assertThrows(
        NullPointerException.class,
        () ->
            adPlaybackTracker.resolveContentMediaItem(
                ADS_ID, /* originalMediaItem= */ null, adViewProvider));
    assertThrows(
        NullPointerException.class,
        () ->
            adPlaybackTracker.resolveContentMediaItem(
                ADS_ID, originalMediaItem, /* adViewProvider= */ null));

    verify(mockSdkBridge, never()).resolveContentMediaItem(any(), any(), any());
  }

  @Test
  public void resolveContentMediaItem_offTrackerLooperThread_throwsIllegalStateException() {
    HandlerThread trackerThread = new HandlerThread("AdPlaybackTrackerContentResolutionTest");
    trackerThread.start();
    try {
      AdPlaybackTracker customLooperTracker =
          new AdPlaybackTracker(mockSdkBridge, trackerThread.getLooper());
      MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);

      IllegalStateException thrown =
          assertThrows(
              IllegalStateException.class,
              () ->
                  customLooperTracker.resolveContentMediaItem(
                      ADS_ID, originalMediaItem, adViewProvider));

      assertThat(thrown)
          .hasMessageThat()
          .contains("Method must be called on the tracker looper thread");
      verify(mockSdkBridge, never()).resolveContentMediaItem(any(), any(), any());
    } finally {
      trackerThread.quit();
    }
  }

  @Test
  public void resolveContentMediaItem_nullBridge_returnsOriginalMediaItem() throws Exception {
    standaloneTracker = new AdPlaybackTracker(/* sdkBridge= */ null);
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);

    ListenableFuture<MediaItem> future =
        standaloneTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isSameInstanceAs(originalMediaItem);
  }

  @Test
  public void resolveContentMediaItem_afterRelease_returnsOriginalMediaItem() throws Exception {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    adPlaybackTracker.release();

    ListenableFuture<MediaItem> future =
        adPlaybackTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isSameInstanceAs(originalMediaItem);
    verify(mockSdkBridge, never()).resolveContentMediaItem(any(), any(), any());
  }

  @Test
  public void resolveContentMediaItem_bridgeReturnsFailedFuture_returnsFailedFuture() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    Exception resolutionError = new IOException("resolution failed");
    ListenableFuture<MediaItem> failedFuture = immediateFailedFuture(resolutionError);
    when(mockSdkBridge.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider))
        .thenReturn(failedFuture);

    ListenableFuture<MediaItem> future =
        adPlaybackTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider);

    assertThat(future).isSameInstanceAs(failedFuture);
    ExecutionException thrown = assertThrows(ExecutionException.class, future::get);
    assertThat(thrown).hasCauseThat().isSameInstanceAs(resolutionError);
  }

  @Test
  public void resolveContentMediaItem_bridgeThrows_propagatesException() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    RuntimeException bridgeException = new IllegalStateException("bridge failure");
    when(mockSdkBridge.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider))
        .thenThrow(bridgeException);

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                adPlaybackTracker.resolveContentMediaItem(
                    ADS_ID, originalMediaItem, adViewProvider));

    assertThat(thrown).isSameInstanceAs(bridgeException);
  }

  @Test
  public void resolveContentMediaItem_bridgeReturnsNull_throwsNullPointerException() {
    MediaItem originalMediaItem = createSgaiMediaItem(ADS_ID);
    when(mockSdkBridge.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider))
        .thenReturn(null);

    assertThrows(
        NullPointerException.class,
        () -> adPlaybackTracker.resolveContentMediaItem(ADS_ID, originalMediaItem, adViewProvider));
  }

  private static MediaItem createSgaiMediaItem(Object adsId) {
    return createContentMediaItem(adsId).buildUpon().setUri(SGAI_URI).build();
  }

  private static AdsLoader createMinimalAdsLoader() {
    return new AdsLoader() {
      @Override
      public void setPlayer(@Nullable Player player) {}

      @Override
      public void release() {}

      @Override
      public void setSupportedContentTypes(int... contentTypes) {}

      @Override
      public void start(
          AdsMediaSource adsMediaSource,
          DataSpec adTagDataSpec,
          Object adsId,
          AdViewProvider adViewProvider,
          EventListener eventListener) {}

      @Override
      public void stop(AdsMediaSource adsMediaSource, EventListener eventListener) {}

      @Override
      public void handlePrepareComplete(
          AdsMediaSource adsMediaSource, int adGroupIndex, int adIndexInAdGroup) {}

      @Override
      public void handlePrepareError(
          AdsMediaSource adsMediaSource,
          int adGroupIndex,
          int adIndexInAdGroup,
          IOException exception) {}
    };
  }
}
