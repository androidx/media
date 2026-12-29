/*
 * Copyright 2020 The Android Open Source Project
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

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.ImmutableList.toImmutableList;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.Uri;
import android.os.Looper;
import android.util.Pair;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MaskingMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSource.MediaSourceCaller;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.ads.AdsLoader.EventListener;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.test.utils.FakeAdsLoader;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMediaSourceFactory;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.TestUtil;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

/** Unit tests for {@link AdsMediaSource}. */
@RunWith(AndroidJUnit4.class)
public final class AdsMediaSourceTest {

  private static final long PREROLL_AD_DURATION_US = 10 * C.MICROS_PER_SECOND;
  private static final Timeline PREROLL_AD_TIMELINE =
      new SinglePeriodTimeline(
          PREROLL_AD_DURATION_US,
          /* isSeekable= */ true,
          /* isDynamic= */ false,
          /* useLiveConfiguration= */ false,
          /* manifest= */ null,
          MediaItem.fromUri(Uri.parse("https://google.com/empty")));
  private static final Object PREROLL_AD_PERIOD_UID =
      PREROLL_AD_TIMELINE.getUidOfPeriod(/* periodIndex= */ 0);

  private static final long CONTENT_DURATION_US = 30 * C.MICROS_PER_SECOND;
  private static final Timeline CONTENT_TIMELINE =
      new SinglePeriodTimeline(
          CONTENT_DURATION_US,
          /* isSeekable= */ true,
          /* isDynamic= */ false,
          /* useLiveConfiguration= */ false,
          /* manifest= */ null,
          FakeMediaSource.FAKE_MEDIA_ITEM);
  private static final Timeline PLACEHOLDER_CONTENT_TIMELINE =
      new MaskingMediaSource.PlaceholderTimeline(FakeMediaSource.FAKE_MEDIA_ITEM);
  private static final Object CONTENT_PERIOD_UID =
      CONTENT_TIMELINE.getUidOfPeriod(/* periodIndex= */ 0);

  private static final AdPlaybackState PREROLL_AD_PLAYBACK_STATE =
      new AdPlaybackState(/* adsId= */ new Object(), /* adGroupTimesUs...= */ 0)
          .withContentDurationUs(CONTENT_DURATION_US)
          .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
          .withAvailableAdMediaItem(
              /* adGroupIndex= */ 0,
              /* adIndexInAdGroup= */ 0,
              MediaItem.fromUri("https://google.com/ad"))
          .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
          .withAdResumePositionUs(/* adResumePositionUs= */ 0);

  private static final DataSpec TEST_ADS_DATA_SPEC = new DataSpec(Uri.EMPTY);
  private static final Object TEST_ADS_ID = new Object();
  private static final long TIMEOUT_MS = 5_000L;

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  private FakeMediaSource contentMediaSource;
  private FakeMediaSource prerollAdMediaSource;
  @Mock private MediaSourceCaller mockMediaSourceCaller;
  private AdsMediaSource adsMediaSource;
  private EventListener adsLoaderEventListener;

