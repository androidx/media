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
import static androidx.media3.common.AdPlaybackState.AD_STATE_SKIPPED;
import static androidx.media3.common.AdPlaybackState.AD_STATE_UNAVAILABLE;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SKIP;
import static androidx.media3.common.Player.STATE_READY;
import static androidx.media3.common.Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED;
import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.getClosestSegmentBoundaryUs;
import static androidx.media3.exoplayer.hls.HlsInterstitialsTestUtil.getJsonAssetList;
import static androidx.media3.exoplayer.hls.HlsInterstitialsTestUtil.getJsonAssetListWithSkipInformation;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.SNAP_TYPE_IN;
import static androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial.SNAP_TYPE_OUT;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.DEFAULT_TIMEOUT_MS;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.createRobolectricConditionVariable;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.play;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AdPlaybackState.SkipInfo;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.PlayerMessage;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.AdsMediaSourceSessionManager;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.AdsResumptionState;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.Asset;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.AssetList;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.Listener;
import androidx.media3.exoplayer.hls.HlsInterstitialsAdsLoader.PendingSnapInResolution;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist.Interstitial;
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.source.ads.AdsLoader;
import androidx.media3.exoplayer.source.ads.AdsMediaSource;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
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

/** Unit tests for {@link HlsInterstitialsAdsLoaderTest}. */
@SuppressWarnings({"DataFlowIssue"})
@RunWith(AndroidJUnit4.class)
public class HlsInterstitialsAdsLoaderTest {

  private static final long TIMEOUT_MS = 1_000L;

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  @Mock private HlsInterstitialsAdsLoader.Listener mockAdsLoaderListener;
  @Mock private AdsLoader.EventListener mockEventListener;
  // TODO: b/591672679 - Migrate all tests in this class to a real ExoPlayer and remove mockPlayer.
  @Mock private ExoPlayer mockPlayer;
  @Mock private AdViewProvider mockAdViewProvider;

  private JsonUriResolver jsonUriResolver;
  private HlsInterstitialsAdsLoader adsLoader;
  private AssetListLoadingListener assetListLoadingListener;
  private MediaItem.AdsConfiguration adsConfiguration;
  private MediaItem contentMediaItem;
  private TimelineWindowDefinition contentWindowDefinition;
  private DataSpec adTagDataSpec;
  private AdsMediaSource adsMediaSource;
  private @Nullable ExoPlayer player;

  @Before
  public void setUp() {
    when(mockPlayer.getApplicationLooper()).thenReturn(Looper.myLooper());
    jsonUriResolver = new JsonUriResolver();
    adsLoader = new HlsInterstitialsAdsLoader(() -> new ByteArrayDataSource(jsonUriResolver));
    adsLoader.addListener(mockAdsLoaderListener);
    assetListLoadingListener = new AssetListLoadingListener();
    adsLoader.addListener(assetListLoadingListener);
    adsConfiguration = new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId").build();
    // The HLS media item to play.
    contentMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media.m3u8")
            .setAdsConfiguration(adsConfiguration)
            .build();
    // The content timeline with AdPlaybackState.NONE.
    contentWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setDurationUs(90_000_000L)
            .setWindowPositionInFirstPeriodUs(0L)
            .setMediaItem(contentMediaItem)
            .build();
    adTagDataSpec = new DataSpec(Uri.EMPTY);
    // The ads media source using the ads loader.
    adsMediaSource =
        (AdsMediaSource)
            new HlsInterstitialsAdsLoader.AdsMediaSourceFactory(
                    adsLoader,
                    mockAdViewProvider,
                    (Context) ApplicationProvider.getApplicationContext())
                .createMediaSource(contentMediaItem);
  }

  @After
  public void tearDown() {
    jsonUriResolver.allowBlockingLoadToFinish.open();
    if (player != null) {
      player.release();
    }
    adsLoader.release();
  }

