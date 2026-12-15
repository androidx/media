/*
 * Copyright 2021 The Android Open Source Project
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

import static androidx.media3.common.C.DATA_TYPE_MEDIA;
import static androidx.media3.exoplayer.source.ads.ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.TestUtil.assertSubclassOverridesAllMethods;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.runUntilPlaybackState;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.util.Pair;
import android.view.Surface;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.TeeAudioProcessor;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.CapturingAudioSink;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.robolectric.CapturingRenderersFactory;
import androidx.media3.test.utils.robolectric.PlaybackOutput;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Unit test for {@link ServerSideAdInsertionMediaSource}. */
@RunWith(ParameterizedRobolectricTestRunner.class) // TODO: b/510217604 - Remove parameterization.
public final class ServerSideAdInsertionMediaSourceTest {

  @ParameterizedRobolectricTestRunner.Parameters(name = "perStream={0}")
  public static ImmutableList<Boolean> params() {
    return ImmutableList.of(Boolean.FALSE, Boolean.TRUE);
  }

  @ParameterizedRobolectricTestRunner.Parameter(0)
  @BindFlag(Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION)
  public Boolean perStreamMediaProgressionEnabled;

  @Rule
  public ShadowMediaCodecConfig mediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private static final String TEST_ASSET = "asset:///media/mp4/sample.mp4";

  @Test
  public void mediaPeriod_overridesAllMethods() throws Exception {
    assertSubclassOverridesAllMethods(
        MediaPeriod.class, ServerSideAdInsertionMediaSource.MediaPeriodImpl.class);
  }

