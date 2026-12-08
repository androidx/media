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
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.AD_DURATION_US;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.AD_MEDIA_ITEM_0;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.AD_MEDIA_ITEM_1;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createAdsMediaSource;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createDefaultAdMediaSourceFactory;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.createVodContentTimeline;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.util.Clock;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.metadata.MetadataRenderer;
import androidx.media3.exoplayer.source.ForwardingMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.metadata.emsg.EventMessage;
import androidx.media3.extractor.metadata.emsg.EventMessageEncoder;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeAdsLoader;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

/**
 * Unit tests for {@link AdPlaybackTracker} in-band metadata forwarding ({@code
 * Player.Listener.onMetadata}).
 */
@RunWith(AndroidJUnit4.class)
public final class AdPlaybackTrackerMetadataForwardingTest {

  private static final Format EMSG_FORMAT =
      new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_EMSG).build();
  private static final MediaItem AD_MEDIA_ITEM_2 =
      MediaItem.fromUri("https://example.com/ad_2.mp4");

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  @Mock private AdPlaybackTracker.SdkBridge mockSdkBridge;

  private AdViewProvider adViewProvider;
  private AdPlaybackTracker adPlaybackTracker;
  private FakeAdsLoader fakeAdsLoader;
  private ExoPlayer player;

  @Before
  public void setUp() {
    adViewProvider = () -> null;
    adPlaybackTracker = new AdPlaybackTracker(mockSdkBridge);
    fakeAdsLoader = new FakeAdsLoader(adPlaybackTracker);
    player = buildPlayerWithMetadataRenderer();
    fakeAdsLoader.setPlayer(player);
  }

  @After
  public void tearDown() {
    player.release();
    fakeAdsLoader.release();
  }

  @Test
  public void onMetadata_emittedDuringAdPlayback_forwardsMetadataWithActiveAdIndicesToBridge()
      throws Exception {
    EventMessage adEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "impression",
            /* durationMs= */ 1_000L,
            /* id= */ 1L,
            new byte[] {1, 2, 3});
    byte[] encodedAdEmsg = new EventMessageEncoder().encode(adEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    MediaSource.Factory adMediaSourceFactoryWithMetadata =
        createAdMediaSourceFactoryWithEmsg(
            AD_DURATION_US, ImmutableMap.of(AD_MEDIA_ITEM_0, encodedAdEmsg));
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline,
            adMediaSourceFactoryWithMetadata,
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);

    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            new Metadata(/* presentationTimeUs= */ 1_000_000L, adEventMessage));
  }

  @Test
  public void onMetadata_duringNonZeroDistinctAdIndices_forwardsMatchingIndices() throws Exception {
    EventMessage secondAdEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "pod-second-ad",
            /* durationMs= */ 1_000L,
            /* id= */ 2L,
            new byte[] {2, 3, 4});
    EventMessage midrollEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "midroll",
            /* durationMs= */ 1_000L,
            /* id= */ 3L,
            new byte[] {3, 4, 5});
    EventMessageEncoder encoder = new EventMessageEncoder();
    byte[] encodedSecondAdEmsg = encoder.encode(secondAdEventMessage);
    byte[] encodedMidrollEmsg = encoder.encode(midrollEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L, 30 * C.MICROS_PER_SECOND)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 1, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_2);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    MediaSource.Factory adMediaSourceFactoryWithMetadata =
        createAdMediaSourceFactoryWithEmsg(
            AD_DURATION_US,
            ImmutableMap.of(
                AD_MEDIA_ITEM_1, encodedSecondAdEmsg,
                AD_MEDIA_ITEM_2, encodedMidrollEmsg));
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline,
            adMediaSourceFactoryWithMetadata,
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);

    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1,
            new Metadata(/* presentationTimeUs= */ 1_000_000L, secondAdEventMessage));
    verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 1,
            /* adIndexInAdGroup= */ 0,
            new Metadata(/* presentationTimeUs= */ 1_000_000L, midrollEventMessage));
  }

  @Test
  public void onMetadata_emittedDuringContentPlayback_isIgnoredByTracker() throws Exception {
    EventMessage contentEventMessage =
        new EventMessage(
            "urn:scte:scte35:2013:bin",
            "splice",
            /* durationMs= */ 1_000L,
            /* id= */ 42L,
            new byte[] {4, 5, 6});
    byte[] encodedContentEmsg = new EventMessageEncoder().encode(contentEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    FakeMediaSource contentMediaSource =
        createFakeMediaSourceWithEmsg(contentTimeline, encodedContentEmsg);
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentMediaSource,
            createDefaultAdMediaSourceFactory(),
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);

    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(emittedMetadata)
        .containsExactly(new Metadata(/* presentationTimeUs= */ 1_000_000L, contentEventMessage));
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
    verify(mockSdkBridge).onContentCompleted(ADS_ID);
  }

  @Test
  public void onMetadata_atPrerollStart_forwardsAfterAdStarted() throws Exception {
    EventMessage prerollEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "preroll-start",
            /* durationMs= */ 1_000L,
            /* id= */ 10L,
            new byte[] {10});
    byte[] encodedPrerollEmsg = new EventMessageEncoder().encode(prerollEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    MediaSource.Factory adMediaSourceFactoryWithMetadata =
        createAdMediaSourceFactoryWithEmsg(
            AD_DURATION_US,
            /* sampleTimeUs= */ 0L,
            ImmutableMap.of(AD_MEDIA_ITEM_0, encodedPrerollEmsg));
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline,
            adMediaSourceFactoryWithMetadata,
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);

    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            new Metadata(/* presentationTimeUs= */ 0L, prerollEventMessage));
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void onMetadata_nearEndOfFirstAdInPod_forwardsForFirstAdOnly() throws Exception {
    long nearEndTimeUs = AD_DURATION_US - 1_000L;
    EventMessage firstAdEndEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "pod-first-ad-end",
            /* durationMs= */ 1_000L,
            /* id= */ 11L,
            new byte[] {11});
    byte[] encodedFirstAdEndEmsg = new EventMessageEncoder().encode(firstAdEndEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    MediaSource.Factory adMediaSourceFactoryWithMetadata =
        createAdMediaSourceFactoryWithEmsg(
            AD_DURATION_US, nearEndTimeUs, ImmutableMap.of(AD_MEDIA_ITEM_0, encodedFirstAdEndEmsg));
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline,
            adMediaSourceFactoryWithMetadata,
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);

    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            new Metadata(nearEndTimeUs, firstAdEndEventMessage));
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void setPlayer_nullBeforeAdStarts_discardsPendingMetadata() throws Exception {
    EventMessage prerollEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "preroll-pending",
            /* durationMs= */ 1_000L,
            /* id= */ 12L,
            new byte[] {12});
    byte[] encodedPrerollEmsg = new EventMessageEncoder().encode(prerollEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    AtomicReference<@Nullable FakeSampleStream> videoStreamRef = new AtomicReference<>();
    AtomicReference<@Nullable FakeSampleStream> emsgStreamRef = new AtomicReference<>();
    MediaSource.Factory adMediaSourceFactory =
        new ForwardingMediaSourceFactory(createDefaultAdMediaSourceFactory()) {
          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            Timeline adTimeline = createAdTimeline(AD_DURATION_US);
            return createFakeMediaSourceCapturingSampleStreams(
                adTimeline,
                (format, mediaPeriodId) ->
                    Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                        ? ImmutableList.of(
                            sample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME, encodedPrerollEmsg),
                            END_OF_STREAM_ITEM)
                        : ImmutableList.of(),
                videoStreamRef,
                emsgStreamRef);
          }
        };
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline, adMediaSourceFactory, fakeAdsLoader, adViewProvider, ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    runMainLooperUntil(() -> !emittedMetadata.isEmpty());
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    verify(mockSdkBridge, never()).onAdGroupStarted(any(), anyInt());
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());

    adPlaybackTracker.setPlayer(null);
    adPlaybackTracker.setPlayer(player);
    appendAndWriteSamples(
        player,
        checkNotNull(videoStreamRef.get()),
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    advance(player).untilState(Player.STATE_READY);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void onMetadata_duringMidAdRebuffer_forwardsDirectlyToBridge() throws Exception {
    long rebufferTimeUs = 5 * C.MICROS_PER_SECOND;
    EventMessage rebufferEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "mid-ad-rebuffer",
            /* durationMs= */ 1_000L,
            /* id= */ 13L,
            new byte[] {13});
    byte[] encodedRebufferEmsg = new EventMessageEncoder().encode(rebufferEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    AtomicReference<@Nullable FakeSampleStream> videoStreamRef = new AtomicReference<>();
    AtomicReference<@Nullable FakeSampleStream> emsgStreamRef = new AtomicReference<>();
    MediaSource.Factory stallingAdMediaSourceFactory =
        new ForwardingMediaSourceFactory(createDefaultAdMediaSourceFactory()) {
          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            Timeline adTimeline = createAdTimeline(AD_DURATION_US);
            return createFakeMediaSourceCapturingSampleStreams(
                adTimeline,
                (format, mediaPeriodId) ->
                    Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                        ? ImmutableList.of()
                        : ImmutableList.of(
                            oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME),
                            oneByteSample(rebufferTimeUs, C.BUFFER_FLAG_KEY_FRAME)),
                videoStreamRef,
                emsgStreamRef);
          }
        };
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline, stallingAdMediaSourceFactory, fakeAdsLoader, adViewProvider, ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilState(Player.STATE_BUFFERING);
    verify(mockSdkBridge).onAdBuffering(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    appendAndWriteSamples(
        player,
        checkNotNull(emsgStreamRef.get()),
        ImmutableList.of(
            sample(rebufferTimeUs, C.BUFFER_FLAG_KEY_FRAME, encodedRebufferEmsg),
            END_OF_STREAM_ITEM));
    runMainLooperUntil(() -> !emittedMetadata.isEmpty());

    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdBuffering(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            new Metadata(rebufferTimeUs, rebufferEventMessage));
  }

  @Test
  public void onMetadata_secondAdInPodBuffering_defersUntilAdStarted() throws Exception {
    EventMessage secondAdEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "pod-second-ad-buffered",
            /* durationMs= */ 1_000L,
            /* id= */ 14L,
            new byte[] {14});
    byte[] encodedSecondAdEmsg = new EventMessageEncoder().encode(secondAdEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    AtomicReference<@Nullable FakeSampleStream> secondAdVideoStreamRef = new AtomicReference<>();
    AtomicReference<@Nullable FakeSampleStream> secondAdEmsgStreamRef = new AtomicReference<>();
    MediaSource.Factory adMediaSourceFactory =
        new ForwardingMediaSourceFactory(createDefaultAdMediaSourceFactory()) {
          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            Timeline adTimeline = createAdTimeline(AD_DURATION_US);
            if (mediaItem.equals(AD_MEDIA_ITEM_1)) {
              return createFakeMediaSourceCapturingSampleStreams(
                  adTimeline,
                  (format, mediaPeriodId) ->
                      Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                          ? ImmutableList.of(
                              sample(
                                  /* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME, encodedSecondAdEmsg),
                              END_OF_STREAM_ITEM)
                          : ImmutableList.of(),
                  secondAdVideoStreamRef,
                  secondAdEmsgStreamRef);
            }
            return new FakeMediaSource(adTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
          }
        };
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline, adMediaSourceFactory, fakeAdsLoader, adViewProvider, ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    advance(player).untilState(Player.STATE_BUFFERING);
    adPlaybackTracker.updateAdPlaybackState(
        ADS_ID,
        state ->
            state.withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1));
    runMainLooperUntil(() -> !emittedMetadata.isEmpty());
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    verify(mockSdkBridge, never())
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());

    appendAndWriteSamples(
        player,
        checkNotNull(secondAdVideoStreamRef.get()),
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1,
            new Metadata(/* presentationTimeUs= */ 0L, secondAdEventMessage));
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void onMetadata_preemptedByEarlierAdInPod_discardsPendingMetadata() throws Exception {
    EventMessage secondAdEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "pod-second-ad-preempted",
            /* durationMs= */ 1_000L,
            /* id= */ 15L,
            new byte[] {15});
    byte[] encodedSecondAdEmsg = new EventMessageEncoder().encode(secondAdEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    AtomicInteger firstAdPeriodCount = new AtomicInteger();
    AtomicInteger secondAdPeriodCount = new AtomicInteger();
    AtomicReference<@Nullable FakeSampleStream> secondAdVideoStreamRef = new AtomicReference<>();
    AtomicReference<@Nullable FakeSampleStream> secondAdEmsgStreamRef = new AtomicReference<>();
    MediaSource.Factory adMediaSourceFactory =
        new ForwardingMediaSourceFactory(createDefaultAdMediaSourceFactory()) {
          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            Timeline adTimeline = createAdTimeline(AD_DURATION_US);
            if (mediaItem.equals(AD_MEDIA_ITEM_0)) {
              TrackGroupArray trackGroupArray =
                  new TrackGroupArray(new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT));
              FakeMediaPeriod.TrackDataFactory trackDataFactory =
                  (format, mediaPeriodId) ->
                      ImmutableList.of(
                          oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME),
                          END_OF_STREAM_ITEM);
              return new FakeMediaSource(
                  adTimeline,
                  DrmSessionManager.DRM_UNSUPPORTED,
                  trackDataFactory,
                  /* syncSampleTimesUs= */ null,
                  trackGroupArray) {
                @Override
                protected MediaPeriod createMediaPeriod(
                    MediaPeriodId id,
                    TrackGroupArray trackGroupArray,
                    Allocator allocator,
                    MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                    DrmSessionManager drmSessionManager,
                    DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                    @Nullable TransferListener transferListener) {
                  boolean deferOnPrepared = firstAdPeriodCount.incrementAndGet() > 1;
                  return new FakeMediaPeriod(
                      trackGroupArray,
                      allocator,
                      trackDataFactory,
                      mediaSourceEventDispatcher,
                      drmSessionManager,
                      drmEventDispatcher,
                      deferOnPrepared);
                }
              };
            }
            if (mediaItem.equals(AD_MEDIA_ITEM_1)) {
              TrackGroupArray trackGroupArray =
                  new TrackGroupArray(
                      new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
                      new TrackGroup(EMSG_FORMAT));
              return new FakeMediaSource(
                  adTimeline,
                  DrmSessionManager.DRM_UNSUPPORTED,
                  (format, mediaPeriodId) -> ImmutableList.of(),
                  /* syncSampleTimesUs= */ null,
                  trackGroupArray) {
                @Override
                protected MediaPeriod createMediaPeriod(
                    MediaPeriodId id,
                    TrackGroupArray trackGroupArray,
                    Allocator allocator,
                    MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
                    DrmSessionManager drmSessionManager,
                    DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                    @Nullable TransferListener transferListener) {
                  if (secondAdPeriodCount.incrementAndGet() == 1) {
                    return createFakeMediaPeriodCapturingSampleStreams(
                        trackGroupArray,
                        allocator,
                        (format, mediaPeriodId) ->
                            Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                                ? ImmutableList.of(
                                    sample(
                                        /* timeUs= */ 0L,
                                        C.BUFFER_FLAG_KEY_FRAME,
                                        encodedSecondAdEmsg),
                                    END_OF_STREAM_ITEM)
                                : ImmutableList.of(),
                        mediaSourceEventDispatcher,
                        drmSessionManager,
                        drmEventDispatcher,
                        secondAdVideoStreamRef,
                        secondAdEmsgStreamRef);
                  }
                  return new FakeMediaPeriod(
                      trackGroupArray,
                      allocator,
                      (format, mediaPeriodId) ->
                          Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                              ? ImmutableList.of(END_OF_STREAM_ITEM)
                              : ImmutableList.of(
                                  oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME),
                                  END_OF_STREAM_ITEM),
                      mediaSourceEventDispatcher,
                      drmSessionManager,
                      drmEventDispatcher,
                      /* deferOnPrepared= */ false);
                }
              };
            }
            return new FakeMediaSource(adTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
          }
        };
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline, adMediaSourceFactory, fakeAdsLoader, adViewProvider, ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player).untilPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    advance(player).untilState(Player.STATE_BUFFERING);
    adPlaybackTracker.updateAdPlaybackState(
        ADS_ID,
        state ->
            state.withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1));
    runMainLooperUntil(() -> !emittedMetadata.isEmpty());
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    verify(mockSdkBridge, never())
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());

    adPlaybackTracker.updateAdPlaybackState(
        ADS_ID, state -> state.withResetAdGroup(/* adGroupIndex= */ 0));
    advance(player).untilPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    adPlaybackTracker.updateAdPlaybackState(
        ADS_ID, state -> state.withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    advance(player).untilState(Player.STATE_ENDED);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge).onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void onMetadata_inReadyStateBeforeAdStarted_dropsMetadata() throws Exception {
    long metadataTimeUs = 5 * C.MICROS_PER_SECOND;
    EventMessage adEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "ready-not-started",
            /* durationMs= */ 1_000L,
            /* id= */ 16L,
            new byte[] {16});
    byte[] encodedAdEmsg = new EventMessageEncoder().encode(adEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    MediaSource.Factory adMediaSourceFactoryWithMetadata =
        createAdMediaSourceFactoryWithEmsg(
            AD_DURATION_US, metadataTimeUs, ImmutableMap.of(AD_MEDIA_ITEM_0, encodedAdEmsg));
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline,
            adMediaSourceFactoryWithMetadata,
            fakeAdsLoader,
            adViewProvider,
            ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    advance(player)
        .untilAdPositionAtLeast(
            /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* adPositionMs= */ 1_000L);
    assertThat(emittedMetadata).isEmpty();
    adPlaybackTracker.setPlayer(null);
    adPlaybackTracker.setPlayer(player);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.isPlayingAd()).isTrue();

    advance(player).untilState(Player.STATE_ENDED);

    assertThat(emittedMetadata).containsExactly(new Metadata(metadataTimeUs, adEventMessage));
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void resetAllAds_whilePrerollBuffering_deliversPendingMetadataOnce() throws Exception {
    EventMessage prerollEventMessage =
        new EventMessage(
            "urn:google:ad-beacon",
            "preroll-reset",
            /* durationMs= */ 1_000L,
            /* id= */ 17L,
            new byte[] {17});
    byte[] encodedPrerollEmsg = new EventMessageEncoder().encode(prerollEventMessage);
    Timeline contentTimeline = createVodContentTimeline();
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L, 30 * C.MICROS_PER_SECOND)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 1, AD_DURATION_US)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_1)
            .withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
    fakeAdsLoader.setInitialAdPlaybackState(ADS_ID, initialState);
    AtomicReference<@Nullable FakeSampleStream> videoStreamRef = new AtomicReference<>();
    AtomicReference<@Nullable FakeSampleStream> emsgStreamRef = new AtomicReference<>();
    MediaSource.Factory adMediaSourceFactory =
        new ForwardingMediaSourceFactory(createDefaultAdMediaSourceFactory()) {
          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            Timeline adTimeline = createAdTimeline(AD_DURATION_US);
            if (mediaItem.equals(AD_MEDIA_ITEM_0)) {
              return createFakeMediaSourceCapturingSampleStreams(
                  adTimeline,
                  (format, mediaPeriodId) ->
                      Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)
                          ? ImmutableList.of(
                              sample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME, encodedPrerollEmsg),
                              END_OF_STREAM_ITEM)
                          : ImmutableList.of(),
                  videoStreamRef,
                  emsgStreamRef);
            }
            return new FakeMediaSource(adTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
          }
        };
    AdsMediaSource adsMediaSource =
        createAdsMediaSource(
            contentTimeline, adMediaSourceFactory, fakeAdsLoader, adViewProvider, ADS_ID);
    List<Metadata> emittedMetadata = recordEmittedMetadata(player);
    player.setMediaSource(adsMediaSource);
    player.prepare();
    player.play();
    runMainLooperUntil(() -> !emittedMetadata.isEmpty());
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    verify(mockSdkBridge, never()).onAdStarted(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());

    adPlaybackTracker.resetAllAds(ADS_ID, /* resetErrorAds= */ true);
    appendAndWriteSamples(
        player,
        checkNotNull(videoStreamRef.get()),
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(
            ADS_ID,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            new Metadata(/* presentationTimeUs= */ 0L, prerollEventMessage));
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  private ExoPlayer buildPlayerWithMetadataRenderer() {
    TestExoPlayerBuilder builder =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext());
    Clock playerClock = builder.getClock();
    return builder
        .setRenderersFactory(
            (eventHandler,
                videoRendererEventListener,
                audioRendererEventListener,
                textRendererOutput,
                metadataRendererOutput) ->
                new Renderer[] {
                  new FakeVideoRenderer(
                      playerClock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                      videoRendererEventListener),
                  new MetadataRenderer(metadataRendererOutput, eventHandler.getLooper())
                })
        .build();
  }

  private static MediaSource.Factory createAdMediaSourceFactoryWithEmsg(
      long durationUs, Map<MediaItem, byte[]> encodedEmsgByMediaItem) {
    return createAdMediaSourceFactoryWithEmsg(
        durationUs, /* sampleTimeUs= */ 1_000_000L, encodedEmsgByMediaItem);
  }

  private static MediaSource.Factory createAdMediaSourceFactoryWithEmsg(
      long durationUs, long sampleTimeUs, Map<MediaItem, byte[]> encodedEmsgByMediaItem) {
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
        Timeline adTimeline = createAdTimeline(durationUs);
        byte @Nullable [] encodedEmsg = encodedEmsgByMediaItem.get(mediaItem);
        if (encodedEmsg != null) {
          return createFakeMediaSourceWithEmsg(adTimeline, sampleTimeUs, encodedEmsg);
        }
        return new FakeMediaSource(adTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
      }
    };
  }

  private static FakeMediaSource createFakeMediaSourceWithEmsg(
      Timeline timeline, byte[] encodedEmsg) {
    return createFakeMediaSourceWithEmsg(timeline, /* sampleTimeUs= */ 1_000_000L, encodedEmsg);
  }

  private static FakeMediaSource createFakeMediaSourceWithEmsg(
      Timeline timeline, long sampleTimeUs, byte[] encodedEmsg) {
    return new FakeMediaSource.Builder()
        .setTimeline(timeline)
        .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, EMSG_FORMAT)
        .setTrackDataFactory((format, mediaPeriodId) -> {
          if (Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_EMSG)) {
            return ImmutableList.of(
                sample(sampleTimeUs, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg), END_OF_STREAM_ITEM);
          }
          return ImmutableList.of(
              sample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME, new byte[] {0}),
              END_OF_STREAM_ITEM);
        })
        .build();
  }

  private static FakeMediaSource createFakeMediaSourceCapturingSampleStreams(
      Timeline timeline,
      FakeMediaPeriod.TrackDataFactory trackDataFactory,
      AtomicReference<@Nullable FakeSampleStream> videoStreamRef,
      AtomicReference<@Nullable FakeSampleStream> emsgStreamRef) {
    TrackGroupArray trackGroupArray =
        new TrackGroupArray(
            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT), new TrackGroup(EMSG_FORMAT));
    return new FakeMediaSource(
        timeline,
        DrmSessionManager.DRM_UNSUPPORTED,
        trackDataFactory,
        /* syncSampleTimesUs= */ null,
        trackGroupArray) {
      @Override
      protected MediaPeriod createMediaPeriod(
          MediaPeriodId id,
          TrackGroupArray trackGroupArray,
          Allocator allocator,
          MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
          DrmSessionManager drmSessionManager,
          DrmSessionEventListener.EventDispatcher drmEventDispatcher,
          @Nullable TransferListener transferListener) {
        return createFakeMediaPeriodCapturingSampleStreams(
            trackGroupArray,
            allocator,
            trackDataFactory,
            mediaSourceEventDispatcher,
            drmSessionManager,
            drmEventDispatcher,
            videoStreamRef,
            emsgStreamRef);
      }
    };
  }

  private static FakeMediaPeriod createFakeMediaPeriodCapturingSampleStreams(
      TrackGroupArray trackGroupArray,
      Allocator allocator,
      FakeMediaPeriod.TrackDataFactory trackDataFactory,
      MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
      DrmSessionManager drmSessionManager,
      DrmSessionEventListener.EventDispatcher drmEventDispatcher,
      AtomicReference<@Nullable FakeSampleStream> videoStreamRef,
      AtomicReference<@Nullable FakeSampleStream> emsgStreamRef) {
    return new FakeMediaPeriod(
        trackGroupArray,
        allocator,
        trackDataFactory,
        mediaSourceEventDispatcher,
        drmSessionManager,
        drmEventDispatcher,
        /* deferOnPrepared= */ false) {
      @Override
      public long getBufferedPositionUs() {
        @Nullable FakeSampleStream videoStream = videoStreamRef.get();
        if (videoStream == null) {
          return super.getBufferedPositionUs();
        }
        if (videoStream.isLoadingFinished()) {
          return C.TIME_END_OF_SOURCE;
        }
        long largestQueuedTimestampUs = videoStream.getLargestQueuedTimestampUs();
        return largestQueuedTimestampUs == Long.MIN_VALUE ? 0L : largestQueuedTimestampUs;
      }

      @Override
      protected FakeSampleStream createSampleStream(
          Allocator allocator,
          MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
          DrmSessionManager drmSessionManager,
          DrmSessionEventListener.EventDispatcher drmEventDispatcher,
          Format initialFormat,
          List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
        FakeSampleStream sampleStream =
            super.createSampleStream(
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                fakeSampleStreamItems);
        if (Objects.equals(initialFormat.sampleMimeType, MimeTypes.APPLICATION_EMSG)) {
          emsgStreamRef.set(sampleStream);
        } else {
          videoStreamRef.set(sampleStream);
        }
        return sampleStream;
      }
    };
  }

  private static List<Metadata> recordEmittedMetadata(Player player) {
    List<Metadata> emittedMetadata = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onMetadata(Metadata metadata) {
            emittedMetadata.add(metadata);
          }
        });
    return emittedMetadata;
  }

  private static Timeline createAdTimeline(long durationUs) {
    return new FakeTimeline(
        new TimelineWindowDefinition.Builder().setDurationUs(durationUs).build());
  }

  private static void appendAndWriteSamples(
      ExoPlayer player,
      FakeSampleStream sampleStream,
      List<FakeSampleStream.FakeSampleStreamItem> items) {
    player
        .createMessage((messageType, payload) -> {
          sampleStream.append(items);
          sampleStream.writeData(/* startPositionUs= */ 0L);
        })
        .send();
  }
}