  @Before
  public void setUp() {
    // Set up content and ad media sources, passing a null timeline so tests can simulate setting it
    // later.
    contentMediaSource = new FakeMediaSource(/* timeline= */ null);
    prerollAdMediaSource = new FakeMediaSource(/* timeline= */ null);
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class)))
        .thenReturn(prerollAdMediaSource);

    // Prepare the AdsMediaSource and capture its ads loader listener.
    AdsLoader mockAdsLoader = mock(AdsLoader.class);
    AdViewProvider mockAdViewProvider = mock(AdViewProvider.class);
    ArgumentCaptor<EventListener> eventListenerArgumentCaptor =
        ArgumentCaptor.forClass(AdsLoader.EventListener.class);
    adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            mockAdsLoader,
            mockAdViewProvider,
            /* useLazyContentSourcePreparation= */ true,
            /* useAdMediaSourceClipping= */ false);
    adsMediaSource.prepareSource(mockMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockAdsLoader)
        .start(
            eq(adsMediaSource),
            eq(TEST_ADS_DATA_SPEC),
            eq(TEST_ADS_ID),
            eq(mockAdViewProvider),
            eventListenerArgumentCaptor.capture());
    adsLoaderEventListener = eventListenerArgumentCaptor.getValue();
  }

  private void setAdPlaybackState(AdPlaybackState adPlaybackState) {
    adsLoaderEventListener.onAdPlaybackState(adPlaybackState);
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void createPeriod_forPreroll_preparesChildAdMediaSourceAndRefreshesSourceInfo() {
    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    // This should be unused if we only create the preroll period.
    contentMediaSource.setNewSourceInfo(CONTENT_TIMELINE);
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            CONTENT_PERIOD_UID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(prerollAdMediaSource.isPrepared()).isTrue();
    verify(mockMediaSourceCaller)
        .onSourceInfoRefreshed(
            adsMediaSource,
            new AdTimeline(PLACEHOLDER_CONTENT_TIMELINE, PREROLL_AD_PLAYBACK_STATE));
  }

  @Test
  public void
      createPeriod_forPreroll_preparesChildAdMediaSourceAndRefreshesSourceInfoWithAdMediaSourceInfo() {
    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    // This should be unused if we only create the preroll period.
    contentMediaSource.setNewSourceInfo(CONTENT_TIMELINE);
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            CONTENT_PERIOD_UID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);
    prerollAdMediaSource.setNewSourceInfo(PREROLL_AD_TIMELINE);
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockMediaSourceCaller)
        .onSourceInfoRefreshed(
            adsMediaSource,
            new AdTimeline(
                PLACEHOLDER_CONTENT_TIMELINE,
                PREROLL_AD_PLAYBACK_STATE.withAdDurationsUs(
                    new long[][] {{PREROLL_AD_DURATION_US}})));
  }

  @Test
  public void createPeriod_forPreroll_createsChildPrerollAdMediaPeriod() {
    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            CONTENT_PERIOD_UID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);
    prerollAdMediaSource.setNewSourceInfo(PREROLL_AD_TIMELINE);
    shadowOf(Looper.getMainLooper()).idle();

    prerollAdMediaSource.assertMediaPeriodCreated(
        new MediaPeriodId(PREROLL_AD_PERIOD_UID, /* windowSequenceNumber= */ 0));
  }

  @Test
  public void createPeriod_forContent_createsChildContentMediaPeriodAndLoadsContentTimeline() {
    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    contentMediaSource.setNewSourceInfo(CONTENT_TIMELINE);
    shadowOf(Looper.getMainLooper()).idle();
    adsMediaSource.createPeriod(
        new MediaPeriodId(CONTENT_PERIOD_UID, /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);

    shadowOf(Looper.getMainLooper()).idle();
    contentMediaSource.assertMediaPeriodCreated(
        new MediaPeriodId(CONTENT_PERIOD_UID, /* windowSequenceNumber= */ 0));
    ArgumentCaptor<Timeline> adsTimelineCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(2))
        .onSourceInfoRefreshed(eq(adsMediaSource), adsTimelineCaptor.capture());
    TestUtil.timelinesAreSame(
        adsTimelineCaptor.getValue(), new AdTimeline(CONTENT_TIMELINE, PREROLL_AD_PLAYBACK_STATE));
  }

  @Test
  public void releasePeriod_releasesChildMediaPeriodsAndSources() {
    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    contentMediaSource.setNewSourceInfo(CONTENT_TIMELINE);
    MediaPeriod prerollAdMediaPeriod =
        adsMediaSource.createPeriod(
            new MediaPeriodId(
                CONTENT_PERIOD_UID,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0),
            mock(Allocator.class),
            /* startPositionUs= */ 0);
    prerollAdMediaSource.setNewSourceInfo(PREROLL_AD_TIMELINE);
    shadowOf(Looper.getMainLooper()).idle();
    MediaPeriod contentMediaPeriod =
        adsMediaSource.createPeriod(
            new MediaPeriodId(CONTENT_PERIOD_UID, /* windowSequenceNumber= */ 0),
            mock(Allocator.class),
            /* startPositionUs= */ 0);
    adsMediaSource.releasePeriod(prerollAdMediaPeriod);

    prerollAdMediaSource.assertReleased();

    adsMediaSource.releasePeriod(contentMediaPeriod);
    adsMediaSource.releaseSource(mockMediaSourceCaller);
    shadowOf(Looper.getMainLooper()).idle();
    prerollAdMediaSource.assertReleased();
    contentMediaSource.assertReleased();
  }

  @Test
  public void canUpdateMediaItem_withIrrelevantFieldsChanged_returnsTrue() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.uri")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.parse("http://ad.tag.test")).build())
            .build();
    MediaItem updatedMediaItem =
        TestUtil.buildFullyCustomizedMediaItem()
            .buildUpon()
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.parse("http://ad.tag.test")).build())
            .build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_withChangedAdsConfiguration_returnsFalse() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.uri")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.parse("http://ad.tag.test")).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.uri")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.parse("http://other.tag.test")).build())
            .build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void updateMediaItem_createsTimelineWithUpdatedItem() throws Exception {
    MediaItem initialMediaItem = new MediaItem.Builder().setUri("http://test.test").build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setUri("http://test2.test").build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();

    mediaSource.updateMediaItem(updatedMediaItem);
    mediaSource.prepareSource(
        (source, timeline) -> timelineReference.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> timelineReference.get() != null);

    assertThat(
            timelineReference
                .get()
                .getWindow(/* windowIndex= */ 0, new Timeline.Window())
                .mediaItem)
        .isEqualTo(updatedMediaItem);
  }

  @Test
  public void updateMediaItem_lazyContentBeforePrepare_preservesItemOnAdState() {
    FakeMediaSource contentSource = new FakeMediaSource(/* timeline= */ null);
    contentSource.setCanUpdateMediaItems(true);
    AtomicReference<EventListener> eventListenerRef = new AtomicReference<>();
    AdsMediaSource source =
        new AdsMediaSource(
            contentSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext()),
            new NoOpAdsLoader() {
              @Override
              public void start(
                  AdsMediaSource adsMediaSource,
                  DataSpec adTagDataSpec,
                  Object adsId,
                  AdViewProvider adViewProvider,
                  EventListener eventListener) {
                eventListenerRef.set(eventListener);
              }
            },
            /* adViewProvider= */ () -> null,
            /* useLazyContentSourcePreparation= */ true,
            /* useAdMediaSourceClipping= */ false);
    AtomicReference<Timeline> timelineRef = new AtomicReference<>();
    MediaSourceCaller caller = (mediaSource, timeline) -> timelineRef.set(timeline);
    source.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    MediaItem updatedItem =
        new MediaItem.Builder().setUri("https://test.test").setTag("updatedTag").build();

    source.updateMediaItem(updatedItem);
    eventListenerRef.get().onAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    shadowOf(Looper.getMainLooper()).idle();

    Timeline.Window window =
        checkNotNull(timelineRef.get()).getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(source.getMediaItem()).isEqualTo(updatedItem);
    assertThat(window.mediaItem).isEqualTo(updatedItem);
    source.releaseSource(caller);
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void updateMediaItem_afterContentLoaded_preservesLatestItemOnAdState() {
    FakeMediaSource contentSource = new FakeMediaSource(CONTENT_TIMELINE);
    contentSource.setCanUpdateMediaItems(true);
    AtomicReference<EventListener> eventListenerRef = new AtomicReference<>();
    AdsMediaSource source =
        new AdsMediaSource(
            contentSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext()),
            new NoOpAdsLoader() {
              @Override
              public void start(
                  AdsMediaSource adsMediaSource,
                  DataSpec adTagDataSpec,
                  Object adsId,
                  AdViewProvider adViewProvider,
                  EventListener eventListener) {
                eventListenerRef.set(eventListener);
              }
            },
            /* adViewProvider= */ () -> null,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ false);
    AtomicReference<Timeline> timelineRef = new AtomicReference<>();
    MediaSourceCaller caller = (mediaSource, timeline) -> timelineRef.set(timeline);
    source.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    eventListenerRef.get().onAdPlaybackState(new AdPlaybackState(TEST_ADS_ID));
    shadowOf(Looper.getMainLooper()).idle();
    timelineRef.set(null);
    MediaItem updatedItem1 =
        new MediaItem.Builder().setUri("https://test1.test").setTag("updatedTag1").build();
    MediaItem updatedItem2 =
        new MediaItem.Builder().setUri("https://test2.test").setTag("updatedTag2").build();

    source.updateMediaItem(updatedItem1);
    source.updateMediaItem(updatedItem2);
    eventListenerRef.get().onAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);
    shadowOf(Looper.getMainLooper()).idle();

    Timeline.Window window =
        checkNotNull(timelineRef.get()).getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem2);
    source.releaseSource(caller);
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void
      prepare_withPrerollUsingLazyContentSourcePreparationFalse_allExternalTimelinesWithAds()
          throws InterruptedException {
    AtomicBoolean contentMediaPeriodCreated = new AtomicBoolean();
    MediaSource fakeContentMediaSource =
        new FakeMediaSource() {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            contentMediaPeriodCreated.set(true);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    CountDownLatch adSourcePreparedLatch = new CountDownLatch(1);
    AtomicInteger adSourcePreparedCounter = new AtomicInteger();
    List<MediaPeriodId> createdAdMediaPeriodIds = new ArrayList<>();
    MediaSource fakeAdMediaSource =
        new FakeMediaSource() {
          @Override
          public synchronized void prepareSourceInternal(
              @Nullable TransferListener mediaTransferListener) {
            adSourcePreparedLatch.countDown();
            adSourcePreparedCounter.incrementAndGet();
            super.prepareSourceInternal(mediaTransferListener);
          }

          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            createdAdMediaPeriodIds.add(id);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    CountDownLatch contentTimelineChangedCalledLatch = new CountDownLatch(1);
    AtomicReference<EventListener> eventListenerRef = new AtomicReference<>();
    AdsLoader fakeAdsLoader =
        new NoOpAdsLoader() {
          @Override
          public void start(
              AdsMediaSource adsMediaSource,
              DataSpec adTagDataSpec,
              Object adsId,
              AdViewProvider adViewProvider,
              EventListener eventListener) {
            eventListenerRef.set(eventListener);
          }

          @Override
          public boolean handleContentTimelineChanged(
              AdsMediaSource adsMediaSource, Timeline timeline) {
            contentTimelineChangedCalledLatch.countDown();
            return false;
          }
        };
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class)))
        .thenReturn(fakeAdMediaSource);
    // Prepare the AdsMediaSource and capture the event listener the ads loader receives.
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            fakeContentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            fakeAdsLoader,
            mock(AdViewProvider.class),
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ false);
    AtomicInteger mediaSourceCallerCallCounter = new AtomicInteger();
    List<Timeline> externallyReceivedTimelines = new ArrayList<>();
    List<MediaPeriodId> externallyRequestedPeriods = new ArrayList<>();
    MediaSource.MediaSourceCaller fakeMediaSourceCaller =
        (source, timeline) -> {
          // The caller creates a media period at position 0 according to the timeline.
          mediaSourceCallerCallCounter.incrementAndGet();
          externallyReceivedTimelines.add(timeline);
          Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
          Timeline.Period period =
              timeline.getPeriod(
                  window.firstPeriodIndex, new Timeline.Period(), /* setIds= */ true);
          // Search for pre roll ad group if any.
          int adGroupIndex =
              period.adPlaybackState.getAdGroupIndexForPositionUs(
                  window.positionInFirstPeriodUs, period.durationUs);
          MediaPeriodId mediaPeriodId =
              adGroupIndex == C.INDEX_UNSET
                  ? new MediaPeriodId(period.uid, /* windowSequenceNumber= */ 0L)
                  : new MediaPeriodId(
                      123L,
                      /* adGroupIndex= */ adGroupIndex,
                      /* adIndexInAdGroup= */ 0,
                      /* windowSequenceNumber= */ 0L);
          externallyRequestedPeriods.add(mediaPeriodId);
          // Create a media period immediately regardless whether it is the same as before.
          source.createPeriod(mediaPeriodId, mock(Allocator.class), /* startPositionUs= */ 0L);
        };

    // Prepare the source which must not notify the caller with a timeline yet.
    adsMediaSource.prepareSource(fakeMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();

    // Verify ads loader was called with the content timeline to allow populating the ads.
    assertThat(contentTimelineChangedCalledLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    // Verify external caller not yet notified even when content timeline available.
    assertThat(mediaSourceCallerCallCounter.get()).isEqualTo(0);
    // Verify no content media period has been created.
    assertThat(contentMediaPeriodCreated.get()).isFalse();
    // Verify ad source not yet prepared.
    assertThat(adSourcePreparedCounter.get()).isEqualTo(0);

    // Setting the ad playback state allows the outer AdsMediaSource to complete
    // preparation of the AdsMediaSource that makes the external caller create the first period
    // according to the timeline.
    eventListenerRef
        .get()
        .onAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object(), /* adGroupTimesUs...= */ 0)
                .withContentDurationUs(CONTENT_DURATION_US)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    MediaItem.fromUri("https://google.com/ad"))
                .withAdResumePositionUs(/* adResumePositionUs= */ 0)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L));
    shadowOf(Looper.getMainLooper()).idle();

    // Ad source was prepared once.
    assertThat(adSourcePreparedCounter.get()).isEqualTo(1);
    // Verify that no content period was created. Content source prepared only to get the playlist.
    assertThat(contentMediaPeriodCreated.get()).isFalse();
    // Verify the caller got two timeline updates.
    assertThat(mediaSourceCallerCallCounter.get()).isEqualTo(2);
    // Verify whether every externally exposed timeline was augmented with ad data.
    assertThat(externallyRequestedPeriods)
        .containsExactly(
            new MediaPeriodId(
                123L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0L),
            new MediaPeriodId(
                123L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0L))
        .inOrder();
    // Verify the requested media ID in the child ad sources without ad data.
    assertThat(createdAdMediaPeriodIds)
        .containsExactly(
            new MediaPeriodId(
                new Pair<>(0, 0),
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1,
                /* windowSequenceNumber= */ 0L),
            new MediaPeriodId(
                new Pair<>(0, 0),
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1,
                /* windowSequenceNumber= */ 0L))
        .inOrder();
    // Verify all external exposed timelines contained ad data with the duration updated according
    // to the actual duration of the ad sources.
    assertThat(externallyReceivedTimelines).hasSize(2);
    assertThat(
            externallyReceivedTimelines
                .get(0)
                .getPeriod(0, new Timeline.Period())
                .getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(C.TIME_UNSET); // Overridden by AdsMediaSource before the source was prepared.
    assertThat(
            externallyReceivedTimelines
                .get(1)
                .getPeriod(0, new Timeline.Period())
                .getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(133_000_000); // Overridden by AdsMediaSource with the actual source duration.
  }

  @Test
  public void prepare_withPrerollUsingLazyContentSourcePreparationTrue_allExternalTimelinesWithAds()
      throws InterruptedException {
    AtomicBoolean contentMediaPeriodCreated = new AtomicBoolean();
    MediaSource fakeContentMediaSource =
        new FakeMediaSource() {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            contentMediaPeriodCreated.set(true);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    CountDownLatch adSourcePreparedLatch = new CountDownLatch(1);
    AtomicInteger adSourcePreparedCounter = new AtomicInteger();
    List<MediaPeriodId> createdAdMediaPeriodIds = new ArrayList<>();
    MediaSource fakeAdMediaSource =
        new FakeMediaSource() {
          @Override
          public synchronized void prepareSourceInternal(
              @Nullable TransferListener mediaTransferListener) {
            adSourcePreparedLatch.countDown();
            adSourcePreparedCounter.incrementAndGet();
            super.prepareSourceInternal(mediaTransferListener);
          }

          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            createdAdMediaPeriodIds.add(id);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    AtomicInteger contentTimelineChangedCallCount = new AtomicInteger();
    AtomicReference<EventListener> eventListenerRef = new AtomicReference<>();
    AdsLoader fakeAdsLoader =
        new NoOpAdsLoader() {
          @Override
          public void start(
              AdsMediaSource adsMediaSource,
              DataSpec adTagDataSpec,
              Object adsId,
              AdViewProvider adViewProvider,
              EventListener eventListener) {
            eventListenerRef.set(eventListener);
          }

          @Override
          public boolean handleContentTimelineChanged(
              AdsMediaSource adsMediaSource, Timeline timeline) {
            contentTimelineChangedCallCount.incrementAndGet();
            return false;
          }
        };
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class)))
        .thenReturn(fakeAdMediaSource);
    // Prepare the AdsMediaSource and capture the event listener the ads loader receives.
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            fakeContentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            fakeAdsLoader,
            mock(AdViewProvider.class),
            /* useLazyContentSourcePreparation= */ true,
            /* useAdMediaSourceClipping= */ false);
    AtomicInteger mediaSourceCallerCallCounter = new AtomicInteger();
    List<Timeline> externallyReceivedTimelines = new ArrayList<>();
    List<MediaPeriodId> externallyRequestedPeriods = new ArrayList<>();
    MediaSource.MediaSourceCaller fakeMediaSourceCaller =
        (source, timeline) -> {
          mediaSourceCallerCallCounter.incrementAndGet();
          externallyReceivedTimelines.add(timeline);
          Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
          Timeline.Period period =
              timeline.getPeriod(
                  window.firstPeriodIndex, new Timeline.Period(), /* setIds= */ true);
          // Search for the preroll ad group.
          int adGroupIndex =
              period.adPlaybackState.getAdGroupIndexForPositionUs(
                  window.positionInFirstPeriodUs, period.durationUs);
          MediaPeriodId mediaPeriodId =
              adGroupIndex == C.INDEX_UNSET
                  ? new MediaPeriodId(period.uid, /* windowSequenceNumber= */ 0L)
                  : new MediaPeriodId(
                      123L,
                      /* adGroupIndex= */ adGroupIndex,
                      /* adIndexInAdGroup= */ 0,
                      /* windowSequenceNumber= */ 0L);
          externallyRequestedPeriods.add(mediaPeriodId);
          // Create a media period immediately.
          source.createPeriod(mediaPeriodId, mock(Allocator.class), /* startPositionUs= */ 0L);
        };

    // Prepare the source that must not result in an external timeline without ad data.
    adsMediaSource.prepareSource(fakeMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();

    // External caller not yet notified.
    assertThat(mediaSourceCallerCallCounter.get()).isEqualTo(0);
    // Verify that the content source is not prepared. Must never happen.
    assertThat(contentTimelineChangedCallCount.get()).isEqualTo(0);
    // Verify that th ad source is not yet prepared.
    assertThat(adSourcePreparedCounter.get()).isEqualTo(0);

    // Setting the ad playback state allows the outer AdsMediaSource to complete
    // preparation of the AdsMediaSource that makes the external caller create the first period
    // according to the timeline.
    eventListenerRef
        .get()
        .onAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object(), /* adGroupTimesUs...= */ 0)
                .withContentDurationUs(CONTENT_DURATION_US)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    MediaItem.fromUri("https://google.com/ad"))
                .withAdResumePositionUs(/* adResumePositionUs= */ 0)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L));
    shadowOf(Looper.getMainLooper()).idle();

    // Content source not prepared.
    assertThat(contentTimelineChangedCallCount.get()).isEqualTo(0);
    // Verify that the ad source was prepared once.
    assertThat(adSourcePreparedCounter.get()).isEqualTo(1);
    // Verify that no content period was created.
    assertThat(contentMediaPeriodCreated.get()).isFalse();
    // Verify the caller got two timeline updates.
    assertThat(mediaSourceCallerCallCounter.get()).isEqualTo(2);
    // Verify whether every externally exposed timeline was augmented with ad data.
    assertThat(externallyRequestedPeriods)
        .containsExactly(
            new MediaPeriodId(
                123L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0L),
            new MediaPeriodId(
                123L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0L))
        .inOrder();
    // Verify the requested media ID in the child ad sources without ad data.
    assertThat(createdAdMediaPeriodIds)
        .containsExactly(
            new MediaPeriodId(
                new Pair<>(0, 0),
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1,
                /* windowSequenceNumber= */ 0L),
            new MediaPeriodId(
                new Pair<>(0, 0),
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1,
                /* windowSequenceNumber= */ 0L))
        .inOrder();
    // Verify all external exposed timeline contained ad data with the duration updated according
    // to the actual duration of the ad sources.
    assertThat(externallyReceivedTimelines).hasSize(2);
    assertThat(
            externallyReceivedTimelines
                .get(0)
                .getPeriod(0, new Timeline.Period())
                .getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(C.TIME_UNSET); // Overridden by AdsMediaSource before the source was prepared.
    assertThat(
            externallyReceivedTimelines
                .get(1)
                .getPeriod(0, new Timeline.Period())
                .getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(133_000_000); // Overridden by AdsMediaSource with the actual source duration.
  }

  @Test
  public void onAdPlaybackState_correctAdPlaybackStateInTimeline() {
    ArgumentCaptor<Timeline> timelineCaptor = ArgumentCaptor.forClass(Timeline.class);

    setAdPlaybackState(PREROLL_AD_PLAYBACK_STATE);

    verify(mockMediaSourceCaller).onSourceInfoRefreshed(any(), timelineCaptor.capture());
    assertThat(
            timelineCaptor
                .getValue()
                .getPeriod(/* periodIndex= */ 0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(PREROLL_AD_PLAYBACK_STATE);
  }

  @Test
  public void onAdPlaybackState_growingLiveAdPlaybackState_correctAdPlaybackStateInTimeline() {
    AdPlaybackState initialLiveAdPlaybackState =
        new AdPlaybackState("adsId")
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false);
    AdPlaybackState singleAdInFirstAdGroup =
        initialLiveAdPlaybackState
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    AdPlaybackState twoAdsInFirstAdGroup =
        singleAdInFirstAdGroup
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L, 2_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 3_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                MediaItem.fromUri("https://example.com/ad0-1"));
    AdPlaybackState singleAdInSecondAdGroup =
        twoAdsInFirstAdGroup
            .withNewAdGroup(/* adGroupIndex= */ 1, /* adGroupTimeUs= */ 10_000L)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 1, 10_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 10_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad1-0"));
    AdPlaybackState twoAdsInSecondAdGroup =
        singleAdInSecondAdGroup
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 1, 10_000L, 20_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 30_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 1,
                MediaItem.fromUri("https://example.com/ad1-1"));
    ArgumentCaptor<Timeline> timelineCaptor = ArgumentCaptor.forClass(Timeline.class);

    setAdPlaybackState(initialLiveAdPlaybackState);
    setAdPlaybackState(singleAdInFirstAdGroup);
    setAdPlaybackState(twoAdsInFirstAdGroup);
    setAdPlaybackState(singleAdInSecondAdGroup);
    setAdPlaybackState(twoAdsInSecondAdGroup);

    verify(mockMediaSourceCaller, times(5)).onSourceInfoRefreshed(any(), timelineCaptor.capture());
    assertThat(
            timelineCaptor
                .getAllValues()
                .get(0)
                .getPeriod(0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(initialLiveAdPlaybackState);
    assertThat(
            timelineCaptor
                .getAllValues()
                .get(1)
                .getPeriod(0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(
            singleAdInFirstAdGroup.withAdDurationsUs(
                /* adGroupIndex= */ 0,
                /* adDurationsUs...= */ C.TIME_UNSET)); // durations are overridden by ads source
    assertThat(
            timelineCaptor
                .getAllValues()
                .get(2)
                .getPeriod(0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(
            twoAdsInFirstAdGroup.withAdDurationsUs(
                /* adGroupIndex= */ 0, /* adDurationsUs...= */ C.TIME_UNSET, C.TIME_UNSET));
    assertThat(
            timelineCaptor
                .getAllValues()
                .get(3)
                .getPeriod(0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(
            singleAdInSecondAdGroup
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, /* adDurationsUs...= */ C.TIME_UNSET, C.TIME_UNSET)
                .withAdDurationsUs(/* adGroupIndex= */ 1, /* adDurationsUs...= */ C.TIME_UNSET));
    assertThat(
            timelineCaptor
                .getAllValues()
                .get(4)
                .getPeriod(0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(
            twoAdsInSecondAdGroup
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, /* adDurationsUs...= */ C.TIME_UNSET, C.TIME_UNSET)
                .withAdDurationsUs(
                    /* adGroupIndex= */ 1, /* adDurationsUs...= */ C.TIME_UNSET, C.TIME_UNSET));
  }

  @Test
  public void
      onAdPlaybackState_shrinkingAdPlaybackStateForLiveStream_throwsIllegalStateException() {
    AdPlaybackState initialLiveAdPlaybackState =
        new AdPlaybackState("adsId")
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    setAdPlaybackState(initialLiveAdPlaybackState);

    assertThrows(
        IllegalStateException.class,
        () ->
            setAdPlaybackState(
                new AdPlaybackState("adsId")
                    .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)));
  }

  @Test
  public void onAdPlaybackState_timeUsOfAdGroupChanged_throwsIllegalStateException() {
    AdPlaybackState initialLiveAdPlaybackState =
        new AdPlaybackState("adsId")
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    setAdPlaybackState(initialLiveAdPlaybackState);

    assertThrows(
        IllegalStateException.class,
        () ->
            setAdPlaybackState(
                initialLiveAdPlaybackState.withAdGroupTimeUs(
                    /* adGroupIndex= */ 0, /* adGroupTimeUs= */ 1234L)));
  }

  @Test
  public void onAdPlaybackState_mediaItemOfAdChanged_throwsIllegalStateException() {
    AdPlaybackState initialLiveAdPlaybackState =
        new AdPlaybackState("adsId")
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    setAdPlaybackState(initialLiveAdPlaybackState);

    assertThrows(
        IllegalStateException.class,
        () ->
            setAdPlaybackState(
                initialLiveAdPlaybackState.withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    MediaItem.fromUri("https://example.com/ad0-1"))));
  }

  @Test
  public void onAdPlaybackState_postRollAdded_throwsIllegalStateException() {
    AdPlaybackState withoutLivePostRollPlaceholder =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));

    setAdPlaybackState(withoutLivePostRollPlaceholder);

    assertThrows(
        IllegalStateException.class,
        () ->
            setAdPlaybackState(
                withoutLivePostRollPlaceholder.withLivePostrollPlaceholderAppended(
                    /* isServerSideInserted= */ false)));
  }

  @Test
  public void onAdPlaybackState_postRollRemoved_throwsIllegalStateException() {
    AdPlaybackState withoutLivePostRollPlaceholder =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    setAdPlaybackState(
        withoutLivePostRollPlaceholder.withLivePostrollPlaceholderAppended(
            /* isServerSideInserted= */ false));

    assertThrows(
        IllegalStateException.class, () -> setAdPlaybackState(withoutLivePostRollPlaceholder));
  }

  @Test
  public void onAdPlaybackState_mediaItemChangedForAvailableAd_throwsIllegalStateException() {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"));
    setAdPlaybackState(adPlaybackState);

    assertThrows(
        IllegalStateException.class,
        () ->
            setAdPlaybackState(
                adPlaybackState.withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    MediaItem.fromUri("https://example.com/ad0-1"))));
  }

  @Test
  public void onAdPlaybackState_mediaItemChangedForPlayedAd_passesValidationWithoutException() {
    AdPlaybackState adPlaybackStateWithPlayedAd =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"))
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    assertUpdatingAdPlaybackStateWithDifferentMediaItem(adPlaybackStateWithPlayedAd);
  }

  @Test
  public void onAdPlaybackState_mediaItemChangedForSkippedAd_passesValidationWithoutException() {
    AdPlaybackState adPlaybackStateWithSkippedAd =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"))
            .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    assertUpdatingAdPlaybackStateWithDifferentMediaItem(adPlaybackStateWithSkippedAd);
  }

  @Test
  public void onAdPlaybackState_mediaItemChangedForFailedAd_passesValidationWithoutException() {
    AdPlaybackState adPlaybackStateWithFailedAd =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://example.com/ad0-0"))
            .withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    assertUpdatingAdPlaybackStateWithDifferentMediaItem(adPlaybackStateWithFailedAd);
  }

  @Test
  public void
      onAdPlaybackState_adGroupCountShrinksForFullyProcessedAdGroup_passesValidationWithoutException() {
    AdPlaybackState initialAdPlaybackState =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(0, 0, MediaItem.fromUri("https://example.com/ad0-0"))
            .withAvailableAdMediaItem(0, 1, MediaItem.fromUri("https://example.com/ad0-1"))
            .withAvailableAdMediaItem(0, 2, MediaItem.fromUri("https://example.com/ad0-2"))
            .withPlayedAd(0, 0)
            .withSkippedAd(0, 1)
            .withAdLoadError(0, 2);
    setAdPlaybackState(initialAdPlaybackState);
    // Shrink ad count from 3 to 1, resetting to unavailable.
    AdPlaybackState shrunkenAdPlaybackState =
        initialAdPlaybackState
            .withRemovedAdsAfterIndex(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withUnavailableAdGroup(/* adGroupIndex= */ 0);

    setAdPlaybackState(shrunkenAdPlaybackState);

    ArgumentCaptor<Timeline> timeline = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(2)).onSourceInfoRefreshed(any(), timeline.capture());
    assertThat(
            timeline.getAllValues().stream()
                .map(t -> t.getPeriod(/* periodIndex= */ 0, new Period()).adPlaybackState))
        .containsExactly(initialAdPlaybackState, shrunkenAdPlaybackState)
        .inOrder();
  }

  @Test
  public void
      onAdPlaybackState_adGroupCountShrinksForAdGroupWithPlayableAds_throwsIllegalStateException() {
    AdPlaybackState initialAdPlaybackState =
        new AdPlaybackState("adsId")
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_000L)
            .withAvailableAdMediaItem(0, 0, MediaItem.fromUri("https://example.com/ad0-0"))
            .withAvailableAdMediaItem(0, 1, MediaItem.fromUri("https://example.com/ad0-1"))
            .withAvailableAdMediaItem(0, 2, MediaItem.fromUri("https://example.com/ad0-2"))
            .withPlayedAd(0, 0)
            .withSkippedAd(0, 1);
    // Ad index 2 is still AD_STATE_AVAILABLE (playable).
    setAdPlaybackState(initialAdPlaybackState);
    // Attempt to shrink ad count from 3 to 1 while playable ads remain.
    AdPlaybackState shrunkenAdPlaybackState =
        initialAdPlaybackState
            .withRemovedAdsAfterIndex(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withUnavailableAdGroup(/* adGroupIndex= */ 0);

    assertThrows(IllegalStateException.class, () -> setAdPlaybackState(shrunkenAdPlaybackState));
  }

  @Test
  public void onAdPlaybackState_decreasingRemovedAdGroupCount_throwsIllegalStateException() {
    AdPlaybackState initialAdPlaybackState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 10_000_000L)
            .withRemovedAdGroupCount(1);
    setAdPlaybackState(initialAdPlaybackState);
    AdPlaybackState updatedAdPlaybackState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 10_000_000L);

    assertThrows(IllegalStateException.class, () -> setAdPlaybackState(updatedAdPlaybackState));
  }

  @Test
  public void
      onAdPlaybackState_withClippingAndRemovedActiveAdGroup_updatesTimelineWithoutException() {
    MediaSourceCaller mockMediaSourceCaller = mock(MediaSourceCaller.class);
    FakeAdsLoader fakeAdsLoader = new FakeAdsLoader();
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            new FakeMediaSourceFactory(),
            fakeAdsLoader,
            /* adViewProvider= */ () -> null,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ true);
    adsMediaSource.prepareSource(mockMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    // Setup initial AdPlaybackState with one ad in the first ad group.
    AdPlaybackState initialAdPlaybackState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 10_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 10_000_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com"));
    EventListener adsLoaderEventListener =
        checkNotNull(fakeAdsLoader.eventListeners.get(TEST_ADS_ID));
    adsLoaderEventListener.onAdPlaybackState(initialAdPlaybackState);
    shadowOf(Looper.getMainLooper()).idle();
    // Create the first ad media period.
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);
    // Setup the ad playback state with the second ad group removed. This forces AdsMediaSource to
    // handle the removed ad group that has a durations array with zero elements.
    AdPlaybackState updatedAdPlaybackState =
        initialAdPlaybackState
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withRemovedAdGroupCount(1);

    adsLoaderEventListener.onAdPlaybackState(updatedAdPlaybackState);
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<Timeline> timelineArgumentCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(3))
        .onSourceInfoRefreshed(any(), timelineArgumentCaptor.capture());
    assertThat(
            timelineArgumentCaptor
                .getValue()
                .getPeriod(/* periodIndex= */ 0, new Timeline.Period())
                .adPlaybackState)
        .isEqualTo(updatedAdPlaybackState);
  }

  private void assertUpdatingAdPlaybackStateWithDifferentMediaItem(
      AdPlaybackState initialAdPlaybackState) {
    setAdPlaybackState(initialAdPlaybackState);
    AdPlaybackState adPlaybackStateWithDifferentMediaItem =
        initialAdPlaybackState.withAvailableAdMediaItem(
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            MediaItem.fromUri("https://example.com/ad0-new"));

    setAdPlaybackState(adPlaybackStateWithDifferentMediaItem);

    ArgumentCaptor<Timeline> timeline = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(2)).onSourceInfoRefreshed(any(), timeline.capture());
    assertThat(
            timeline.getAllValues().stream()
                .map(t -> t.getPeriod(/* periodIndex= */ 0, new Period()).adPlaybackState))
        .containsExactly(initialAdPlaybackState, adPlaybackStateWithDifferentMediaItem)
        .inOrder();
  }

  @Test
  public void onAdPlaybackState_withoutClipping_unsetDurationsOverriddenByActualSourceDuration() {
    AdViewProvider mockAdViewProvider = mock(AdViewProvider.class);
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class)))
        .thenReturn(new FakeMediaSource(new FakeTimeline()));
    MediaSourceCaller mockMediaSourceCaller = mock(MediaSourceCaller.class);
    AdsLoader mockAdsLoader = mock(AdsLoader.class);
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            mockAdsLoader,
            mockAdViewProvider,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ false);
    adsMediaSource.prepareSource(mockMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    ArgumentCaptor<EventListener> eventListenerArgumentCaptor =
        ArgumentCaptor.forClass(AdsLoader.EventListener.class);
    verify(mockAdsLoader)
        .start(
            eq(adsMediaSource),
            eq(TEST_ADS_DATA_SPEC),
            eq(TEST_ADS_ID),
            eq(mockAdViewProvider),
            eventListenerArgumentCaptor.capture());
    EventListener adsLoaderEventListener = eventListenerArgumentCaptor.getValue();
    AdPlaybackState expectedInitialAdPlaybackState =
        new AdPlaybackState("adsId", 0, 10_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                MediaItem.fromUri("http://example.com"))
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com"));

    adsLoaderEventListener.onAdPlaybackState(
        new AdPlaybackState("adsId", 0, 10_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdDurationsUs(
                new long[][] {
                  new long[] {10L, 20L},
                  new long[] {30L},
                })
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                MediaItem.fromUri("http://example.com"))
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com")));
    shadowOf(Looper.getMainLooper()).idle();
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 1,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);

    ArgumentCaptor<Timeline> timelineArgumentCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(3))
        .onSourceInfoRefreshed(any(), timelineArgumentCaptor.capture());
    ImmutableList<AdPlaybackState> capturedAdPlaybackStates =
        timelineArgumentCaptor.getAllValues().stream()
            .map(timeline -> timeline.getPeriod(0, new Timeline.Period()).adPlaybackState)
            .collect(toImmutableList());
    // AdsMediaSource uses actual durations from ad sources, ignoring durations in AdPlaybackState.
    assertThat(capturedAdPlaybackStates)
        .containsExactly(
            expectedInitialAdPlaybackState,
            expectedInitialAdPlaybackState.withAdDurationsUs(
                new long[][] {
                  new long[] {C.TIME_UNSET, 133_000_000L},
                  new long[] {C.TIME_UNSET}
                }),
            expectedInitialAdPlaybackState.withAdDurationsUs(
                new long[][] {
                  new long[] {C.TIME_UNSET, 133_000_000L},
                  new long[] {133_000_000L}
                }))
        .inOrder();
  }

  @Test
  public void onAdPlaybackState_withoutClipping_emptyAdDurationsArrayReplacedWithTimeUnset() {
    AdViewProvider mockAdViewProvider = mock(AdViewProvider.class);
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class)))
        .thenReturn(new FakeMediaSource(new FakeTimeline()));
    MediaSourceCaller mockMediaSourceCaller = mock(MediaSourceCaller.class);
    AdsLoader mockAdsLoader = mock(AdsLoader.class);
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            mockAdsLoader,
            mockAdViewProvider,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ false);
    adsMediaSource.prepareSource(mockMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    ArgumentCaptor<EventListener> eventListenerArgumentCaptor =
        ArgumentCaptor.forClass(AdsLoader.EventListener.class);
    verify(mockAdsLoader)
        .start(
            eq(adsMediaSource),
            eq(TEST_ADS_DATA_SPEC),
            eq(TEST_ADS_ID),
            eq(mockAdViewProvider),
            eventListenerArgumentCaptor.capture());
    EventListener adsLoaderEventListener = eventListenerArgumentCaptor.getValue();
    AdPlaybackState expectedInitialAdPlaybackState = new AdPlaybackState("adsId", 10_000_000L);

    adsLoaderEventListener.onAdPlaybackState(expectedInitialAdPlaybackState);
    shadowOf(Looper.getMainLooper()).idle();
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);
    adsLoaderEventListener.onAdPlaybackState(
        expectedInitialAdPlaybackState.withNewAdGroup(
            /* adGroupIndex= */ 1, /* adGroupTimeUs= */ 20_000_000L));
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<Timeline> timelineArgumentCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(2))
        .onSourceInfoRefreshed(any(), timelineArgumentCaptor.capture());
    ImmutableList<AdPlaybackState> capturedAdPlaybackStates =
        timelineArgumentCaptor.getAllValues().stream()
            .map(timeline ->
                timeline.getPeriod(/* periodIndex= */ 0, new Timeline.Period()).adPlaybackState)
            .collect(toImmutableList());
    // AdsMediaSource replaces durations in empty array of the first ad group with C.TIME_UNSET
    assertThat(capturedAdPlaybackStates)
        .containsExactly(
            expectedInitialAdPlaybackState,
            expectedInitialAdPlaybackState
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, /* adDurationsUs...= */ C.TIME_UNSET, C.TIME_UNSET)
                .withNewAdGroup(/* adGroupIndex= */ 1, /* adGroupTimeUs= */ 20_000_000L))
        .inOrder();
  }

  @Test
  public void onAdPlaybackState_withClipping_adDurationsClippedIfAdDurationSet() {
    AdViewProvider mockAdViewProvider = mock(AdViewProvider.class);
    MediaSource.Factory adMediaSourceFactory = mock(MediaSource.Factory.class);
    FakeMediaSource adMediaSource = new FakeMediaSource(new FakeTimeline());
    when(adMediaSourceFactory.createMediaSource(any(MediaItem.class))).thenReturn(adMediaSource);
    MediaSourceCaller mockMediaSourceCaller = mock(MediaSourceCaller.class);
    AdsLoader mockAdsLoader = mock(AdsLoader.class);
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            adMediaSourceFactory,
            mockAdsLoader,
            mockAdViewProvider,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ true);
    adsMediaSource.prepareSource(mockMediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    ArgumentCaptor<EventListener> eventListenerArgumentCaptor =
        ArgumentCaptor.forClass(AdsLoader.EventListener.class);
    verify(mockAdsLoader)
        .start(
            eq(adsMediaSource),
            eq(TEST_ADS_DATA_SPEC),
            eq(TEST_ADS_ID),
            eq(mockAdViewProvider),
            eventListenerArgumentCaptor.capture());
    EventListener adsLoaderEventListener = eventListenerArgumentCaptor.getValue();
    AdPlaybackState inputAdPlaybackStateFromLoader =
        new AdPlaybackState("adsId", 0, 10_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdDurationsUs(
                new long[][] {
                  new long[] {10L, C.TIME_UNSET},
                  new long[] {30L},
                })
            .withAvailableAdMediaItem(0, 0, MediaItem.fromUri("http://example.com"))
            .withAvailableAdMediaItem(0, 1, MediaItem.fromUri("http://example.com"));

    adsLoaderEventListener.onAdPlaybackState(inputAdPlaybackStateFromLoader);
    shadowOf(Looper.getMainLooper()).idle();
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            new Object(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0L);

    ArgumentCaptor<Timeline> timelineArgumentCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(3))
        .onSourceInfoRefreshed(any(), timelineArgumentCaptor.capture());
    ImmutableList<AdPlaybackState> capturedAdPlaybackStates =
        timelineArgumentCaptor.getAllValues().stream()
            .map(timeline -> timeline.getPeriod(0, new Timeline.Period()).adPlaybackState)
            .collect(toImmutableList());
    // Clipping mode enable: AdsMediaSource uses durations from AdPlaybackState.
    assertThat(capturedAdPlaybackStates)
        .containsExactly(
            inputAdPlaybackStateFromLoader,
            inputAdPlaybackStateFromLoader,
            inputAdPlaybackStateFromLoader.withAdDurationsUs(
                new long[][] {
                  new long[] {10L, 133_000_000L},
                  new long[] {30L},
                }))
        .inOrder();
  }

  @Test
  public void
      onChildSourceInfoRefreshed_liveStreamWithWindowOffset_adGroupTimesUnmodifiedInPeriod() {
    Timeline liveTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setPeriodCount(1)
                .setLive(true)
                .setDynamic(true)
                .setDurationUs(60_000_000L)
                .setWindowPositionInFirstPeriodUs(10_000_000L)
                .build());
    AdPlaybackState adPlaybackState =
        new AdPlaybackState("adsId", 15_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1);

    setAdPlaybackState(adPlaybackState);
    contentMediaSource.setNewSourceInfo(liveTimeline);
    adsMediaSource.createPeriod(
        new MediaPeriodId(liveTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<Timeline> timelineCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockMediaSourceCaller, times(2))
        .onSourceInfoRefreshed(eq(adsMediaSource), timelineCaptor.capture());

    Timeline publishedTimeline = timelineCaptor.getValue();
    Period period = new Period();
    publishedTimeline.getPeriod(0, period);
    assertThat(period.adPlaybackState.getAdGroup(0).timeUs).isEqualTo(15_000_000L);
  }

  @Test
  public void releaseSource_afterChildSourceInfoRefreshed_doesNotThrow() {
    FakeMediaSource contentMediaSource = new FakeMediaSource(CONTENT_TIMELINE);
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            contentMediaSource,
            TEST_ADS_DATA_SPEC,
            TEST_ADS_ID,
            new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext()),
            new NoOpAdsLoader(),
            /* adViewProvider= */ () -> null,
            /* useLazyContentSourcePreparation= */ false,
            /* useAdMediaSourceClipping= */ false);
    MediaSourceCaller mediaSourceCaller = (source, timeline) -> {};
    adsMediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);

    adsMediaSource.releaseSource(mediaSourceCaller);
    shadowOf(Looper.getMainLooper()).idle();

    contentMediaSource.assertReleased();
  }

  @Test
  public void builder_requiredParameters_buildsConfiguredSource() {
    FakeMediaSource contentSource = new FakeMediaSource(CONTENT_TIMELINE);
    DataSpec adTagDataSpec = new DataSpec(Uri.parse("https://example.com/adtag"));
    Object adsId = new Object();
    FakeMediaSourceFactory adMediaSourceFactory = new FakeMediaSourceFactory();
    AdViewProvider adViewProvider = () -> null;
    CapturingAdsLoader adsLoader = new CapturingAdsLoader();

    AdsMediaSource builtSource =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(adTagDataSpec)
            .setAdsId(adsId)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider)
            .build();

    builtSource.prepareSource((source, timeline) -> {}, PlayerId.UNSET, BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    assertThat(builtSource.getMediaItem()).isEqualTo(contentSource.getMediaItem());
    assertThat(builtSource.getAdsId()).isSameInstanceAs(adsId);
    assertThat(adsLoader.supportedContentTypes).isEqualTo(adMediaSourceFactory.getSupportedTypes());
    assertThat(adsLoader.startedSource).isSameInstanceAs(builtSource);
    assertThat(adsLoader.startedDataSpec).isSameInstanceAs(adTagDataSpec);
    assertThat(adsLoader.startedAdsId).isSameInstanceAs(adsId);
    assertThat(adsLoader.startedAdViewProvider).isSameInstanceAs(adViewProvider);
    assertThat(adsLoader.eventListener).isNotNull();
  }

  @Test
  public void builder_defaultOptions_usesLazyPreparationAndNoAdClipping() {
    FakeMediaSource contentSource = new FakeMediaSource(CONTENT_TIMELINE);
    CapturingAdsLoader adsLoader = new CapturingAdsLoader();
    AdsMediaSource.Builder builder = createBuilderForPrerollAd(contentSource, adsLoader);
    AdPlaybackState adPlaybackState =
        PREROLL_AD_PLAYBACK_STATE.withAdDurationsUs(
            /* adGroupIndex= */ 0, /* adDurationsUs...= */ 10L);

    AdsMediaSource builtSource = builder.build();

    AdPlaybackState publishedAdPlaybackState =
        preparePrerollAndGetPublishedAdPlaybackState(builtSource, adsLoader, adPlaybackState);
    assertThat(contentSource.isPrepared()).isFalse();
    // Unclipped: uses the ad source duration rather than 10us from AdPlaybackState.
    assertThat(publishedAdPlaybackState.getAdGroup(/* adGroupIndex= */ 0).durationsUs[0])
        .isEqualTo(PREROLL_AD_DURATION_US);
  }

  @Test
  public void builder_nonDefaultOptions_disablesLazyPreparationAndEnablesAdClipping() {
    FakeMediaSource contentSource = new FakeMediaSource(CONTENT_TIMELINE);
    CapturingAdsLoader adsLoader = new CapturingAdsLoader();
    AdsMediaSource.Builder builder = createBuilderForPrerollAd(contentSource, adsLoader);
    AdPlaybackState adPlaybackState =
        PREROLL_AD_PLAYBACK_STATE.withAdDurationsUs(
            /* adGroupIndex= */ 0, /* adDurationsUs...= */ 10L);

    AdsMediaSource builtSource =
        builder.setUseLazyContentSourcePreparation(false).setUseAdMediaSourceClipping(true).build();

    AdPlaybackState publishedAdPlaybackState =
        preparePrerollAndGetPublishedAdPlaybackState(builtSource, adsLoader, adPlaybackState);
    assertThat(contentSource.isPrepared()).isTrue();
    assertThat(publishedAdPlaybackState.getAdGroup(/* adGroupIndex= */ 0).durationsUs[0])
        .isEqualTo(10L);
  }

  @Test
  public void builder_calledAfterBuild_throwsIllegalStateException() {
    FakeMediaSource contentSource = new FakeMediaSource();
    FakeMediaSourceFactory adMediaSourceFactory = new FakeMediaSourceFactory();
    AdsLoader adsLoader = new NoOpAdsLoader();
    AdViewProvider adViewProvider = () -> null;
    AdsMediaSource.Builder builder =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdsId(TEST_ADS_ID)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider);

    AdsMediaSource unused = builder.build();

    assertThrows(IllegalStateException.class, () -> builder.setContentMediaSource(contentSource));
    assertThrows(IllegalStateException.class, () -> builder.setAdTagDataSpec(TEST_ADS_DATA_SPEC));
    assertThrows(IllegalStateException.class, () -> builder.setAdsId(TEST_ADS_ID));
    assertThrows(
        IllegalStateException.class, () -> builder.setAdMediaSourceFactory(adMediaSourceFactory));
    assertThrows(IllegalStateException.class, () -> builder.setAdsLoader(adsLoader));
    assertThrows(IllegalStateException.class, () -> builder.setAdViewProvider(adViewProvider));
    assertThrows(
        IllegalStateException.class, () -> builder.setUseLazyContentSourcePreparation(false));
    assertThrows(IllegalStateException.class, () -> builder.setUseAdMediaSourceClipping(true));
    assertThrows(IllegalStateException.class, builder::build);
  }

  @Test
  public void builder_missingRequiredProperty_throwsIllegalStateException() {
    MediaSource contentSource = new FakeMediaSource();
    MediaSource.Factory adMediaSourceFactory = new FakeMediaSourceFactory();
    AdsLoader adsLoader = new NoOpAdsLoader();
    AdViewProvider adViewProvider = () -> null;
    AdsMediaSource.Builder missingContentSource =
        new AdsMediaSource.Builder()
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdsId(TEST_ADS_ID)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider);
    AdsMediaSource.Builder missingAdTagDataSpec =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdsId(TEST_ADS_ID)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider);
    AdsMediaSource.Builder missingAdsId =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider);
    AdsMediaSource.Builder missingAdMediaSourceFactory =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdsId(TEST_ADS_ID)
            .setAdsLoader(adsLoader)
            .setAdViewProvider(adViewProvider);
    AdsMediaSource.Builder missingAdsLoader =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdsId(TEST_ADS_ID)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdViewProvider(adViewProvider);
    AdsMediaSource.Builder missingAdViewProvider =
        new AdsMediaSource.Builder()
            .setContentMediaSource(contentSource)
            .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
            .setAdsId(TEST_ADS_ID)
            .setAdMediaSourceFactory(adMediaSourceFactory)
            .setAdsLoader(adsLoader);

    assertThrows(IllegalStateException.class, missingContentSource::build);
    assertThrows(IllegalStateException.class, missingAdTagDataSpec::build);
    assertThrows(IllegalStateException.class, missingAdsId::build);
    assertThrows(IllegalStateException.class, missingAdMediaSourceFactory::build);
    assertThrows(IllegalStateException.class, missingAdsLoader::build);
    assertThrows(IllegalStateException.class, missingAdViewProvider::build);
  }

  @Test
  public void builder_nullRequiredArgument_throwsNullPointerException() {
    AdsMediaSource.Builder builder = new AdsMediaSource.Builder();

    assertThrows(NullPointerException.class, () -> builder.setContentMediaSource(null));
    assertThrows(NullPointerException.class, () -> builder.setAdTagDataSpec(null));
    assertThrows(NullPointerException.class, () -> builder.setAdsId(null));
    assertThrows(NullPointerException.class, () -> builder.setAdMediaSourceFactory(null));
    assertThrows(NullPointerException.class, () -> builder.setAdsLoader(null));
    assertThrows(NullPointerException.class, () -> builder.setAdViewProvider(null));
  }

  private static AdsMediaSource.Builder createBuilderForPrerollAd(
      FakeMediaSource contentSource, CapturingAdsLoader adsLoader) {
    FakeMediaSourceFactory adMediaSourceFactory =
        new FakeMediaSourceFactory(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(PREROLL_AD_DURATION_US)
                .setWindowPositionInFirstPeriodUs(0));
    return new AdsMediaSource.Builder()
        .setContentMediaSource(contentSource)
        .setAdTagDataSpec(TEST_ADS_DATA_SPEC)
        .setAdsId(TEST_ADS_ID)
        .setAdMediaSourceFactory(adMediaSourceFactory)
        .setAdsLoader(adsLoader)
        .setAdViewProvider(() -> null);
  }

  private static AdPlaybackState preparePrerollAndGetPublishedAdPlaybackState(
      AdsMediaSource adsMediaSource,
      CapturingAdsLoader adsLoader,
      AdPlaybackState adPlaybackState) {
    AtomicReference<Timeline> latestTimelineRef = new AtomicReference<>();
    adsMediaSource.prepareSource(
        (source, timeline) -> latestTimelineRef.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    shadowOf(Looper.getMainLooper()).idle();
    checkNotNull(adsLoader.eventListener).onAdPlaybackState(adPlaybackState);
    shadowOf(Looper.getMainLooper()).idle();
    adsMediaSource.createPeriod(
        new MediaPeriodId(
            CONTENT_PERIOD_UID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0),
        mock(Allocator.class),
        /* startPositionUs= */ 0);
    shadowOf(Looper.getMainLooper()).idle();
    return checkNotNull(latestTimelineRef.get())
        .getPeriod(/* periodIndex= */ 0, new Timeline.Period())
        .adPlaybackState;
  }

  private static final class CapturingAdsLoader extends NoOpAdsLoader {

    int @Nullable [] supportedContentTypes;
    @Nullable AdsMediaSource startedSource;
    @Nullable DataSpec startedDataSpec;
    @Nullable Object startedAdsId;
    @Nullable AdViewProvider startedAdViewProvider;
    @Nullable EventListener eventListener;

    @Override
    public void setSupportedContentTypes(@C.ContentType int... contentTypes) {
      supportedContentTypes = contentTypes;
    }

    @Override
    public void start(
        AdsMediaSource adsMediaSource,
        DataSpec adTagDataSpec,
        Object adsId,
        AdViewProvider adViewProvider,
        EventListener eventListener) {
      startedSource = adsMediaSource;
      startedDataSpec = adTagDataSpec;
      startedAdsId = adsId;
      startedAdViewProvider = adViewProvider;
      this.eventListener = eventListener;
    }
  }

  private static class NoOpAdsLoader implements AdsLoader {

    @Override
    public void setPlayer(@Nullable Player player) {}

    @Override
    public void release() {}

    @Override
    public void setSupportedContentTypes(@C.ContentType int... contentTypes) {}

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
  }

  private static MediaSource buildMediaSource(MediaItem mediaItem) {
    FakeMediaSource fakeMediaSource = new FakeMediaSource();
    fakeMediaSource.setCanUpdateMediaItems(true);
    fakeMediaSource.updateMediaItem(mediaItem);
    AdsLoader adsLoader = mock(AdsLoader.class);
    doAnswer(method -> {
          ((EventListener) method.getArgument(4))
              .onAdPlaybackState(new AdPlaybackState(TEST_ADS_ID));
          return null;
        })
        .when(adsLoader)
        .start(any(), any(), any(), any(), any());
    return new AdsMediaSource(
        fakeMediaSource,
        TEST_ADS_DATA_SPEC,
        TEST_ADS_ID,
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext()),
        adsLoader,
        /* adViewProvider= */ () -> null,
        /* useLazyContentSourcePreparation= */ true,
        /* useAdMediaSourceClipping= */ false);
  }
}