  @Test
  public void timeline_vodSinglePeriod_containsAdsDefinedInAdPlaybackState() throws Exception {
    FakeTimeline wrappedTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10_000_000L)
                .setDefaultPositionUs(3_000_000L)
                .setWindowPositionInFirstPeriodUs(42_000_000L)
                .build());
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            new FakeMediaSource(wrappedTimeline), /* adPlaybackStateUpdater= */ null);
    // Test with one ad group before the window, and the window starting within the second ad group.
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(
                /* adsId= */ new Object(), /* adGroupTimesUs...= */
                15_000_000,
                41_500_000,
                42_200_000)
            .withIsServerSideInserted(/* adGroupIndex= */ 0, /* isServerSideInserted= */ true)
            .withIsServerSideInserted(/* adGroupIndex= */ 1, /* isServerSideInserted= */ true)
            .withIsServerSideInserted(/* adGroupIndex= */ 2, /* isServerSideInserted= */ true)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 2)
            .withAdCount(/* adGroupIndex= */ 2, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 500_000)
            .withAdDurationsUs(/* adGroupIndex= */ 1, /* adDurationsUs...= */ 300_000, 100_000)
            .withAdDurationsUs(/* adGroupIndex= */ 2, /* adDurationsUs...= */ 400_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 100_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, /* contentResumeOffsetUs= */ 400_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 2, /* contentResumeOffsetUs= */ 200_000);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(new Pair<>(0, 0), adPlaybackState), wrappedTimeline);

    mediaSource.prepareSource(
        (source, timeline) -> timelineReference.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);

    Timeline timeline = timelineReference.get();
    assertThat(timeline.getPeriodCount()).isEqualTo(1);
    Timeline.Period period = timeline.getPeriod(/* periodIndex= */ 0, new Timeline.Period());
    assertThat(period.getAdGroupCount()).isEqualTo(3);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 0)).isEqualTo(1);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 1)).isEqualTo(2);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 2)).isEqualTo(1);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 0)).isEqualTo(15_000_000);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 1)).isEqualTo(41_500_000);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 2)).isEqualTo(42_200_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(500_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0))
        .isEqualTo(300_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1))
        .isEqualTo(100_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0))
        .isEqualTo(400_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 0)).isEqualTo(100_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 1)).isEqualTo(400_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 2)).isEqualTo(200_000);
    // windowDurationUs + windowOffsetInFirstPeriodUs - sum(adDurations) + sum(contentResumeOffsets)
    assertThat(period.getDurationUs()).isEqualTo(51_400_000);
    // positionInWindowUs + sum(adDurationsBeforeWindow) - sum(contentResumeOffsetsBeforeWindow)
    assertThat(period.getPositionInWindowUs()).isEqualTo(-41_600_000);
    Timeline.Window window = timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.positionInFirstPeriodUs).isEqualTo(41_600_000);
    // windowDurationUs - sum(adDurationsInWindow) + sum(applicableContentResumeOffsetUs)
    assertThat(window.durationUs).isEqualTo(9_800_000);
  }

  @Test
  public void createPeriod_unpreparedAdMediaPeriodImplReplacesContentPeriod_adPeriodNotSelected()
      throws Exception {
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    MediaPeriod.Callback callback =
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {}

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        };
    AdPlaybackState adPlaybackState =
        new AdPlaybackState("adsId")
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ true);
    FakeTimeline wrappedTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10_000_000L)
                .setDefaultPositionUs(3_000_000L)
                .setWindowPositionInFirstPeriodUs(0L)
                .build());
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            new FakeMediaSource(wrappedTimeline), /* adPlaybackStateUpdater= */ null);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    AtomicReference<MediaSource.MediaPeriodId> mediaPeriodIdReference = new AtomicReference<>();
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(new Pair<>(0, 0), adPlaybackState), wrappedTimeline);
    mediaSource.addEventListener(
        new Handler(Util.getCurrentOrMainLooper()),
        new MediaSourceEventListener() {
          @Override
          public void onDownstreamFormatChanged(
              int windowIndex,
              MediaSource.@Nullable MediaPeriodId mediaPeriodId,
              MediaLoadData mediaLoadData) {
            mediaPeriodIdReference.set(mediaPeriodId);
          }
        });
    mediaSource.prepareSource(
        (source, timeline) -> timelineReference.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);
    Timeline firstTimeline = timelineReference.get();
    MediaSource.MediaPeriodId mediaPeriodId1 =
        new MediaSource.MediaPeriodId(
            new Pair<>(0, 0), /* windowSequenceNumber= */ 0L, /* nextAdGroupIndex= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId2 =
        new MediaSource.MediaPeriodId(
            new Pair<>(0, 0),
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0L);

    // Create and prepare the first period.
    MediaPeriod mediaPeriod1 =
        mediaSource.createPeriod(mediaPeriodId1, allocator, /* startPositionUs= */ 0L);
    mediaPeriod1.prepare(callback, /* positionUs= */ 0L);

    // Update the playback state to turn the content period into an ad period.
    adPlaybackState =
        adPlaybackState
            .withNewAdGroup(/* adGroupIndex= */ 0, /* adGroupTimeUs= */ 0L)
            .withIsServerSideInserted(/* adGroupIndex= */ 0, true)
            .withAdCount(/* adGroupIndex= */ 0, 1)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, 10_000_000L)
            .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(new Pair<>(0, 0), adPlaybackState), wrappedTimeline);
    runMainLooperUntil(() -> !timelineReference.get().equals(firstTimeline));

    // Create the second period that is tied to the same SharedMediaPeriod internally.
    mediaSource.createPeriod(mediaPeriodId2, allocator, /* startPositionUs= */ 0L);

    // Issue a onDownstreamFormatChanged event for mediaPeriodId1. The SharedPeriod selects in
    // `getMediaPeriodForEvent` from the following `MediaPeriodImpl`s for
    // MediaLoadData.mediaStartTimeMs=0 to 10_000_00.
    // [
    //    isPrepared: true,
    //    startPositionMs: 0,
    //    endPositionMs: 0,
    //    adGroupIndex: -1,
    //    adIndexInAdGroup: -1,
    //    nextAdGroupIndex: 0,
    // ],
    // [
    //    isPrepared: false,
    //    startPositionMs: 0,
    //    endPositionMs: 10_000_000,
    //    adGroupIndex: 0,
    //    adIndexInAdGroup: 0,
    //    nextAdGroupIndex: -1,
    // ]
    MediaLoadData mediaLoadData =
        new MediaLoadData(
            /* dataType= */ DATA_TYPE_MEDIA,
            C.TRACK_TYPE_VIDEO,
            new Format.Builder().build(),
            C.SELECTION_REASON_INITIAL,
            /* trackSelectionData= */ null,
            /* mediaStartTimeMs= */ 123L,
            /* mediaEndTimeMs= */ 10_000_000L);
    mediaSource.onDownstreamFormatChanged(/* windowIndex= */ 0, mediaPeriodId1, mediaLoadData);
    runMainLooperUntil(
        () -> mediaPeriodId1.equals(mediaPeriodIdReference.get()),
        /* timeoutMs= */ 500L,
        Clock.DEFAULT);

    assertThat(mediaPeriodIdReference.get()).isEqualTo(mediaPeriodId1);
  }

  @Test
  public void timeline_liveSinglePeriodWithUnsetPeriodDuration_containsAdsDefinedInAdPlaybackState()
      throws Exception {
    Timeline wrappedTimeline =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ C.TIME_UNSET,
            /* windowDurationUs= */ 10_000_000,
            /* windowPositionInPeriodUs= */ 42_000_000L,
            /* windowDefaultStartPositionUs= */ 3_000_000,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            /* mediaItem= */ MediaItem.EMPTY);
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            new FakeMediaSource(wrappedTimeline), /* adPlaybackStateUpdater= */ null);
    // Test with one ad group before the window, and the window starting within the second ad group.
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(
                /* adsId= */ new Object(), /* adGroupTimesUs...= */
                15_000_000,
                41_500_000,
                42_200_000)
            .withIsServerSideInserted(/* adGroupIndex= */ 0, /* isServerSideInserted= */ true)
            .withIsServerSideInserted(/* adGroupIndex= */ 1, /* isServerSideInserted= */ true)
            .withIsServerSideInserted(/* adGroupIndex= */ 2, /* isServerSideInserted= */ true)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 2)
            .withAdCount(/* adGroupIndex= */ 2, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 500_000)
            .withAdDurationsUs(/* adGroupIndex= */ 1, /* adDurationsUs...= */ 300_000, 100_000)
            .withAdDurationsUs(/* adGroupIndex= */ 2, /* adDurationsUs...= */ 400_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 0, /* contentResumeOffsetUs= */ 100_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 1, /* contentResumeOffsetUs= */ 400_000)
            .withContentResumeOffsetUs(/* adGroupIndex= */ 2, /* contentResumeOffsetUs= */ 200_000);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(
            wrappedTimeline.getPeriod(
                    /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                .uid,
            adPlaybackState),
        wrappedTimeline);

    mediaSource.prepareSource(
        (source, timeline) -> timelineReference.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);

    Timeline timeline = timelineReference.get();
    assertThat(timeline.getPeriodCount()).isEqualTo(1);
    Timeline.Period period = timeline.getPeriod(/* periodIndex= */ 0, new Timeline.Period());
    assertThat(period.getAdGroupCount()).isEqualTo(3);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 0)).isEqualTo(1);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 1)).isEqualTo(2);
    assertThat(period.getAdCountInAdGroup(/* adGroupIndex= */ 2)).isEqualTo(1);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 0)).isEqualTo(15_000_000);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 1)).isEqualTo(41_500_000);
    assertThat(period.getAdGroupTimeUs(/* adGroupIndex= */ 2)).isEqualTo(42_200_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0))
        .isEqualTo(500_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0))
        .isEqualTo(300_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1))
        .isEqualTo(100_000);
    assertThat(period.getAdDurationUs(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0))
        .isEqualTo(400_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 0)).isEqualTo(100_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 1)).isEqualTo(400_000);
    assertThat(period.getContentResumeOffsetUs(/* adGroupIndex= */ 2)).isEqualTo(200_000);
    assertThat(period.getDurationUs()).isEqualTo(C.TIME_UNSET);
    // positionInWindowUs + sum(adDurationsBeforeWindow) - sum(contentResumeOffsetsBeforeWindow)
    assertThat(period.getPositionInWindowUs()).isEqualTo(-41_600_000);
    Timeline.Window window = timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.positionInFirstPeriodUs).isEqualTo(41_600_000);
    // windowDurationUs - sum(adDurationsInWindow) + sum(applicableContentResumeOffsetUs)
    assertThat(window.durationUs).isEqualTo(9_800_000);
  }

  @Test
  public void timeline_missingAdPlaybackStateByPeriodUid_isAssertedAndThrows() {
    FakeMediaSource contentSource = new FakeMediaSource();
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(contentSource, /* adPlaybackStateUpdater= */ null);
    // The map of adPlaybackStates does not contain a valid period UID as key.
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(new Object(), new AdPlaybackState(/* adsId= */ new Object())),
        contentSource.getInitialTimeline());

    Assert.assertThrows(
        IllegalStateException.class,
        () ->
            mediaSource.prepareSource(
                (source, timeline) -> {
                  /* Do nothing. */
                },
                PlayerId.UNSET,
                BandwidthMeter.NO_OP));
  }

  @Test
  public void updateMediaItem_thenSetAdPlaybackStates_preservesAdAndMediaItem() throws Exception {
    FakeMediaSource childSource = new FakeMediaSource();
    childSource.setCanUpdateMediaItems(true);
    AtomicReference<Timeline> updaterTimelineRef = new AtomicReference<>();
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            childSource,
            contentTimeline -> {
              updaterTimelineRef.set(contentTimeline);
              return true;
            });
    List<Timeline> publishedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> publishedTimelines.add(timeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> updaterTimelineRef.get() != null);
    Timeline originalContentTimeline = updaterTimelineRef.get();
    Object periodUid =
        checkNotNull(
            originalContentTimeline.getPeriod(
                    /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                .uid);
    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState("adsId"),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(periodUid, firstAdPlaybackState), originalContentTimeline);
    runMainLooperUntil(() -> publishedTimelines.size() == 1);
    MediaItem updatedItem1 =
        new MediaItem.Builder().setUri("https://test1.test").setTag("updatedTag1").build();
    MediaItem updatedItem2 =
        new MediaItem.Builder().setUri("https://test2.test").setTag("updatedTag2").build();

    mediaSource.updateMediaItem(updatedItem1);
    mediaSource.updateMediaItem(updatedItem2);
    AdPlaybackState secondAdPlaybackState =
        addAdGroupToAdPlaybackState(
            firstAdPlaybackState,
            /* fromPositionUs= */ 500_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 200_000);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(periodUid, secondAdPlaybackState), originalContentTimeline);
    runMainLooperUntil(() -> publishedTimelines.size() == 2);

    Timeline latestTimeline = publishedTimelines.get(1);
    assertThat(
            latestTimeline.getPeriod(/* periodIndex= */ 0, new Timeline.Period()).getAdGroupCount())
        .isEqualTo(2);
    Timeline.Window window = latestTimeline.getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem2);
    mediaSource.releaseSource(caller);
  }

  @Test
  public void updateMediaItem_followedByChildRefresh_clearsPendingUpdatedItem() throws Exception {
    FakeMediaSource childSource = new FakeMediaSource();
    childSource.setCanUpdateMediaItems(true);
    AtomicReference<Timeline> updaterTimelineRef = new AtomicReference<>();
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            childSource,
            contentTimeline -> {
              updaterTimelineRef.set(contentTimeline);
              return true;
            });
    List<Timeline> publishedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> publishedTimelines.add(timeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> updaterTimelineRef.get() != null);
    Timeline originalContentTimeline = updaterTimelineRef.get();
    Object originalPeriodUid =
        checkNotNull(
            originalContentTimeline.getPeriod(
                    /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                .uid);
    AdPlaybackState adPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState("adsId"),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(originalPeriodUid, adPlaybackState), originalContentTimeline);
    runMainLooperUntil(() -> publishedTimelines.size() == 1);
    mediaSource.updateMediaItem(
        new MediaItem.Builder().setUri("https://stale.test").setTag("staleTag").build());

    MediaItem freshItem =
        new MediaItem.Builder().setUri("https://fresh.test").setTag("freshTag").build();
    Timeline freshContentTimeline =
        new SinglePeriodTimeline(
            /* durationUs= */ 10_000_000L,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            freshItem);
    childSource.setNewSourceInfo(freshContentTimeline);
    runMainLooperUntil(() -> freshContentTimeline.equals(updaterTimelineRef.get()));
    Object freshPeriodUid =
        checkNotNull(
            freshContentTimeline.getPeriod(
                    /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                .uid);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(freshPeriodUid, adPlaybackState), freshContentTimeline);
    runMainLooperUntil(() -> publishedTimelines.size() == 2);

    Timeline.Window window =
        publishedTimelines.get(1).getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(freshItem);
    mediaSource.releaseSource(caller);
  }

  @Test
  public void prepareSource_afterRelease_ignoresStaleAdPlaybackStates() throws Exception {
    FakeMediaSource childSource = new FakeMediaSource();
    AtomicReference<Timeline> updaterTimelineRef = new AtomicReference<>();
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            childSource,
            contentTimeline -> {
              updaterTimelineRef.set(contentTimeline);
              return true;
            });
    List<Timeline> publishedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> publishedTimelines.add(timeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> updaterTimelineRef.get() != null);
    Timeline originalContentTimeline = updaterTimelineRef.get();
    Object originalPeriodUid =
        checkNotNull(
            originalContentTimeline.getPeriod(
                    /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                .uid);
    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState("adsId"),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(originalPeriodUid, firstAdPlaybackState), originalContentTimeline);
    runMainLooperUntil(() -> publishedTimelines.size() == 1);
    mediaSource.releaseSource(caller);
    childSource.setAllowPreparation(false);

    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    AdPlaybackState secondAdPlaybackState =
        addAdGroupToAdPlaybackState(
            firstAdPlaybackState,
            /* fromPositionUs= */ 500_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 200_000);
    mediaSource.setAdPlaybackStates(
        ImmutableMap.of(originalPeriodUid, secondAdPlaybackState), originalContentTimeline);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(publishedTimelines).hasSize(1);
    mediaSource.releaseSource(caller);
  }

  @Test
  public void playbackWithPredefinedAds_playsSuccessfulWithoutRendererResets() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    CapturingRenderersFactory renderersFactory = new CapturingRenderersFactory(context, clock);
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    PlaybackOutput playbackOutput = PlaybackOutput.register(player, renderersFactory);

    AdPlaybackState adPlaybackState = new AdPlaybackState(/* adsId= */ new Object());
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 200_000);
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 400_000,
            /* contentResumeOffsetUs= */ 1_000_000,
            /* adDurationsUs...= */ 300_000);
    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 900_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);

    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef = new AtomicReference<>();
    mediaSourceRef.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            contentTimeline -> {
              Object periodUid =
                  checkNotNull(
                      contentTimeline.getPeriod(
                              /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                          .uid);
              mediaSourceRef
                  .get()
                  .setAdPlaybackStates(
                      ImmutableMap.of(periodUid, firstAdPlaybackState), contentTimeline);
              return true;
            }));

    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    player.setMediaSource(mediaSourceRef.get());
    player.prepare();
    player.play();
    runUntilPlaybackState(player, Player.STATE_ENDED);
    player.release();
    surface.release();

    // Assert all samples have been played.
    DumpFileAsserts.assertOutput(
        context, playbackOutput, "playbackdumps/mp4/ssai-predefined-ads.mp4.dump");
    // Assert playback has been reported with ads: [ad0][content][ad1][content][ad2][content]
    // 6*2(audio+video) format changes, 5 discontinuities between parts.
    verify(listener, times(5))
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    verify(listener, times(12)).onDownstreamFormatChanged(any(), any());
    // Assert renderers played through without reset (=decoders have been enabled only once).
    verify(listener).onVideoEnabled(any(), any());
    verify(listener).onAudioEnabled(any(), any());
    // Assert playback progression was smooth (=no unexpected delays that cause audio to underrun)
    verify(listener, never()).onAudioUnderrun(any(), anyInt(), anyLong(), anyLong());
  }

  @Test
  public void playbackWithNewlyInsertedAds_playsSuccessfulWithoutRendererResets() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicReference<Object> periodUid = new AtomicReference<>();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    CapturingRenderersFactory renderersFactory =
        new CapturingRenderersFactory(
            context, clock, DiscontinuitySkippingCapturingAudioSink.create());
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    PlaybackOutput playbackOutput = PlaybackOutput.register(player, renderersFactory);

    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object()),
            /* fromPositionUs= */ 700_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef = new AtomicReference<>();
    ArrayList<Timeline> contentTimelines = new ArrayList<>();
    mediaSourceRef.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            /* adPlaybackStateUpdater= */ contentTimeline -> {
              periodUid.set(
                  checkNotNull(
                      contentTimeline.getPeriod(
                              /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                          .uid));
              contentTimelines.add(contentTimeline);
              mediaSourceRef
                  .get()
                  .setAdPlaybackStates(
                      ImmutableMap.of(periodUid.get(), firstAdPlaybackState), contentTimeline);
              return true;
            }));
    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    player.setMediaSource(mediaSourceRef.get());
    player.prepare();

    // Add ad at the current playback position during playback.
    runUntilPlaybackState(player, Player.STATE_READY);
    advance(player).untilFullyBuffered();
    AdPlaybackState secondAdPlaybackState =
        addAdGroupToAdPlaybackState(
            firstAdPlaybackState,
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 500_000);
    mediaSourceRef
        .get()
        .setAdPlaybackStates(
            ImmutableMap.of(periodUid.get(), secondAdPlaybackState), contentTimelines.get(1));
    runUntilPendingCommandsAreFullyHandled(player);

    player.play();
    runUntilPlaybackState(player, Player.STATE_ENDED);
    player.release();
    surface.release();

    // Assert all samples have been played.
    DumpFileAsserts.assertOutput(
        context, playbackOutput, "playbackdumps/mp4/ssai-newly-inserted-adgroup.mp4.dump");
    assertThat(contentTimelines).hasSize(2);
    // Assert playback has been reported with ads: [content][ad0][content][ad1][content]
    // 5*2(audio+video) format changes, 4 discontinuities between parts.
    verify(listener, times(4))
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    verify(listener, times(10)).onDownstreamFormatChanged(any(), any());
    // Assert renderers played through without reset (=decoders have been enabled only once).
    verify(listener).onVideoEnabled(any(), any());
    verify(listener).onAudioEnabled(any(), any());
    // Assert playback progression was smooth (=no unexpected delays that cause audio to underrun)
    verify(listener, never()).onAudioUnderrun(any(), anyInt(), anyLong(), anyLong());
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void playbackWithAdditionalAdsInAdGroup_playsSuccessfulWithoutRendererResets()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicReference<Object> periodUid = new AtomicReference<>();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    CapturingRenderersFactory renderersFactory =
        new CapturingRenderersFactory(
            context, clock, DiscontinuitySkippingCapturingAudioSink.create());
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    PlaybackOutput playbackOutput = PlaybackOutput.register(player, renderersFactory);

    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object()),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 500_000);
    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef = new AtomicReference<>();
    ArrayList<Timeline> contentTimelines = new ArrayList<>();
    mediaSourceRef.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            /* adPlaybackStateUpdater= */ contentTimeline -> {
              contentTimelines.add(contentTimeline);
              if (periodUid.get() == null) {
                periodUid.set(
                    checkNotNull(
                        contentTimeline.getPeriod(
                                /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                            .uid));
                mediaSourceRef
                    .get()
                    .setAdPlaybackStates(
                        ImmutableMap.of(periodUid.get(), firstAdPlaybackState), contentTimeline);
              }
              return true;
            }));

    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    player.setMediaSource(mediaSourceRef.get());
    player.prepare();

    // Wait until playback is ready with first ad and then replace by 3 ads.
    runUntilPlaybackState(player, Player.STATE_READY);
    AdPlaybackState secondAdPlaybackState =
        firstAdPlaybackState
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
            .withAdDurationsUs(
                /* adGroupIndex= */ 0, /* adDurationsUs...= */ 50_000, 250_000, 200_000);
    mediaSourceRef
        .get()
        .setAdPlaybackStates(
            ImmutableMap.of(periodUid.get(), secondAdPlaybackState), contentTimelines.get(1));
    runUntilPendingCommandsAreFullyHandled(player);

    player.play();
    runUntilPlaybackState(player, Player.STATE_ENDED);
    player.release();
    surface.release();

    // Assert all samples have been played.
    DumpFileAsserts.assertOutput(
        context, playbackOutput, "playbackdumps/mp4/ssai-extended-adgroup.mp4.dump");
    assertThat(contentTimelines).hasSize(2);
    // Assert playback has been reported with ads: [ad0][ad1][ad2][content]
    // 4*2(audio+video) format changes, 3 discontinuities between parts.
    verify(listener, times(3))
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    verify(listener, times(8)).onDownstreamFormatChanged(any(), any());
    // Assert renderers played through without reset (=decoders have been enabled only once).
    verify(listener).onVideoEnabled(any(), any());
    verify(listener).onAudioEnabled(any(), any());
    // Assert playback progression was smooth (=no unexpected delays that cause audio to underrun)
    verify(listener, never()).onAudioUnderrun(any(), anyInt(), anyLong(), anyLong());
  }

  @Test
  public void playbackWithSeek_isHandledCorrectly() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player =
        new ExoPlayer.Builder(context).setClock(new FakeClock(/* isAutoAdvancing= */ true)).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);

    AdPlaybackState adPlaybackState = new AdPlaybackState(/* adsId= */ new Object());
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 600_000,
            /* contentResumeOffsetUs= */ 1_000_000,
            /* adDurationsUs...= */ 100_000);
    AdPlaybackState firstAdPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 900_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);

    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef = new AtomicReference<>();
    mediaSourceRef.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            /* adPlaybackStateUpdater= */ contentTimeline -> {
              Object periodUid =
                  checkNotNull(
                      contentTimeline.getPeriod(
                              /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                          .uid);
              mediaSourceRef
                  .get()
                  .setAdPlaybackStates(
                      ImmutableMap.of(periodUid, firstAdPlaybackState), contentTimeline);
              return true;
            }));

    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    player.setMediaSource(mediaSourceRef.get());
    player.prepare();
    player.play();
    // Play to the first content part, then seek past the midroll.
    advance(player).untilPositionAtLeast(150);
    player.seekTo(/* positionMs= */ 1_600);
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAfterSeekMs = player.getCurrentPosition();
    long contentPositionAfterSeekMs = player.getContentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    // Assert playback has been reported with ads: [ad0][content] seek [ad1][content][ad2][content]
    // 6*2(audio+video) format changes, 4 auto-transitions between parts, 1 seek with adjustment.
    verify(listener, times(4))
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    verify(listener, times(1))
        .onPositionDiscontinuity(any(), any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
    verify(listener, times(1))
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT));
    verify(listener, times(12)).onDownstreamFormatChanged(any(), any());
    assertThat(contentPositionAfterSeekMs).isEqualTo(1_600);
    assertThat(positionAfterSeekMs).isEqualTo(0); // Beginning of second ad.
    // Assert renderers played through without reset, except for the seek. With per-stream media
    // progression, the content period after the seek reports a preroll because of the 1-second gap
    // in contentResumeOffsetUs, resetting the video renderer once more. Audio has no preroll and is
    // not reset.
    verify(listener, times(perStreamMediaProgressionEnabled ? 3 : 2)).onVideoEnabled(any(), any());
    verify(listener, times(2)).onAudioEnabled(any(), any());
    // Assert playback progression was smooth (=no unexpected delays that cause audio to underrun)
    verify(listener, never()).onAudioUnderrun(any(), anyInt(), anyLong(), anyLong());
  }

  @Test
  public void serverSideAdInsertionSampleStream_withFastLoadingSourceAfterFirstRead_canBeReadFully()
      throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    // Set up MediaPeriod with no samples and only add samples after the first SampleStream read.
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            new TrackGroupArray(trackGroup),
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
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
                /* fakeSampleStreamItems= */ ImmutableList.of()) {
              private boolean addedSamples = false;

              @Override
              public int readData(
                  FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
                int result = super.readData(formatHolder, buffer, readFlags);
                if (!addedSamples) {
                  append(
                      ImmutableList.of(
                          oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
                          END_OF_STREAM_ITEM));
                  writeData(/* startPositionUs= */ 0);
                  addedSamples = true;
                }
                return result;
              }
            };
          }
        };
    FakeMediaSource mediaSource =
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
            return mediaPeriod;
          }
        };
    ServerSideAdInsertionMediaSource serverSideAdInsertionMediaSource =
        new ServerSideAdInsertionMediaSource(mediaSource, /* adPlaybackStateUpdater= */ null);
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    serverSideAdInsertionMediaSource.setAdPlaybackStates(
        ImmutableMap.of(periodUid, new AdPlaybackState(/* adsId= */ new Object())), timeline);
    AtomicBoolean sourcePrepared = new AtomicBoolean();
    serverSideAdInsertionMediaSource.prepareSource(
        (source, newTimeline) -> sourcePrepared.set(true), PlayerId.UNSET, BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(sourcePrepared::get);
    MediaPeriod serverSideAdInsertionMediaPeriod =
        serverSideAdInsertionMediaSource.createPeriod(
            new MediaSource.MediaPeriodId(periodUid),
            /* allocator= */ null,
            /* startPositionUs= */ 0);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    serverSideAdInsertionMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            serverSideAdInsertionMediaPeriod.continueLoading(
                new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        },
        /* positionUs= */ 0);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[1];
    serverSideAdInsertionMediaPeriod.selectTracks(
        new ExoTrackSelection[] {new FixedTrackSelection(trackGroup, /* track= */ 0)},
        /* mayRetainStreamFlags= */ new boolean[] {false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[] {true},
        /* positionUs= */ 0);
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    ArrayList<Long> readSamples = new ArrayList<>();

    int result;
    do {
      result = sampleStreams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (result == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        readSamples.add(buffer.timeUs);
      }
    } while (result != C.RESULT_BUFFER_READ || !buffer.isEndOfStream());

    assertThat(readSamples).containsExactly(0L, 200L, 400L, 600L, 800L).inOrder();
  }

  @Test
  public void getFlags_firstStreamWithAlreadyPlayedPrerollAdGroup_keepsPrerollFlag()
      throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPlayedPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    // The already played preroll ad group is skipped, so the first media period of the stream is a
    // content period whose next ad group is the midroll at index 1.
    MediaSource.MediaPeriodId contentPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 1);
    MediaPeriod mediaPeriod =
        mediaSource.createPeriod(contentPeriodId, allocator, /* startPositionUs= */ 0);
    prepareMediaPeriod(mediaPeriod, /* positionUs= */ 0);

    SampleStream[] streams = selectSingleTrack(mediaPeriod, trackGroup, /* positionUs= */ 0);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  @Test
  public void getFlags_firstStreamStartingAfterSourceStreamStart_keepsPrerollFlag()
      throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPlayedPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    // The content period starts at a non-zero position and its next ad group is the midroll at
    // index 1, but it still triggers the track selection of the wrapped period at that position, so
    // any preroll the wrapped period reports belongs to this stream.
    MediaSource.MediaPeriodId contentPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 1);
    MediaPeriod mediaPeriod =
        mediaSource.createPeriod(contentPeriodId, allocator, /* startPositionUs= */ 100_000);
    prepareMediaPeriod(mediaPeriod, /* positionUs= */ 100_000);

    SampleStream[] streams = selectSingleTrack(mediaPeriod, trackGroup, /* positionUs= */ 100_000);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  @Test
  public void getFlags_streamOfPeriodAfterInStreamTransition_removesPrerollFlag() throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPlayedPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    MediaSource.MediaPeriodId contentPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 1);
    MediaPeriod contentMediaPeriod =
        mediaSource.createPeriod(contentPeriodId, allocator, /* startPositionUs= */ 0);
    prepareMediaPeriod(contentMediaPeriod, /* positionUs= */ 0);
    SampleStream[] unusedContentStreams =
        selectSingleTrack(contentMediaPeriod, trackGroup, /* positionUs= */ 0);
    // The midroll ad period continues reading the same stream right after the content period.
    MediaSource.MediaPeriodId midrollAdPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid,
            /* adGroupIndex= */ 1,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0);
    MediaPeriod adMediaPeriod =
        mediaSource.createPeriod(midrollAdPeriodId, allocator, /* startPositionUs= */ 0);
    prepareMediaPeriod(adMediaPeriod, /* positionUs= */ 0);

    SampleStream[] streams = selectSingleTrack(adMediaPeriod, trackGroup, /* positionUs= */ 0);

    assertThat(streams[0].getFlags()).isEqualTo(0);
  }

  @Test
  public void getFlags_firstStreamOfPrerollAd_keepsPrerollFlag() throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    MediaSource.MediaPeriodId prerollAdPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0);
    MediaPeriod mediaPeriod =
        mediaSource.createPeriod(prerollAdPeriodId, allocator, /* startPositionUs= */ 0);
    prepareMediaPeriod(mediaPeriod, /* positionUs= */ 0);

    SampleStream[] streams = selectSingleTrack(mediaPeriod, trackGroup, /* positionUs= */ 0);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  @Test
  public void getFlags_firstStreamStartingInsidePrerollAd_keepsPrerollFlag() throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    // Playback resumes in the middle of the preroll ad, which triggers a new track selection of the
    // wrapped period at that position, so any preroll it reports belongs to this stream.
    MediaSource.MediaPeriodId prerollAdPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid,
            /* adGroupIndex= */ 0,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0);
    MediaPeriod mediaPeriod =
        mediaSource.createPeriod(prerollAdPeriodId, allocator, /* startPositionUs= */ 100_000);
    prepareMediaPeriod(mediaPeriod, /* positionUs= */ 100_000);

    SampleStream[] streams = selectSingleTrack(mediaPeriod, trackGroup, /* positionUs= */ 100_000);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  @Test
  public void getFlags_streamOfContentPeriodAfterInStreamTransitionFromAd_removesPrerollFlag()
      throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    AdPlaybackState adPlaybackState =
        createAdPlaybackStateWithPlayedPrerollAndMidroll(/* adsId= */ new Object());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithPrerollFlagInChildStreams(
            timeline, periodUid, adPlaybackState, trackGroup, allocator);
    MediaSource.MediaPeriodId midrollAdPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid,
            /* adGroupIndex= */ 1,
            /* adIndexInAdGroup= */ 0,
            /* windowSequenceNumber= */ 0);
    MediaPeriod adMediaPeriod =
        mediaSource.createPeriod(midrollAdPeriodId, allocator, /* startPositionUs= */ 0);
    prepareMediaPeriod(adMediaPeriod, /* positionUs= */ 0);
    SampleStream[] unusedAdStreams =
        selectSingleTrack(adMediaPeriod, trackGroup, /* positionUs= */ 0);
    // The content period continues reading the same stream right after the midroll ad. The midroll
    // is inserted at stream position 500_000, which is content position 300_000.
    MediaSource.MediaPeriodId contentPeriodId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ C.INDEX_UNSET);
    MediaPeriod contentMediaPeriod =
        mediaSource.createPeriod(contentPeriodId, allocator, /* startPositionUs= */ 300_000);
    prepareMediaPeriod(contentMediaPeriod, /* positionUs= */ 300_000);

    SampleStream[] streams =
        selectSingleTrack(contentMediaPeriod, trackGroup, /* positionUs= */ 300_000);

    assertThat(streams[0].getFlags()).isEqualTo(0);
  }

  @Test
  public void readData_seekWithUnchangedSelection_notifiesDownstreamFormat() throws Exception {
    Format format = new Format.Builder().setId("track0").build();
    TrackGroup trackGroup = new TrackGroup(format);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10_000_000L)
                .setWindowPositionInFirstPeriodUs(0L)
                .build());
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    // Midroll ad at stream position 5s with a duration of 1s.
    AdPlaybackState adPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object()),
            /* fromPositionUs= */ 5_000_000L,
            /* contentResumeOffsetUs= */ 0L,
            /* adDurationsUs...= */ 1_000_000L);
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    FakeMediaSource wrappedMediaSource =
        createSilentFormatFakeMediaSource(timeline, new TrackGroupArray(trackGroup));
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            wrappedMediaSource, /* adPlaybackStateUpdater= */ null);
    mediaSource.setAdPlaybackStates(ImmutableMap.of(periodUid, adPlaybackState), timeline);
    MediaSourceEventListener eventListener = mock(MediaSourceEventListener.class);
    mediaSource.addEventListener(new Handler(Util.getCurrentOrMainLooper()), eventListener);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    MediaSource.MediaSourceCaller caller =
        (source, newTimeline) -> timelineReference.set(newTimeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);
    MediaSource.MediaPeriodId wrappedPeriodId =
        new MediaSource.MediaPeriodId(periodUid, /* windowSequenceNumber= */ 0);
    MediaSource.MediaPeriodId contentBeforeAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 0);
    MediaSource.MediaPeriodId contentAfterAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ C.INDEX_UNSET);
    MediaLoadData downstreamFormatData =
        new MediaLoadData(
            DATA_TYPE_MEDIA,
            C.TRACK_TYPE_DEFAULT,
            format,
            C.SELECTION_REASON_INITIAL,
            /* trackSelectionData= */ null,
            /* mediaStartTimeMs= */ 0L,
            /* mediaEndTimeMs= */ C.TIME_UNSET);
    MediaPeriod contentBeforeAd =
        mediaSource.createPeriod(contentBeforeAdId, allocator, /* startPositionUs= */ 0L);
    prepareMediaPeriod(contentBeforeAd, /* positionUs= */ 0L);
    SampleStream[] streamsBeforeAd =
        selectSingleTrack(contentBeforeAd, trackGroup, /* positionUs= */ 0L);
    boolean unused =
        contentBeforeAd.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1f).build());
    // The wrapped source reports the downstream format once for the whole wrapped period.
    mediaSource.onDownstreamFormatChanged(
        /* windowIndex= */ 0, wrappedPeriodId, downstreamFormatData);
    readUntilSampleRead(streamsBeforeAd[0]);
    shadowOf(Looper.getMainLooper()).idle();

    // Seek across the ad: the player releases the period before the ad and creates the content
    // period after the ad with the same track selection.
    mediaSource.releasePeriod(contentBeforeAd);
    MediaPeriod contentAfterAd =
        mediaSource.createPeriod(contentAfterAdId, allocator, /* startPositionUs= */ 5_000_000L);
    prepareMediaPeriod(contentAfterAd, /* positionUs= */ 5_000_000L);
    SampleStream[] streamsAfterAd =
        selectSingleTrack(contentAfterAd, trackGroup, /* positionUs= */ 5_000_000L);
    unused =
        contentAfterAd.continueLoading(
            new LoadingInfo.Builder()
                .setPlaybackPositionUs(5_000_000L)
                .setPlaybackSpeed(1f)
                .build());
    readUntilSampleRead(streamsAfterAd[0]);
    shadowOf(Looper.getMainLooper()).idle();
    mediaSource.releasePeriod(contentAfterAd);
    mediaSource.releaseSource(caller);

    ArgumentCaptor<MediaLoadData> beforeAdLoadData = ArgumentCaptor.forClass(MediaLoadData.class);
    ArgumentCaptor<MediaLoadData> afterAdLoadData = ArgumentCaptor.forClass(MediaLoadData.class);
    verify(eventListener)
        .onDownstreamFormatChanged(eq(0), eq(contentBeforeAdId), beforeAdLoadData.capture());
    verify(eventListener)
        .onDownstreamFormatChanged(eq(0), eq(contentAfterAdId), afterAdLoadData.capture());
    assertThat(beforeAdLoadData.getValue().trackFormat).isEqualTo(format);
    assertThat(afterAdLoadData.getValue().trackFormat).isEqualTo(format);
    wrappedMediaSource.assertReleased();
  }

  @Test
  public void readData_seekWithChangedSelection_clearsPreviousDownstreamFormat() throws Exception {
    Format format0 = new Format.Builder().setId("track0").build();
    Format format1 = new Format.Builder().setId("track1").build();
    TrackGroup trackGroup0 = new TrackGroup(format0);
    TrackGroup trackGroup1 = new TrackGroup(format1);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10_000_000L)
                .setWindowPositionInFirstPeriodUs(0L)
                .build());
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    // Midroll ad at stream position 5s with a duration of 1s.
    AdPlaybackState adPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object()),
            /* fromPositionUs= */ 5_000_000L,
            /* contentResumeOffsetUs= */ 0L,
            /* adDurationsUs...= */ 1_000_000L);
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    FakeMediaSource wrappedMediaSource =
        createSilentFormatFakeMediaSource(timeline, new TrackGroupArray(trackGroup0, trackGroup1));
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            wrappedMediaSource, /* adPlaybackStateUpdater= */ null);
    mediaSource.setAdPlaybackStates(ImmutableMap.of(periodUid, adPlaybackState), timeline);
    MediaSourceEventListener eventListener = mock(MediaSourceEventListener.class);
    mediaSource.addEventListener(new Handler(Util.getCurrentOrMainLooper()), eventListener);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    MediaSource.MediaSourceCaller caller =
        (source, newTimeline) -> timelineReference.set(newTimeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);
    MediaSource.MediaPeriodId wrappedPeriodId =
        new MediaSource.MediaPeriodId(periodUid, /* windowSequenceNumber= */ 0);
    MediaSource.MediaPeriodId contentBeforeAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 0);
    MediaSource.MediaPeriodId contentAfterAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ C.INDEX_UNSET);
    MediaLoadData downstreamFormat0Data =
        new MediaLoadData(
            DATA_TYPE_MEDIA,
            C.TRACK_TYPE_DEFAULT,
            format0,
            C.SELECTION_REASON_INITIAL,
            /* trackSelectionData= */ null,
            /* mediaStartTimeMs= */ 0L,
            /* mediaEndTimeMs= */ C.TIME_UNSET);
    MediaPeriod contentBeforeAd =
        mediaSource.createPeriod(contentBeforeAdId, allocator, /* startPositionUs= */ 0L);
    prepareMediaPeriod(contentBeforeAd, /* positionUs= */ 0L);
    SampleStream[] streamsBeforeAd =
        selectSingleTrack(contentBeforeAd, trackGroup0, /* positionUs= */ 0L);
    boolean unused =
        contentBeforeAd.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1f).build());
    mediaSource.onDownstreamFormatChanged(
        /* windowIndex= */ 0, wrappedPeriodId, downstreamFormat0Data);
    readUntilSampleRead(streamsBeforeAd[0]);
    shadowOf(Looper.getMainLooper()).idle();

    // Seek across the ad and switch to trackGroup1: the cached downstream format for trackGroup0
    // must be cleared and not re-emitted for contentAfterAdId.
    mediaSource.releasePeriod(contentBeforeAd);
    MediaPeriod contentAfterAd =
        mediaSource.createPeriod(contentAfterAdId, allocator, /* startPositionUs= */ 5_000_000L);
    prepareMediaPeriod(contentAfterAd, /* positionUs= */ 5_000_000L);
    SampleStream[] streamsAfterAd =
        selectSingleTrack(contentAfterAd, trackGroup1, /* positionUs= */ 5_000_000L);
    unused =
        contentAfterAd.continueLoading(
            new LoadingInfo.Builder()
                .setPlaybackPositionUs(5_000_000L)
                .setPlaybackSpeed(1f)
                .build());
    readUntilSampleRead(streamsAfterAd[0]);
    shadowOf(Looper.getMainLooper()).idle();
    mediaSource.releasePeriod(contentAfterAd);
    mediaSource.releaseSource(caller);

    ArgumentCaptor<MediaLoadData> beforeAdLoadData = ArgumentCaptor.forClass(MediaLoadData.class);
    verify(eventListener)
        .onDownstreamFormatChanged(eq(0), eq(contentBeforeAdId), beforeAdLoadData.capture());
    assertThat(beforeAdLoadData.getValue().trackFormat).isEqualTo(format0);
    verify(eventListener, never()).onDownstreamFormatChanged(eq(0), eq(contentAfterAdId), any());
    wrappedMediaSource.assertReleased();
  }

  @Test
  public void releasePeriod_beforePrepared_doesNotReuseWrappedPeriod() throws Exception {
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10_000_000L)
                .setWindowPositionInFirstPeriodUs(0L)
                .build());
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    // Midroll ad at stream position 5s with a duration of 1s.
    AdPlaybackState adPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(/* adsId= */ new Object()),
            /* fromPositionUs= */ 5_000_000L,
            /* contentResumeOffsetUs= */ 0L,
            /* adDurationsUs...= */ 1_000_000L);
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    List<Long> wrappedStartPositionsUs = new ArrayList<>();
    FakeMediaSource wrappedMediaSource =
        new FakeMediaSource(timeline) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            wrappedStartPositionsUs.add(startPositionUs);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    wrappedMediaSource.setPeriodDefersOnPreparedCallback(true);
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(
            wrappedMediaSource, /* adPlaybackStateUpdater= */ null);
    mediaSource.setAdPlaybackStates(ImmutableMap.of(periodUid, adPlaybackState), timeline);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();
    MediaSource.MediaSourceCaller caller =
        (source, newTimeline) -> timelineReference.set(newTimeline);
    mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelineReference.get() != null);
    MediaSource.MediaPeriodId contentBeforeAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 0);
    MediaSource.MediaPeriodId contentAfterAdId =
        new MediaSource.MediaPeriodId(
            periodUid, /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ C.INDEX_UNSET);
    MediaPeriod.Callback callback =
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {}

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        };
    MediaPeriod contentBeforeAd =
        mediaSource.createPeriod(contentBeforeAdId, allocator, /* startPositionUs= */ 0L);
    contentBeforeAd.prepare(callback, /* positionUs= */ 0L);

    // Seek across the ad before the preparation of the first period completes.
    mediaSource.releasePeriod(contentBeforeAd);
    MediaPeriod contentAfterAd =
        mediaSource.createPeriod(contentAfterAdId, allocator, /* startPositionUs= */ 5_000_000L);
    contentAfterAd.prepare(callback, /* positionUs= */ 5_000_000L);
    mediaSource.releasePeriod(contentAfterAd);
    mediaSource.releaseSource(caller);

    // The unprepared wrapped period is released and a new one is created at the stream position
    // of the content after the ad.
    assertThat(wrappedStartPositionsUs).containsExactly(0L, 6_000_000L).inOrder();
    wrappedMediaSource.assertReleased();
  }

  private static FakeMediaSource createSilentFormatFakeMediaSource(
      Timeline timeline, TrackGroupArray trackGroups) {
    // Wrapped source whose sample streams never report downstream format changes themselves (like
    // ProgressiveMediaPeriod, which only reports the first format per track).
    return new FakeMediaSource(timeline) {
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
            trackGroups,
            allocator,
            /* trackDataFactory= */ (unusedFormat, mediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 6_000_000L, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM),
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
                /* mediaSourceEventDispatcher= */ null,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                fakeSampleStreamItems);
          }
        };
      }
    };
  }

  private static void readUntilSampleRead(SampleStream sampleStream) {
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int result;
    do {
      buffer.clear();
      result = sampleStream.readData(formatHolder, buffer, /* readFlags= */ 0);
    } while (result != C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
  }

  /**
   * Returns an {@link AdPlaybackState} with an unplayed server-side inserted preroll ad group and
   * an unplayed server-side inserted midroll ad group.
   */
  private static AdPlaybackState createAdPlaybackStateWithPrerollAndMidroll(Object adsId) {
    AdPlaybackState adPlaybackState =
        addAdGroupToAdPlaybackState(
            new AdPlaybackState(adsId),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 200_000);
    return addAdGroupToAdPlaybackState(
        adPlaybackState,
        /* fromPositionUs= */ 500_000,
        /* contentResumeOffsetUs= */ 0,
        /* adDurationsUs...= */ 100_000);
  }

  /**
   * Returns an {@link AdPlaybackState} with an already played server-side inserted preroll ad group
   * and an unplayed server-side inserted midroll ad group.
   */
  private static AdPlaybackState createAdPlaybackStateWithPlayedPrerollAndMidroll(Object adsId) {
    return createAdPlaybackStateWithPrerollAndMidroll(adsId)
        .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  /**
   * Creates and prepares a {@link ServerSideAdInsertionMediaSource} whose wrapped media period
   * creates sample streams reporting {@link SampleStream#FLAG_HAS_PREROLL}.
   */
  private static ServerSideAdInsertionMediaSource prepareSourceWithPrerollFlagInChildStreams(
      Timeline timeline,
      Object periodUid,
      AdPlaybackState adPlaybackState,
      TrackGroup trackGroup,
      Allocator allocator)
      throws Exception {
    FakeMediaPeriod childMediaPeriod =
        new FakeMediaPeriod(
            new TrackGroupArray(trackGroup),
            allocator,
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            FakeSampleStream sampleStream =
                new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems);
            sampleStream.setFlags(SampleStream.FLAG_HAS_PREROLL);
            return sampleStream;
          }
        };
    return prepareSourceWithChildPeriod(timeline, periodUid, adPlaybackState, childMediaPeriod);
  }

  private static void prepareMediaPeriod(MediaPeriod mediaPeriod, long positionUs)
      throws Exception {
    AtomicBoolean periodPrepared = new AtomicBoolean();
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        positionUs);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
  }

  private static SampleStream[] selectSingleTrack(
      MediaPeriod mediaPeriod, TrackGroup trackGroup, long positionUs) {
    SampleStream[] streams = new SampleStream[1];
    mediaPeriod.selectTracks(
        new ExoTrackSelection[] {new FixedTrackSelection(trackGroup, /* track= */ 0)},
        /* mayRetainStreamFlags= */ new boolean[] {false},
        streams,
        /* streamResetFlags= */ new boolean[] {false},
        positionUs);
    return streams;
  }

  @Test
  public void playlistWithTwoSsaiStreams_reportsExpectedDiscontinuities() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    CapturingRenderersFactory renderersFactory = new CapturingRenderersFactory(context, clock);
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);

    AdPlaybackState adPlaybackState = new AdPlaybackState(/* adsId= */ new Object());
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 200_000);
    // This is a server-side post-roll, reaching to exactly the content duration of 1024ms.
    adPlaybackState =
        addAdGroupToAdPlaybackState(
            adPlaybackState,
            /* fromPositionUs= */ 924_000,
            /* contentResumeOffsetUs= */ 0,
            /* adDurationsUs...= */ 100_000);
    AdPlaybackState finalAdPlaybackState = adPlaybackState;
    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef1 = new AtomicReference<>();
    AtomicReference<ServerSideAdInsertionMediaSource> mediaSourceRef2 = new AtomicReference<>();
    mediaSourceRef1.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            contentTimeline -> {
              Object periodUid =
                  checkNotNull(
                      contentTimeline.getPeriod(
                              /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                          .uid);
              mediaSourceRef1
                  .get()
                  .setAdPlaybackStates(
                      ImmutableMap.of(periodUid, finalAdPlaybackState), contentTimeline);
              return true;
            }));
    mediaSourceRef2.set(
        new ServerSideAdInsertionMediaSource(
            new DefaultMediaSourceFactory(context).createMediaSource(MediaItem.fromUri(TEST_ASSET)),
            contentTimeline -> {
              Object periodUid =
                  checkNotNull(
                      contentTimeline.getPeriod(
                              /* periodIndex= */ 0, new Timeline.Period(), /* setIds= */ true)
                          .uid);
              mediaSourceRef2
                  .get()
                  .setAdPlaybackStates(
                      ImmutableMap.of(periodUid, finalAdPlaybackState), contentTimeline);
              return true;
            }));

    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    player.setMediaSources(ImmutableList.of(mediaSourceRef1.get(), mediaSourceRef2.get()));
    player.prepare();
    player.play();
    runUntilPlaybackState(player, Player.STATE_ENDED);
    player.release();
    surface.release();

    ArgumentCaptor<Player.PositionInfo> oldPositionCaptor =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPositionCaptor =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Integer> reasonCaptor = ArgumentCaptor.forClass(Integer.class);
    verify(listener, atLeastOnce())
        .onPositionDiscontinuity(
            any(),
            oldPositionCaptor.capture(),
            newPositionCaptor.capture(),
            reasonCaptor.capture());

    List<Player.PositionInfo> oldPositions = oldPositionCaptor.getAllValues();
    List<Player.PositionInfo> newPositions = newPositionCaptor.getAllValues();
    assertThat(oldPositions).hasSize(7);
    assertThat(reasonCaptor.getAllValues())
        .containsExactly(
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION);

    // 1. S1: Pre-roll to Content
    Player.PositionInfo oldPosition = oldPositions.get(0);
    Player.PositionInfo newPosition = newPositions.get(0);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(0);
    assertThat(oldPosition.adGroupIndex).isEqualTo(0);
    assertThat(oldPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(oldPosition.positionMs).isEqualTo(200);
    assertThat(oldPosition.contentPositionMs).isEqualTo(0);
    assertThat(newPosition.mediaItemIndex).isEqualTo(0);
    assertThat(newPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(newPosition.positionMs).isEqualTo(0);
    assertThat(newPosition.contentPositionMs).isEqualTo(0);

    // 2. S1: Content to Post-roll
    oldPosition = oldPositions.get(1);
    newPosition = newPositions.get(1);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(0);
    assertThat(oldPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(oldPosition.positionMs).isEqualTo(724);
    assertThat(oldPosition.contentPositionMs).isEqualTo(724);
    assertThat(newPosition.mediaItemIndex).isEqualTo(0);
    assertThat(newPosition.adGroupIndex).isEqualTo(1);
    assertThat(newPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(newPosition.positionMs).isEqualTo(0);
    assertThat(newPosition.contentPositionMs).isEqualTo(724);

    // 3. S1: Post-roll to Content End
    oldPosition = oldPositions.get(2);
    newPosition = newPositions.get(2);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(0);
    assertThat(oldPosition.adGroupIndex).isEqualTo(1);
    assertThat(oldPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(oldPosition.positionMs).isEqualTo(100);
    assertThat(oldPosition.contentPositionMs).isEqualTo(724);
    assertThat(newPosition.mediaItemIndex).isEqualTo(0);
    assertThat(newPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(newPosition.positionMs).isEqualTo(723);
    assertThat(newPosition.contentPositionMs).isEqualTo(723);

    // 4. S1 to S2 pre-roll
    oldPosition = oldPositions.get(3);
    newPosition = newPositions.get(3);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(0);
    assertThat(oldPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(oldPosition.positionMs).isEqualTo(724);
    assertThat(oldPosition.contentPositionMs).isEqualTo(724);
    assertThat(newPosition.mediaItemIndex).isEqualTo(1);
    assertThat(newPosition.adGroupIndex).isEqualTo(0);
    assertThat(newPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(newPosition.positionMs).isEqualTo(0);
    assertThat(newPosition.contentPositionMs).isEqualTo(0);

    // 5. S2: Pre-roll to Content
    oldPosition = oldPositions.get(4);
    newPosition = newPositions.get(4);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(1);
    assertThat(oldPosition.adGroupIndex).isEqualTo(0);
    assertThat(oldPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(oldPosition.positionMs).isEqualTo(200);
    assertThat(oldPosition.contentPositionMs).isEqualTo(0);
    assertThat(newPosition.mediaItemIndex).isEqualTo(1);
    assertThat(newPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(newPosition.positionMs).isEqualTo(0);
    assertThat(newPosition.contentPositionMs).isEqualTo(0);

    // 6. S2: Content to Post-roll
    oldPosition = oldPositions.get(5);
    newPosition = newPositions.get(5);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(1);
    assertThat(oldPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(oldPosition.positionMs).isEqualTo(724);
    assertThat(oldPosition.contentPositionMs).isEqualTo(724);
    assertThat(newPosition.mediaItemIndex).isEqualTo(1);
    assertThat(newPosition.adGroupIndex).isEqualTo(1);
    assertThat(newPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(newPosition.positionMs).isEqualTo(0);
    assertThat(newPosition.contentPositionMs).isEqualTo(724);

    // 7. S2: Post-roll to Content End
    oldPosition = oldPositions.get(6);
    newPosition = newPositions.get(6);
    assertThat(oldPosition.mediaItemIndex).isEqualTo(1);
    assertThat(oldPosition.adGroupIndex).isEqualTo(1);
    assertThat(oldPosition.adIndexInAdGroup).isEqualTo(0);
    assertThat(oldPosition.positionMs).isEqualTo(100);
    assertThat(oldPosition.contentPositionMs).isEqualTo(724);
    assertThat(newPosition.mediaItemIndex).isEqualTo(1);
    assertThat(newPosition.adGroupIndex).isEqualTo(C.INDEX_UNSET);
    assertThat(newPosition.positionMs).isEqualTo(723);
    assertThat(newPosition.contentPositionMs).isEqualTo(723);
  }

  @Test
  public void requestSampleAvailableNotification_emptyChild_notifiesOnWrite() throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    FakeMediaPeriod childMediaPeriod =
        createFakeChildMediaPeriod(
            trackGroup,
            allocator,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)),
            /* bufferedPositionUs= */ C.TIME_UNSET);
    Pair<ServerSideAdInsertionMediaSource, MediaPeriod> sourceAndAdPeriod =
        preparePrerollAdPeriod(childMediaPeriod, allocator);
    SampleStream[] streams =
        selectSingleTrack(sourceAndAdPeriod.second, trackGroup, /* positionUs= */ 0);
    SampleStream.Listener listener = mock(SampleStream.Listener.class);

    boolean registered = streams[0].requestSampleAvailableNotification(listener);
    boolean unusedContinue =
        sourceAndAdPeriod.second.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    sourceAndAdPeriod.first.releasePeriod(sourceAndAdPeriod.second);

    assertThat(registered).isTrue();
    verify(listener).onSampleAvailable();
  }

  @Test
  public void requestSampleAvailableNotification_bufferedPastEnd_returnsFalse() throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    FakeMediaPeriod childMediaPeriod =
        createFakeChildMediaPeriod(
            trackGroup, allocator, ImmutableList.of(), /* bufferedPositionUs= */ 1_000_000L);
    Pair<ServerSideAdInsertionMediaSource, MediaPeriod> sourceAndAdPeriod =
        preparePrerollAdPeriod(childMediaPeriod, allocator);
    SampleStream[] streams =
        selectSingleTrack(sourceAndAdPeriod.second, trackGroup, /* positionUs= */ 0);

    boolean registered = streams[0].requestSampleAvailableNotification(() -> {});
    sourceAndAdPeriod.first.releasePeriod(sourceAndAdPeriod.second);

    assertThat(registered).isFalse();
  }

  @Test
  public void requestSampleAvailableNotification_bufferedPastEnd_clearsPendingListener()
      throws Exception {
    TrackGroup trackGroup = new TrackGroup(new Format.Builder().build());
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024);
    AtomicLong bufferedPositionUs = new AtomicLong(0);
    FakeMediaPeriod childMediaPeriod =
        createFakeChildMediaPeriod(
            trackGroup,
            allocator,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)),
            bufferedPositionUs::get);
    Pair<ServerSideAdInsertionMediaSource, MediaPeriod> sourceAndAdPeriod =
        preparePrerollAdPeriod(childMediaPeriod, allocator);
    SampleStream[] streams =
        selectSingleTrack(sourceAndAdPeriod.second, trackGroup, /* positionUs= */ 0);
    SampleStream.Listener firstListener = mock(SampleStream.Listener.class);
    boolean firstRegistered = streams[0].requestSampleAvailableNotification(firstListener);
    bufferedPositionUs.set(1_000_000L);

    boolean secondRegistered = streams[0].requestSampleAvailableNotification(() -> {});
    boolean unusedContinue =
        sourceAndAdPeriod.second.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    sourceAndAdPeriod.first.releasePeriod(sourceAndAdPeriod.second);

    assertThat(firstRegistered).isTrue();
    assertThat(secondRegistered).isFalse();
    verify(firstListener, never()).onSampleAvailable();
  }

  private static FakeMediaPeriod createFakeChildMediaPeriod(
      TrackGroup trackGroup,
      Allocator allocator,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems,
      long bufferedPositionUs) {
    return createFakeChildMediaPeriod(
        trackGroup, allocator, sampleStreamItems, () -> bufferedPositionUs);
  }

  private static FakeMediaPeriod createFakeChildMediaPeriod(
      TrackGroup trackGroup,
      Allocator allocator,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems,
      LongSupplier bufferedPositionUsSupplier) {
    return new FakeMediaPeriod(
        new TrackGroupArray(trackGroup),
        allocator,
        /* trackDataFactory= */ (format, mediaPeriodId) -> sampleStreamItems,
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(
                /* windowIndex= */ 0, new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        /* deferOnPrepared= */ false) {
      @Override
      public long getBufferedPositionUs() {
        long bufferedPositionUs = bufferedPositionUsSupplier.getAsLong();
        return bufferedPositionUs != C.TIME_UNSET
            ? bufferedPositionUs
            : super.getBufferedPositionUs();
      }
    };
  }

  private static Pair<ServerSideAdInsertionMediaSource, MediaPeriod> preparePrerollAdPeriod(
      MediaPeriod childMediaPeriod, Allocator allocator) throws Exception {
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(1_000_000L)
                .setWindowPositionInFirstPeriodUs(0L)
                .build());
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    ServerSideAdInsertionMediaSource mediaSource =
        prepareSourceWithChildPeriod(
            timeline,
            periodUid,
            createAdPlaybackStateWithPrerollAndMidroll(/* adsId= */ new Object()),
            childMediaPeriod);
    MediaPeriod adPeriod =
        mediaSource.createPeriod(
            new MediaSource.MediaPeriodId(
                periodUid,
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                /* windowSequenceNumber= */ 0),
            allocator,
            /* startPositionUs= */ 0);
    prepareMediaPeriod(adPeriod, /* positionUs= */ 0);
    return Pair.create(mediaSource, adPeriod);
  }

  private static ServerSideAdInsertionMediaSource prepareSourceWithChildPeriod(
      Timeline timeline,
      Object periodUid,
      AdPlaybackState adPlaybackState,
      MediaPeriod childMediaPeriod)
      throws Exception {
    FakeMediaSource childMediaSource =
        new FakeMediaSource(timeline) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            return childMediaPeriod;
          }
        };
    ServerSideAdInsertionMediaSource mediaSource =
        new ServerSideAdInsertionMediaSource(childMediaSource, /* adPlaybackStateUpdater= */ null);
    mediaSource.setAdPlaybackStates(ImmutableMap.of(periodUid, adPlaybackState), timeline);
    AtomicBoolean sourcePrepared = new AtomicBoolean();
    mediaSource.prepareSource(
        (source, newTimeline) -> sourcePrepared.set(true), PlayerId.UNSET, BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(sourcePrepared::get);
    return mediaSource;
  }

  private static final class DiscontinuitySkippingCapturingAudioSink extends CapturingAudioSink {
    /** Creates the capturing audio sink that skips dumping discontinuity events. */
    public static DiscontinuitySkippingCapturingAudioSink create() {
      InterceptingBufferSink interceptingBufferSink = new InterceptingBufferSink();
      DiscontinuitySkippingCapturingAudioSink capturingAudioSink =
          new DiscontinuitySkippingCapturingAudioSink(
              new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
                  .setAudioProcessorChain(
                      new DefaultAudioSink.DefaultAudioProcessorChain(
                          new TeeAudioProcessor(interceptingBufferSink)))
                  .build());
      interceptingBufferSink.setCapturingAudioSink(capturingAudioSink);
      return capturingAudioSink;
    }

    private DiscontinuitySkippingCapturingAudioSink(AudioSink sink) {
      super(sink, /* shouldCaptureIndividualBuffers= */ true);
    }

    @Override
    public void handleDiscontinuity() {
      getDelegateAudioSink().handleDiscontinuity();
    }
  }
}