  @Test
  public void setSupportedContentTypes_hlsNotSupported_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setSupportedContentTypes(C.CONTENT_TYPE_DASH));
  }

  @Test
  public void start_playerNotSet_throwsException() {
    assertThrows(
        NullPointerException.class,
        () ->
            adsLoader.start(
                adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener));
  }

  @Test
  public void start_nonHlsMediaItem_emptyAdPlaybackState() {
    MediaItem mp4MediaItem =
        new MediaItem.Builder()
            .setUri("http:///example.com/media.mp4")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId").build())
            .build();
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            defaultMediaSourceFactory.createMediaSource(mp4MediaItem),
            new DataSpec(Uri.EMPTY),
            "adsId",
            defaultMediaSourceFactory,
            adsLoader,
            mockAdViewProvider);
    when(mockPlayer.getCurrentTimeline())
        .thenReturn(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setDynamic(true)
                    .setDurationUs(C.TIME_UNSET)
                    .setMediaItem(mp4MediaItem)
                    .build()));
    adsLoader.setPlayer(mockPlayer);

    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);

    verify(mockEventListener).onAdPlaybackState(new AdPlaybackState("adsId"));
  }

  @Test
  public void start_twiceWithIdenticalAdsId_throwIllegalStateException() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    verify(mockAdsLoaderListener)
        .onStart(contentMediaItem, adsMediaSource.getAdsId(), mockAdViewProvider);

    assertThrows(
        IllegalStateException.class,
        () ->
            adsLoader.start(
                adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener));

    verifyNoMoreInteractions(mockAdsLoaderListener);
  }

  @Test
  public void start_twiceWithIdenticalUnsupportedAdsId_throwIllegalStateException() {
    MediaItem mp4MediaItem =
        new MediaItem.Builder()
            .setUri("http:///example.com/media.mp4")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId").build())
            .build();
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            defaultMediaSourceFactory.createMediaSource(mp4MediaItem),
            new DataSpec(Uri.EMPTY),
            "adsId",
            defaultMediaSourceFactory,
            adsLoader,
            mockAdViewProvider);
    when(mockPlayer.getCurrentTimeline())
        .thenReturn(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setDynamic(true)
                    .setDurationUs(C.TIME_UNSET)
                    .setMediaItem(mp4MediaItem)
                    .build()));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);

    assertThrows(
        IllegalStateException.class,
        () ->
            adsLoader.start(
                adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener));

    verifyNoMoreInteractions(mockAdsLoaderListener);
  }

  @Test
  public void start_resumptionStateAvailable_resumptionStateUsedAndEventListenerCalled() {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0, 10L, C.TIME_END_OF_SOURCE)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdCount(/* adGroupIndex= */ 1, 2)
            .withAdCount(/* adGroupIndex= */ 2, 3)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com"));
    adsLoader.addAdResumptionState(new AdsResumptionState("adsId", adPlaybackState));
    adsLoader.setPlayer(mockPlayer);

    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    adsLoader.stop(adsMediaSource, mockEventListener);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    verify(mockAdsLoaderListener)
        .onStop(any(), eq("adsId"), adPlaybackStateArgumentCaptor.capture());
    assertThat(adPlaybackStateArgumentCaptor.getAllValues())
        .containsExactly(adPlaybackState, adPlaybackState);
    verify(mockAdsLoaderListener).onStart(eq(contentMediaItem), eq("adsId"), isNotNull());
    assertThat(adsLoader.removeAdResumptionState("adsId")).isFalse();
  }

  @Test
  public void addAdResumptionState_whileAdsIdIsActive_ignored() throws IOException {
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main2.0.ts\n"
            + "#EXTINF:6,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n",
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    adsLoader.addAdResumptionState(new AdsResumptionState("adsId", new AdPlaybackState("adsId")));

    assertThat(adsLoader.getAdsResumptionStates())
        .containsExactly(
            new AdsResumptionState(
                "adsId",
                new AdPlaybackState("adsId", 0L)
                    .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                    .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                    .withAvailableAdMediaItem(
                        /* adGroupIndex= */ 0,
                        /* adIndexInAdGroup= */ 0,
                        new MediaItem.Builder()
                            .setUri("http://example.com/media-0-0.m3u8")
                            .setMimeType("application/x-mpegURL")
                            .build())));
    assertThat(adsLoader.removeAdResumptionState("adsId")).isFalse();
  }

  @Test
  public void addAdResumptionState_withLivePostRollHolder_throwsIllegalArgumentException() {
    AdsResumptionState adsResumptionState =
        new AdsResumptionState(
            "adsId",
            new AdPlaybackState("adsId")
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false));

    assertThrows(
        IllegalArgumentException.class, () -> adsLoader.addAdResumptionState(adsResumptionState));
  }

  @Test
  public void getAdsResumptionStates_withLivePostRollPlaceholder_ignored() throws IOException {
    List<AdPlaybackState> adPlaybackStates =
        callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
            adsLoader,
            /* startAdsLoader= */ true,
            /* windowOffsetInFirstPeriodUs= */ 0L,
            "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n"
                + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                + "#EXTINF:6,\nmain0.0.ts\n"
                + "#EXTINF:6,\nmain1.0.ts\n"
                + "#EXTINF:6,\nmain2.0.ts\n"
                + "#EXTINF:6,\nmain3.0.ts\n"
                + "#EXTINF:6,\nmain4.0.ts\n"
                + "\n");

    // active ad playback state with live post roll is ignored.
    assertThat(adsLoader.getAdsResumptionStates()).isEmpty();

    // Stop to verify that there was an active ad playback state when calling getAdResumptionStates.
    adsLoader.stop(adsMediaSource, mockEventListener);
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockAdsLoaderListener).onStop(any(), eq("adsId"), adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues()).isEqualTo(adPlaybackStates);
  }

  @Test
  public void getAdsResumptionStates_returnsResumptionStateOfActiveAdsIds() throws IOException {
    String secondPlaylistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main2.0.ts\n"
            + "#EXTINF:6,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-1.m3u8\""
            + "\n";
    HlsMediaPlaylist secondMediaPlaylist =
        (HlsMediaPlaylist)
            new HlsPlaylistParser()
                .parse(
                    Uri.EMPTY, new ByteArrayInputStream(Util.getUtf8Bytes(secondPlaylistString)));
    HlsManifest secondHlsManifest =
        new HlsManifest(/* multivariantPlaylist= */ null, secondMediaPlaylist);
    TimelineWindowDefinition secondInitialTimelineWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setPlaceholder(true)
            .setDynamic(true)
            .setDurationUs(C.TIME_UNSET)
            .setWindowPositionInFirstPeriodUs(0)
            .setMediaItem(MediaItem.fromUri("http://example.com/2.m3u8"))
            .build();
    AdsMediaSource secondAdsMediaSource =
        new AdsMediaSource(
            new FakeMediaSource(new FakeTimeline(secondInitialTimelineWindowDefinition)),
            new DataSpec(secondInitialTimelineWindowDefinition.mediaItem.localConfiguration.uri),
            "adsId2",
            new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext()),
            adsLoader,
            mockAdViewProvider);
    AdsResumptionState firstAdsResumptionState =
        new AdsResumptionState(
            "adsId",
            new AdPlaybackState("adsId", 0L)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType("application/x-mpegURL")
                        .build()));
    AdsResumptionState secondAdsResumptionState =
        new AdsResumptionState(
            "adsId2",
            new AdPlaybackState("adsId2", C.TIME_END_OF_SOURCE)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad1-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-1.m3u8")
                        .setMimeType("application/x-mpegURL")
                        .build()));

    // Start the first adsId with a pre roll.
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main2.0.ts\n"
            + "#EXTINF:6,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n",
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    assertThat(adsLoader.getAdsResumptionStates()).containsExactly(firstAdsResumptionState);

    // Start a second adsId with a post roll.
    adsLoader.start(
        secondAdsMediaSource,
        new DataSpec(Uri.EMPTY),
        "adsId2",
        mockAdViewProvider,
        mockEventListener);
    adsLoader.handleContentTimelineChanged(
        secondAdsMediaSource,
        new FakeTimeline(
            new Object[] {secondHlsManifest},
            secondInitialTimelineWindowDefinition
                .buildUpon()
                .setDurationUs(secondMediaPlaylist.durationUs)
                .setDynamic(false)
                .setPlaceholder(false)
                .build()));

    assertThat(adsLoader.getAdsResumptionStates())
        .containsExactly(firstAdsResumptionState, secondAdsResumptionState);

    // Stop the first ads media source.
    adsLoader.stop(adsMediaSource, mockEventListener);

    assertThat(adsLoader.getAdsResumptionStates()).containsExactly(secondAdsResumptionState);

    // Stop the second ads media source.
    adsLoader.stop(secondAdsMediaSource, mockEventListener);

    assertThat(adsLoader.getAdsResumptionStates()).isEmpty();
  }

  @Test
  public void removeAdResumptionState_removesAvailableResumptionState() {
    AdsResumptionState adsResumptionState =
        new AdsResumptionState("adsId", new AdPlaybackState("adsId"));
    adsLoader.addAdResumptionState(adsResumptionState);

    assertThat(adsLoader.removeAdResumptionState("adsId")).isTrue();
    assertThat(adsLoader.removeAdResumptionState("adsId")).isFalse();
  }

  @Test
  public void clearAllAdResumptionStates_removesAvailableResumptionState() {
    adsLoader.addAdResumptionState(new AdsResumptionState("adsId", new AdPlaybackState("adsId")));
    adsLoader.addAdResumptionState("adsId2", new AdPlaybackState("adsId2"));

    adsLoader.clearAllAdResumptionStates();

    assertThat(adsLoader.removeAdResumptionState("adsId")).isFalse();
  }

  @Test
  public void handleContentTimelineChanged_preMidAndPostRolls_translatedToAdPlaybackState()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main2.0.ts\n"
            + "#EXTINF:6,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:55.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-2-0.m3u8\"\n";

    AdPlaybackState actual =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 1,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    AdPlaybackState expected =
        new AdPlaybackState("adsId", 0L, 15_000_000L, C.TIME_END_OF_SOURCE)
            .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET)
            .withAdDurationsUs(/* adGroupIndex= */ 1, C.TIME_UNSET)
            .withAdDurationsUs(/* adGroupIndex= */ 2, C.TIME_UNSET)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdCount(/* adGroupIndex= */ 2, 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 0L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 2, 0L)
            .withAdId(0, 0, "ad0-0")
            .withAdId(1, 0, "ad1-0")
            .withAdId(2, 0, "ad2-0")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build())
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-1-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build())
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 2,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-2-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  public void handleContentTimelineChanged_clippedWindow_translatedToClippedWindow()
      throws IOException {
    AdPlaybackState actual =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                + "#EXTINF:6,\nmain1.0.ts\n"
                + "#EXTINF:6,\nmain2.0.ts\n"
                + "#EXTINF:6,\nmain3.0.ts\n"
                + "#EXTINF:6,\nmain4.0.ts\n" // ends at 24_000_000 -> 21:56:04.000Z
                + "#EXT-X-ENDLIST"
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad0-0\"," // pre roll
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:55:44.000Z\","
                + "CUE=\"PRE\"," // Explicit pre roll. Aligned to clip start.
                + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad1-0\"," // ignored
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:55:42.999Z\"," // non-pre roll behind clipped window
                + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad2-0\"," // ignored
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:55:39.999Z\"," // snaps to the playlist window start
                + "X-SNAP=\"OUT\""
                + "X-ASSET-URI=\"http://example.com/media-2-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad3-0\"," // mid roll at 15_000_000
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:55:55.000Z\","
                + "X-ASSET-URI=\"http://example.com/media-3-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad4-0\"," // post roll 0
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:56:00.321Z\"," // exact match at end of clip
                + "X-ASSET-URI=\"http://example.com/media-4-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad4-1\"," // ignored
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:56:00.322Z\"," // after end of clip
                + "X-ASSET-URI=\"http://example.com/media-4-1.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad4-2\"," // post roll 1
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2050-01-02T21:55:08.000Z\","
                + "CUE=\"POST\"," // explicit post roll
                + "X-ASSET-URI=\"http://example.com/media-4-2.m3u8\"\n",
            adsLoader,
            /* windowIndex= */ 1,
            6_000_123L, // clipped to 6s after start of period
            20_321_000L); // clipped to 4s before end of period
    assertThat(actual)
        .isEqualTo(
            new AdPlaybackState("adsId", 6_000_123L, 15_000_000L, C.TIME_END_OF_SOURCE)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withAdCount(/* adGroupIndex= */ 2, 2)
                .withAdId(0, 0, "ad0-0")
                .withAdId(1, 0, "ad3-0")
                .withAdId(2, 0, "ad4-0")
                .withAdId(2, 1, "ad4-2")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-3-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-4-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-4-2.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_3preRolls_mergedIntoSinglePreRollAdGroup()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 3,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", 0L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-2")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-2.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_3midRolls_mergedIntoSingleMidRollAdGroup()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 4_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-2")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-2.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_3postRolls_mergedIntoSinglePostRollAdGroup()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6,\n"
                    + "main1.0.ts\n"
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:30.000Z\","
                    + "CUE=\"POST\"," // cued as post roll
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-1\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.000Z\"," // exact match
                    + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-2\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.001Z\"," // late but snaps to post roll.
                    + "X-SNAP=\"OUT\""
                    + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-3\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.001Z\"," // late and hence ignored.
                    + "X-ASSET-URI=\"http://example.com/media-0-3.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ C.TIME_END_OF_SOURCE)
                .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-2")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-2.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_midRollAndPostRollNotInOrder_insertedCorrectly()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.500Z\","
            + "CUE=\"POST\","
            + "X-PLAYOUT-LIMIT=3,"
            + "X-ASSET-URI=\"http://example.com/media-2-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:42.000Z\","
            + "X-PLAYOUT-LIMIT=2.0,"
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.000Z\","
            + "X-PLAYOUT-LIMIT=1,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState(
                    "adsId", /* adGroupTimesUs...= */ 1_000_000L, 2_000_000L, C.TIME_END_OF_SOURCE)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 1, 2_000_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 2, 3_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
                .withAdCount(/* adGroupIndex= */ 2, /* adCount= */ 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 0L)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 2, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAdId(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, "ad2-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-2-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_resumeOffsetSetToZero_contentResumeOffsetUsIsZero()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "DURATION=2.0,"
            + "X-PLAYOUT-LIMIT=1.0,"
            + "CUE=\"PRE\","
            + "X-RESUME-OFFSET=0.0,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-PLAYOUT-LIMIT=1.0,"
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000_000L, 1_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_unknownDuration_handledAsZeroForContentResumeOffsetUs()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-PLAYOUT-LIMIT=1.0,"
            + "CUE=\"PRE\","
            + "X-RESUME-OFFSET=0.0,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 1_000_000L, C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_durationPlayoutLimitAndContentOffset_correctPrecedence()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            // no duration, no resume offset, no playout limit
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            // duration set, no playout limit, no resume offset
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "DURATION=1.0," // added to resume offset
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n"
            // duration set, playout limit > duration, no resume offset
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "DURATION=1.0," // added to resume offset
            + "X-PLAYOUT-LIMIT=2.1,"
            + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
            + "\n"
            // duration set, playout limit set, resume offset set
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-3\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "DURATION=1.0,"
            + "X-PLAYOUT-LIMIT=2.1,"
            + "X-RESUME-OFFSET=3.2," // added to resume offset
            + "X-ASSET-URI=\"http://example.com/media-0-3.m3u8\""
            + "\n"
            // duration set, no playout limit, resume offset set
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-4\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "DURATION=1.0,"
            + "X-RESUME-OFFSET=3.2," // added to resume offset
            + "X-ASSET-URI=\"http://example.com/media-0-4.m3u8\""
            + "\n"
            // duration set, playout limit < duration, no resume offset
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-5\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "DURATION=3.0,"
            + "X-PLAYOUT-LIMIT=2.1," // added to resume offset
            + "X-ASSET-URI=\"http://example.com/media-0-5.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 4_000_000L)
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0,
                    C.TIME_UNSET,
                    C.TIME_UNSET,
                    2_100_000L,
                    2_100_000L,
                    C.TIME_UNSET,
                    2_100_000L)
                .withAdCount(/* adGroupIndex= */ 0, 6)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_500_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-2")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 3, "ad0-3")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 4, "ad0-4")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 5, "ad0-5")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-2.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 3,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-3.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 4,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-4.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 5,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-5.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_playoutLimitSet_playoutLimitUsedAsAdDuration()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "END-DATE=\"2020-01-02T21:55:42.123Z\","
            + "DURATION=2.0,"
            + "PLANNED-DURATION=3.0,"
            + "X-PLAYOUT-LIMIT=4.0,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 1_123_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 4_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 2_000_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void
      handleContentTimelineChanged_playoutLimitOnlyWithoutDuration_setsAdDurationAndZeroContentResumeOffset()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-PLAYOUT-LIMIT=4.0,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 1_123_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 4_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_endDateSet_durationAndContentResumeOffsetSetCorrectly()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "END-DATE=\"2020-01-02T21:55:42.246Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 1_123_000L)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_123_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void
      handleContentTimelineChanged_withPlannedDurationSet_durationUnsetAndContentResumeOffsetSetCorrectly()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "PLANNED-DURATION=2.234," // used as duration fallback to calculate the resume offset
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 1_123_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 2_234_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapOut_snapToClosestSegmentBoundaryOfStartPosition()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.ts\n"
                    + "#EXTINF:6.111,\nmain2.ts\n"
                    + "#EXTINF:6.111,\nmain3.ts\n" // end of window: 18_333_000 -> 21:55:58.333
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // post roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:58.000Z\"," // snap to 21:55:58.333
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\"," // mid roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.000Z\"," // snap to 21:55:46.111
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad3-0\"," // pre roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.123Z\"," // snap to 21:55:40.000
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-3-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState(
                    "adsId", /* adGroupTimesUs...= */ 0L, 6_111_000L, C.TIME_END_OF_SOURCE)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withAdCount(/* adGroupIndex= */ 2, 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad3-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAdId(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-3-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapOutLive_snapToClosestSegmentBoundaryOfStartPosition()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 2_000_123L, // window offset!
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // mid roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.000\"," // snap to 6.111 + 2_000_123
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\"," // mid roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:52.999Z\"," // snap to 12.222 + 2_000_123
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad2-0\"," // mid roll at end of window
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2050-01-02T21:56:04.000Z\"," // snap to 18.333 + 2_000_123
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-2-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n" // 2s offset in period
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n"
                    + "#EXTINF:6.111,\nmain3.0.ts\n")) // window end time at 18.333 -> 21:55:58.333
        .containsExactly(
            new AdPlaybackState(
                    "adsId", /* adGroupTimesUs...= */ 8_111_123L, 14_222_123L, 20_333_123L)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withAdCount(/* adGroupIndex= */ 2, 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAdId(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, "ad2-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-2-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapIn_snapToClosestSegmentBoundaryOfResumptionPosition()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.ts\n"
                    + "#EXTINF:6.111,\nmain2.ts\n" // segment start at 6.111
                    + "#EXTINF:6.111,\nmain3.ts\n" // end of window at 18.333
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.000\"," //
                    + "X-SNAP=\"IN\","
                    + "DURATION=3.222,"
                    + "X-PLAYOUT-LIMIT=3.222,"
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:52.222\","
                    + "X-SNAP=\"IN\","
                    + "DURATION=4.333,"
                    + "X-PLAYOUT-LIMIT=4.333,"
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 12_222_000)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 6_111_000L)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 6_111_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 3_222_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 1, 4_333_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapInWithExplicitResumeOffset_usesExplicitResumeOffset()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.ts\n"
                    + "#EXTINF:6.111,\nmain2.ts\n" // segment start at 6.111
                    + "#EXTINF:6.111,\nmain3.ts\n" // end of window at 18.333
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.000\"," //
                    + "X-SNAP=\"IN\","
                    + "X-RESUME-OFFSET=1.234,"
                    + "X-PLAYOUT-LIMIT=3.222,"
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:52.222\","
                    + "X-SNAP=\"IN\","
                    + "X-RESUME-OFFSET=2.345,"
                    + "X-PLAYOUT-LIMIT=4.333,"
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 12_222_000)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 1_234_000L)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 2_345_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 3_222_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 1, 4_333_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void
      handleContentTimelineChanged_snapInLive_snapToClosestSegmentBoundaryOfResumptionPosition()
          throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 123L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.111\","
                    + "PLANNED-DURATION=4.333,"
                    + "X-SNAP=\"IN\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:52.332\","
                    + "X-SNAP=\"IN\","
                    + "DURATION=4.333,"
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.ts\n"
                    + "#EXTINF:6.111,\nmain2.ts\n" // segment start at 6.111
                    + "#EXTINF:6.111,\nmain3.ts\n")) // segment start at 12.222
        .containsExactly(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 111_123L, 12_332_123L)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 6_000_000L)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 6_001_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapInFarBeforeOrAfterWindow_ignored()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // pre roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:39.999\"," // Starts behind live window: ignore
                    + "X-SNAP=\"IN\","
                    + "X-PLAYOUT-LIMIT=1.0,"
                    + "X-RESUME-OFFSET=1.0,"
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\"," // ignored
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.112\"," // Before end of window.
                    + "X-SNAP=\"IN\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(new AdPlaybackState("adsId"));
  }

  @Test
  public void handleContentTimelineChanged_snapInLiveBeforeOrAfterWindow_ignored()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // pre roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:39.999Z\"," // Starts behind start of window.
                    + "X-PLAYOUT-LIMIT=1.0,"
                    + "X-RESUME-OFFSET=0.0,"
                    + "X-SNAP=\"IN\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\"," // midroll starts 3x target duration before window: ignored
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:56:10.223\","
                    + "X-SNAP=\"IN\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n" // end of window: 12:222 - 21:55:52.222
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId")
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false));
  }

  @Test
  public void
      handleContentTimelineChanged_snapInLiveEndsBeforeWindowEnds_deferredResumeOffsetCalculation()
          throws IOException {
    AdPlaybackState expectedAdPlaybackState =
        new AdPlaybackState("adsId", 6_111_000L)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_000_000L)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // pre roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:48.111Z\"," // snap OUT to start of segment
                    + "DURATION=10.000," // snap IN to end of playlist: 12_222
                    + "X-SNAP=\"OUT,IN\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // end of window: 12:222 - 21:55:52.222
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // pre roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.111Z\","
                    + "DURATION=10.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // end of window: 12:222 - 21:55:52.222
                    + "#EXTINF:6.111,\nmain3.0.ts\n" // new segment triggers deferred resolution
                    + "\n"))
        .containsExactly(
            expectedAdPlaybackState,
            expectedAdPlaybackState.withContentResumeOffsetUs(/* adGroupIndex= */ 0, 12_222_000L));
  }

  @Test
  public void
      handleContentTimelineChanged_snapInLiveWithPlayoutLimitLessThanDuration_deferredResumeOffsetUsesPlayoutLimit()
          throws IOException {
    AdPlaybackState expectedAdPlaybackState =
        new AdPlaybackState("adsId", 6_111_000L)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 8_000_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 8_000_000L)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());

    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.111Z\","
                    + "DURATION=15.000,"
                    + "X-PLAYOUT-LIMIT=8.000,"
                    + "X-SNAP=\"OUT,IN\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // end of window: 12:222 - 21:55:52.222
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.111Z\","
                    + "DURATION=15.000,"
                    + "X-PLAYOUT-LIMIT=8.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // end of window: 12:222 - 21:55:52.222
                    + "#EXTINF:6.111,\nmain3.0.ts\n" // new segment triggers deferred resolution
                    + "\n"))
        .containsExactly(
            expectedAdPlaybackState,
            expectedAdPlaybackState.withContentResumeOffsetUs(/* adGroupIndex= */ 0, 6_111_000L));
  }

  @Test
  public void handleContentTimelineChanged_snapInLiveMultipleDeferred_resolvesInOrder()
      throws IOException {
    AdPlaybackState firstAdPlaybackState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L, 6_111_000L)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 12_222_000L)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build())
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, 10_000_000L)
            .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-1-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());

    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.000Z\","
                    + "DURATION=10.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\"\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.111Z\","
                    + "DURATION=10.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\"\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n"
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:40.000Z\","
                    + "DURATION=10.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\"\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.111Z\","
                    + "DURATION=10.000,"
                    + "X-SNAP=\"IN,OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\"\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n"
                    + "#EXTINF:6.111,\nmain3.0.ts\n"
                    + "\n"))
        .containsExactly(
            firstAdPlaybackState,
            firstAdPlaybackState.withContentResumeOffsetUs(/* adGroupIndex= */ 1, 12_222_000L));
  }

  @Test
  public void
      handleContentTimelineChanged_snapInOut_snapToSameSegmentBoundaryMergedIntoSameAdGroup()
          throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // segment start at 6.111 -> 21:55:46.111
                    + "#EXTINF:6.111,\nmain3.0.ts\n" // segment start at 12.222 -> 21:55:52.222
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\"," // mid roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:45.000\"," // snaps OUT to 6_111_000
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-1\"," // mid roll
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:47.111\"," // snaps OUT to 6_111_000
                    + "X-SNAP=\"OUT,IN\","
                    + "DURATION=3.111," // Changed by snap IN to 6.111
                    + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 6_111_000L)
                .withAdCount(/* adGroupIndex= */ 0, 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 6_111_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void
      handleContentTimelineChanged_snapInOutLive_snapToSameSegmentBoundaryMergedInSameAdGroup()
          throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:45.000\"," // snaps OUT to 6_111_000L
                    + "X-SNAP=\"OUT,IN\","
                    + "DURATION=4.222," // snaps IN to 6.111
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-1\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:47.000\"," // snaps OUT to 6_111_000L
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain1.0.ts\n"
                    + "#EXTINF:6.111,\nmain2.0.ts\n" // segment start at 6.111 -> 21:55:46.111
                    + "#EXTINF:6.111,\nmain3.0.ts\n" // segment start at 12.222 -> 21:55:52.222
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 6_111_000L)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
                .withAdCount(/* adGroupIndex= */ 0, 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 6_111_000L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_snapOut_snapToExactTargetDurationBoundaryInWindow()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6.111,\nmain0.ts\n"
                    + "#EXTINF:6.111,\nmain1.ts\n"
                    + "#EXTINF:6.111,\nmain2.ts\n"
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "X-SNAP=\"OUT\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:46.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:58.000Z\","
                    + "X-SNAP=\"OUT\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 6_111_000L, C.TIME_END_OF_SOURCE)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withAdCount(/* adGroupIndex= */ 1, 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_noDurationSet_durationTimeUnset() throws IOException {
    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
                    + "#EXTINF:6,\n"
                    + "main1.0.ts\n"
                    + "#EXT-X-ENDLIST"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:55:41.123Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n",
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 1_123_000L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, 1)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()));
  }

  @Test
  public void handleContentTimelineChanged_livePlaylistWithoutInterstitials_hasLivePlaceholder()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                    + "#EXTINF:6,\nmain0.0.ts\n"
                    + "#EXTINF:6,\nmain1.0.ts\n"
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n"
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:1\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:06.000Z\n"
                    + "#EXTINF:6,\nmain1.0.ts\n"
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n"
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "#EXTINF:6,\nmain5.0.ts\n"
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId")
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false));
  }

  @Test
  public void
      handleContentTimelineChanged_threeLivePlaylistUpdatesUnplayed_correctAdPlaybackStateUpdates()
          throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:06.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                    + "#EXTINF:6,\nmain0.0.ts\n"
                    + "#EXTINF:6,\nmain1.0.ts\n" // ad0-0 cue point: 21:00:06
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n"
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:1\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:06.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:18.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\"\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:06.000Z\n"
                    + "#EXTINF:6,\nmain1.0.ts\n" // ad0-0 cue point: 21:00:06
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n" // ad1-0 cue point: 21:00:18
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "#EXTINF:6,\nmain5.0.ts\n"
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:2\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:18.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\"\n"
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-1\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:18.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-1-1.m3u8\"\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:12.000Z\n"
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n" // ad1-0 cue point: 21:00:18
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "#EXTINF:6,\nmain5.0.ts\n"
                    + "#EXTINF:6,\nmain6.0.ts\n"
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId", 6_000_000L)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false),
            new AdPlaybackState("adsId", 6_000_000L)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withNewAdGroup(1, 18_000_000L)
                .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
                .withAdId(1, 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false),
            new AdPlaybackState("adsId", 6_000_000L)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withNewAdGroup(1, 18_000_000L)
                .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 2)
                .withAdId(1, 0, "ad1-0")
                .withAdId(1, 1, "ad1-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false))
        .inOrder();
  }

  @Test
  public void handleContentTimelineChanged_livePreRollAndPostRoll_addPreRollIgnorePostRoll()
      throws IOException {

    List<AdPlaybackState> playbackStates =
        callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
            adsLoader,
            /* startAdsLoader= */ true,
            /* windowOffsetInFirstPeriodUs= */ 0L,
            "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad0-0\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T22:00:00.000Z\","
                + "CUE=\"POST\","
                + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                + "\n"
                + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                + "#EXTINF:6,\nmain0.0.ts\n"
                + "#EXTINF:6,\nmain1.0.ts\n"
                + "#EXTINF:6,\nmain2.0.ts\n"
                + "#EXTINF:6,\nmain3.0.ts\n"
                + "#EXTINF:6,\nmain4.0.ts\n"
                + "\n",
            "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad0-0\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T22:00:00.000Z\","
                + "CUE=\"POST\","
                + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad1-0\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"1970-01-02T20:00:00.000Z\","
                + "CUE=\"PRE\","
                + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                + "\n"
                + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:06.000Z\n"
                + "#EXTINF:6,\nmain1.0.ts\n" // pre-roll queue point
                + "#EXTINF:6,\nmain2.0.ts\n"
                + "#EXTINF:6,\nmain3.0.ts\n"
                + "#EXTINF:6,\nmain4.0.ts\n"
                + "#EXTINF:6,\nmain5.0.ts\n"
                + "\n");

    Window window = mockPlayer.getCurrentTimeline().getWindow(0, new Window());
    long expectedPreRollAdGroupTimeUs = window.positionInFirstPeriodUs + window.defaultPositionUs;
    assertThat(playbackStates)
        .containsExactly(
            new AdPlaybackState("adsId")
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false),
            new AdPlaybackState("adsId", expectedPreRollAdGroupTimeUs)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_livePreRollAndMidRolls_prerollWithDefaultPositionAndAdjustedAdGroupIndex()
          throws IOException {

    List<AdPlaybackState> playbackStates =
        callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
            adsLoader,
            /* startAdsLoader= */ true,
            /* windowOffsetInFirstPeriodUs= */ 0L,
            "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"preroll-id\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:00:00.000Z\","
                + "CUE=\"PRE\"," // preroll in 3rd position of interstitials
                + "X-ASSET-URI=\"http://example.com/media-preroll.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad0-0\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:00:06.000Z\","
                + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                + "\n"
                + "#EXT-X-DATERANGE:"
                + "ID=\"ad1-0\","
                + "CLASS=\"com.apple.hls.interstitial\","
                + "START-DATE=\"2020-01-02T21:00:28.000Z\","
                + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                + "\n"
                + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                + "#EXTINF:6,\nmain1.0.ts\n"
                + "#EXTINF:6,\nmain2.0.ts\n"
                + "#EXTINF:6,\nmain3.0.ts\n"
                + "#EXTINF:6,\nmain4.0.ts\n"
                + "#EXTINF:6,\nmain5.0.ts\n"
                + "\n");

    Window window = mockPlayer.getCurrentTimeline().getWindow(0, new Window());
    long expectedPreRollAdGroupTimeUs = window.positionInFirstPeriodUs + window.defaultPositionUs;
    assertThat(playbackStates)
        .containsExactly(
            new AdPlaybackState("adsId", 6_000_000L, expectedPreRollAdGroupTimeUs, 28_000_000L)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
                .withAdCount(/* adGroupIndex= */ 2, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "preroll-id")
                .withAdId(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-preroll.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 2,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false));
  }

  @Test
  public void
      handleContentTimelineChanged_livePlaylistUpdateNewAdAfterPlayedAd_correctAdPlaybackStateUpdates()
          throws IOException {
    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0L,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:06.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:6,\nmain0.0.ts\n"
            + "#EXTINF:6,\nmain1.0.ts\n" // ad0-0 cue point: 21:00:06
            + "#EXTINF:6,\nmain2.0.ts\n"
            + "#EXTINF:6,\nmain3.0.ts\n"
            + "#EXTINF:6,\nmain4.0.ts\n"
            + "\n");
    reset(mockEventListener);
    // Mark ad as played by a automatic discontinuity from the ad to the content.
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();
    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            DISCONTINUITY_REASON_AUTO_TRANSITION);
    verify(mockEventListener)
        .onAdPlaybackState(
            new AdPlaybackState("adsId", 6_000_000L)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    reset(mockEventListener);

    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ false,
                /* windowOffsetInFirstPeriodUs= */ 6_000_000L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:1\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:06.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:18.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\"\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:06.000Z\n"
                    + "#EXTINF:6,\nmain1.0.ts\n" // ad0-0 cue point: 21:00:06
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n"
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "#EXTINF:6,\nmain5.0.ts\n" // ad1-0 cue point: 21:00:30
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId", 6_000_000L)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
                .withNewAdGroup(1, 18_000_000L)
                .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
                .withAdId(1, 0, "ad1-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 1,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-1-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_attemptInsertionForLiveBeforeAvailableAdGroup_interstitialIgnored()
          throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:18.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
                    + "#EXTINF:6,\nmain0.0.ts\n"
                    + "#EXTINF:6,\nmain1.0.ts\n"
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n" // ad0-0 cue point: 21:00:18
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "\n",
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:1\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad1-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:06.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:06.000Z\n"
                    + "#EXTINF:6,\nmain1.0.ts\n" // ad1-0 cue point: 21:00:06
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "#EXTINF:6,\nmain3.0.ts\n" // ad0-0 cue point: 21:00:18
                    + "#EXTINF:6,\nmain4.0.ts\n"
                    + "#EXTINF:6,\nmain5.0.ts\n"
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId", 18_000_000L)
                .withAdResumePositionUs(0)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false))
        .inOrder();
  }

  @Test
  public void handleContentTimelineChanged_attemptInsertionBehindLiveWindow_interstitialIgnored()
      throws IOException {
    assertThat(
            callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0L,
                "#EXTM3U\n"
                    + "#EXT-X-TARGETDURATION:6\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n"
                    + "#EXT-X-DATERANGE:"
                    + "ID=\"ad0-0\","
                    + "CLASS=\"com.apple.hls.interstitial\","
                    + "START-DATE=\"2020-01-02T21:00:00.000Z\","
                    + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
                    + "\n"
                    + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.001Z\n"
                    + "#EXTINF:6,\nmain0.0.ts\n"
                    + "#EXTINF:6,\nmain1.0.ts\n"
                    + "#EXTINF:6,\nmain2.0.ts\n"
                    + "\n"))
        .containsExactly(
            new AdPlaybackState("adsId")
                .withAdResumePositionUs(0)
                .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false));
  }

  @Test
  public void handleContentTimelineChanged_preRollWithAssetList_resolveAssetListImmediately()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0");

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(
            eq(contentMediaItem),
            eq("adsId"),
            /* adGroupIndex= */ eq(0),
            /* adIndexInAdGroup= */ eq(0),
            eq(
                new AssetList(
                    ImmutableList.of(
                        new Asset(Uri.parse("http://0"), /* durationUs= */ 10_123_000L)),
                    /* skipInfo= */ null)),
            any());
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_123_000L))
        .inOrder();
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void handleContentTimelineChanged_assetListResolvedTwice_correctContentResumeOffsetUs()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main5.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074666,"
            + "X-PLAYOUT-LIMIT=12.074666,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    assetListLoadingListener.reset();
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    assertThat(adsLoader.setWithAssetListReset("adsId", "ad-break-12338")).isTrue();
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState firstResolvedState = capturedStates.get(1);
    AdPlaybackState skippedState = capturedStates.get(2);
    AdPlaybackState resetState = capturedStates.get(3);
    AdPlaybackState secondResolvedState = capturedStates.get(4);
    assertThat(initialState.adGroupCount).isEqualTo(1);
    assertThat(initialState.getAdGroup(0).contentResumeOffsetUs).isEqualTo(12_074_666L);
    assertThat(firstResolvedState.adGroupCount).isEqualTo(1);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
    assertThat(skippedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(skippedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED, AD_STATE_SKIPPED);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
  }

  @Test
  public void handleContentTimelineChanged_assetListResolved_calculatesContentResumeOffsetUs()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-PLAYOUT-LIMIT=12.074665,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n";
    String playlistString2 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-PLAYOUT-LIMIT=12.074665,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts"
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0,
        playlistString,
        playlistString2);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState firstResolvedState = capturedStates.get(1);
    AdPlaybackState secondResolvedState = capturedStates.get(2);
    assertThat(initialState.adGroupCount).isEqualTo(2);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_665L);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(firstResolvedState.adGroupCount).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
  }

  @Test
  public void
      handleContentTimelineChanged_assetListResolvedWithExplicitResumeOffset_usesExplicitResumeOffsetUs()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-PLAYOUT-LIMIT=12.074665,"
            + "X-RESUME-OFFSET=1.2345,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n";
    String playlistString2 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-PLAYOUT-LIMIT=12.074665,"
            + "X-RESUME-OFFSET=1.2345,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts"
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0,
        playlistString,
        playlistString2);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState firstResolvedState = capturedStates.get(1);
    assertThat(initialState.adGroupCount).isEqualTo(2);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(1_234_500L);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(firstResolvedState.adGroupCount).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(1_234_500L);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void
      handleContentTimelineChanged_durationChangedByAssetList_deferredCalculationSnapsToSegmentEnd()
          throws Exception {
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665," // Initial duration defined by playlist.
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n");

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState firstResolvedState = capturedStates.get(1);
    assertThat(initialState.adGroupCount).isEqualTo(2);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_665L); // Interstitial duration in the playlist.
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(firstResolvedState.adGroupCount).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_664L); // Snap segment not available: durations from asset list.
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);

    reset(mockEventListener);
    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ false,
        /* windowOffsetInFirstPeriodUs= */ 0,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665," // Initial duration defined by playlist.
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts"
            + "\n");

    verify(mockEventListener).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState secondResolvedState = adPlaybackStateCaptor.getValue();
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L); // The offset snapped to the end of the segment.
  }

  @Test
  public void
      handleContentTimelineChanged_assetListShorterThanPlannedDurationSnapsImmediately_removesPendingSnapInResolution()
          throws Exception {
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:05.800Z\","
            + "PLANNED-DURATION=20.0," // Exceeds initial playlist end, so snap-in is deferred.
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n");
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState resolvedState = capturedStates.get(1);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(20_000_000L);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
    reset(mockEventListener);

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ false,
        /* windowOffsetInFirstPeriodUs= */ 6_037_333L,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:05.800Z\","
            + "PLANNED-DURATION=20.0,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\","
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12339\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:24.149Z\","
            + "X-ASSET-URI=\"http://example.com/ad2.m3u8\""
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts"
            + "\n");

    verify(mockEventListener).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState stateAfterPlaylistAdvance = adPlaybackStateCaptor.getValue();
    assertThat(stateAfterPlaylistAdvance.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L);
  }

  @Test
  public void
      handleContentTimelineChanged_undefinedDurationChangedByAssetList_deferredCalculationSnapsToSegmentEnd()
          throws Exception {
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\"," // Snap requested with undefined duration (defaults to 0).
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n");

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    List<AdPlaybackState> capturedStates = adPlaybackStateCaptor.getAllValues();
    AdPlaybackState initialState = capturedStates.get(0);
    AdPlaybackState firstResolvedState = capturedStates.get(1);
    assertThat(initialState.adGroupCount).isEqualTo(2);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(0); // Undefined duration in the playlist defaults to 0.
    assertThat(initialState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(firstResolvedState.adGroupCount).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_664L); // Snap segment not available: durations from asset list.
    assertThat(firstResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);

    reset(mockEventListener);
    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ false,
        /* windowOffsetInFirstPeriodUs= */ 0,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-PLAYOUT-LIMIT=12.074665,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\"," // Snap requested with duration available from asset list.
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts"
            + "\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts"
            + "\n");

    verify(mockEventListener).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState secondResolvedState = adPlaybackStateCaptor.getValue();
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(2);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(secondResolvedState.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(12_074_666L); // The offset snapped to the end of the segment.
    // Reset the listener to be able to wait for another asset list resolution to happen.
    assetListLoadingListener.reset();
    // Skip ads to allow resetting the asset list.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    // Reset the asset list which removes the known durations and recalculates resume offset again.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0)).isTrue();

    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState adPlaybackStateAfterAssetReset = adPlaybackStateCaptor.getValue();
    assertThat(adPlaybackStateAfterAssetReset.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(adPlaybackStateAfterAssetReset.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(
            adPlaybackStateAfterAssetReset.getAdGroup(/* adGroupIndex= */ 0).contentResumeOffsetUs)
        .isEqualTo(0L); // The offset collapsed because the interstitial duration is unset.

    // Wait for the async asset list resolution to complete...
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    // and verify the updated ad playback state that now should have a resume offset calculated with
    // the durations declared by the asset list that was fetched again.
    verify(mockEventListener, times(4)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState adPlaybackStateAfterAssetResolution = adPlaybackStateCaptor.getValue();
    assertThat(adPlaybackStateAfterAssetResolution.getAdGroup(/* adGroupIndex= */ 0).count)
        .isEqualTo(2);
    assertThat(adPlaybackStateAfterAssetResolution.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            adPlaybackStateAfterAssetResolution.getAdGroup(/* adGroupIndex= */ 0)
                .contentResumeOffsetUs)
        .isEqualTo(12_074_666L); // The offset snapped to the end of the segment again.
  }

  @Test
  public void
      handleContentTimelineChanged_preRollWithAssetList_resolvesAndSchedulesNextPlayerMessage()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:81,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:01:21.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(eq(contentMediaItem), eq("adsId"), eq(0), eq(0), any(), any());
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(54_000L);
    assertThat(midRollPlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRollPlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      handleContentTimelineChanged_midRollCloserToPreviousAdThan3TimesTargetDuration_schedulesNextPlayerMessageAtEndOfPreviousAdGroup()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:81,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            // The pre roll ad has a content resume offset equal to its duration of 10.123s.
            // The duration is set by the asset list JSON loaded during the test.
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            // trigger at 00:02.000 (29 - (3 * 9)) is within content resume offset
            + "START-DATE=\"2020-01-02T21:00:29.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    // Assert the message is scheduled at the position right after the pre roll's resume offset.
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(10_123L);
  }

  @Test
  public void
      handleContentTimelineChanged_liveMidRollCloserToPreviousAdThan3TimesTargetDuration_schedulesNextPlayerMessageAtEndOfPreviousAdGroup()
          throws IOException, TimeoutException {
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0L,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            // window.positionInFirstPeriod = 0
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "\n",
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            // window.positionInFirstPeriod = 9_000_000
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:09.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n"
            + "main0.ts"
            + "\n"
            // adGroup.timeUs = 18_000_900 (window positionMs: 9_000; resumes 29_123)
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:18.000Z\","
            + "DURATION=20.123,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.ts\""
            + "\n",
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            // window.positionInFirstPeriod = 18_000_000
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:18.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            // adGroup.timeUs = 18_000_000 (window positionMs: 0; resumes 20_123)
            + "START-DATE=\"2020-01-02T21:00:18.000Z\","
            + "DURATION=20.123,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.ts\""
            + "\n"
            + "#EXTINF:81,\n"
            + "main0.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            // adGroup.timeUs = 58_000_000 (window positionMs: 40_000)
            // Message trigger at window positionMs: 40_000 - 27_000 = 13_000 which is in the resume
            // offset of the previous ad.
            + "START-DATE=\"2020-01-02T21:00:58.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n");

    runMainLooperUntil(
        () -> midRollPlayerMessage.getPositionMs() != C.TIME_UNSET, TIMEOUT_MS, Clock.DEFAULT);
    // Assert that the message is scheduled at the position right after the mid roll's resume
    // offset. At the moment of scheduling, the most recent timeline/playlist has not yet been
    // published. Hence the message must be scheduled at the window position of the last published
    // timeline, which was created with the previous playlist.
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(29_123L);
  }

  @Test
  public void
      handleContentTimelineChanged_livePlayingOnLastSegmentWhenAdInserted_triggersAssetLoading()
          throws Exception {
    AssetListLoadingListener assetListLoadingListener = new AssetListLoadingListener();
    adsLoader.addListener(assetListLoadingListener);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getContentPosition()).thenReturn(27_000L); // content pos in first window

    callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
        adsLoader,
        /* startAdsLoader= */ true,
        /* windowOffsetInFirstPeriodUs= */ 0L,
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n" // ends at pos 26_999
            + "main0.ts"
            + "\n",
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:09.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:9,\n"
            + "main0.ts"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:27.000Z\","
            + "DURATION=20.123,"
            + "X-ASSET-LIST=\"http://example.com/media-1-0.ts\""
            + "\n"
            + "#EXTINF:9,\n" // Starts at pos 18 in second window; at pos 27 in first window.
            + "main0.ts"
            + "\n");

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> captor = ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(captor.capture());
    assertThat(captor.getAllValues().get(2).getAdGroup(0).mediaItems[0])
        .isEqualTo(
            new MediaItem.Builder()
                .setUri("http://0")
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build());
  }

  @Test
  public void
      handleContentTimelineChanged_startPositionAfterMidRollTimeUs_resolvesAndSchedulesMidRoll()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:30\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:30,\n"
            + "main0.ts\n"
            + "#EXTINF:30,\n"
            + "main1.ts\n"
            + "#EXTINF:30,\n"
            + "main2.ts\n"
            + "#EXTINF:30,\n"
            + "main3.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:15.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(52_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0L,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadStarted(eq(contentMediaItem), eq("adsId"), eq(1), eq(0));
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(eq(contentMediaItem), eq("adsId"), eq(1), eq(0), any(), any());
  }

  @Test
  public void handleContentTimelineChanged_assetListWithMultipleAssets_resolvesAndExpandsAdGroup()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";

    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0");

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(expectedAdPlaybackStateAtTimelineChange);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(
                    /* adGroupIndex= */ 0, 10_123_000L + 11_123_000L + 12_123_000L))
        .inOrder();
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlayoutLimitClippingLastAd_capsAdDurationAndResumeOffset()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=25.0,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 25_000_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 3_754_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 25_000_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlayoutLimitExceedingTotalDuration_usesAssetDurations()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=50.0,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 50_000_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(
                    /* adGroupIndex= */ 0, 10_123_000L + 11_123_000L + 12_123_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlayoutLimitAndResumeOffset_usesExplicitResumeOffsetAndCapsAdDurations()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=15.0,"
            + "X-RESUME-OFFSET=5.0,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 15_000_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 5_000_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 4_877_000L, 0L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 5_000_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlayoutLimitEqualToFirstAssetDuration_skipsRemainingAds()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=10.123,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 0L, 0L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_123_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlayoutLimitEqualToTotalAssetDuration_doesNotSkipAds()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=33.369,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 33_369_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 33_369_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithZeroPlayoutLimit_skipsAllAdsWithZeroDurationAndResumeOffset()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-PLAYOUT-LIMIT=0.0,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, 0L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 0L, 0L, 0L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 0L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithMultipleAssets_jsonDeliveredToEventListener()
          throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    List<JSONObject> jsonObjects = new ArrayList<>();
    adsLoader.addListener(
        new Listener() {
          @Override
          public void onAssetListLoadCompleted(
              MediaItem mediaItem,
              Object adsId,
              int adGroupIndex,
              int adIndexInAdGroup,
              AssetList assetList,
              JSONObject rawAssetListJson) {
            jsonObjects.add(rawAssetListJson);
          }
        });

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(() -> !jsonObjects.isEmpty(), TIMEOUT_MS, Clock.DEFAULT);
    assertThat(jsonObjects).hasSize(1);
    assertThat(jsonObjects.get(0).toString())
        .isEqualTo(
            new JSONObject(
                    new String(
                        getJsonAssetList(/* assetCount= */ 3, /* delayMs= */ 0),
                        Charset.defaultCharset()))
                .toString());
  }

  @Test
  public void handleContentTimelineChanged_loadingAssetListFails_marksAdAndSchedulesNextMessage()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:9,\n"
            + "main1.0.ts\n"
            + "#EXTINF:9,\n"
            + "main2.0.ts\n"
            + "#EXTINF:7.001,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://invalid\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:34.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.getCurrentMediaItemIndex()).thenReturn(1);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L, 34_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0");

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 1,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::failed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange.withAdLoadError(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .inOrder();
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(7_000L);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void handleContentTimelineChanged_emptyAssetList_marksAdAsFailedAndSchedulesNextMessage()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:81,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:21.000Z\","
            + "X-ASSET-LIST=\"http://empty\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:51.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-2-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L, 21_000_000L, 51_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdCount(/* adGroupIndex= */ 2, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0")
            .withAdId(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, "ad2-0");
    when(mockPlayer.getContentPosition()).thenReturn(21_000L);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 1,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::failed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadFailed(any(), eq("adsId"), eq(1), eq(0), isNotNull(), eq(false));
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange.withAdLoadError(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0))
        .inOrder();
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(24_000L);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      handleContentTimelineChanged_publicPlaceholderPeriod_useDefaultPositionToScheduleMessage()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:00.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "DURATION=3.246,"
            + "START-DATE=\"2020-01-02T21:00:15.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\nmain0.0.ts\n"
            + "#EXTINF:9,\nmain1.0.ts\n"
            + "#EXTINF:9,\nmain2.0.ts\n"
            + "#EXTINF:3,\nmain3.0.ts\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    contentWindowDefinition =
        contentWindowDefinition
            .buildUpon()
            .setPlaceholder(true)
            .setDynamic(true)
            .setLive(true)
            .setDefaultPositionUs(15_000_000L)
            .build();

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 2,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(
            eq(contentMediaItem), eq("adsId"), eq(1), eq(0), isNotNull(), any());
    verify(mockEventListener, times(2)).onAdPlaybackState(any());
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    // Timeline change immediately starts asset list resolution using the default position instead
    // of the current content position.
    inOrder.verify(mockPlayer).getCurrentMediaItem();
    inOrder.verify(mockPlayer).getCurrentPeriodIndex();
    inOrder.verify(mockPlayer).getCurrentTimeline();
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListAndAssetUriMixture_adPlaybackStateCorrectlyPopulated()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "DURATION=3.246,"
            + "X-PLAYOUT-LIMIT=3.246,"
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.ts\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.createMessage(any()))
        .thenReturn(
            new PlayerMessage(
                mock(PlayerMessage.Sender.class),
                mock(PlayerMessage.Target.class),
                Timeline.EMPTY,
                /* defaultMediaItemIndex= */ 0,
                /* Clock ignored */ null,
                /* Looper ignored */ null));
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad1-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, 3_246_000L)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 3_246_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-1-0.ts")
                    .setMimeType("application/x-mpegURL")
                    .build());

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                // TODO: b/570090695 - Expanding ad0-0 at index 0 should shift ad1-0 rather than
                // placing ad0-0's remaining assets at indices 2 and 3 after ad1-0 at index 1.
                .withAdCount(/* adGroupIndex= */ 0, 4)
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, 10_123_000L, 3_246_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 3, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 3,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 3_246_000L + 33_369_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithPlannedDurationAndAssetUriInSameAdGroup_replacesOnlyAssetListResumeOffsetShare()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "PLANNED-DURATION=20.0,"
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "DURATION=3.246,"
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad1-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, C.TIME_UNSET)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 20_000_000L + 3_246_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-1-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 4)
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, 10_123_000L, C.TIME_UNSET, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 3, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 3,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 3_246_000L + 33_369_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithSnapInAndAssetUriInSameAdGroup_replacesSnappedAssetListResumeOffsetShare()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n"
            + "#EXTINF:6,\nmain7.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:00.000Z\","
            + "CUE=\"PRE\","
            + "PLANNED-DURATION=10.0,"
            + "X-SNAP=\"IN\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "DURATION=3.246,"
            + "START-DATE=\"2020-01-02T21:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 2)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad1-0")
            .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, C.TIME_UNSET)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 12_000_000L + 3_246_000L)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-1-0.m3u8")
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build());

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 4)
                .withAdDurationsUs(
                    /* adGroupIndex= */ 0, 10_123_000L, C.TIME_UNSET, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 3, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 3,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 3_246_000L + 36_000_000L))
        .inOrder();
  }

  @Test
  public void
      handleContentTimelineChanged_playlistWithSkipInformation_adPlaybackStateCorrectlyPopulated()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-SKIP-CONTROL-OFFSET=4.5,"
            + "X-SKIP-CONTROL-DURATION=5.5,"
            + "X-SKIP-CONTROL-LABEL-ID=\"skip_label_from_playlist\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.ts\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-SKIP-CONTROL-OFFSET=6.5,"
            + "X-ASSET-URI=\"http://example.com/media-0-1.ts\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-SKIP-CONTROL-DURATION=7.5,"
            + "X-ASSET-URI=\"http://example.com/media-0-2.ts\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-3\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-SKIP-CONTROL-LABEL-ID=\"skip_label_from_playlist\","
            + "X-ASSET-URI=\"http://example.com/media-0-3.ts\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 4)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-2")
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 3, "ad0-3")
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-0.ts")
                    .setMimeType("application/x-mpegURL")
                    .build())
            .withAdSkipInfo(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new SkipInfo(
                    /* skipOffsetUs= */ 4_500_000L,
                    /* skipDurationUs= */ 5_500_000L,
                    /* labelId= */ "skip_label_from_playlist"))
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-1.ts")
                    .setMimeType("application/x-mpegURL")
                    .build())
            .withAdSkipInfo(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1,
                new SkipInfo(
                    /* skipOffsetUs= */ 6_500_000L,
                    /* skipDurationUs= */ C.TIME_UNSET,
                    /* labelId= */ null))
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 2,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-2.ts")
                    .setMimeType("application/x-mpegURL")
                    .build())
            .withAdSkipInfo(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 2,
                new SkipInfo(
                    /* skipOffsetUs= */ 0L, /* skipDurationUs= */ 7_500_000L, /* labelId= */ null))
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 3,
                new MediaItem.Builder()
                    .setUri("http://example.com/media-0-3.ts")
                    .setMimeType("application/x-mpegURL")
                    .build())
            .withAdSkipInfo(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 3,
                new SkipInfo(
                    /* skipOffsetUs= */ 0L,
                    /* skipDurationUs= */ C.TIME_UNSET,
                    /* labelId= */ "skip_label_from_playlist"));

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(expectedAdPlaybackStateAtTimelineChange);
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithSkipInformation_resolvesAndSetsSkipInfoOnEveryAd()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://three-assets-skip-info\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0");
    SkipInfo expectedSkipInfo =
        new SkipInfo(
            /* skipOffsetUs= */ 5_500_000L, /* skipDurationUs= */ 6_500_000L, /* labelId= */ null);

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(expectedAdPlaybackStateAtTimelineChange);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    /* skipInfo= */ expectedSkipInfo)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    /* skipInfo= */ expectedSkipInfo)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    /* skipInfo= */ expectedSkipInfo)
                .withContentResumeOffsetUs(
                    /* adGroupIndex= */ 0, 10_123_000L + 11_123_000L + 12_123_000L))
        .inOrder();
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      handleContentTimelineChanged_assetListWithSkipInfoDefaults_resolvesAndSetsSkipInfoOnEveryAd()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://three-assets-skip-info-label-only\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 0L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0");
    SkipInfo expectedSkipInfo =
        new SkipInfo(
            /* skipOffsetUs= */ 0,
            /* skipDurationUs= */ C.TIME_UNSET,
            /* labelId= */ "skip_label_from_json");

    assertThat(
            callHandleContentTimelineChangedAndCaptureAdPlaybackState(
                playlistString,
                adsLoader,
                /* windowIndex= */ 0,
                /* windowPositionInPeriodUs= */ 0,
                /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE))
        .isEqualTo(expectedAdPlaybackStateAtTimelineChange);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdCount(/* adGroupIndex= */ 0, 3)
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L, 11_123_000L, 12_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    /* skipInfo= */ expectedSkipInfo)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://1")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    /* skipInfo= */ expectedSkipInfo)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, "ad0-0")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    new MediaItem.Builder()
                        .setUri("http://2")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAdSkipInfo(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 2,
                    /* skipInfo= */ expectedSkipInfo)
                .withContentResumeOffsetUs(
                    /* adGroupIndex= */ 0, 10_123_000L + 11_123_000L + 12_123_000L))
        .inOrder();
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void timelineChange_mediaItemsClearedWithoutPositionDiscontinuity_cancelsPendingMessage()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:9,\n"
            + "main1.0.ts\n"
            + "#EXTINF:9,\n"
            + "main2.0.ts\n"
            + "#EXTINF:9,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage playerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(playerMessage);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(listener.capture());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ true,
        /* currentTimelineRequestCount= */ 1);

    listener.getValue().onTimelineChanged(Timeline.EMPTY, TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);

    assertThat(playerMessage.isCanceled()).isTrue();
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void handleMessage_playerMessageExecuted_resolvesAssetListAndSchedulesNextMessage()
      throws IOException, TimeoutException, ExoPlaybackException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:81,\n"
            + "main0.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:54.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    PlayerMessage midRoll2PlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.createMessage(any()))
        .thenReturn(
            new PlayerMessage(
                mock(PlayerMessage.Sender.class),
                mock(PlayerMessage.Target.class),
                Timeline.EMPTY,
                /* defaultMediaItemIndex= */ 0,
                /* Clock ignored */ null,
                /* Looper ignored */ null));
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 2,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(2);
    when(mockPlayer.getCurrentMediaItemIndex()).thenReturn(2);
    InOrder inOrder = inOrder(mockPlayer);
    // Timeline change schedules asset list resolution.
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 1);
    ArgumentCaptor<PlayerMessage.Target> targetCaptor =
        ArgumentCaptor.forClass(PlayerMessage.Target.class);
    inOrder.verify(mockPlayer).createMessage(targetCaptor.capture());
    when(mockPlayer.createMessage(any())).thenReturn(midRoll2PlayerMessage);

    targetCaptor.getValue().handleMessage(/* ignored */ -1, contentMediaItem);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    assertThat(midRoll2PlayerMessage.isCanceled()).isFalse();
    assertThat(midRoll2PlayerMessage.getPositionMs()).isEqualTo(27_000L);
    assertThat(midRoll2PlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRoll2PlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
  }

  @Test
  public void positionDiscontinuity_reasonSeek_immediatelyResolvesAndSchedulesNextMessages()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:81,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:54.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-2-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad3-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T20:00:00.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-3-0.json\""
            + "\n";
    Object windowUid = new Object();
    Object periodUid = new Object();
    PlayerMessage midRoll1PlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    PlayerMessage midRoll2PlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    PlayerMessage postRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    Player.PositionInfo positionZero =
        new Player.PositionInfo(
            windowUid,
            /* mediaItemIndex= */ 1,
            contentMediaItem,
            periodUid,
            /* periodIndex= */ 1,
            /* positionMs= */ 0L,
            /* contentPositionMs= */ 0L,
            /* adGroupIndex= */ -1,
            /* adIndexInAdGroup= */ -1);
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    when(mockPlayer.createMessage(any())).thenReturn(midRoll1PlayerMessage);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 1,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(listener.capture());
    // This call must be a no-op because the loader is loading.
    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ positionZero,
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 1,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 1,
                /* positionMs= */ 30_001L,
                /* contentPositionMs= */ 30_001L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            Player.DISCONTINUITY_REASON_SEEK);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    when(mockPlayer.createMessage(any())).thenReturn(midRoll2PlayerMessage);

    // A seek beyond the ad group at 30_000_000 with an unresolved asset list. The asset list for
    // 30_000_000 is immediately loaded and the player message for the next mid roll is scheduled.
    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ positionZero,
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 1,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 1,
                /* positionMs= */ 30_001L,
                /* contentPositionMs= */ 30_001L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(
        () -> assetListLoadingListener.assetListLoadCompletedCounter.get() == 2,
        TIMEOUT_MS,
        Clock.DEFAULT);
    when(mockPlayer.createMessage(any())).thenReturn(postRollPlayerMessage);
    // A seek beyond the ad group at 54_000_000 with an unresolved asset list. The asset list for
    // 54_000_000 is immediately loaded and the player message for the post roll is scheduled.
    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ positionZero,
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 1,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 1,
                /* positionMs= */ 54_001L,
                /* contentPositionMs= */ 54_001L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(
        () -> assetListLoadingListener.assetListLoadCompletedCounter.get() == 3,
        TIMEOUT_MS,
        Clock.DEFAULT);
    assertThat(midRoll1PlayerMessage.isCanceled()).isTrue();
    assertThat(midRoll1PlayerMessage.getPositionMs()).isEqualTo(10_123L);
    assertThat(midRoll1PlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRoll1PlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    assertThat(midRoll2PlayerMessage.isCanceled()).isTrue();
    assertThat(midRoll2PlayerMessage.getPositionMs()).isEqualTo(27_000L);
    assertThat(midRoll2PlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRoll1PlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    assertThat(postRollPlayerMessage.isCanceled()).isFalse();
    assertThat(postRollPlayerMessage.getPositionMs()).isEqualTo(64_123L);
    assertThat(postRollPlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRoll1PlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    ArgumentCaptor<AssetList> argumentCaptor = ArgumentCaptor.forClass(AssetList.class);
    verify(mockAdsLoaderListener, times(3))
        .onAssetListLoadCompleted(
            eq(contentMediaItem), eq("adsId"), anyInt(), anyInt(), argumentCaptor.capture(), any());
    assertThat(argumentCaptor.getAllValues())
        .containsExactly(
            new AssetList(
                ImmutableList.of(new Asset(Uri.parse("http://0"), 10_123_000L)),
                /* skipInfo= */ null),
            new AssetList(
                ImmutableList.of(new Asset(Uri.parse("http://0"), 10_123_000L)),
                /* skipInfo= */ null),
            new AssetList(
                ImmutableList.of(new Asset(Uri.parse("http://0"), 10_123_000L)),
                /* skipInfo= */ null))
        .inOrder();
    // Timeline change immediately starts asset list resolution.
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 2);
    // Position discontinuity during asset list loading.
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    // Position discontinuity immediately starts asset list resolution.
    inOrder.verify(mockPlayer).getCurrentTimeline();
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    // Position discontinuity immediately starts asset list resolution.
    inOrder.verify(mockPlayer).getCurrentTimeline();
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void positionDiscontinuity_reasonSeek_adPlaybackStatePopulatedCorrectly()
      throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:9,\n"
            + "main1.0.ts\n"
            + "#EXTINF:72,\n"
            + "main2.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:51.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n";
    Object windowUid = new Object();
    Object periodUid = new Object();
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState expectedAdPlaybackStateAtTimelineChange =
        new AdPlaybackState("adsId", 30_000_000L, 51_000_000L)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withAdCount(/* adGroupIndex= */ 1, 1)
            .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
            .withAdId(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, "ad1-0");
    PlayerMessage midRoll1PlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRoll1PlayerMessage);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Emulate position discontinuity.
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    PlayerMessage midRoll2PlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRoll2PlayerMessage);

    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 20_000L,
                /* contentPositionMs= */ 20_000L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    assertThat(midRoll1PlayerMessage.isCanceled()).isTrue();
    assertThat(midRoll1PlayerMessage.getPositionMs()).isEqualTo(3_000L);
    assertThat(midRoll1PlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRoll2PlayerMessage.isCanceled()).isFalse();
    assertThat(midRoll2PlayerMessage.getPositionMs()).isEqualTo(24_000L);
    assertThat(midRoll2PlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    assertThat(adPlaybackStateCaptor.getAllValues())
        .containsExactly(
            expectedAdPlaybackStateAtTimelineChange,
            expectedAdPlaybackStateAtTimelineChange
                .withAdDurationsUs(/* adGroupIndex= */ 0, 10_123_000L)
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://0")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_123_000L))
        .inOrder();
  }

  @Test
  public void
      positionDiscontinuity_reasonSeekToMediaItemWithoutAd_cancelsPendingAssetListResolutionMessage()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.0.ts\n"
            + "#EXTINF:9,\n"
            + "main1.0.ts\n"
            + "#EXTINF:9,\n"
            + "main2.0.ts\n"
            + "#EXTINF:9,\n"
            + "main3.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage playerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(playerMessage);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 1,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Emulate position discontinuity to a non-ad media item.
    MediaItem nonAdMediaItem = MediaItem.fromUri(Uri.parse("http://example.com/no-ad"));
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(listener.capture());

    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                /* windowUid= */ new Object(),
                /* mediaItemIndex= */ 1,
                contentMediaItem,
                /* periodUid= */ new Object(),
                /* periodIndex= */ 1,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            /* newPosition= */ new Player.PositionInfo(
                /* windowUid= */ new Object(),
                /* mediaItemIndex= */ 0,
                nonAdMediaItem,
                /* periodUid= */ new Object(),
                /* periodIndex= */ 0,
                /* positionMs= */ 20_000L,
                /* contentPositionMs= */ 20_000L,
                /* adGroupIndex= */ -1,
                /* adIndexInAdGroup= */ -1),
            Player.DISCONTINUITY_REASON_SEEK);

    assertThat(playerMessage.isCanceled()).isTrue();
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ true,
        /* currentTimelineRequestCount= */ 1);
    // Position discontinuity to next media item cancels pending message.
    inOrder.verify(mockPlayer).getCurrentTimeline();
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void positionDiscontinuity_reasonSkippedToContent_callsOnAdSkipped() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 6_000L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            DISCONTINUITY_REASON_SKIP);

    verify(mockAdsLoaderListener)
        .onAdSkipped(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
  }

  @Test
  public void positionDiscontinuity_reasonSkippedToAd_callsOnAdSkipped() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 6_000L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            DISCONTINUITY_REASON_SKIP);

    verify(mockAdsLoaderListener)
        .onAdSkipped(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void positionDiscontinuity_reasonAutoTransition_marksAdAsPlayed() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            DISCONTINUITY_REASON_AUTO_TRANSITION);
    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            DISCONTINUITY_REASON_AUTO_TRANSITION);

    verify(mockAdsLoaderListener)
        .onAdCompleted(
            contentMediaItem,
            adsMediaSource.getAdsId(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0);
    verify(mockAdsLoaderListener)
        .onAdCompleted(
            contentMediaItem,
            adsMediaSource.getAdsId(),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 1);
    verify(mockEventListener)
        .onAdPlaybackState(
            new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 0L)
                .withAdDurationsUs(/* adGroupIndex= */ 0, C.TIME_UNSET, C.TIME_UNSET)
                .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
                .withContentResumeOffsetUs(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0)
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, "ad0-0")
                .withAdId(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, "ad0-1")
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 0,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-0.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withAvailableAdMediaItem(
                    /* adGroupIndex= */ 0,
                    /* adIndexInAdGroup= */ 1,
                    new MediaItem.Builder()
                        .setUri("http://example.com/media-0-1.m3u8")
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build())
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1));
  }

  @Test
  public void positionDiscontinuity_reasonAutoTransitionMidRolls_callsOnAdStarted()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    // content to first midroll
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 6_000L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            DISCONTINUITY_REASON_AUTO_TRANSITION);
    // first to second midroll
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(1);
    listener
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 6_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            DISCONTINUITY_REASON_AUTO_TRANSITION);
    // second to midroll to content
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            DISCONTINUITY_REASON_AUTO_TRANSITION);

    InOrder inOrder = inOrder(mockAdsLoaderListener);
    inOrder
        .verify(mockAdsLoaderListener)
        .onAdStarted(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockAdsLoaderListener)
        .onAdCompleted(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockAdsLoaderListener)
        .onAdStarted(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder
        .verify(mockAdsLoaderListener)
        .onAdCompleted(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
  }

  @Test
  public void playbackStateChanged_readyWhenAwaitingFirstAdToStart_callsOnAdStarted()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    when(mockPlayer.getPlaybackState()).thenReturn(STATE_READY);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());

    // When a source with a preroll is initially prepared, there is no position discontinuity to
    // detect the ad start. In such a case, we need to detect the first STATE_READY state after an
    // adsId was started.
    listener.getValue().onPlaybackStateChanged(Player.STATE_READY);
    // But once the first ad start was notified, this behaviour needs to be disabled.
    listener.getValue().onPlaybackStateChanged(Player.STATE_READY);

    verify(mockAdsLoaderListener)
        .onAdStarted(contentMediaItem, "adsId", /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void skipCurrentAd_whenAdIsPlaying_adSkippedAndEventListenerNotified() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.skipCurrentAd();

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void skipCurrentAd_whenContentIsPlaying_ignored() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.skipCurrentAd();

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    AdPlaybackState adPlaybackState = adPlaybackStateArgumentCaptor.getValue();
    assertThat(adPlaybackState.getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
  }

  @Test
  public void skipCurrentAdGroup_whenAdIsPlaying_adSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.skipCurrentAdGroup();

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[1]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[2]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[2])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void skipCurrentAdGroup_whenContentIsPlaying_ignored() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-2.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.skipCurrentAdGroup();

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[1]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[2]).isEqualTo(AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithSkippedAd_whenContentIsPlaying_adSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void setWithSkippedAd_whenAdToSkipIsPlaying_adSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void setWithSkippedAd_skipPostRollWhenPreRollIsPlaying_adSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(1).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void setWithSkippedAd_invalidIndices_throwsIllegalArgumentException() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 42, /* adIndexInAdGroup= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 42));
  }

  @Test
  public void setWithSkippedAdGroup_pendingSnapIn_preservesExplicitResumeOffset()
      throws IOException {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\",DURATION=10,X-SNAP=\"IN\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    AdPlaybackState initialState =
        callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
                adsLoader,
                /* startAdsLoader= */ true,
                /* windowOffsetInFirstPeriodUs= */ 0,
                playlist)
            .get(0);
    assertThat(initialState.getAdGroup(0).contentResumeOffsetUs).isEqualTo(10_000_000);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0);
    // The new segment would normally snap the resume position from 16 to 18 seconds.
    adsLoader.handleContentTimelineChanged(
        adsMediaSource,
        createLiveContentTimeline(
            contentMediaItem,
            playlist + "#EXTINF:6,\nmain3.ts\n",
            /* windowPositionInPeriodUs= */ 0,
            /* defaultPositionUs= */ 0));

    ArgumentCaptor<AdPlaybackState> captor = ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, atLeast(2)).onAdPlaybackState(captor.capture());
    assertThat(captor.getValue().getAdGroup(0).contentResumeOffsetUs).isEqualTo(0);
  }

  @Test
  public void setWithSkippedAdGroup_duringSecondAd_resumesAtSpecifiedOffset() throws Exception {
    preparePlayerWithMidroll();
    play(player)
        .untilAdPositionAtLeast(
            /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* adPositionMs= */ 4_000);
    player.pause();

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 6_000_000);
    advance(player).untilPlayingAdIs(false);

    // The break starts at two seconds and the offset is relative to that start.
    assertThat(player.getContentPosition()).isEqualTo(8_000);
  }

  @Test
  public void setWithSkippedAdGroup_negativeOffset_preservesSignedOffset() throws Exception {
    preparePlayerWithMidroll();
    play(player).untilPlayingAdIs(true);
    player.pause();

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ -1_000_000);
    advance(player).untilPlayingAdIs(false);

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).contentResumeOffsetUs)
        .isEqualTo(-1_000_000);
    // The requested content position at the break start takes precedence over the earlier target.
    assertThat(player.getContentPosition()).isEqualTo(2_000);
  }

  @Test
  public void setWithSkippedAdGroup_zeroOffset_continuesContentAtBreakStart() throws Exception {
    preparePlayerWithMidroll();

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0);
    play(player).untilPositionAtLeast(/* positionMs= */ 2_500);

    assertThat(player.isPlayingAd()).isFalse();
    assertThat(player.getContentPosition()).isLessThan(3_000L);
  }

  @Test
  public void setWithSkippedAdGroup_afterPrepareErrorDuringSecondAd_resumesAtBreakStart()
      throws Exception {
    preparePlayerWithMidroll();
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, new IOException());
    play(player)
        .untilAdPositionAtLeast(
            /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* adPositionMs= */ 1_000);
    player.pause();

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0);
    advance(player).untilPlayingAdIs(false);

    assertThat(player.getContentPosition()).isEqualTo(2_000);
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_ERROR, AdPlaybackState.AD_STATE_SKIPPED)
        .inOrder();
  }

  @Test
  public void setWithSkippedAdGroup_explicitOffset_publishesSkipAndOffsetTogether()
      throws IOException {
    AdPlaybackState initialState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            midrollPlaylist(),
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    clearInvocations(mockEventListener);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 6_000_000);

    verify(mockEventListener)
        .onAdPlaybackState(
            initialState
                .withSkippedAdGroup(/* adGroupIndex= */ 0)
                .withContentResumeOffsetUs(
                    /* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 6_000_000));
    verifyNoMoreInteractions(mockEventListener);
  }

  @Test
  public void setWithSkippedAdGroup_invalidAdGroupIndex_throwsIllegalArgumentException()
      throws Exception {
    // Use a resumption state to exercise a non-zero removedAdGroupCount.
    AdPlaybackState resumptionState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 2_000_000L, 10_000_000L)
            .withRemovedAdGroupCount(1);
    adsLoader.addAdResumptionState("adsId", resumptionState);
    preparePlayer(createVodContentTimeline(contentMediaItem, midrollPlaylist()));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ -1));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 2));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithSkippedAdGroup(
                /* adGroupIndex= */ -1, /* contentResumeOffsetUs= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 2, /* contentResumeOffsetUs= */ 0));
  }

  @Test
  public void setWithSkippedAdGroup_livePostrollPlaceholder_throwsIllegalArgumentException()
      throws Exception {
    // Include one interstitial at index 0 so the live postroll placeholder is at non-zero index 1.
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    prepareLivePlayer(livePlaylist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0)
            .isLivePostrollPlaceholder(/* adGroupIndex= */ 1));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1, /* contentResumeOffsetUs= */ 0));
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).endsWithLivePostrollPlaceHolder())
        .isTrue();
  }

  @Test
  public void setWithSkippedAd_invalidAdGroupOrAdIndex_throwsIllegalArgumentException()
      throws Exception {
    // Use a resumption state to exercise a non-zero removedAdGroupCount.
    AdPlaybackState resumptionState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 2_000_000L, 10_000_000L)
            .withRemovedAdGroupCount(1)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com/ad1.m3u8"));
    adsLoader.addAdResumptionState("adsId", resumptionState);
    preparePlayer(createVodContentTimeline(contentMediaItem, midrollPlaylist()));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ -1, /* adIndexInAdGroup= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ -1));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1));
  }

  @Test
  public void setWithSkippedAd_livePostrollPlaceholder_throwsIllegalArgumentException()
      throws Exception {
    // Include one interstitial at index 0 so the live postroll placeholder is at non-zero index 1.
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    prepareLivePlayer(livePlaylist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0)
            .isLivePostrollPlaceholder(/* adGroupIndex= */ 1));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0));
    // Placeholder count is C.LENGTH_UNSET (-1), so -2 tests an ad index strictly below count.
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ -2));
  }

  @Test
  public void setWithAvailableAdMediaItem_invalidAdGroupOrAdIndex_throwsIllegalArgumentException()
      throws Exception {
    // Use a resumption state to exercise a non-zero removedAdGroupCount.
    AdPlaybackState resumptionState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 2_000_000L, 10_000_000L)
            .withRemovedAdGroupCount(1)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("http://example.com/ad1.m3u8"));
    adsLoader.addAdResumptionState("adsId", resumptionState);
    preparePlayer(createVodContentTimeline(contentMediaItem, midrollPlaylist()));
    MediaItem adMediaItem = MediaItem.fromUri("http://example.com/ad2.m3u8");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ -1, /* adIndexInAdGroup= */ 0, adMediaItem));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, adMediaItem));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0, adMediaItem));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ -1, adMediaItem));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1, adMediaItem));
  }

  @Test
  public void setWithAvailableAdMediaItem_livePostrollPlaceholder_throwsIllegalArgumentException()
      throws Exception {
    // Include one interstitial at index 0 so the live postroll placeholder is at non-zero index 1.
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    prepareLivePlayer(livePlaylist);
    MediaItem adMediaItem = MediaItem.fromUri("http://example.com/ad2.m3u8");
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0)
            .isLivePostrollPlaceholder(/* adGroupIndex= */ 1));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, adMediaItem));
    // Placeholder count is C.LENGTH_UNSET (-1), so -2 tests an ad index strictly below count.
    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ -2, adMediaItem));
  }

  @Test
  public void setWithAvailableAdGroup_invalidAdGroupIndex_throwsIllegalArgumentException()
      throws Exception {
    // Use a resumption state to exercise a non-zero removedAdGroupCount.
    AdPlaybackState resumptionState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 2_000_000L, 10_000_000L)
            .withRemovedAdGroupCount(1);
    adsLoader.addAdResumptionState("adsId", resumptionState);
    preparePlayer(createVodContentTimeline(contentMediaItem, midrollPlaylist()));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ -1));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 2));
  }

  @Test
  public void setWithAvailableAdGroup_livePostrollPlaceholder_throwsIllegalArgumentException()
      throws Exception {
    // Include one interstitial at index 0 so the live postroll placeholder is at non-zero index 1.
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    prepareLivePlayer(livePlaylist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0)
            .isLivePostrollPlaceholder(/* adGroupIndex= */ 1));

    assertThrows(
        IllegalArgumentException.class,
        () -> adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 1));
  }

  @Test
  public void setWithAssetListReset_invalidAdGroupIndex_returnsFalse() throws Exception {
    // Use a resumption state to exercise a non-zero removedAdGroupCount.
    AdPlaybackState resumptionState =
        new AdPlaybackState("adsId", /* adGroupTimesUs...= */ 2_000_000L, 10_000_000L)
            .withRemovedAdGroupCount(1);
    adsLoader.addAdResumptionState("adsId", resumptionState);
    preparePlayer(createVodContentTimeline(contentMediaItem, midrollPlaylist()));

    boolean negativeResult = adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ -1);
    boolean removedResult = adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0);
    boolean outOfBoundsResult = adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 2);
    ListenableFuture<Boolean> asyncRemovedResult =
        adsLoader.setWithAssetListResetAsync("adsId", /* adGroupIndex= */ 0);
    runMainLooperUntil(asyncRemovedResult::isDone, TIMEOUT_MS, Clock.DEFAULT);

    assertThat(negativeResult).isFalse();
    assertThat(removedResult).isFalse();
    assertThat(outOfBoundsResult).isFalse();
    assertThat(asyncRemovedResult.get()).isFalse();
  }

  @Test
  public void setWithAssetListReset_livePostrollPlaceholder_returnsFalse() throws Exception {
    // Include one interstitial at index 0 so the live postroll placeholder is at non-zero index 1.
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    prepareLivePlayer(livePlaylist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0)
            .isLivePostrollPlaceholder(/* adGroupIndex= */ 1));

    boolean syncResult = adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 1);
    ListenableFuture<Boolean> asyncResult =
        adsLoader.setWithAssetListResetAsync("adsId", /* adGroupIndex= */ 1);
    runMainLooperUntil(asyncResult::isDone, TIMEOUT_MS, Clock.DEFAULT);

    assertThat(syncResult).isFalse();
    assertThat(asyncResult.get()).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).endsWithLivePostrollPlaceHolder())
        .isTrue();
  }

  @Test
  public void setWithSkippedAdGroup_timeUnset_preservesResumeOffsetAndPendingSnapIn()
      throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\",DURATION=10,X-SNAP=\"IN\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    FakeHlsMediaSource contentMediaSource = prepareLivePlayer(playlist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).contentResumeOffsetUs
            == 10_000_000);

    adsLoader.setWithSkippedAdGroup(
        /* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ C.TIME_UNSET);
    advance(player).untilTimelineChanges();
    AdPlaybackState.AdGroup adGroupAfterSkip =
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0);
    // Appending main3.ts extends the playlist to 18s, resolving the pending snap-in from 16s
    // (6s + 10s) to the 18s segment boundary and updating the resume offset to 12s (18s - 6s).
    contentMediaSource.setNewSourceInfo(
        createLiveContentTimeline(
            contentMediaItem,
            playlist + "#EXTINF:6,\nmain3.ts\n",
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
    advance(player).untilTimelineChanges();

    assertThat(adGroupAfterSkip.states).asList().containsExactly(AD_STATE_SKIPPED);
    assertThat(adGroupAfterSkip.contentResumeOffsetUs).isEqualTo(10_000_000);
    AdPlaybackState.AdGroup adGroupAfterUpdate =
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0);
    assertThat(adGroupAfterUpdate.states).asList().containsExactly(AD_STATE_SKIPPED);
    assertThat(adGroupAfterUpdate.contentResumeOffsetUs).isEqualTo(12_000_000);
  }

  @Test
  public void setWithSkippedAdGroup_withoutOffset_preservesResumeOffsetAndPendingSnapIn()
      throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-DATERANGE:ID=\"ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\",DURATION=10,X-SNAP=\"IN\","
            + "X-ASSET-URI=\"http://example.com/ad.m3u8\"\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n";
    FakeHlsMediaSource contentMediaSource = prepareLivePlayer(playlist);
    checkState(
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).contentResumeOffsetUs
            == 10_000_000);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    advance(player).untilTimelineChanges();
    AdPlaybackState.AdGroup adGroupAfterSkip =
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0);
    // Appending main3.ts extends the playlist to 18s, resolving the pending snap-in from 16s
    // (6s + 10s) to the 18s segment boundary and updating the resume offset to 12s (18s - 6s).
    contentMediaSource.setNewSourceInfo(
        createLiveContentTimeline(
            contentMediaItem,
            playlist + "#EXTINF:6,\nmain3.ts\n",
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
    advance(player).untilTimelineChanges();

    assertThat(adGroupAfterSkip.states).asList().containsExactly(AD_STATE_SKIPPED);
    assertThat(adGroupAfterSkip.contentResumeOffsetUs).isEqualTo(10_000_000);
    AdPlaybackState.AdGroup adGroupAfterUpdate =
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0);
    assertThat(adGroupAfterUpdate.states).asList().containsExactly(AD_STATE_SKIPPED);
    assertThat(adGroupAfterUpdate.contentResumeOffsetUs).isEqualTo(12_000_000);
  }

  @Test
  public void setWithSkippedAdGroup_allAdsInErrorState_updatesResumeOffsetAndNotifiesListener()
      throws Exception {
    preparePlayerWithMidroll();
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, new IOException());
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, new IOException());
    advance(player).untilPendingCommandsAreFullyHandled();
    checkState(
        Arrays.equals(
            getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states,
            new int[] {AD_STATE_ERROR, AD_STATE_ERROR}));

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 0);
    advance(player).untilTimelineChanges();

    AdPlaybackState.AdGroup adGroup =
        getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0);
    assertThat(adGroup.states).asList().containsExactly(AD_STATE_ERROR, AD_STATE_ERROR).inOrder();
    assertThat(adGroup.contentResumeOffsetUs).isEqualTo(0);
  }

  @Test
  public void setWithSkippedAdGroup_whenContentIsPlaying_adGroupSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[1]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void setWithSkippedAdGroup_whenAdToSkipIsPlaying_adGroupSkippedAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[1]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void
      setWithSkippedAdGroup_skipPostRollWhenPreRollIsPlaying_adSkippedAndEventListenerNotified()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-1.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(0);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);

    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(0).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(1).states[0]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(1).states[1]).isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(1).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void
      setWithSkippedAdGroup_skipsAdDuringLoading_assetListLoadingCancelledToPreferManualChange()
          throws IOException, TimeoutException {
    setWithSkippedAdOrAdGroup_skipsAdDuringLoading_assetListLoadingCancelledToPreferManualChange(
        () -> {
          adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
        });
  }

  @Test
  public void setWithSkippedAd_skipsAdDuringLoading_assetListLoadingCancelledToPreferManualChange()
      throws IOException, TimeoutException {
    setWithSkippedAdOrAdGroup_skipsAdDuringLoading_assetListLoadingCancelledToPreferManualChange(
        () -> adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
  }

  private void
      setWithSkippedAdOrAdGroup_skipsAdDuringLoading_assetListLoadingCancelledToPreferManualChange(
          Runnable runnableUnderTest) throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:51,\n"
            + "main1.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://slow_loading\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    AdPlaybackState initialAdPlaybackState =
        new AdPlaybackState("adsId", 0L).withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runnableUnderTest.run();

    runMainLooperUntil(assetListLoadingListener::failed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadFailed(
            /* mediaItem= */ eq(contentMediaItem),
            /* adsId= */ eq("adsId"),
            /* adGroupIndex= */ eq(0),
            /* adIndexInAdGroup= */ eq(0),
            /* ioException= */ isNull(),
            /* cancelled= */ eq(true));
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 2);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ false);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void setWithSkippedAd_skipsAdWithPendingAssetList_assetListRemovedToPreferManualChange()
      throws IOException, TimeoutException {
    setWithSkippedAdOrAdGroup_skipsAdWithPendingAssetList_assetListRemovedToPreferManualChange(
        () -> {
          // Skip the midroll just before its asset list should be scheduled for resolution.
          // Skipping then removes the pending asset list and the next mid roll is expected to be
          // scheduled instead. The expected position when to trigger asset list loading is at
          // position 'adGroup.timeUs - (3 * target duration)' 60_000 - 27_000 = 33_000
          adsLoader.setWithSkippedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
        });
  }

  @Test
  public void
      setWithSkippedAdGroup_skipsAdWithPendingAssetList_assetListRemovedToPreferManualChange()
          throws IOException, TimeoutException {
    setWithSkippedAdOrAdGroup_skipsAdWithPendingAssetList_assetListRemovedToPreferManualChange(
        () -> {
          // Skip the midroll group just before its asset list should be scheduled for resolution.
          // Skipping then removes the pending asset list and the next mid roll is expected to be
          // scheduled instead. The expected position when to trigger asset list loading is at
          // position 'adGroup.timeUs - (3 * target duration)' 60_000 - 27_000 = 33_000
          adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);
        });
  }

  private void
      setWithSkippedAdOrAdGroup_skipsAdWithPendingAssetList_assetListRemovedToPreferManualChange(
          Runnable runnableUnderTest) throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:51,\n"
            + "main1.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:01:00.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-2-0.json\""
            + "\n";
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);
    adsLoader.addListener(
        new Listener() {
          @Override
          public void onAssetListLoadCompleted(
              MediaItem mediaItem,
              Object adsId,
              int adGroupIndex,
              int adIndexInAdGroup,
              AssetList assetList,
              JSONObject rawAssetListJson) {
            runnableUnderTest.run();
          }
        });

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(eq(contentMediaItem), eq("adsId"), eq(0), eq(0), any(), any());
    // asset list load trigger position is at 'adGroup.timeUs - (3 * target duration)'
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(33_000L);
    assertThat(midRollPlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRollPlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE); // first ad playback state from timeline
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE); // asset list resolved
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED); // ad was skipped and reported to the source
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 2);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void
      setWithAvailableAdMediaItem_forSkippedAdsWhenContentIsPlaying_adAvailableAndEventListenerNotified()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    adsLoader.setWithAvailableAdMediaItem(
        /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* mediaItem= */ null);
    adsLoader.setWithAvailableAdMediaItem(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        /* mediaItem= */ new MediaItem.Builder()
            .setUri("http://example.com/updated.m3u8")
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build());

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(4)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(
            adPlaybackStates
                .get(2)
                .getAdGroup(/* adGroupIndex= */ 0)
                .mediaItems[0]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-0-0.m3u8"));
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(
            adPlaybackStates
                .get(3)
                .getAdGroup(/* adGroupIndex= */ 0)
                .mediaItems[1]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/updated.m3u8"));
  }

  @Test
  public void setWithAvailableAdMediaItem_withNonHlsMediaItem_throwsIllegalArgumentException() {
    adsLoader.setPlayer(mockPlayer);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder().setUri("http://example.com/stream.mp4").build()));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            adsLoader.setWithAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                new MediaItem.Builder()
                    .setUri("http://example.com/stream.something")
                    .setMimeType(MimeTypes.APPLICATION_MP4)
                    .build()));
  }

  @Test
  public void
      setWithAvailableAd_makesAdWithPendingAssetListAvailable_assetListRemovedToPreferManualChange()
          throws IOException, TimeoutException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:9\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:9,\n"
            + "main0.ts\n"
            + "#EXTINF:51,\n"
            + "main1.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T22:00:00.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-1-0.json\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad2-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:01:00.000Z\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-2-0.json\""
            + "\n";
    MediaItem availableMediaItem =
        new MediaItem.Builder().setUri("http://example.com/it.m3u8").build();
    adsLoader.addListener(
        new Listener() {
          @Override
          public void onAssetListLoadCompleted(
              MediaItem mediaItem,
              Object adsId,
              int adGroupIndex,
              int adIndexInAdGroup,
              AssetList assetList,
              JSONObject rawAssetListJson) {
            if (adGroupIndex == 0) {
              // When the preroll asset resolution completes, set the midroll available just before
              // its asset list should be scheduled. This removes the pending asset list and the
              // post roll is expected to be scheduled instead. The expected position when to
              // trigger asset list loading is at position
              // 'durationUs - (3 * target duration)' 60_000 - 27_000 = 33_000L
              adsLoader.setWithAvailableAdMediaItem(
                  /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, availableMediaItem);
            }
          }
        });
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    PlayerMessage midRollPlayerMessage =
        new PlayerMessage(
            mock(PlayerMessage.Sender.class),
            mock(PlayerMessage.Target.class),
            Timeline.EMPTY,
            /* defaultMediaItemIndex= */ 0,
            /* Clock ignored */ null,
            /* Looper ignored */ null);
    when(mockPlayer.createMessage(any())).thenReturn(midRollPlayerMessage);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    runMainLooperUntil(
        () -> midRollPlayerMessage.getPositionMs() != C.TIME_UNSET, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockAdsLoaderListener)
        .onAssetListLoadCompleted(eq(contentMediaItem), eq("adsId"), eq(0), eq(0), any(), any());
    // asset list load trigger position is at 'adGroup.timeUs - (3 * target duration)'
    assertThat(midRollPlayerMessage.getPositionMs()).isEqualTo(33_000L);
    assertThat(midRollPlayerMessage.getPayload()).isEqualTo(contentMediaItem);
    assertThat(midRollPlayerMessage.getLooper()).isEqualTo(Looper.myLooper());
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE); // first ad playback state from timeline
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE); // asset list resolved
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(1).states[0])
        .isEqualTo(AD_STATE_AVAILABLE); // ad was made available and reported
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(1).mediaItems[0])
        .isEqualTo(availableMediaItem);
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(2).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(any());
    verifyTimelineUpdate(
        inOrder,
        mockPlayer,
        /* verifyMessageScheduled= */ false,
        /* currentTimelineRequestCount= */ 2);
    verifyAssetListLoadCompleted(inOrder, mockPlayer, /* verifyMessageScheduled= */ true);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void setWithAvailableAdGroup_resetSkippedAds_adAvailableAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"PRE\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-1.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1-2\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-1-2.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);

    adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 1);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 1).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 1).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 1).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 1).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 1).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 1).states[2])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 1).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 1).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 1).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(
            adPlaybackStates
                .get(2)
                .getAdGroup(/* adGroupIndex= */ 1)
                .mediaItems[0]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-1-0.m3u8"));
    assertThat(
            adPlaybackStates
                .get(2)
                .getAdGroup(/* adGroupIndex= */ 1)
                .mediaItems[1]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-1-1.m3u8"));
    assertThat(
            adPlaybackStates
                .get(2)
                .getAdGroup(/* adGroupIndex= */ 1)
                .mediaItems[2]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-1-2.m3u8"));
  }

  @Test
  public void setWithAvailableAdGroup_resetPlayedAds_adAvailableAndEventListenerNotified()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();
    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 10_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 10_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            DISCONTINUITY_REASON_AUTO_TRANSITION);
    listener
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 10_000L,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 1),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 10_000L,
                /* contentPositionMs= */ 10_000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            DISCONTINUITY_REASON_AUTO_TRANSITION);

    adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(4)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_PLAYED);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_PLAYED);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_PLAYED);
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(
            adPlaybackStates
                .get(3)
                .getAdGroup(/* adGroupIndex= */ 0)
                .mediaItems[0]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-0-0.m3u8"));
    assertThat(
            adPlaybackStates
                .get(3)
                .getAdGroup(/* adGroupIndex= */ 0)
                .mediaItems[1]
                .localConfiguration
                .uri)
        .isEqualTo(Uri.parse("http://example.com/media-0-1.m3u8"));
  }

  @Test
  public void setWithAvailableAdGroup_adsInErrorState_remainInErrorState() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:44.000Z\","
            + "CUE=\"POST\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    AdPlaybackState initialAdPlaybackState =
        callHandleContentTimelineChangedAndCaptureAdPlaybackState(
            playlistString,
            adsLoader,
            /* windowIndex= */ 0,
            /* windowPositionInPeriodUs= */ 0,
            /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(C.INDEX_UNSET);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(C.INDEX_UNSET);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(initialAdPlaybackState))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(timeline);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, new IOException());

    adsLoader.setWithAvailableAdGroup(/* adGroupIndex= */ 0);

    ArgumentCaptor<AdPlaybackState> adPlaybackStateArgumentCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(4)).onAdPlaybackState(adPlaybackStateArgumentCaptor.capture());
    List<AdPlaybackState> adPlaybackStates = adPlaybackStateArgumentCaptor.getAllValues();
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(0).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(1).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
    assertThat(adPlaybackStates.get(2).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_ERROR);
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(adPlaybackStates.get(3).getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AdPlaybackState.AD_STATE_ERROR);
  }

  @Test
  public void handlePrepareError_adPlaybackStateUpdatedAccordingly() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);

    adsLoader.handlePrepareError(adsMediaSource, 0, 1, new IOException());
    adsLoader.handlePrepareError(adsMediaSource, 0, 0, new IOException());

    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(3)).onAdPlaybackState(adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues().get(0).getAdGroup(/* adGroupIndex= */ 0).states)
        .isEqualTo(new int[] {1, 1});
    assertThat(adPlaybackState.getAllValues().get(1).getAdGroup(/* adGroupIndex= */ 0).states)
        .isEqualTo(new int[] {1, 4});
    assertThat(adPlaybackState.getAllValues().get(2).getAdGroup(/* adGroupIndex= */ 0).states)
        .isEqualTo(new int[] {4, 4});
  }

  @Test
  public void onMetadata_listenerCallbackCalled() {
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(1);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(2);
    when(mockPlayer.getCurrentTimeline())
        .thenReturn(
            new FakeTimeline(
                contentWindowDefinition
                    .buildUpon()
                    .setAdPlaybackStates(
                        ImmutableList.of(new AdPlaybackState(adsConfiguration.adsId)))
                    .build()));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());

    listener.getValue().onMetadata(metadata);

    InOrder inOrder = inOrder(mockAdsLoaderListener);
    inOrder
        .verify(mockAdsLoaderListener)
        .onStart(contentMediaItem, adsMediaSource.getAdsId(), mockAdViewProvider);
    inOrder
        .verify(mockAdsLoaderListener)
        .onMetadata(
            contentMediaItem,
            adsMediaSource.getAdsId(),
            /* adGroupIndex= */ 1,
            /* adIndexInAdGroup= */ 2,
            metadata);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void onMetadata_differentMediaItem_listenerCallbackNotCalled() {
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(1);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(2);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());

    listener.getValue().onMetadata(metadata);

    verify(mockAdsLoaderListener)
        .onStart(contentMediaItem, adsMediaSource.getAdsId(), mockAdViewProvider);
    verifyNoMoreInteractions(mockAdsLoaderListener);
  }

  @Test
  public void onMetadata_noAdIsPlaying_listenerCallbackNotCalled() {
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.isPlayingAd()).thenReturn(false);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(-1);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(-1);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(listener.capture());

    listener.getValue().onMetadata(metadata);

    verify(mockAdsLoaderListener)
        .onStart(contentMediaItem, adsMediaSource.getAdsId(), mockAdViewProvider);
    verifyNoMoreInteractions(mockAdsLoaderListener);
  }

  @Test
  public void stop_playerListenerRemoved() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(listener.capture());
    inOrder.verifyNoMoreInteractions();
    reset(mockPlayer);

    adsLoader.stop(adsMediaSource, mockEventListener);

    verify(mockPlayer).removeListener(listener.getValue());
    verifyNoMoreInteractions(mockPlayer);
  }

  @Test
  public void stop_lastSourceDuringLoad_cancelsLoadAndAllowsRestart() throws Exception {
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-LIST=\"http://blocking\"\n";
    String fastPlaylist = blockingPlaylist.replace("http://blocking", "http://fast");
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadStarted::isOpen);

    player.clearMediaItems();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, fastPlaylist));
    player.setMediaItem(contentMediaItem);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    verify(mockAdsLoaderListener).onStop(eq(contentMediaItem), eq("adsId"), any());
    verify(mockAdsLoaderListener, never())
        .onAssetListLoadFailed(any(), any(), anyInt(), anyInt(), any(), anyBoolean());
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void stop_withAnotherActiveSource_keepsInFlightLoadRunning() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-LIST=\"http://blocking\"\n";
    String noAdsPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, noAdsPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            jsonUriResolver.blockingLoadStarted.isOpen()
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);

    player.removeMediaItem(/* index= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean interruptedBeforeFinish = jsonUriResolver.blockingLoadInterrupted.isOpen();
    jsonUriResolver.allowBlockingLoadToFinish.open();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    assertThat(interruptedBeforeFinish).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void stop_withAnotherActiveSource_keepsScheduledMessage() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String midrollPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:60,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:30.000Z\",X-ASSET-LIST=\"http://fast\"\n";
    String noAdsPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, midrollPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, noAdsPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            !player
                .getCurrentTimeline()
                .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                .isPlaceholder);
    advance(player).untilState(STATE_READY);

    player.removeMediaItem(/* index= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    play(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 10_000L);
    boolean loadStartedBeforeMessageTime = assetListLoadingListener.started();
    play(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 13_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(mockAdsLoaderListener).onStop(eq(secondMediaItem), eq("adsId2"), any());
    assertThat(loadStartedBeforeMessageTime).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void stop_loadingSourceWithActiveSibling_cancelsAndResolvesSibling() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-LIST=\"http://blocking\"\n";
    String siblingPlaylist = blockingPlaylist.replace("http://blocking", "http://fast");
    String restartedPlaylist = blockingPlaylist.replace("http://blocking", "http://three-assets");
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, siblingPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadStarted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);
    AdPlaybackState siblingState = getAdPlaybackState(player, /* periodIndex= */ 0);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    advance(player).untilPlayingAdIs(false);
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, restartedPlaylist));
    player.addMediaItem(contentMediaItem);
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindowCount() == 2
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0L);
    advance(player).untilBackgroundThreadCondition(() -> assetListLoadingListener.completed(2));
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    InOrder listenerOrder = inOrder(mockAdsLoaderListener);
    listenerOrder.verify(mockAdsLoaderListener).onStop(eq(contentMediaItem), eq("adsId"), any());
    listenerOrder
        .verify(mockAdsLoaderListener)
        .onAssetListLoadStarted(eq(secondMediaItem), eq("adsId2"), eq(0), eq(0));
    verify(mockAdsLoaderListener, never())
        .onAssetListLoadFailed(any(), any(), anyInt(), anyInt(), any(), anyBoolean());
    assertThat(siblingState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 1).getAdGroup(0).count).isEqualTo(3);
  }

  @Test
  public void release_duringAssetListLoad_marksAdErrorWithoutContinuing() throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "X-ASSET-LIST=\"http://blocking\"\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:46.000Z\","
            + "X-ASSET-LIST=\"http://fast\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadStarted::isOpen);

    adsLoader.release();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* positionMs= */ 6_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState stateAfterRelease = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(stateAfterRelease.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_ERROR);
    assertThat(stateAfterRelease.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    verify(mockAdsLoaderListener, never())
        .onAssetListLoadFailed(any(), any(), anyInt(), anyInt(), any(), anyBoolean());
    verify(mockAdsLoaderListener).onAssetListLoadStarted(any(), any(), anyInt(), anyInt());
  }

  @Test
  public void stop_loadingSourceWithSiblingPastAd_resolvesDueSiblingAd() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    String siblingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:60,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad-10s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:10.000Z\",X-ASSET-LIST=\"http://fast\"\n"
            + "#EXT-X-DATERANGE:ID=\"ad-55s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:55.000Z\",X-ASSET-LIST=\"http://three-assets\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, siblingPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            jsonUriResolver.blockingLoadStarted.isOpen()
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 20_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    AdPlaybackState resolvedState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void stop_siblingAtPostroll_resolvesPostrollWithoutMidroll() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    String siblingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:60,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"midroll\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:10.000Z\",X-ASSET-LIST=\"http://three-assets\"\n"
            + "#EXT-X-DATERANGE:ID=\"postroll\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:30.000Z\",CUE=\"POST\","
            + "X-ASSET-LIST=\"http://fast\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, siblingPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            jsonUriResolver.blockingLoadStarted.isOpen()
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 55_000L);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    advance(player).untilPlayingAdIs(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    play(player).untilPlayingAdIs(true);
    player.pause();
    boolean resetMidroll = adsLoader.setWithAssetListReset("adsId2", "midroll");
    advance(player).untilPendingCommandsAreFullyHandled();

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    AdPlaybackState resolvedState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(resetMidroll).isTrue();
    assertThat(player.getCurrentAdGroupIndex()).isEqualTo(1);
    assertThat(assetListLoadingListener.started(3)).isFalse();
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void stop_clippedPlaceholderSibling_schedulesPostroll() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/clipped.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    String postrollPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:60,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"post\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:30.000Z\",CUE=\"POST\","
            + "X-ASSET-LIST=\"http://fast\"\n";
    AtomicBoolean wasPlaceholderAtStop = new AtomicBoolean();
    adsLoader.addListener(
        new HlsInterstitialsAdsLoader.Listener() {
          @Override
          public void onStop(MediaItem mediaItem, Object adsId, AdPlaybackState adPlaybackState) {
            if (adsId.equals("adsId")) {
              wasPlaceholderAtStop.set(
                  checkNotNull(player)
                      .getCurrentTimeline()
                      .getPeriod(/* periodIndex= */ 0, new Timeline.Period())
                      .isPlaceholder);
            }
          }
        });
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(secondMediaItem, /* timeline= */ null);
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadStarted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();

    mediaSourceFactory
        .getCreatedSource(secondMediaItem)
        .setNewSourceInfo(
            createVodContentTimeline(
                secondMediaItem,
                postrollPlaylist,
                /* windowPositionInPeriodUs= */ 10_000_000L,
                /* windowDurationUs= */ 40_000_000L));
    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 21_000L);
    boolean secondLoadStartedBeforeMessageTime = assetListLoadingListener.started(2);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 23_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(wasPlaceholderAtStop.get()).isTrue();
    assertThat(secondLoadStartedBeforeMessageTime).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void stop_livePlaceholderSibling_resolvesDefaultPositionAd() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/live.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String blockingPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    String livePlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:12,\nmain0.ts\n"
            + "#EXTINF:12,\nmain1.ts\n"
            + "#EXTINF:12,\nmain2.ts\n"
            + "#EXT-X-DATERANGE:ID=\"live-ad\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:30.000Z\",X-ASSET-LIST=\"http://fast\"\n";
    AtomicBoolean wasPlaceholderAtLoadStart = new AtomicBoolean();
    adsLoader.addListener(
        new HlsInterstitialsAdsLoader.Listener() {
          @Override
          public void onAssetListLoadStarted(
              MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
            if (adsId.equals("adsId2")) {
              wasPlaceholderAtLoadStart.set(
                  checkNotNull(player)
                      .getCurrentTimeline()
                      .getPeriod(/* periodIndex= */ 0, new Timeline.Period())
                      .isPlaceholder);
            }
          }
        });
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, blockingPlaylist));
    mediaSourceFactory.setInitialTimeline(secondMediaItem, /* timeline= */ null);
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadStarted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();

    mediaSourceFactory
        .getCreatedSource(secondMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                secondMediaItem,
                livePlaylist,
                /* windowPositionInPeriodUs= */ 0L,
                /* defaultPositionUs= */ 30_000_000L));
    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(wasPlaceholderAtLoadStart.get()).isTrue();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void release_afterSkippingInFlightAd_keepsAdSkipped() throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            jsonUriResolver.blockingLoadStarted.isOpen()
                && getAdPlaybackState(player, /* periodIndex= */ 0).adGroupCount == 1);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    advance(player).untilState(STATE_READY);

    adsLoader.release();
    advance(player).untilBackgroundThreadCondition(jsonUriResolver.blockingLoadInterrupted::isOpen);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
  }

  @Test
  public void stop_afterCompletedLoad_releasesLoaderThread() throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://fast\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilState(STATE_READY);
    Thread capturedThread = checkNotNull(jsonUriResolver.lastLoaderThread.get());

    player.clearMediaItems();
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilBackgroundThreadCondition(() -> !capturedThread.isAlive());

    assertThat(capturedThread.isAlive()).isFalse();
  }

  @Test
  public void stop_completedLoadWithNoAssetListSibling_releasesLoaderThread() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String firstPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://fast\"\n";
    String secondPlaylistWithoutAssetList =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, firstPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, secondPlaylistWithoutAssetList));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilState(STATE_READY);
    Thread capturedThread = checkNotNull(jsonUriResolver.lastLoaderThread.get());

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilBackgroundThreadCondition(() -> !capturedThread.isAlive());

    assertThat(capturedThread.isAlive()).isFalse();
  }

  @Test
  public void stop_completedSourceWithUnresolvedSibling_resolvesSibling() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\",X-ASSET-LIST=\"http://fast\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, playlist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            assetListLoadingListener.completed(1)
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);
    advance(player).untilState(STATE_READY);

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilBackgroundThreadCondition(() -> assetListLoadingListener.completed(2));
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_firstLoadDone_resolvesSibling() throws Exception {
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/media2.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String firstPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\",X-ASSET-LIST=\"http://blocking\"\n";
    String secondPlaylist = firstPlaylist.replace("http://blocking", "http://fast");
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, firstPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, secondPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            jsonUriResolver.blockingLoadStarted.isOpen()
                && !player
                    .getCurrentTimeline()
                    .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                    .isPlaceholder);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0L);
    advance(player).untilPendingCommandsAreFullyHandled();

    jsonUriResolver.allowBlockingLoadToFinish.open();
    advance(player).untilBackgroundThreadCondition(() -> assetListLoadingListener.completed(2));
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilState(STATE_READY);

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 1).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void addAdResumptionState_nullAdsId_updatesAdsId() throws Exception {
    AdPlaybackState stateWithoutAdsId =
        new AdPlaybackState(/* adsId= */ null, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    String noAdsPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, noAdsPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);

    adsLoader.addAdResumptionState("adsId", stateWithoutAdsId);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilState(STATE_READY);

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0))
        .isEqualTo(stateWithoutAdsId.withAdsId("adsId").withContentDurationUs(6_000_000L));
  }

  @Test
  public void release_neverStarted_playerListenerNotAddedNorRemoved() {
    adsLoader.setPlayer(mockPlayer);
    assertThat(adsLoader.isReleased()).isFalse();

    adsLoader.release();

    assertThat(adsLoader.isReleased()).isTrue();
    verify(mockPlayer).getApplicationLooper();
    verifyNoMoreInteractions(mockPlayer);
  }

  @Test
  public void release_clearsResumptionStates() {
    adsLoader.addAdResumptionState(
        "adsId", new AdPlaybackState(/* adsId= */ "adsId", 0L, C.TIME_END_OF_SOURCE));

    adsLoader.release();

    assertThat(adsLoader.removeAdResumptionState("adsId")).isFalse();
  }

  @Test
  public void release_afterStartButBeforeStopped_playerListenerRemovedAfterAllSourcesStopped() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);
    InOrder inOrder = inOrder(mockPlayer);
    inOrder.verify(mockPlayer).addListener(listener.capture());
    inOrder.verifyNoMoreInteractions();
    reset(mockPlayer);

    adsLoader.release();
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(contentWindowDefinition));
    adsLoader.stop(adsMediaSource, mockEventListener);

    verify(mockPlayer).removeListener(listener.capture());
    verifyNoMoreInteractions(mockPlayer);
  }

  @Test
  public void start_whenReleased_keepsPlaybackOnGoingAndNoListenerCalled() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.release();

    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(contentWindowDefinition));
    adsLoader.stop(adsMediaSource, mockEventListener);

    verifyNoMoreInteractions(mockAdsLoaderListener);
    verify(mockEventListener).onAdPlaybackState(new AdPlaybackState("adsId"));
    verifyNoMoreInteractions(mockEventListener);
  }

  @Test
  public void
      handleContentTimelineChanged_whenReleasedWithStartedSource_keepsPlaybackOnGoingAndNoListenerCalled()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "DURATION=15,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist contentMediaPlaylist =
        (HlsMediaPlaylist) new HlsPlaylistParser().parse(Uri.EMPTY, inputStream);
    HlsManifest hlsManifest =
        new HlsManifest(/* multivariantPlaylist= */ null, contentMediaPlaylist);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    // Set the player.
    adsLoader.setPlayer(mockPlayer);
    // Start the ad.
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    reset(mockEventListener);
    reset(mockAdsLoaderListener);

    adsLoader.release();
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(new Object[] {hlsManifest}, contentWindowDefinition));
    adsLoader.stop(adsMediaSource, mockEventListener);

    verifyNoMoreInteractions(mockAdsLoaderListener);
    verify(mockEventListener).onAdPlaybackState(new AdPlaybackState("adsId"));
    verifyNoMoreInteractions(mockEventListener);
  }

  @Test
  public void setPlayer_nulledWithStartedSource_doesNotCrashAndListenerCalled() throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:40.000Z\","
            + "DURATION=15,"
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    reset(mockPlayer);
    reset(mockEventListener);
    reset(mockAdsLoaderListener);

    adsLoader.setPlayer(null);
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(contentWindowDefinition));
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, new IOException());
    adsLoader.handlePrepareComplete(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    adsLoader.stop(adsMediaSource, mockEventListener);

    verify(mockPlayer).removeListener(any());
    verifyNoMoreInteractions(mockPlayer);
    verify(mockEventListener).onAdPlaybackState(any());
    verifyNoMoreInteractions(mockEventListener);
    InOrder inOrder = inOrder(mockAdsLoaderListener);
    inOrder.verify(mockAdsLoaderListener).onPrepareError(any(), any(), anyInt(), anyInt(), any());
    inOrder.verify(mockAdsLoaderListener).onPrepareCompleted(any(), any(), anyInt(), anyInt());
    inOrder.verify(mockAdsLoaderListener).onStop(any(), any(), any());
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void setPlayer_playerAlreadySetWithActiveListeners_throwIllegalArgumentException() {
    Player secondMockPlayer = mock(Player.class);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);

    assertThrows(IllegalArgumentException.class, () -> adsLoader.setPlayer(secondMockPlayer));
  }

  @Test
  public void setPlayer_playerAlreadySetWithoutActiveListeners_playerSet() {
    Player secondMockPlayer = mock(ExoPlayer.class);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    when(secondMockPlayer.getApplicationLooper()).thenReturn(Looper.myLooper());
    adsLoader.setPlayer(mockPlayer);

    adsLoader.setPlayer(secondMockPlayer);

    verify(mockPlayer).getApplicationLooper();
    verifyNoMoreInteractions(mockPlayer);
    verify(secondMockPlayer).getApplicationLooper();
    verifyNoMoreInteractions(secondMockPlayer);
  }

  @Test
  public void setPlayer_setToNullWithActiveListeners_playerListenerRemoved() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    reset(mockPlayer);

    adsLoader.setPlayer(null);

    verify(mockPlayer).removeListener(any());
    verifyNoMoreInteractions(mockPlayer);
  }

  @Test
  public void setPlayer_setToNullWithoutActiveListeners_playerSet() {
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);

    adsLoader.setPlayer(/* player= */ null);

    verify(mockPlayer).getApplicationLooper();
    verifyNoMoreInteractions(mockPlayer);
  }

  @Test
  public void addRemoveListener_listenerNotifiedWhenAdded() {
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    HlsInterstitialsAdsLoader.Listener mockAdsLoaderListener2 =
        mock(HlsInterstitialsAdsLoader.Listener.class);

    // add a second listener and trigger onStart callback
    adsLoader.addListener(mockAdsLoaderListener2);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);

    verify(mockAdsLoaderListener2).onStart(any(), any(), any());
    verify(mockAdsLoaderListener).onStart(any(), any(), any());

    // remove the second listener and trigger onStop callback
    adsLoader.removeListener(mockAdsLoaderListener2);
    adsLoader.stop(adsMediaSource, mockEventListener);

    verifyNoMoreInteractions(mockAdsLoaderListener2);
    verify(mockAdsLoaderListener).onStop(any(), any(), any());
    verifyNoMoreInteractions(mockAdsLoaderListener);
  }

  @Test
  public void listener_wholeLifecycle_adsLoaderListenerCallbacksCorrectlyCalled()
      throws IOException {
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    when(mockPlayer.isPlayingAd()).thenReturn(true);
    when(mockPlayer.getCurrentAdGroupIndex()).thenReturn(0);
    when(mockPlayer.getCurrentAdIndexInAdGroup()).thenReturn(1);
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:41.123Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-0.m3u8\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.123Z\","
            + "X-ASSET-URI=\"http://example.com/media-0-1.m3u8\""
            + "\n";
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    IOException exception = new IOException();
    ArgumentCaptor<Player.Listener> listener = ArgumentCaptor.forClass(Player.Listener.class);

    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, exception);
    adsLoader.handlePrepareComplete(
        adsMediaSource, /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
    verify(mockPlayer).addListener(listener.capture());
    listener.getValue().onMetadata(metadata);
    adsLoader.stop(adsMediaSource, mockEventListener);

    InOrder inOrder = inOrder(mockAdsLoaderListener);
    inOrder
        .verify(mockAdsLoaderListener)
        .onStart(contentMediaItem, adsMediaSource.getAdsId(), mockAdViewProvider);
    inOrder
        .verify(mockAdsLoaderListener)
        .onContentTimelineChanged(eq(contentMediaItem), eq(adsMediaSource.getAdsId()), any());
    inOrder
        .verify(mockAdsLoaderListener)
        .onPrepareError(contentMediaItem, adsMediaSource.getAdsId(), 0, 0, exception);
    inOrder
        .verify(mockAdsLoaderListener)
        .onPrepareCompleted(contentMediaItem, adsMediaSource.getAdsId(), 1, 0);
    inOrder
        .verify(mockAdsLoaderListener)
        .onMetadata(contentMediaItem, adsMediaSource.getAdsId(), 0, 1, metadata);
    inOrder
        .verify(mockAdsLoaderListener)
        .onStop(eq(contentMediaItem), eq(adsMediaSource.getAdsId()), adPlaybackState.capture());
    inOrder.verifyNoMoreInteractions();
    assertThat(adPlaybackState.getValue().getAdGroup(/* adGroupIndex= */ 0).states)
        .isEqualTo(new int[] {4});
    assertThat(adPlaybackState.getValue().getAdGroup(/* adGroupIndex= */ 1).states)
        .isEqualTo(new int[] {1});
  }

  @Test
  public void listener_unsupportedMediaItem_adsLoaderListenerNotCalled() {
    DefaultMediaSourceFactory defaultMediaSourceFactory =
        new DefaultMediaSourceFactory((Context) ApplicationProvider.getApplicationContext());
    AdsMediaSource adsMediaSource =
        new AdsMediaSource(
            defaultMediaSourceFactory.createMediaSource(
                MediaItem.fromUri("https://example.com/media.mp4")),
            new DataSpec(Uri.EMPTY),
            "adsId",
            defaultMediaSourceFactory,
            adsLoader,
            mockAdViewProvider);
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(contentWindowDefinition));
    adsLoader.setPlayer(mockPlayer);

    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(contentWindowDefinition));
    adsLoader.stop(adsMediaSource, mockEventListener);

    verifyNoMoreInteractions(mockAdsLoaderListener);
    verify(mockEventListener).onAdPlaybackState(new AdPlaybackState("adsId"));
    verifyNoMoreInteractions(mockEventListener);
  }

  @Test
  public void state_bundleUnbundleRoundTrip_createsEqualInstance() {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(
                /* adsId= */ "1234", /* adGroupTimesUs...= */ 0L, 10L, C.TIME_END_OF_SOURCE)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ true)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1);
    AdsResumptionState adsResumptionState = new AdsResumptionState("1234", adPlaybackState);

    AdsResumptionState resultingAdsResumptionState =
        AdsResumptionState.fromBundle(adsResumptionState.toBundle());

    assertThat(resultingAdsResumptionState).isEqualTo(adsResumptionState);
  }

  @Test
  public void state_constructorWithAdsIdsThatDoNotMatch_throwsIllegalArgumentException() {
    AdPlaybackState adPlaybackState = new AdPlaybackState("1234");

    assertThrows(
        IllegalArgumentException.class, () -> new AdsResumptionState("5678", adPlaybackState));
  }

  @Test
  public void getClosestSegmentBoundaryUs_vastlyVariedSegmentSize() throws IOException {
    String interstitialStartDate = "2025-10-07T01:00:14.000Z";
    long interstitialStartDateUs = msToUs(Util.parseXsDateTime(interstitialStartDate));
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2025-10-07T01:00:00.000Z\n"
            + "#EXTINF:2,\n"
            + "1.aac\n"
            + "#EXTINF:2,\n"
            + "2.aac\n"
            + "#EXTINF:10,\n"
            + "3.aac\n"
            + "#EXT-X-DATERANGE:ID=\"1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\""
            + interstitialStartDate
            + "\","
            + "X-ASSET-LIST=\"http://example.com/assetlist-0-0.json\","
            + "X-SNAP=\"OUT,IN\"\n"
            + "#EXTINF:10,\n"
            + "4.aac";

    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist contentMediaPlaylist =
        (HlsMediaPlaylist) new HlsPlaylistParser().parse(Uri.EMPTY, inputStream);

    long closestSegmentBoundaryUs =
        getClosestSegmentBoundaryUs(interstitialStartDateUs, contentMediaPlaylist);

    assertThat(closestSegmentBoundaryUs)
        .isEqualTo(contentMediaPlaylist.startTimeUs + 2_000_000 + 2_000_000 + 10_000_000);
  }

  @Test
  public void getClosestSegmentBoundaryUs_positionBeforeAndAfterPlaylist_getsSanitizedValues()
      throws IOException {
    String timestampBeforePlaylist = "2025-10-07T00:00:00.000Z";
    long timeBeforePlaylistUs = msToUs(Util.parseXsDateTime(timestampBeforePlaylist));
    String timestampLastNonPostRollSnap = "2025-10-07T01:00:18.999Z";
    long timestampLastNonPostRollSnapUs =
        msToUs(Util.parseXsDateTime(timestampLastNonPostRollSnap));
    String timestampPostRollSnap = "2025-10-07T01:00:19.000Z";
    long timestampPostRollSnapUs = msToUs(Util.parseXsDateTime(timestampPostRollSnap));
    String timestampAfterPlaylist = "2025-10-07T23:59:59.000Z";
    long timestampAfterPlaylistUs = msToUs(Util.parseXsDateTime(timestampAfterPlaylist));
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2025-10-07T01:00:00.000Z\n"
            + "#EXTINF:2,\n"
            + "1.aac\n"
            + "#EXTINF:2,\n"
            + "2.aac\n"
            + "#EXTINF:10,\n"
            + "3.aac\n"
            + "#EXTINF:10,\n"
            + "4.aac";

    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist contentMediaPlaylist =
        (HlsMediaPlaylist) new HlsPlaylistParser().parse(Uri.EMPTY, inputStream);

    assertThat(getClosestSegmentBoundaryUs(timeBeforePlaylistUs, contentMediaPlaylist))
        .isEqualTo(contentMediaPlaylist.startTimeUs);
    assertThat(getClosestSegmentBoundaryUs(timestampLastNonPostRollSnapUs, contentMediaPlaylist))
        .isEqualTo(contentMediaPlaylist.startTimeUs + 14_000_000L);
    assertThat(getClosestSegmentBoundaryUs(timestampPostRollSnapUs, contentMediaPlaylist))
        .isEqualTo(contentMediaPlaylist.startTimeUs + 24_000_000L);
    assertThat(getClosestSegmentBoundaryUs(timestampAfterPlaylistUs, contentMediaPlaylist))
        .isEqualTo(contentMediaPlaylist.startTimeUs + 24_000_000L);
  }

  @Test
  public void addPendingSnapInResolution_withOutOfOrderInserts_maintainsSortedOrder() {
    Interstitial interstitial =
        new Interstitial(
            /* id= */ "ad1",
            /* assetUri= */ Uri.parse("http://example.com/ad1.m3u8"),
            /* assetListUri= */ null,
            /* startDateUnixUs= */ 0L,
            /* endDateUnixUs= */ C.TIME_UNSET,
            /* durationUs= */ C.TIME_UNSET,
            /* plannedDurationUs= */ C.TIME_UNSET,
            /* cue= */ ImmutableList.of(),
            /* endOnNext= */ false,
            /* resumeOffsetUs= */ 0,
            /* playoutLimitUs= */ C.TIME_UNSET,
            ImmutableList.of(SNAP_TYPE_IN, SNAP_TYPE_OUT),
            ImmutableList.of(),
            /* clientDefinedAttributes= */ ImmutableList.of(),
            /* contentMayVary= */ false,
            /* timelineOccupies= */ Interstitial.TIMELINE_OCCUPIES_POINT,
            /* timelineStyle= */ Interstitial.TIMELINE_STYLE_PRIMARY,
            /* skipControlOffsetUs= */ C.TIME_UNSET,
            /* skipControlDurationUs= */ C.TIME_UNSET,
            /* skipControlLabelId= */ null);
    AdsMediaSourceSessionManager holder = new AdsMediaSourceSessionManager();
    holder.startContentSource("adsId", MediaItem.fromUri("http://1"), mockEventListener);
    long[] resumeTimesUs = new long[] {25_001L, 20_000L, 10_000L};
    // Add pending snaps out of order.
    for (int i = 0; i < resumeTimesUs.length; i++) {
      holder
          .getSession("adsId")
          .addPendingSnapInResolution(
              /* resumeTimeUs= */ resumeTimesUs[i],
              /* adGroupIndex= */ i,
              /* interstitial= */ interstitial,
              /* assetListDurationUs= */ C.TIME_UNSET);
    }
    assertThat(holder.getSession("adsId").pendingSnapInResolutions).hasSize(3);
    assertThat(holder.getSession("adsId").pendingSnapInResolutions.keySet())
        .containsExactly(10_000L, 20_000L, 25_001L)
        .inOrder();

    // Get all snaps before and including a given position (like the end of the playlist).
    NavigableMap<Long, PendingSnapInResolution> headMap =
        holder.getSession("adsId").pendingSnapInResolutions.headMap(25_000L, /* inclusive= */ true);

    Iterator<Map.Entry<Long, PendingSnapInResolution>> iterator = headMap.entrySet().iterator();
    while (iterator.hasNext()) {
      iterator.next();
      iterator.remove();
    }
    assertThat(holder.getSession("adsId").pendingSnapInResolutions).hasSize(1);
    assertThat(holder.getSession("adsId").pendingSnapInResolutions.keySet())
        .containsExactly(25_001L);
  }

  @Test
  public void addPendingSnapInResolution_forSameAdGroupAndInterstitial_replacesExistingEntry() {
    Interstitial interstitial =
        new Interstitial(
            /* id= */ "ad1",
            /* assetUri= */ Uri.parse("http://example.com/ad1.m3u8"),
            /* assetListUri= */ null,
            /* startDateUnixUs= */ 0L,
            /* endDateUnixUs= */ C.TIME_UNSET,
            /* durationUs= */ C.TIME_UNSET,
            /* plannedDurationUs= */ C.TIME_UNSET,
            /* cue= */ ImmutableList.of(),
            /* endOnNext= */ false,
            /* resumeOffsetUs= */ 0,
            /* playoutLimitUs= */ C.TIME_UNSET,
            ImmutableList.of(SNAP_TYPE_IN, SNAP_TYPE_OUT),
            ImmutableList.of(),
            /* clientDefinedAttributes= */ ImmutableList.of(),
            /* contentMayVary= */ false,
            /* timelineOccupies= */ Interstitial.TIMELINE_OCCUPIES_POINT,
            /* timelineStyle= */ Interstitial.TIMELINE_STYLE_PRIMARY,
            /* skipControlOffsetUs= */ C.TIME_UNSET,
            /* skipControlDurationUs= */ C.TIME_UNSET,
            /* skipControlLabelId= */ null);
    AdsMediaSourceSessionManager holder = new AdsMediaSourceSessionManager();
    holder.startContentSource("adsId", MediaItem.fromUri("http://1"), mockEventListener);
    holder
        .getSession("adsId")
        .addPendingSnapInResolution(
            /* resumeTimeUs= */ 10_000L,
            /* adGroupIndex= */ 0,
            interstitial,
            /* assetListDurationUs= */ C.TIME_UNSET);

    holder
        .getSession("adsId")
        .addPendingSnapInResolution(
            /* resumeTimeUs= */ 20_000L,
            /* adGroupIndex= */ 0,
            interstitial,
            /* assetListDurationUs= */ C.TIME_UNSET);

    assertThat(holder.getSession("adsId").pendingSnapInResolutions.keySet())
        .containsExactly(20_000L);
  }

  @Test
  public void unresolvedAssetListData_putGetAndRemove_correctOperations() {
    Interstitial interstitial =
        new Interstitial(
            /* id= */ "ad1",
            /* assetUri= */ null,
            /* assetListUri= */ Uri.parse("http://example.com/asset_list.json"),
            /* startDateUnixUs= */ 0L,
            /* endDateUnixUs= */ C.TIME_UNSET,
            /* durationUs= */ C.TIME_UNSET,
            /* plannedDurationUs= */ C.TIME_UNSET,
            /* cue= */ ImmutableList.of(),
            /* endOnNext= */ false,
            /* resumeOffsetUs= */ 0,
            /* playoutLimitUs= */ C.TIME_UNSET,
            ImmutableList.of(SNAP_TYPE_IN, SNAP_TYPE_OUT),
            ImmutableList.of(),
            /* clientDefinedAttributes= */ ImmutableList.of(),
            /* contentMayVary= */ false,
            /* timelineOccupies= */ Interstitial.TIMELINE_OCCUPIES_POINT,
            /* timelineStyle= */ Interstitial.TIMELINE_STYLE_PRIMARY,
            /* skipControlOffsetUs= */ C.TIME_UNSET,
            /* skipControlDurationUs= */ C.TIME_UNSET,
            /* skipControlLabelId= */ null);
    AdsMediaSourceSessionManager sessionManager = new AdsMediaSourceSessionManager();
    sessionManager.startContentSource("adsId", MediaItem.fromUri("http://1"), mockEventListener);

    sessionManager
        .getSession("adsId")
        .unresolvedAssetLists
        .put(
            10_000L,
            new HlsInterstitialsAdsLoader.AssetListData(
                MediaItem.fromUri("http://1"),
                /* adsId= */ "adsId",
                interstitial,
                /* adGroupIndex= */ 1,
                /* adIndexInAdGroup= */ 0,
                /* adGroupTimeUs= */ 10_000L,
                /* targetDurationUs= */ 2_000L));
    sessionManager
        .getSession("adsId")
        .unresolvedAssetLists
        .put(
            20_000L,
            new HlsInterstitialsAdsLoader.AssetListData(
                MediaItem.fromUri("http://2"),
                /* adsId= */ "adsId",
                interstitial,
                /* adGroupIndex= */ 12,
                /* adIndexInAdGroup= */ 0,
                /* adGroupTimeUs= */ 20_000L,
                /* targetDurationUs= */ 2_000L));

    assertThat(sessionManager.getSession("adsId").unresolvedAssetLists).hasSize(2);

    sessionManager.getSession("adsId").unresolvedAssetLists.remove(10_000L);

    assertThat(sessionManager.getSession("adsId").unresolvedAssetLists).hasSize(1);

    // Remove the same asset list data again.
    sessionManager.getSession("adsId").unresolvedAssetLists.remove(10_000L);

    assertThat(sessionManager.getSession("adsId").unresolvedAssetLists).hasSize(1);

    sessionManager.getSession("adsId").unresolvedAssetLists.remove(20_000L);

    assertThat(sessionManager.getSession("adsId").unresolvedAssetLists).isEmpty();
  }

  @Test
  public void setWithAssetListReset_pendingSnapIn_clearsStaleSnapIn() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\"\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts\n";
    String advancedPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6.037333,\n"
            + "main0.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main1.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-break-12338\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:17.860Z\","
            + "PLANNED-DURATION=12.074665,"
            + "X-ASSET-LIST=\"asset-list-two-ads\","
            + "X-SNAP=\"OUT,IN\"\n"
            + "#EXTINF:6.037333,\n"
            + "main2.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main3.ts\n"
            + "#EXTINF:6.037333,\n"
            + "main4.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilState(STATE_READY);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    player.seekTo(/* positionMs= */ 20_000L);
    advance(player).untilState(STATE_READY);

    boolean resetResult = adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0);
    advance(player).untilPendingCommandsAreFullyHandled();
    AdPlaybackState stateAfterReset = getAdPlaybackState(player, /* periodIndex= */ 0);
    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                advancedPlaylist,
                /* windowPositionInPeriodUs= */ 0L,
                /* defaultPositionUs= */ 20_000_000L));
    advance(player).untilTimelineChanges();

    assertThat(resetResult).isTrue();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0)).isEqualTo(stateAfterReset);
  }

  @Test
  public void setWithAssetListReset_afterRelease_returnsFalse() throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\","
            + "X-ASSET-LIST=\"http://three-assets\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlistString));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilState(STATE_READY);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    player.seekTo(/* positionMs= */ 5_000L);
    advance(player).untilState(STATE_READY);
    AdPlaybackState stateBeforeRelease = getAdPlaybackState(player, /* periodIndex= */ 0);

    ListenableFuture<Boolean> asyncResetFuture =
        adsLoader.setWithAssetListResetAsync(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0");
    adsLoader.release();
    boolean resetByIndex =
        adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* adGroupIndex= */ 0);
    boolean resetById =
        adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0");
    advance(player).untilBackgroundThreadCondition(asyncResetFuture::isDone);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(resetByIndex).isFalse();
    assertThat(resetById).isFalse();
    assertThat(asyncResetFuture.get()).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0)).isEqualTo(stateBeforeRelease);
  }

  @Test
  public void setWithAssetListResetAsync_cancelled_doesNotResetAdGroup() throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\","
            + "X-ASSET-LIST=\"http://three-assets\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlistString));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilState(STATE_READY);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    player.seekTo(/* positionMs= */ 5_000L);
    advance(player).untilState(STATE_READY);
    AdPlaybackState stateBeforeCancel = getAdPlaybackState(player, /* periodIndex= */ 0);

    ListenableFuture<Boolean> asyncResetFuture =
        adsLoader.setWithAssetListResetAsync(/* adsId= */ "adsId", /* adGroupIndex= */ 0);
    boolean cancelled = asyncResetFuture.cancel(/* mayInterruptIfRunning= */ false);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(cancelled).isTrue();
    assertThat(asyncResetFuture.isCancelled()).isTrue();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0)).isEqualTo(stateBeforeCancel);
  }

  @Test
  public void setWithAssetListResetAsync_looperQuit_returnsFailedFuture() throws Exception {
    HandlerThread handlerThread = new HandlerThread("HlsInterstitialsAdsLoaderTest");
    handlerThread.start();
    AtomicReference<@Nullable HlsInterstitialsAdsLoader> loaderRef = new AtomicReference<>();
    CountDownLatch createdLatch = new CountDownLatch(1);
    try {
      new Handler(handlerThread.getLooper())
          .post(() -> {
            loaderRef.set(
                new HlsInterstitialsAdsLoader(() -> new ByteArrayDataSource(jsonUriResolver)));
            createdLatch.countDown();
          });
      assertThat(createdLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    } finally {
      handlerThread.quit();
      handlerThread.join(TIMEOUT_MS);
    }

    ListenableFuture<Boolean> future =
        checkNotNull(loaderRef.get())
            .setWithAssetListResetAsync(/* adsId= */ "adsId", /* adGroupIndex= */ 0);

    assertThat(future.isDone()).isTrue();
    ExecutionException exception = assertThrows(ExecutionException.class, future::get);
    assertThat(exception).hasCauseThat().isInstanceOf(IllegalStateException.class);
  }

  @Test
  public void onPositionDiscontinuity_seekToWindowStart_resolvesBoundaryAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-2s\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:02.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad2.json\"\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-12s\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:12.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad12.json\"\n"
            + "#EXTINF:6,\n"
            + "main2.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-18s\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:18.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad18.m3u8\"\n"
            + "#EXTINF:6,\n"
            + "main3.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:12.000Z\n"
            + "#EXTINF:6,\n"
            + "main2.ts\n"
            + "#EXTINF:6,\n"
            + "main3.ts\n"
            + "#EXTINF:6,\n"
            + "main4.ts\n"
            + "#EXTINF:6,\n"
            + "main5.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 22_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 22_000L);
    player.pause();
    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 12_000_000L,
                /* defaultPositionUs= */ 12_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 12_000_000L);

    player.seekTo(/* positionMs= */ 0L);
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_behindLiveWindow_keepsReachableAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6,\n"
            + "main0.ts\n"
            + "#EXTINF:6,\n"
            + "main1.ts\n"
            + "#EXTINF:6,\n"
            + "main2.ts\n"
            + "#EXTINF:6,\n"
            + "main3.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-20s\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:20.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad20.json\"\n"
            + "#EXTINF:6,\n"
            + "main4.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad-26s\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:26.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad26.json\"\n"
            + "#EXTINF:6,\n"
            + "main5.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:30.000Z\n"
            + "#EXTINF:6,\n"
            + "main5.ts\n"
            + "#EXTINF:6,\n"
            + "main6.ts\n"
            + "#EXTINF:6,\n"
            + "main7.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilState(STATE_READY);

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 30_000_000L,
                /* defaultPositionUs= */ 9_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 30_000_000L);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ -27_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_placeholderPeriod_keepsReachableAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-20s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:20.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad20.json\"\n"
            + "#EXTINF:6,\nmain3.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:24.000Z\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-30s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:30.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad30.json\"\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(contentMediaItem, /* timeline= */ null);
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    FakeHlsMediaSource contentSource = mediaSourceFactory.getCreatedSource(contentMediaItem);

    contentSource.setNewSourceInfo(
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
    contentSource.setNewSourceInfo(
        createLiveContentTimeline(
            contentMediaItem,
            slidPlaylist,
            /* windowPositionInPeriodUs= */ 24_000_000L,
            /* defaultPositionUs= */ 0L));
    advance(player).untilBackgroundThreadCondition(() -> assetListLoadingListener.completed(2));
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_pastLiveWindow_prunesUnreachableAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad-2s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:02.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad2.json\"\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-8s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:08.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad8.m3u8\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXTINF:6,\nmain3.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:12.000Z\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXTINF:6,\nmain5.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 20_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 20_000L);
    player.pause();

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 12_000_000L,
                /* defaultPositionUs= */ 12_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 12_000_000L);
    player.seekTo(/* positionMs= */ 0L);
    advance(player).untilState(STATE_READY);

    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
    verify(mockAdsLoaderListener, never()).onAssetListLoadStarted(any(), any(), anyInt(), anyInt());
  }

  @Test
  public void handleContentTimelineChanged_playingAdBehindWindow_keepsLaterAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad-2s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:02.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad2.m3u8\"\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-24s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:24.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad24.json\"\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-32s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:32.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad32.json\"\n"
            + "#EXTINF:6,\nmain5.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:28.000Z\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n"
            + "#EXTINF:6,\nmain7.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 2_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem, /* startPositionMs= */ 2_000L);
    player.prepare();
    advance(player).untilState(STATE_READY);

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 28_000_000L,
                /* defaultPositionUs= */ 9_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 28_000_000L);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ -20_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 2).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_negativeResumeOffset_keepsEarlierAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-10s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:10.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad10.json\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-12s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:12.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad12.m3u8\"\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-20s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:20.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad20.json\"\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-26s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:26.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad26.m3u8\","
            + "X-RESUME-OFFSET=-8.0\n"
            + "#EXTINF:6,\nmain5.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:30.000Z\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n"
            + "#EXTINF:6,\nmain7.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 26_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem, /* startPositionMs= */ 26_000L);
    player.prepare();
    advance(player).untilState(STATE_READY);
    player.pause();
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(player.isPlayingAd()).isTrue();

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 30_000_000L,
                /* defaultPositionUs= */ 9_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 30_000_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 2).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_chainedResumeOffsets_keepsEarlierAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-10s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:10.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad10.json\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-12s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:12.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad12.m3u8\"\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-16s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:16.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad16.json\"\n"
            + "#EXT-X-DATERANGE:ID=\"ad-21s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:21.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad21.m3u8\","
            + "X-RESUME-OFFSET=-6.0\n"
            + "#EXT-X-DATERANGE:ID=\"ad-23s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:23.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad23.m3u8\"\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-26s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:26.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad26.m3u8\","
            + "X-RESUME-OFFSET=-6.0\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXTINF:6,\nmain5.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:30.000Z\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n"
            + "#EXTINF:6,\nmain7.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 24_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem, /* startPositionMs= */ 24_000L);
    player.prepare();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 24_000L);
    player.pause();
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 30_000_000L,
                /* defaultPositionUs= */ 9_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 30_000_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 2).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void handleContentTimelineChanged_slidNegativeOffset_keepsEarlierAd() throws Exception {
    String initialPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:00.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-10s-a\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:10.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad10a.json\"\n"
            + "#EXT-X-DATERANGE:ID=\"ad-10s-b\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:10.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad10b.json\"\n"
            + "#EXTINF:6,\nmain1.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-12s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:12.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad12.m3u8\"\n"
            + "#EXT-X-DATERANGE:ID=\"ad-16s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:16.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad16.json\"\n"
            + "#EXTINF:6,\nmain2.ts\n"
            + "#EXT-X-DATERANGE:ID=\"ad-22s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:22.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad22.m3u8\"\n"
            + "#EXTINF:6,\nmain3.ts\n"
            + "#EXTINF:6,\nmain4.ts\n"
            + "#EXTINF:6,\nmain5.ts\n";
    String slidPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2026-07-14T08:56:30.000Z\n"
            + "#EXT-X-DATERANGE:ID=\"ad-32s\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2026-07-14T08:56:32.000Z\","
            + "X-ASSET-URI=\"http://example.com/ad32.m3u8\","
            + "X-RESUME-OFFSET=-14.0\n"
            + "#EXTINF:6,\nmain5.ts\n"
            + "#EXTINF:6,\nmain6.ts\n"
            + "#EXTINF:6,\nmain7.ts\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem,
        createLiveContentTimeline(
            contentMediaItem,
            initialPlaylist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 28_000_000L));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem, /* startPositionMs= */ 28_000L);
    player.prepare();
    advance(player).untilState(STATE_READY);
    player.pause();
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 1);
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 3);
    advance(player).untilPlayingAdIs(false);
    advance(player).untilPendingCommandsAreFullyHandled();

    mediaSourceFactory
        .getCreatedSource(contentMediaItem)
        .setNewSourceInfo(
            createLiveContentTimeline(
                contentMediaItem,
                slidPlaylist,
                /* windowPositionInPeriodUs= */ 30_000_000L,
                /* defaultPositionUs= */ 9_000_000L));
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentTimeline().getWindow(0, new Window()).positionInFirstPeriodUs
                == 30_000_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED, AD_STATE_SKIPPED);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 2).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
  }

  @Test
  public void setWithSkippedAd_beforeScheduledLoadTime_resolvesNextAd() throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:60,\n"
            + "main0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"ad0\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:56:04.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad0.json\"\n"
            + "#EXT-X-DATERANGE:ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:56:28.000Z\","
            + "X-ASSET-LIST=\"http://example.com/ad1.json\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilState(STATE_READY);

    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    play(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 10_000L);
    boolean loadStartedBeforeSecondMessageTime = assetListLoadingListener.started();
    play(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 31_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(loadStartedBeforeSecondMessageTime).isFalse();
    verify(mockAdsLoaderListener).onAssetListLoadStarted(any(), any(), anyInt(), anyInt());
    AdPlaybackState latestState = getAdPlaybackState(player, /* periodIndex= */ 0);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_SKIPPED);
    assertThat(latestState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void onPositionDiscontinuity_seekToPostrollItem_schedulesBeforeEnd() throws Exception {
    MediaItem removedMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/removed.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsIdRemoved").build())
            .build();
    MediaItem secondMediaItem =
        new MediaItem.Builder()
            .setUri("http://example.com/postroll.m3u8")
            .setAdsConfiguration(
                new MediaItem.AdsConfiguration.Builder(Uri.EMPTY).setAdsId("adsId2").build())
            .build();
    String noAdsPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n";
    String postrollPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:00.000Z\n"
            + "#EXTINF:60,\nmain0.ts\n"
            + "#EXT-X-ENDLIST\n"
            + "#EXT-X-DATERANGE:ID=\"post\",CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:30.000Z\",CUE=\"POST\","
            + "X-ASSET-LIST=\"http://fast\"\n";
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        removedMediaItem, createVodContentTimeline(removedMediaItem, noAdsPlaylist));
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, noAdsPlaylist));
    mediaSourceFactory.setInitialTimeline(
        secondMediaItem, createVodContentTimeline(secondMediaItem, postrollPlaylist));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItems(ImmutableList.of(removedMediaItem, contentMediaItem, secondMediaItem));
    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            !player
                .getCurrentTimeline()
                .getPeriod(/* periodIndex= */ 2, new Timeline.Period())
                .isPlaceholder);
    advance(player).untilState(STATE_READY);
    player.removeMediaItem(/* index= */ 0);
    advance(player).untilPendingCommandsAreFullyHandled();

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0L);
    advance(player).untilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 40_000L);
    boolean loadStartedBeforeMessageTime = assetListLoadingListener.started();
    advance(player).untilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 43_000L);
    player.pause();
    advance(player).untilBackgroundThreadCondition(assetListLoadingListener::completed);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(loadStartedBeforeMessageTime).isFalse();
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 1).getAdGroup(0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE);
  }

  @Test
  public void
      setWithAssetListResetWithInterstitialsId_resetsResolvedAssetList_assetListResolvesAgain()
          throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip all ads to make the ad group eligible for reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();

    // Seek back before the ad group with the reset asset list that should start resolving again.
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    assetListLoadingListener.reset();
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Seek and notify ads loader of the seek to trigger the asset list resolution again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    // The reset state after calling `setWithAssetListReset`
    AdPlaybackState resetState = finalAdPlaybackCaptor.getAllValues().get(3);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    // The refreshed state after the asset list has resolved again.
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getAllValues().get(4);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            refreshedState.getAdGroup(/* adGroupIndex= */ 0).mediaItems[2].localConfiguration.uri)
        .isEqualTo(Uri.parse("http://2"));
    assertThat(refreshedState.getAdGroup(0).mediaItems[2].localConfiguration.mimeType)
        .isEqualTo(MimeTypes.APPLICATION_M3U8);
  }

  @Test
  public void
      setWithAssetListResetWithInterstitialsId_resetsResolvedAssetListOfPostRoll_assetListResolvesAgain()
          throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\","
            + "CUE=\"POST\"," // post roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip all ads to make the ad group eligible for reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();

    // Seek back before the ad group with the reset asset list that should start resolving again.
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    assetListLoadingListener.reset();
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Seek and notify ads loader of the seek to trigger the asset list resolution again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    // The reset state after calling `setWithAssetListReset`
    AdPlaybackState resetState = finalAdPlaybackCaptor.getAllValues().get(3);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    // The refreshed state after the asset list has resolved again.
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getAllValues().get(4);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            refreshedState.getAdGroup(/* adGroupIndex= */ 0).mediaItems[2].localConfiguration.uri)
        .isEqualTo(Uri.parse("http://2"));
    assertThat(refreshedState.getAdGroup(0).mediaItems[2].localConfiguration.mimeType)
        .isEqualTo(MimeTypes.APPLICATION_M3U8);
  }

  @Test
  public void setWithAssetListResetWithAdGroupIndex_resetsResolvedAssetList_assetListResolvesAgain()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip all ads to make the ad group eligible for reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* adGroupIndex= */ 0);
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    assetListLoadingListener.reset();
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Seek back before the ad group with the reset asset list that should start resolving again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    // The reset state after calling `setWithAssetListReset`
    AdPlaybackState resetState = finalAdPlaybackCaptor.getAllValues().get(3);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    // The refreshed state after the asset list has resolved again.
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getAllValues().get(4);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            refreshedState.getAdGroup(/* adGroupIndex= */ 0).mediaItems[2].localConfiguration.uri)
        .isEqualTo(Uri.parse("http://2"));
    assertThat(refreshedState.getAdGroup(0).mediaItems[2].localConfiguration.mimeType)
        .isEqualTo(MimeTypes.APPLICATION_M3U8);
  }

  @Test
  public void
      setWithAssetListResetWithInterstitialsIdAsync_resetsResolvedAssetList_assetListResolvesAgain()
          throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip all ads to make the ad group eligible for reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    ListenableFuture<Boolean> future =
        adsLoader.setWithAssetListResetAsync(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0");
    runMainLooperUntil(future::isDone, TIMEOUT_MS, Clock.DEFAULT);
    assertThat(future.get()).isTrue();

    // Seek back before the ad group with the reset asset list that should start resolving again.
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    assetListLoadingListener.reset();
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Seek and notify ads loader of the seek to trigger the asset list resolution again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    // The reset state after calling `setWithAssetListReset`
    AdPlaybackState resetState = finalAdPlaybackCaptor.getAllValues().get(3);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    // The refreshed state after the asset list has resolved again.
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getAllValues().get(4);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            refreshedState.getAdGroup(/* adGroupIndex= */ 0).mediaItems[2].localConfiguration.uri)
        .isEqualTo(Uri.parse("http://2"));
    assertThat(refreshedState.getAdGroup(0).mediaItems[2].localConfiguration.mimeType)
        .isEqualTo(MimeTypes.APPLICATION_M3U8);
  }

  @Test
  public void
      setWithAssetListResetWithAdGroupIndexAsync_resetsResolvedAssetList_assetListResolvesAgain()
          throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[1])
        .isEqualTo(AD_STATE_AVAILABLE);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AD_STATE_AVAILABLE);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip all ads to make the ad group eligible for reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    ListenableFuture<Boolean> future =
        adsLoader.setWithAssetListResetAsync(/* adsId= */ "adsId", /* adGroupIndex= */ 0);
    runMainLooperUntil(future::isDone, TIMEOUT_MS, Clock.DEFAULT);
    assertThat(future.get()).isTrue();

    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    assetListLoadingListener.reset();
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Seek back before the ad group with the reset asset list that should start resolving again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(5)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    // The reset state after calling `setWithAssetListReset`
    AdPlaybackState resetState = finalAdPlaybackCaptor.getAllValues().get(3);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    // The refreshed state after the asset list has resolved again.
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getAllValues().get(4);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
    assertThat(
            refreshedState.getAdGroup(/* adGroupIndex= */ 0).mediaItems[2].localConfiguration.uri)
        .isEqualTo(Uri.parse("http://2"));
    assertThat(refreshedState.getAdGroup(0).mediaItems[2].localConfiguration.mimeType)
        .isEqualTo(MimeTypes.APPLICATION_M3U8);
  }

  @Test
  public void setWithAssetListResetWithInterstitialsId_withAvailableAds_doesNothingAndReturnsFalse()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockEventListener, times(2)).onAdPlaybackState(any());

    assertThat(adsLoader.setWithAssetListReset("adsId", "ad0-0")).isFalse();

    // No further ad playback updates.
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState unresolvedState = adPlaybackStateCaptor.getAllValues().get(0);
    assertThat(unresolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithAssetListResetWithAdGroupIndex_withAvailableAds_doesNothingAndReturnsFalse()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    verify(mockEventListener, times(2)).onAdPlaybackState(any());

    assertThat(adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* adGroupIndex= */ 0))
        .isFalse();

    // No further ad playback updates.
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getAllValues().get(1);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithAssetListResetWithInterstitialsId_adGroupNotEligibleForReset_returnsFalse()
      throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist mediaPlaylist =
        (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));

    // Ads loader didn't see the timeline yet.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "ad0-0")).isFalse();

    // Start and process the timeline with the HLS playlist with a single intersitial to be played.
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)}, contentWindowDefinition);
    when(mockPlayer.getCurrentTimeline()).thenReturn(fakeTimeline);
    adsLoader.handleContentTimelineChanged(adsMediaSource, fakeTimeline);

    // Assert false unknown ads ID.
    assertThat(adsLoader.setWithAssetListReset("unknownAdsId", /* interstitialsId= */ "ad0-0"))
        .isFalse();
    // Assert false because ad group still contains playable ads.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "ad0-0")).isFalse();

    // Assert the above asserts are not false positives.
    assertThat(adsLoader.getAdsResumptionStates()).hasSize(1);
    // Skip the ad in the timeline to enable the ad group for being reset.
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackState.capture());
    FakeTimeline adFakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)},
            contentWindowDefinition
                .buildUpon()
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState.getValue()))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(adFakeTimeline);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    // Finally assert the skipped unplayable ad group can actually be reset.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "ad0-0")).isTrue();
  }

  @Test
  public void
      setWithAssetListResetWithAdGroupIndex_withMissingAdPlaybackStateAndAdsToPlay_returnsFalse()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist mediaPlaylist =
        (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));

    // No ad playback state for the given ads ID
    assertThat(adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0)).isFalse();

    // Start and process the playlist in the timeline
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)}, contentWindowDefinition);
    when(mockPlayer.getCurrentTimeline()).thenReturn(fakeTimeline);
    adsLoader.handleContentTimelineChanged(adsMediaSource, fakeTimeline);

    // No ad playback state for unknown ads ID
    assertThat(adsLoader.setWithAssetListReset("adsId2", /* adGroupIndex= */ 0)).isFalse();
    // Ad playback state with playable ads (must be played, skipped or failed ads only)
    assertThat(adsLoader.getAdsResumptionStates()).hasSize(1);
    assertThat(adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0)).isFalse();

    // Skip the ad in the timeline
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackState.capture());
    FakeTimeline adFakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)},
            contentWindowDefinition
                .buildUpon()
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState.getValue()))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(adFakeTimeline);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    // Assert the skipped ad group can be reset
    assertThat(adsLoader.getAdsResumptionStates()).hasSize(1);
    assertThat(adsLoader.setWithAssetListReset("adsId", /* adGroupIndex= */ 0)).isTrue();
  }

  @Test
  public void setWithAssetListResetWithInterstitialsId_unknownInterstitialId_returnsFalse()
      throws IOException {
    // Populate the timeline with a single interstitial.
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist mediaPlaylist =
        (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)}, contentWindowDefinition);
    when(mockPlayer.getCurrentTimeline()).thenReturn(fakeTimeline);
    adsLoader.handleContentTimelineChanged(adsMediaSource, fakeTimeline);

    // Assert false because of unknown interstitial ID.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "unknown-id"))
        .isFalse();
  }

  @Test
  public void setWithAssetListResetWithInterstitialsId_interstitialOutsideWindow_returnsFalse()
      throws IOException {
    // Populate the timeline with a single interstitial.
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:38.000Z\"," // -2s, before window.
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist mediaPlaylist =
        (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)}, contentWindowDefinition);
    when(mockPlayer.getCurrentTimeline()).thenReturn(fakeTimeline);
    adsLoader.handleContentTimelineChanged(adsMediaSource, fakeTimeline);

    // The interstitial is ignored in VOD because it's outside the window and not pre/post roll.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "ad0-0")).isFalse();
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackState.capture());
    assertThat(adPlaybackState.getAllValues()).containsExactly(new AdPlaybackState("adsId"));
    verifyNoMoreInteractions(mockEventListener);
  }

  @Test
  public void
      setWithAssetListResetWithInterstitialsId_adGroupWithMultipleInterstitials_returnsFalse()
          throws IOException {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\","
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\"," // different ID
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // Same start time
            + "X-ASSET-LIST=\"http://three-assets-2\""
            + "\n";
    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist mediaPlaylist =
        (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
    adsLoader.setPlayer(mockPlayer);
    when(mockPlayer.getCurrentMediaItem()).thenReturn(MediaItem.fromUri(Uri.EMPTY));

    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)}, contentWindowDefinition);
    when(mockPlayer.getCurrentTimeline()).thenReturn(fakeTimeline);
    adsLoader.handleContentTimelineChanged(adsMediaSource, fakeTimeline);

    // Both interstitials are mapped to the same ad group (index 0) but have different IDs.
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackState.capture());
    FakeTimeline adFakeTimeline =
        new FakeTimeline(
            new Object[] {new HlsManifest(null, mediaPlaylist)},
            contentWindowDefinition
                .buildUpon()
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState.getValue()))
                .build());
    when(mockPlayer.getCurrentTimeline()).thenReturn(adFakeTimeline);

    // We skip all ads, but it should still not allow to reset the group.
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    // Assert false because the ad group consists of multiple interstitials.
    assertThat(adsLoader.setWithAssetListReset("adsId", /* interstitialsId= */ "ad0-0")).isFalse();
  }

  @Test
  public void setWithAssetListReset_fromErrorState_resetsAndResolvesAgain() throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    // Verify initial resolution of the asset list
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, atLeast(1)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getValue();
    assertThat(resolvedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);

    // Mark ad 0 as error, and skip ad 1 and 2. Then reset.
    adsLoader.handlePrepareError(
        adsMediaSource, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, new IOException());
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    adsLoader.setWithSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2);
    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();

    // Assert that reset was successful.
    ArgumentCaptor<AdPlaybackState> resetAdPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, atLeast(1)).onAdPlaybackState(resetAdPlaybackStateCaptor.capture());
    AdPlaybackState resetState = resetAdPlaybackStateCaptor.getValue();
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_UNAVAILABLE);
    assetListLoadingListener.reset();
    reset(mockEventListener);
    // Prepare seeking.
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    // Seek back before the ad group with the reset asset list that should start resolving again.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    // Wait for asset list resolution was triggered by seek.
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getValue();
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithAssetListReset_multipleConsecutiveCycles_resetsAndResolvesCorrectly()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();

    // Cycle 1: Skip all ads, reset, seek back
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    assetListLoadingListener.reset();
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);

    // Cycle 2: Skip all ads again, reset again, seek back again
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);
    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();
    assetListLoadingListener.reset();
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, atLeast(1)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getValue();
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithAssetListReset_inLiveStream_resetsAndResolvesCorrectly() throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:00:00.000Z\n"
            + "#EXTINF:6,\nmain0.0.ts\n"
            + "#EXTINF:6,\nmain1.0.ts\n"
            + "#EXTINF:6,\nmain2.0.ts\n"
            + "#EXTINF:6,\nmain3.0.ts\n"
            + "#EXTINF:6,\nmain4.0.ts\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:00:12.000Z\"," // mid roll
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    HlsMediaPlaylist contentMediaPlaylist =
        (HlsMediaPlaylist)
            new HlsPlaylistParser()
                .parse(Uri.EMPTY, new ByteArrayInputStream(Util.getUtf8Bytes(playlistString)));
    TimelineWindowDefinition initialWindow =
        new TimelineWindowDefinition.Builder()
            .setDynamic(true)
            .setLive(true)
            .setPlaceholder(true)
            .setDurationUs(contentMediaPlaylist.durationUs)
            .setDefaultPositionUs(contentMediaPlaylist.durationUs / 2)
            .setWindowStartTimeUs(contentMediaPlaylist.startTimeUs)
            .setWindowPositionInFirstPeriodUs(0L)
            .setMediaItem(contentMediaItem)
            .build();
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(initialWindow));
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentMediaItem);
    when(mockPlayer.getCurrentMediaItemIndex()).thenReturn(0);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(0);
    adsLoader.setPlayer(mockPlayer);
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    reset(mockEventListener);
    HlsManifest hlsManifest =
        new HlsManifest(/* multivariantPlaylist= */ null, contentMediaPlaylist);
    TimelineWindowDefinition liveWindow = initialWindow.buildUpon().setPlaceholder(false).build();
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(new Object[] {hlsManifest}, liveWindow));
    // Wait until the asset list is resolved asynchronously.
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    // Update the player timeline with the ad playback state.
    ArgumentCaptor<AdPlaybackState> adPlaybackStateCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, times(2)).onAdPlaybackState(adPlaybackStateCaptor.capture());
    AdPlaybackState resolvedState = adPlaybackStateCaptor.getValue();
    when(mockPlayer.getCurrentTimeline())
        .thenReturn(
            new FakeTimeline(
                liveWindow
                    .buildUpon()
                    .setAdPlaybackStates(ImmutableList.of(resolvedState))
                    .build()));
    when(mockPlayer.getContentPosition()).thenReturn(15_000L);
    ArgumentCaptor<Player.Listener> playerListenerCaptor =
        ArgumentCaptor.forClass(Player.Listener.class);
    verify(mockPlayer).addListener(playerListenerCaptor.capture());
    Object windowUid = new Object();
    Object periodUid = new Object();
    // Skip the ad to enable it for being reset.
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();

    assetListLoadingListener.reset();
    reset(mockEventListener);
    // Seek and tell the ads loader about it.
    when(mockPlayer.getContentPosition()).thenReturn(0L);
    playerListenerCaptor
        .getValue()
        .onPositionDiscontinuity(
            /* oldPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 120_000L,
                /* contentPositionMs= */ 120_0000L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            /* newPosition= */ new Player.PositionInfo(
                windowUid,
                /* mediaItemIndex= */ 0,
                contentMediaItem,
                periodUid,
                /* periodIndex= */ 0,
                /* positionMs= */ 0L,
                /* contentPositionMs= */ 0L,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET),
            Player.DISCONTINUITY_REASON_SEEK);

    // Wait for asset list resolution and assert ad playback state.
    runMainLooperUntil(assetListLoadingListener::completed, TIMEOUT_MS, Clock.DEFAULT);
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    AdPlaybackState refreshedState = finalAdPlaybackCaptor.getValue();
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).count).isEqualTo(3);
    assertThat(refreshedState.getAdGroup(/* adGroupIndex= */ 0).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  @Test
  public void setWithAssetListReset_withMultipleInterstitials_resetsIndependently()
      throws Exception {
    String playlistString =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
            + "#EXTINF:6,\n"
            + "main1.0.ts\n"
            + "#EXT-X-ENDLIST"
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-0\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:43.000Z\"," // mid roll 1
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n"
            + "#EXT-X-DATERANGE:"
            + "ID=\"ad0-1\","
            + "CLASS=\"com.apple.hls.interstitial\","
            + "START-DATE=\"2020-01-02T21:55:45.000Z\"," // mid roll 2
            + "X-ASSET-LIST=\"http://three-assets\""
            + "\n";
    callHandleContentTimelineChangedAndCaptureAdPlaybackState(
        playlistString,
        adsLoader,
        /* windowIndex= */ 0,
        /* windowPositionInPeriodUs= */ 0,
        /* windowEndPositionInPeriodUs= */ C.TIME_END_OF_SOURCE);
    runMainLooperUntil(() -> assetListLoadingListener.completed(2), TIMEOUT_MS, Clock.DEFAULT);

    when(mockPlayer.getContentPosition()).thenReturn(10_000L);
    // Skip ad group 0, but leave ad group 1 available
    adsLoader.setWithSkippedAdGroup(/* adGroupIndex= */ 0);

    assertThat(
            adsLoader.setWithAssetListReset(/* adsId= */ "adsId", /* interstitialsId= */ "ad0-0"))
        .isTrue();

    // Verify ad group 1 is still available and untouched
    ArgumentCaptor<AdPlaybackState> finalAdPlaybackCaptor =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener, atLeast(1)).onAdPlaybackState(finalAdPlaybackCaptor.capture());
    AdPlaybackState currentState = finalAdPlaybackCaptor.getValue();
    assertThat(currentState.getAdGroup(/* adGroupIndex= */ 0).states[0])
        .isEqualTo(AdPlaybackState.AD_STATE_UNAVAILABLE);
    assertThat(currentState.getAdGroup(/* adGroupIndex= */ 1).count).isEqualTo(3);
    assertThat(currentState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AD_STATE_AVAILABLE, AD_STATE_AVAILABLE, AD_STATE_AVAILABLE);
  }

  private List<AdPlaybackState> callHandleContentTimelineChangedForLiveAndCaptureAdPlaybackStates(
      HlsInterstitialsAdsLoader adsLoader,
      boolean startAdsLoader,
      long windowOffsetInFirstPeriodUs,
      String... playlistStrings)
      throws IOException {
    if (startAdsLoader) {
      // Set the player.
      adsLoader.setPlayer(mockPlayer);
      // Start the ad.
      adsLoader.start(
          adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);
    }

    HlsPlaylistParser hlsPlaylistParser = new HlsPlaylistParser();
    long firstPlaylistStartTimeUs = C.TIME_UNSET;
    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    for (String playlistString : playlistStrings) {
      InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
      HlsMediaPlaylist mediaPlaylist =
          (HlsMediaPlaylist) hlsPlaylistParser.parse(Uri.EMPTY, inputStream);
      if (firstPlaylistStartTimeUs == C.TIME_UNSET) {
        firstPlaylistStartTimeUs = mediaPlaylist.startTimeUs;
      }
      HlsManifest hlsManifest = new HlsManifest(/* multivariantPlaylist= */ null, mediaPlaylist);
      TimelineWindowDefinition timelineWindowDefinition =
          new TimelineWindowDefinition.Builder()
              .setDynamic(true)
              .setLive(true)
              .setDurationUs(mediaPlaylist.durationUs)
              .setDefaultPositionUs(mediaPlaylist.durationUs / 2)
              .setWindowStartTimeUs(mediaPlaylist.startTimeUs)
              .setWindowPositionInFirstPeriodUs(
                  windowOffsetInFirstPeriodUs
                      + (mediaPlaylist.startTimeUs - firstPlaylistStartTimeUs))
              .setMediaItem(contentMediaItem)
              .build();
      adsLoader.handleContentTimelineChanged(
          adsMediaSource, new FakeTimeline(new Object[] {hlsManifest}, timelineWindowDefinition));
      verify(mockEventListener, atMost(playlistStrings.length))
          .onAdPlaybackState(adPlaybackState.capture());
      when(mockPlayer.getCurrentTimeline())
          .thenReturn(
              new FakeTimeline(
                  timelineWindowDefinition
                      .buildUpon()
                      .setAdPlaybackStates(ImmutableList.of(adPlaybackState.getValue()))
                      .build()));
    }
    return adPlaybackState.getAllValues();
  }

  private static String midrollPlaylist() {
    return "#EXTM3U\n"
        + "#EXT-X-TARGETDURATION:30\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z\n"
        + "#EXT-X-DATERANGE:ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\","
        + "START-DATE=\"2020-01-02T21:55:42.000Z\",X-RESUME-OFFSET=2,"
        + "X-ASSET-URI=\"http://example.com/ad1.m3u8\"\n"
        + "#EXT-X-DATERANGE:ID=\"ad2\",CLASS=\"com.apple.hls.interstitial\","
        + "START-DATE=\"2020-01-02T21:55:42.000Z\",X-RESUME-OFFSET=24,"
        + "X-ASSET-URI=\"http://example.com/ad2.m3u8\"\n"
        + "#EXTINF:30,\nmain.ts\n#EXT-X-ENDLIST\n";
  }

  private void preparePlayerWithMidroll() throws Exception {
    String playlist = midrollPlaylist();
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(
        contentMediaItem, createVodContentTimeline(contentMediaItem, playlist));
    MediaItem firstAd = MediaItem.fromUri("http://example.com/ad1.m3u8");
    MediaItem secondAd = MediaItem.fromUri("http://example.com/ad2.m3u8");
    mediaSourceFactory.setInitialTimeline(
        firstAd,
        new SinglePeriodTimeline(
            2_000_000L,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            firstAd));
    mediaSourceFactory.setInitialTimeline(
        secondAd,
        new SinglePeriodTimeline(
            24_000_000L,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            secondAd));
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilState(STATE_READY);
    assertThat(getAdPlaybackState(player, /* periodIndex= */ 0).getAdGroup(0).contentResumeOffsetUs)
        .isEqualTo(26_000_000);
  }

  @CanIgnoreReturnValue
  private FakeHlsMediaSource prepareLivePlayer(String playlist) throws Exception {
    return preparePlayer(
        createLiveContentTimeline(
            contentMediaItem,
            playlist,
            /* windowPositionInPeriodUs= */ 0L,
            /* defaultPositionUs= */ 0L));
  }

  @CanIgnoreReturnValue
  private FakeHlsMediaSource preparePlayer(Timeline initialTimeline) throws Exception {
    FakeHlsMediaSource.Factory mediaSourceFactory = new FakeHlsMediaSource.Factory();
    mediaSourceFactory.setInitialTimeline(contentMediaItem, initialTimeline);
    player = createPlayer(mediaSourceFactory);
    adsLoader.setPlayer(player);
    player.setMediaItem(contentMediaItem);
    player.prepare();
    advance(player).untilState(STATE_READY);
    return mediaSourceFactory.getCreatedSource(contentMediaItem);
  }

  private AdPlaybackState callHandleContentTimelineChangedAndCaptureAdPlaybackState(
      String playlistString,
      HlsInterstitialsAdsLoader adsLoader,
      int windowIndex,
      long windowPositionInPeriodUs,
      long windowEndPositionInPeriodUs)
      throws IOException {
    checkArgument(
        windowPositionInPeriodUs >= 0
            && (windowEndPositionInPeriodUs == C.TIME_END_OF_SOURCE
                || windowPositionInPeriodUs < windowEndPositionInPeriodUs));
    InputStream inputStream = new ByteArrayInputStream(Util.getUtf8Bytes(playlistString));
    HlsMediaPlaylist contentMediaPlaylist =
        (HlsMediaPlaylist) new HlsPlaylistParser().parse(Uri.EMPTY, inputStream);
    TimelineWindowDefinition[] initialWindows = new TimelineWindowDefinition[windowIndex + 1];
    Arrays.fill(
        initialWindows,
        new TimelineWindowDefinition.Builder()
            .setMediaItem(MediaItem.fromUri("http://example.com/"))
            .build());
    long durationUs =
        (windowEndPositionInPeriodUs != C.TIME_END_OF_SOURCE
                ? windowEndPositionInPeriodUs
                : contentMediaPlaylist.durationUs)
            - windowPositionInPeriodUs;
    initialWindows[windowIndex] =
        contentWindowDefinition
            .buildUpon()
            .setPlaceholder(true)
            .setDynamic(true)
            .setDurationUs(C.TIME_UNSET)
            .setWindowPositionInFirstPeriodUs(windowPositionInPeriodUs)
            .build();
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(initialWindows));
    when(mockPlayer.getCurrentMediaItem()).thenReturn(contentWindowDefinition.mediaItem);
    when(mockPlayer.getCurrentMediaItemIndex()).thenReturn(windowIndex);
    when(mockPlayer.getCurrentPeriodIndex()).thenReturn(windowIndex);
    // Set the player.
    adsLoader.setPlayer(mockPlayer);
    // Start the ad.
    adsLoader.start(adsMediaSource, adTagDataSpec, "adsId", mockAdViewProvider, mockEventListener);

    // Notify ads loader about the media playlist.
    HlsManifest hlsManifest =
        new HlsManifest(/* multivariantPlaylist= */ null, contentMediaPlaylist);
    TimelineWindowDefinition contentWindowWithoutAds =
        contentWindowDefinition
            .buildUpon()
            .setDurationUs(durationUs)
            .setWindowPositionInFirstPeriodUs(windowPositionInPeriodUs)
            .setWindowStartTimeUs(contentMediaPlaylist.startTimeUs)
            .build();
    adsLoader.handleContentTimelineChanged(
        adsMediaSource, new FakeTimeline(new Object[] {hlsManifest}, contentWindowWithoutAds));

    ArgumentCaptor<AdPlaybackState> adPlaybackState =
        ArgumentCaptor.forClass(AdPlaybackState.class);
    verify(mockEventListener).onAdPlaybackState(adPlaybackState.capture());
    TimelineWindowDefinition[] windowsAfterTimelineChange =
        new TimelineWindowDefinition[windowIndex + 1];
    Arrays.fill(
        windowsAfterTimelineChange,
        new TimelineWindowDefinition.Builder()
            .setMediaItem(MediaItem.fromUri("http://example.com/"))
            .build());
    windowsAfterTimelineChange[windowIndex] =
        contentWindowWithoutAds
            .buildUpon()
            .setAdPlaybackStates(ImmutableList.of(adPlaybackState.getValue()))
            .build();
    when(mockPlayer.getCurrentTimeline()).thenReturn(new FakeTimeline(windowsAfterTimelineChange));
    return adPlaybackState.getValue();
  }

  private static void verifyTimelineUpdate(
      InOrder inOrder,
      ExoPlayer mockPlayer,
      boolean verifyMessageScheduled,
      int currentTimelineRequestCount) {
    inOrder.verify(mockPlayer).getCurrentMediaItem();
    inOrder.verify(mockPlayer).getCurrentPeriodIndex();
    inOrder.verify(mockPlayer, times(currentTimelineRequestCount)).getCurrentTimeline();
    if (verifyMessageScheduled) {
      inOrder.verify(mockPlayer).createMessage(any());
    }
  }

  private static void verifyAssetListLoadCompleted(
      InOrder inOrder, ExoPlayer mockPlayer, boolean verifyMessageScheduled) {
    inOrder.verify(mockPlayer).getPlaybackState();
    inOrder.verify(mockPlayer).getCurrentTimeline();
    inOrder.verify(mockPlayer).getCurrentMediaItemIndex();
    inOrder.verify(mockPlayer).getContentPosition();
    if (verifyMessageScheduled) {
      inOrder.verify(mockPlayer).createMessage(any());
    }
  }

  private ExoPlayer createPlayer(MediaSource.Factory contentMediaSourceFactory) {
    return new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
        .setMediaSourceFactory(
            new HlsInterstitialsAdsLoader.AdsMediaSourceFactory(
                adsLoader, mockAdViewProvider, contentMediaSourceFactory))
        .build();
  }

  private static AdPlaybackState getAdPlaybackState(Player player, int periodIndex) {
    return player
        .getCurrentTimeline()
        .getPeriod(periodIndex, new Timeline.Period())
        .adPlaybackState;
  }

  private static HlsMediaPlaylist parseMediaPlaylist(String playlist) throws IOException {
    return (HlsMediaPlaylist)
        new HlsPlaylistParser()
            .parse(Uri.EMPTY, new ByteArrayInputStream(Util.getUtf8Bytes(playlist)));
  }

  private static Timeline createVodContentTimeline(MediaItem mediaItem, String playlist)
      throws IOException {
    HlsMediaPlaylist parsedPlaylist = parseMediaPlaylist(playlist);
    return createVodContentTimeline(
        mediaItem,
        parsedPlaylist,
        /* windowPositionInPeriodUs= */ 0L,
        /* windowDurationUs= */ parsedPlaylist.durationUs);
  }

  private static Timeline createVodContentTimeline(
      MediaItem mediaItem, String playlist, long windowPositionInPeriodUs, long windowDurationUs)
      throws IOException {
    return createVodContentTimeline(
        mediaItem, parseMediaPlaylist(playlist), windowPositionInPeriodUs, windowDurationUs);
  }

  private static Timeline createVodContentTimeline(
      MediaItem mediaItem,
      HlsMediaPlaylist parsedPlaylist,
      long windowPositionInPeriodUs,
      long windowDurationUs) {
    long windowStartTimeMs =
        parsedPlaylist.hasProgramDateTime
            ? Util.usToMs(parsedPlaylist.startTimeUs + windowPositionInPeriodUs)
            : C.TIME_UNSET;
    return new SinglePeriodTimeline(
        /* presentationStartTimeMs= */ windowStartTimeMs,
        windowStartTimeMs,
        /* elapsedRealtimeEpochOffsetMs= */ C.TIME_UNSET,
        /* periodDurationUs= */ windowPositionInPeriodUs + windowDurationUs,
        windowDurationUs,
        windowPositionInPeriodUs,
        /* windowDefaultStartPositionUs= */ 0L,
        /* isSeekable= */ true,
        /* isDynamic= */ false,
        /* suppressPositionProjection= */ true,
        new HlsManifest(HlsMultivariantPlaylist.EMPTY, parsedPlaylist),
        mediaItem,
        /* liveConfiguration= */ null);
  }

  private static Timeline createLiveContentTimeline(
      MediaItem mediaItem, String playlist, long windowPositionInPeriodUs, long defaultPositionUs)
      throws IOException {
    HlsMediaPlaylist parsedPlaylist = parseMediaPlaylist(playlist);
    long windowStartTimeMs =
        parsedPlaylist.hasProgramDateTime ? Util.usToMs(parsedPlaylist.startTimeUs) : C.TIME_UNSET;
    return new SinglePeriodTimeline(
        /* presentationStartTimeMs= */ C.TIME_UNSET,
        windowStartTimeMs,
        /* elapsedRealtimeEpochOffsetMs= */ C.TIME_UNSET,
        /* periodDurationUs= */ C.TIME_UNSET,
        /* windowDurationUs= */ parsedPlaylist.durationUs,
        windowPositionInPeriodUs,
        /* windowDefaultStartPositionUs= */ defaultPositionUs,
        /* isSeekable= */ true,
        /* isDynamic= */ true,
        /* suppressPositionProjection= */ true,
        new HlsManifest(HlsMultivariantPlaylist.EMPTY, parsedPlaylist),
        mediaItem,
        mediaItem.liveConfiguration);
  }

  private static final class FakeHlsMediaSource extends FakeMediaSource {

    private final MediaItem mediaItem;
    private final @Nullable Timeline initialTimeline;

    private FakeHlsMediaSource(MediaItem mediaItem, @Nullable Timeline initialTimeline) {
      super(/* timeline= */ null, ExoPlayerTestRunner.VIDEO_FORMAT);
      this.mediaItem = mediaItem;
      this.initialTimeline = initialTimeline;
    }

    @Override
    public synchronized void prepareSourceInternal(
        @Nullable TransferListener mediaTransferListener) {
      super.prepareSourceInternal(mediaTransferListener);
      if (initialTimeline != null) {
        setNewSourceInfo(initialTimeline);
      }
    }

    @Override
    public MediaItem getMediaItem() {
      return mediaItem;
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
      Timeline currentTimeline = checkNotNull(getTimeline());
      Timeline.Period period = currentTimeline.getPeriodByUid(id.periodUid, new Timeline.Period());
      long sampleDurationUs =
          period.durationUs != C.TIME_UNSET ? period.durationUs : 120 * C.MICROS_PER_SECOND;
      return new FakeMediaPeriod(
          trackGroupArray,
          allocator,
          FakeMediaPeriod.TrackDataFactory.samplesWithRateDurationAndKeyframeInterval(
              /* initialSampleTimeUs= */ 0L,
              /* sampleRate= */ 10f,
              sampleDurationUs,
              /* keyFrameInterval= */ 1),
          /* syncSampleTimestampsUs= */ null,
          mediaSourceEventDispatcher,
          drmSessionManager,
          drmEventDispatcher,
          /* deferOnPrepared= */ false);
    }

    private static final class Factory implements MediaSource.Factory {

      private final Map<Uri, @Nullable Timeline> initialTimelines = new HashMap<>();
      private final Map<Uri, FakeHlsMediaSource> createdSources = new HashMap<>();

      private void setInitialTimeline(MediaItem mediaItem, @Nullable Timeline timeline) {
        initialTimelines.put(checkNotNull(mediaItem.localConfiguration).uri, timeline);
      }

      private FakeHlsMediaSource getCreatedSource(MediaItem mediaItem) {
        return checkNotNull(createdSources.get(checkNotNull(mediaItem.localConfiguration).uri));
      }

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
        return new int[] {C.CONTENT_TYPE_HLS};
      }

      @Override
      public MediaSource createMediaSource(MediaItem mediaItem) {
        Uri uri = checkNotNull(mediaItem.localConfiguration).uri;
        if (initialTimelines.containsKey(uri)) {
          FakeHlsMediaSource source = new FakeHlsMediaSource(mediaItem, initialTimelines.get(uri));
          createdSources.put(uri, source);
          return source;
        }
        Timeline adTimeline =
            new SinglePeriodTimeline(
                /* periodDurationUs= */ C.MICROS_PER_SECOND,
                /* windowDurationUs= */ C.MICROS_PER_SECOND,
                /* windowPositionInPeriodUs= */ 0L,
                /* windowDefaultStartPositionUs= */ 0L,
                /* isSeekable= */ true,
                /* isDynamic= */ false,
                /* useLiveConfiguration= */ false,
                /* manifest= */ null,
                mediaItem);
        return new FakeHlsMediaSource(mediaItem, adTimeline);
      }
    }
  }

  @SuppressWarnings("NewClassNamingConvention")
  private static final class AssetListLoadingListener
      implements HlsInterstitialsAdsLoader.Listener {

    private final AtomicInteger assetListLoadStartedCounter;
    private final AtomicInteger assetListLoadCompletedCounter;
    private final AtomicInteger assetListLoadFailedCounter;

    private AssetListLoadingListener() {
      this.assetListLoadStartedCounter = new AtomicInteger();
      this.assetListLoadCompletedCounter = new AtomicInteger();
      this.assetListLoadFailedCounter = new AtomicInteger();
    }

    private boolean started() {
      return assetListLoadStartedCounter.get() > 0;
    }

    private boolean started(int count) {
      return assetListLoadStartedCounter.get() >= count;
    }

    private boolean completed() {
      return assetListLoadCompletedCounter.get() > 0;
    }

    private boolean completed(int count) {
      return assetListLoadCompletedCounter.get() >= count;
    }

    private boolean failed() {
      return assetListLoadFailedCounter.get() > 0;
    }

    private void reset() {
      assetListLoadStartedCounter.set(0);
      assetListLoadCompletedCounter.set(0);
      assetListLoadFailedCounter.set(0);
    }

    @Override
    public void onAssetListLoadStarted(
        MediaItem mediaItem, Object adsId, int adGroupIndex, int adIndexInAdGroup) {
      assetListLoadStartedCounter.incrementAndGet();
    }

    @Override
    public void onAssetListLoadCompleted(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        AssetList assetList,
        JSONObject rawAssetListJson) {
      assetListLoadCompletedCounter.incrementAndGet();
    }

    @Override
    public void onAssetListLoadFailed(
        MediaItem mediaItem,
        Object adsId,
        int adGroupIndex,
        int adIndexInAdGroup,
        @Nullable IOException ioException,
        boolean cancelled) {
      assetListLoadFailedCounter.incrementAndGet();
    }
  }

  private static final class JsonUriResolver implements ByteArrayDataSource.UriResolver {

    private final ConditionVariable blockingLoadStarted = createRobolectricConditionVariable();
    private final ConditionVariable allowBlockingLoadToFinish =
        createRobolectricConditionVariable();
    private final ConditionVariable blockingLoadInterrupted = createRobolectricConditionVariable();
    private final AtomicReference<@Nullable Thread> lastLoaderThread = new AtomicReference<>();

    @Override
    public byte[] resolve(Uri uri) throws IOException {
      lastLoaderThread.set(Thread.currentThread());
      switch (uri.toString()) {
        case "http://blocking":
          blockingLoadStarted.open();
          try {
            if (!allowBlockingLoadToFinish.block(DEFAULT_TIMEOUT_MS)) {
              throw new IOException("Timed out waiting for blocking load");
            }
          } catch (InterruptedException e) {
            blockingLoadInterrupted.open();
            Thread.currentThread().interrupt();
            throw new IOException(e);
          }
          return getJsonAssetList(/* assetCount= */ 1, /* delayMs= */ 0);
        case "http://invalid":
          return "]".getBytes(Charset.defaultCharset());
        case "http://empty":
          return getJsonAssetList(/* assetCount= */ 0, /* delayMs= */ 0);
        case "http://three-assets":
          return getJsonAssetList(/* assetCount= */ 3, /* delayMs= */ 0);
        case "http://three-assets-skip-info":
          return getJsonAssetListWithSkipInformation(
              /* assetCount= */ 3,
              /* skipInfoOffsetSeconds= */ 5.5f,
              /* skipInfoDurationSeconds= */ 6.5f,
              /* skipInfoLabelId= */ null);
        case "http://three-assets-skip-info-label-only":
          return getJsonAssetListWithSkipInformation(
              /* assetCount= */ 3,
              /* skipInfoOffsetSeconds= */ null,
              /* skipInfoDurationSeconds= */ null,
              /* skipInfoLabelId= */ "skip_label_from_json");
        case "http://slow_loading":
          return getJsonAssetList(/* assetCount= */ 1, /* delayMs= */ 150);
        case "asset-list-two-ads":
          return ("{\n"
                  + "  \"ASSETS\": [\n"
                  + "    {\n"
                  + "      \"URI\": \"http://example.com/ad/1\",\n"
                  + "      \"DURATION\": 6.037332\n"
                  + "    },\n"
                  + "    {\n"
                  + "      \"URI\": \"http://example.com/ad/2\",\n"
                  + "      \"DURATION\": 6.037332\n"
                  + "    }\n"
                  + "  ]\n"
                  + "}\n")
              .getBytes(Charset.defaultCharset());
        default:
          return getJsonAssetList(/* assetCount= */ 1, /* delayMs= */ 0);
      }
    }
  }
}
