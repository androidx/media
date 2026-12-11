/*
 * Copyright (C) 2020 The Android Open Source Project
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
package androidx.media3.exoplayer.dash;

import static androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy.DEFAULT_LOCATION_EXCLUSION_MS;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import android.net.Uri;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.dash.manifest.BaseUrl;
import androidx.media3.exoplayer.dash.manifest.DashManifest;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleQueue;
import androidx.media3.exoplayer.source.chunk.BaseMediaChunk;
import androidx.media3.exoplayer.source.chunk.BaseMediaChunkOutput;
import androidx.media3.exoplayer.source.chunk.BundledChunkExtractor;
import androidx.media3.exoplayer.source.chunk.Chunk;
import androidx.media3.exoplayer.source.chunk.ChunkHolder;
import androidx.media3.exoplayer.source.chunk.MediaChunk;
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator;
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.CmcdConfiguration;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoaderErrorThrower;
import androidx.media3.test.utils.FakeDataSet;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ImmutableMap;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.shadows.ShadowSystemClock;

/** Unit test for {@link DefaultDashChunkSource}. */
@RunWith(AndroidJUnit4.class)
public class DefaultDashChunkSourceTest {

  private static final String SAMPLE_MPD_LIVE_WITH_OFFSET_INSIDE_WINDOW =
      "media/mpd/sample_mpd_live_with_offset_inside_window";
  private static final String SAMPLE_MPD_VOD = "media/mpd/sample_mpd_vod";
  private static final String SAMPLE_MPD_VOD_LOCATION_FALLBACK =
      "media/mpd/sample_mpd_vod_location_fallback";
  private static final String SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK =
      "media/mpd/sample_mpd_vod_location_and_track_fallback";

  @Test
  public void getNextChunk_forLowLatencyManifest_setsCorrectMayNotLoadAtFullNetworkSpeedFlag()
      throws Exception {
    long nowMs = 2_000_000_000_000L;
    SystemClock.setCurrentTimeMillis(nowMs);
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_LIVE_WITH_OFFSET_INSIDE_WINDOW));
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(new Format.Builder().build()), /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);

    long nowInPeriodUs = Util.msToUs(nowMs - manifest.availabilityStartTimeMs);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder()
            .setPlaybackPositionUs(nowInPeriodUs - 5 * C.MICROS_PER_SECOND)
            .build(),
        /* loadPositionUs= */ nowInPeriodUs - 5 * C.MICROS_PER_SECOND,
        /* queue= */ ImmutableList.of(),
        output);
    assertThat(output.chunk.dataSpec.flags & DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED)
        .isEqualTo(0);

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(nowInPeriodUs).build(),
        /* loadPositionUs= */ nowInPeriodUs,
        /* queue= */ ImmutableList.of(),
        output);
    assertThat(output.chunk.dataSpec.flags & DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED)
        .isNotEqualTo(0);
  }

  @Test
  public void getNextChunk_forVodManifest_doesNotSetMayNotLoadAtFullNetworkSpeedFlag()
      throws Exception {
    long nowMs = 2_000_000_000_000L;
    SystemClock.setCurrentTimeMillis(nowMs);
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(), SAMPLE_MPD_VOD));
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(new Format.Builder().build()), /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);

    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.flags & DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED)
        .isEqualTo(0);
  }

  @Test
  public void getNextChunk_lowLatencyTimelineCompleted_omitsNotFullSpeedFlag() throws Exception {
    DashManifest manifest =
        createTimelineManifest(
            /* dynamic= */ true,
            /* availabilityTimeOffset= */ "2",
            /* segmentDurationUs= */ 2_000_000,
            /* segmentCount= */ 3);
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 4_000);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(2_000_000).build(),
        /* loadPositionUs= */ 2_000_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isFalse();
  }

  @Test
  public void getNextChunk_lowLatencyTimelineIncomplete_setsNotFullSpeedFlag() throws Exception {
    DashManifest manifest =
        createTimelineManifest(
            /* dynamic= */ true,
            /* availabilityTimeOffset= */ "2",
            /* segmentDurationUs= */ 2_000_000,
            /* segmentCount= */ 3);
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 3_999);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(2_000_000).build(),
        /* loadPositionUs= */ 2_000_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isTrue();
  }

  @Test
  public void getNextChunk_timelineWithoutOffset_omitsNotFullSpeedFlag() throws Exception {
    DashManifest manifest =
        createTimelineManifest(
            /* dynamic= */ true,
            /* availabilityTimeOffset= */ null,
            /* segmentDurationUs= */ 2_000_000,
            /* segmentCount= */ 3);
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 5_000);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(4_500_000).build(),
        /* loadPositionUs= */ 4_500_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isFalse();
  }

  @Test
  public void getNextChunk_timelineWithInfOffset_omitsNotFullSpeedFlag() throws Exception {
    DashManifest manifest =
        createTimelineManifest(
            /* dynamic= */ true,
            /* availabilityTimeOffset= */ "INF",
            /* segmentDurationUs= */ 2_000_000,
            /* segmentCount= */ 3);
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 5_000);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(4_500_000).build(),
        /* loadPositionUs= */ 4_500_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isFalse();
  }

  @Test
  public void getNextChunk_staticTimelineWithOffset_omitsNotFullSpeedFlag() throws Exception {
    DashManifest manifest =
        createTimelineManifest(
            /* dynamic= */ false,
            /* availabilityTimeOffset= */ "2",
            /* segmentDurationUs= */ 2_000_000,
            /* segmentCount= */ 3);
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 1_000);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(4_500_000).build(),
        /* loadPositionUs= */ 4_500_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isFalse();
  }

  @Test
  public void getNextChunk_lowLatencySegmentList_setsNotFullSpeedFlag() throws Exception {
    String mpdXml =
        "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"dynamic\""
            + " availabilityStartTime=\"2020-01-01T00:00:00Z\" minimumUpdatePeriod=\"PT4M\""
            + " timeShiftBufferDepth=\"PT6S\">\n"
            + "  <Period start=\"PT0S\">\n"
            + "    <AdaptationSet contentType=\"video\">\n"
            + "      <Representation id=\"0\" mimeType=\"video/mp4\">\n"
            + "        <SegmentList timescale=\"1000000\" duration=\"2000000\""
            + " availabilityTimeOffset=\"2\">\n"
            + "          <SegmentURL media=\"seg-1.mp4\"/>\n"
            + "          <SegmentURL media=\"seg-2.mp4\"/>\n"
            + "          <SegmentURL media=\"seg-3.mp4\"/>\n"
            + "        </SegmentList>\n"
            + "      </Representation>\n"
            + "    </AdaptationSet>\n"
            + "  </Period>\n"
            + "</MPD>";
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                new ByteArrayInputStream(mpdXml.getBytes(UTF_8)));
    SystemClock.setCurrentTimeMillis(manifest.availabilityStartTimeMs + 5_000);
    DefaultDashChunkSource chunkSource = createSingleTrackChunkSource(manifest);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(4_500_000).build(),
        /* loadPositionUs= */ 4_500_000,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.isFlagSet(DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED))
        .isTrue();
  }

  @Test
  public void getNextChunk_onChunkLoadErrorLocationExclusionEnabled_correctFallbackBehavior()
      throws Exception {
    DefaultLoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              FallbackOptions fallbackOptions, LoadErrorInfo loadErrorInfo) {
            return new FallbackSelection(FALLBACK_TYPE_LOCATION, DEFAULT_LOCATION_EXCLUSION_MS);
          }
        };
    List<Chunk> chunks = new ArrayList<>();
    DashChunkSource chunkSource =
        createDashChunkSource(/* numberOfTracks= */ 1, /* cmcdConfiguration= */ null);
    ChunkHolder output = new ChunkHolder();

    boolean requestReplacementChunk = true;
    while (requestReplacementChunk) {
      chunkSource.getNextChunk(
          new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
          /* loadPositionUs= */ 0,
          /* queue= */ ImmutableList.of(),
          output);
      chunks.add(output.chunk);
      requestReplacementChunk =
          chunkSource.onChunkLoadError(
              checkNotNull(output.chunk),
              /* cancelable= */ true,
              createFakeLoadErrorInfo(
                  output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
              loadErrorHandlingPolicy);
    }

    assertThat(chunks.stream().map(chunk -> chunk.dataSpec.uri.toString()))
        .containsExactly(
            "http://video.com/baseUrl/a/video/video_0_1300000.m4s",
            "http://video.com/baseUrl/b/video/video_0_1300000.m4s",
            "http://video.com/baseUrl/d/video/video_0_1300000.m4s")
        .inOrder();

    // Assert expiration of exclusions.
    ShadowSystemClock.advanceBy(Duration.ofMillis(DEFAULT_LOCATION_EXCLUSION_MS));
    chunkSource.onChunkLoadError(
        checkNotNull(output.chunk),
        /* cancelable= */ true,
        createFakeLoadErrorInfo(
            output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
        loadErrorHandlingPolicy);
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    assertThat(output.chunk.dataSpec.uri.toString())
        .isEqualTo("http://video.com/baseUrl/a/video/video_0_1300000.m4s");
  }

  @Test
  public void getNextChunk_onChunkLoadErrorTrackExclusionEnabled_correctFallbackBehavior()
      throws Exception {
    DefaultLoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              FallbackOptions fallbackOptions, LoadErrorInfo loadErrorInfo) {
            // Exclude tracks only.
            return new FallbackSelection(
                FALLBACK_TYPE_TRACK, DefaultLoadErrorHandlingPolicy.DEFAULT_TRACK_EXCLUSION_MS);
          }
        };
    DashChunkSource chunkSource =
        createDashChunkSource(/* numberOfTracks= */ 4, /* cmcdConfiguration= */ null);
    ChunkHolder output = new ChunkHolder();
    List<Chunk> chunks = new ArrayList<>();
    boolean requestReplacementChunk = true;
    while (requestReplacementChunk) {
      chunkSource.getNextChunk(
          new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
          /* loadPositionUs= */ 0,
          /* queue= */ ImmutableList.of(),
          output);
      chunks.add(output.chunk);
      requestReplacementChunk =
          chunkSource.onChunkLoadError(
              checkNotNull(output.chunk),
              /* cancelable= */ true,
              createFakeLoadErrorInfo(
                  output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
              loadErrorHandlingPolicy);
    }
    assertThat(chunks.stream().map(chunk -> chunk.dataSpec.uri.toString()))
        .containsExactly(
            "http://video.com/baseUrl/a/video/video_0_700000.m4s",
            "http://video.com/baseUrl/a/video/video_0_452000.m4s",
            "http://video.com/baseUrl/a/video/video_0_250000.m4s",
            "http://video.com/baseUrl/a/video/video_0_1300000.m4s")
        .inOrder();
  }

  @Test
  public void getNextChunk_onChunkLoadErrorExclusionDisabled_neverRequestReplacementChunk()
      throws Exception {
    DefaultLoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public @Nullable FallbackSelection getFallbackSelectionFor(
              FallbackOptions fallbackOptions, LoadErrorInfo loadErrorInfo) {
            // Never exclude, neither tracks nor locations.
            return null;
          }
        };
    DashChunkSource chunkSource =
        createDashChunkSource(/* numberOfTracks= */ 2, /* cmcdConfiguration= */ null);
    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    boolean requestReplacementChunk =
        chunkSource.onChunkLoadError(
            checkNotNull(output.chunk),
            /* cancelable= */ true,
            createFakeLoadErrorInfo(
                output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
            loadErrorHandlingPolicy);

    assertThat(requestReplacementChunk).isFalse();
  }

  @Test
  public void getNextChunk_chunkSourceWithDefaultCmcdConfiguration_setsCmcdHttpRequestHeaders()
      throws Exception {
    CmcdConfiguration.Factory cmcdConfigurationFactory = CmcdConfiguration.Factory.DEFAULT;
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    CmcdConfiguration cmcdConfiguration =
        cmcdConfigurationFactory.createCmcdConfiguration(mediaItem);
    DashChunkSource chunkSource = createDashChunkSource(/* numberOfTracks= */ 2, cmcdConfiguration);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1.0f).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders)
        .containsExactly(
            "CMCD-Object",
            "br=700,d=4000,ot=v,tb=1300",
            "CMCD-Request",
            "bl=0,dl=0,mtp=1000,nor=\"..%2Fvideo_4000_700000.m4s\",nrr=\"0-\",su",
            "CMCD-Session",
            "cid=\"mediaId\",sf=d,sid=\"" + cmcdConfiguration.sessionId + "\",st=v");

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(3_000_000).setPlaybackSpeed(1.25f).build(),
        /* loadPositionUs= */ 4_000_000,
        /* queue= */ ImmutableList.of((MediaChunk) output.chunk),
        output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders)
        .containsExactly(
            "CMCD-Object",
            "br=700,d=4000,ot=v,tb=1300",
            "CMCD-Request",
            "bl=1000,dl=800,mtp=1000,nor=\"..%2Fvideo_8000_700000.m4s\",nrr=\"0-\"",
            "CMCD-Session",
            "cid=\"mediaId\",pr=1.25,sf=d,sid=\"" + cmcdConfiguration.sessionId + "\",st=v");

    // Playing mid-chunk, where loadPositionUs is less than playbackPositionUs
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(5_000_000).setPlaybackSpeed(1.25f).build(),
        /* loadPositionUs= */ 4_000_000,
        /* queue= */ ImmutableList.of((MediaChunk) output.chunk),
        output);

    // buffer length is set to 0 when bufferedDurationUs is negative
    assertThat(output.chunk.dataSpec.httpRequestHeaders)
        .containsExactly(
            "CMCD-Object",
            "br=700,d=4000,ot=v,tb=1300",
            "CMCD-Request",
            "bl=0,dl=0,mtp=1000,nor=\"..%2Fvideo_12000_700000.m4s\",nrr=\"0-\"",
            "CMCD-Session",
            "cid=\"mediaId\",pr=1.25,sf=d,sid=\"" + cmcdConfiguration.sessionId + "\",st=v");
  }

  @Test
  public void getNextChunk_chunkSourceWithDefaultCmcdConfiguration_setsCorrectBufferStarvationKey()
      throws Exception {
    CmcdConfiguration.Factory cmcdConfigurationFactory = CmcdConfiguration.Factory.DEFAULT;
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    CmcdConfiguration cmcdConfiguration =
        cmcdConfigurationFactory.createCmcdConfiguration(mediaItem);
    DashChunkSource chunkSource = createDashChunkSource(/* numberOfTracks= */ 2, cmcdConfiguration);
    ChunkHolder output = new ChunkHolder();
    LoadingInfo loadingInfo =
        new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1.0f).build();

    chunkSource.getNextChunk(
        loadingInfo, /* loadPositionUs= */ 0, /* queue= */ ImmutableList.of(), output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders).doesNotContainKey("CMCD-Status");

    loadingInfo =
        loadingInfo
            .buildUpon()
            .setPlaybackPositionUs(2_000_000)
            .setLastRebufferRealtimeMs(SystemClock.elapsedRealtime())
            .build();
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));

    chunkSource.getNextChunk(
        loadingInfo, /* loadPositionUs= */ 4_000_000, /* queue= */ ImmutableList.of(), output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders).containsEntry("CMCD-Status", "bs");

    loadingInfo = loadingInfo.buildUpon().setPlaybackPositionUs(6_000_000).build();
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));

    chunkSource.getNextChunk(
        loadingInfo, /* loadPositionUs= */ 8_000_000, /* queue= */ ImmutableList.of(), output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders).doesNotContainKey("CMCD-Status");
  }

  @Test
  public void getNextChunk_chunkSourceWithCustomCmcdConfiguration_setsCmcdHttpRequestHeaders()
      throws Exception {
    CmcdConfiguration.Factory cmcdConfigurationFactory =
        mediaItem -> {
          CmcdConfiguration.RequestConfig cmcdRequestConfig =
              new CmcdConfiguration.RequestConfig() {
                @Override
                public boolean isKeyAllowed(String key) {
                  return !key.equals(CmcdConfiguration.KEY_SESSION_ID);
                }

                @Override
                public int getRequestedMaximumThroughputKbps(int throughputKbps) {
                  return 5 * throughputKbps;
                }
              };

          return new CmcdConfiguration(
              /* sessionId= */ "sessionId",
              /* contentId= */ mediaItem.mediaId + "contentIdSuffix",
              cmcdRequestConfig);
        };
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    CmcdConfiguration cmcdConfiguration =
        cmcdConfigurationFactory.createCmcdConfiguration(mediaItem);
    DashChunkSource chunkSource = createDashChunkSource(/* numberOfTracks= */ 2, cmcdConfiguration);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1.0f).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders)
        .containsExactly(
            "CMCD-Object",
            "br=700,d=4000,ot=v,tb=1300",
            "CMCD-Request",
            "bl=0,dl=0,mtp=1000,nor=\"..%2Fvideo_4000_700000.m4s\",nrr=\"0-\",su",
            "CMCD-Session",
            "cid=\"mediaIdcontentIdSuffix\",sf=d,st=v",
            "CMCD-Status",
            "rtp=3500");
  }

  @Test
  public void
      getNextChunk_chunkSourceWithCustomCmcdConfigurationAndCustomData_setsCmcdHttpRequestHeaders()
          throws Exception {
    CmcdConfiguration.Factory cmcdConfigurationFactory =
        mediaItem -> {
          CmcdConfiguration.RequestConfig cmcdRequestConfig =
              new CmcdConfiguration.RequestConfig() {
                @Override
                public ImmutableListMultimap<@CmcdConfiguration.HeaderKey String, String>
                    getCustomData() {
                  return new ImmutableListMultimap.Builder<
                          @CmcdConfiguration.HeaderKey String, String>()
                      .put(CmcdConfiguration.KEY_CMCD_OBJECT, "key-1=1")
                      .put(CmcdConfiguration.KEY_CMCD_REQUEST, "key-2=\"stringValue\"")
                      .put(CmcdConfiguration.KEY_CMCD_SESSION, "com.example-key3=3")
                      .put(CmcdConfiguration.KEY_CMCD_STATUS, "com.example.test-key4=5.0")
                      .build();
                }
              };

          return new CmcdConfiguration(
              /* sessionId= */ "sessionId", /* contentId= */ mediaItem.mediaId, cmcdRequestConfig);
        };
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    CmcdConfiguration cmcdConfiguration =
        cmcdConfigurationFactory.createCmcdConfiguration(mediaItem);
    DashChunkSource chunkSource = createDashChunkSource(/* numberOfTracks= */ 2, cmcdConfiguration);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1.0f).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk.dataSpec.httpRequestHeaders)
        .containsExactly(
            "CMCD-Object",
            "br=700,d=4000,key-1=1,ot=v,tb=1300",
            "CMCD-Request",
            "bl=0,dl=0,key-2=\"stringValue\",mtp=1000,nor=\"..%2Fvideo_4000_700000.m4s\",nrr=\"0-\",su",
            "CMCD-Session",
            "cid=\"mediaId\",com.example-key3=3,sf=d,sid=\""
                + cmcdConfiguration.sessionId
                + "\",st=v",
            "CMCD-Status",
            "com.example.test-key4=5.0");
  }

  @Test
  public void
      getNextChunk_chunkSourceWithCustomCmcdConfigurationAndCustomData_setsCmcdHttpQueryParameters()
          throws Exception {
    CmcdConfiguration.Factory cmcdConfigurationFactory =
        mediaItem -> {
          CmcdConfiguration.RequestConfig cmcdRequestConfig =
              new CmcdConfiguration.RequestConfig() {
                @Override
                public ImmutableListMultimap<@CmcdConfiguration.HeaderKey String, String>
                    getCustomData() {
                  return new ImmutableListMultimap.Builder<
                          @CmcdConfiguration.HeaderKey String, String>()
                      .put(CmcdConfiguration.KEY_CMCD_OBJECT, "com.example.test-key-1=1")
                      .put(CmcdConfiguration.KEY_CMCD_REQUEST, "key-2=\"stringValue\"")
                      .build();
                }
              };

          return new CmcdConfiguration(
              /* sessionId= */ "sessionId",
              /* contentId= */ mediaItem.mediaId,
              cmcdRequestConfig,
              CmcdConfiguration.MODE_QUERY_PARAMETER);
        };
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    CmcdConfiguration cmcdConfiguration =
        cmcdConfigurationFactory.createCmcdConfiguration(mediaItem);
    DashChunkSource chunkSource = createDashChunkSource(/* numberOfTracks= */ 2, cmcdConfiguration);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).setPlaybackSpeed(1.0f).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(
            output.chunk.dataSpec.uri.getQueryParameter(CmcdConfiguration.CMCD_QUERY_PARAMETER_KEY))
        .isEqualTo(
            "bl=0,br=700,cid=\"mediaId\",com.example.test-key-1=1,d=4000,dl=0,"
                + "key-2=\"stringValue\",mtp=1000,nor=\"..%2Fvideo_4000_700000.m4s\",nrr=\"0-\","
                + "ot=v,sf=d,sid=\"sessionId\",st=v,su,tb=1300");
  }

  @Test
  public void
      getNextChunk_afterLastAvailableButBeforeEndOfLiveManifestWithKnownDuration_doesNotReturnEndOfStream()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    "media/mpd/sample_mpd_live_known_duration_not_ended"));
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(new Format.Builder().build()), /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();
    // Populate with last available media chunk
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    Chunk previousChunk = output.chunk;
    output.clear();

    // Request another chunk
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 4_000_000,
        /* queue= */ ImmutableList.of((MediaChunk) previousChunk),
        output);

    assertThat(output.endOfStream).isFalse();
    assertThat(output.chunk).isNull();
  }

  @Test
  public void getNextChunk_atEndOfLiveManifestWithKnownDuration_returnsEndOfStream()
      throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    "media/mpd/sample_mpd_live_known_duration_ended"));
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(new Format.Builder().build()), /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();
    // Populate with last media chunk
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 4_000_000,
        /* queue= */ ImmutableList.of(),
        output);
    Chunk previousChunk = output.chunk;
    output.clear();

    // Request next chunk
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 8_000_000,
        /* queue= */ ImmutableList.of((MediaChunk) previousChunk),
        output);

    assertThat(output.endOfStream).isTrue();
  }

  @Test
  public void getNextChunk_imageTrackWithPresentationTimeOffset_setsCorrectSampleOffsetUs()
      throws Exception {
    String mpdXml =
        "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\""
            + " profiles=\"urn:mpeg:dash:profile:isoff-live:2011\" minBufferTime=\"PT1.5S\""
            + " mediaPresentationDuration=\"PT10S\">\n"
            + "  <Period id=\"0\" start=\"PT0S\">\n"
            + "    <AdaptationSet contentType=\"image\" mimeType=\"image/jpeg\">\n"
            + "      <SegmentTemplate timescale=\"1000\" presentationTimeOffset=\"50000000\""
            + " media=\"https://example.com/thumb_$Time$.jpg\">\n"
            + "        <SegmentTimeline>\n"
            + "          <S t=\"50000000\" d=\"5000\" r=\"10\"/>\n"
            + "        </SegmentTimeline>\n"
            + "      </SegmentTemplate>\n"
            + "      <Representation id=\"0\" bandwidth=\"10000\" width=\"192\" height=\"108\"/>\n"
            + "    </AdaptationSet>\n"
            + "  </Period>\n"
            + "</MPD>";
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                new ByteArrayInputStream(mpdXml.getBytes(UTF_8)));
    FakeDataSet fakeDataSet =
        new FakeDataSet()
            .newData("https://example.com/thumb_50000000.jpg")
            .appendReadData(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})
            .endData();
    FakeDataSource fakeDataSource = new FakeDataSource(fakeDataSet);
    Format trackFormat = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(trackFormat), /* track= */ 0),
            C.TRACK_TYPE_IMAGE,
            fakeDataSource,
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    BaseMediaChunk mediaChunk = (BaseMediaChunk) output.chunk;
    SampleQueue sampleQueue =
        SampleQueue.createWithoutDrm(
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE));
    BaseMediaChunkOutput chunkOutput =
        new BaseMediaChunkOutput(new int[] {C.TRACK_TYPE_IMAGE}, new SampleQueue[] {sampleQueue});
    mediaChunk.init(chunkOutput);
    mediaChunk.load();

    assertThat(sampleQueue.getLargestQueuedTimestampUs()).isEqualTo(0);
  }

  @Test
  public void getNextChunk_correctlySetsLocationOnDataSpec() throws Exception {
    String mpdXml =
        "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\""
            + " profiles=\"urn:mpeg:dash:profile:isoff-live:2011\" minBufferTime=\"PT1.5S\""
            + " mediaPresentationDuration=\"PT10S\">\n"
            + "  <BaseURL serviceLocation=\"cdn_east\">https://example.com/video/</BaseURL>\n"
            + "  <Period id=\"0\" start=\"PT0S\">\n"
            + "    <AdaptationSet id=\"0\" contentType=\"video\">\n"
            + "      <Representation id=\"0\" bandwidth=\"10000\" width=\"192\" height=\"108\">\n"
            + "        <SegmentList duration=\"1000\">\n"
            + "          <Initialization sourceURL=\"init.mp4\"/>\n"
            + "          <SegmentURL media=\"seg-1.mp4\"/>\n"
            + "        </SegmentList>\n"
            + "      </Representation>\n"
            + "    </AdaptationSet>\n"
            + "  </Period>\n"
            + "</MPD>";
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                new ByteArrayInputStream(mpdXml.getBytes(UTF_8)));
    Format trackFormat = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(new TrackGroup(trackFormat), /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.dataSpec.location).isEqualTo("cdn_east");
  }

  @Test
  public void
      getNextChunk_withContentSteeringAndMultipleTrackFormatsEligible_getsChunkWithHighestSteeringPriority()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"d\", \"c\", \"b\", \"a\"]}";
    AtomicBoolean steeringPriorityUpdated = new AtomicBoolean();
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    DashContentSteeringTracker.Callback callback =
        serviceLocationPriority -> {
          baseUrlExclusionList.updateServiceLocationSteeringPriority(serviceLocationPriority);
          steeringPriorityUpdated.set(true);
        };
    DashContentSteeringTracker contentSteeringTracker =
        createDashContentSteeringTracker(manifest, steeringManifest, callback);
    contentSteeringTracker.start(
        Uri.parse("https://example.com/steering"),
        ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher());
    runMainLooperUntil(steeringPriorityUpdated::get);
    assertThat(contentSteeringTracker.getCurrentServiceLocationPriority())
        .containsExactly("d", "c", "b", "a")
        .inOrder();
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    // Sets a high bitrate estimate so that all track formats are eligible.
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .setInitialBitrateEstimate(10_000_000)
                    .build()));
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            contentSteeringTracker);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    ArgumentCaptor<MediaChunkIterator[]> iteratorsCaptor =
        ArgumentCaptor.forClass(MediaChunkIterator[].class);
    verify(adaptiveTrackSelection)
        .updateSelectedTrack(anyLong(), anyLong(), anyLong(), any(), iteratorsCaptor.capture());
    MediaChunkIterator[] iterators = iteratorsCaptor.getValue();
    assertThat(iterators).hasLength(2);
    int trackIndexForFormat0 = adaptiveTrackSelection.indexOf(format0);
    int trackIndexForFormat1 = adaptiveTrackSelection.indexOf(format1);
    // Format 0 has service location "c" whose steering priority is relatively the highest, which is
    // at index 1 in the global steering priority list ["d",
    // "c", "b", "a"].
    assertThat(iterators[trackIndexForFormat0].getLocationSteeringPriorityIndex()).isEqualTo(1);
    // Format 1 has service location "d" whose steering priority is relatively the highest, which is
    // at index 0 in the global steering priority list ["d",
    // "c", "b", "a"].
    assertThat(iterators[trackIndexForFormat1].getLocationSteeringPriorityIndex()).isEqualTo(0);
    // Verify output chunk is from preferred track 1 (format 1) and service location "d".
    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.trackFormat).isEqualTo(format1);
    assertThat(output.chunk.dataSpec.location).isEqualTo("d");
    assertThat(output.chunk.dataSpec.uri)
        .isEqualTo(Uri.parse("http://video.com/baseUrl/d/video_0_1300000.m4s"));

    contentSteeringTracker.release();
  }

  @Test
  public void
      getNextChunk_withContentSteeringAndMultipleTrackFormatsEligibleAndHaveSameSteeringPriority_getsChunkWithHighestTrackFormatPriority()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"b\", \"a\", \"c\", \"d\"]}";
    AtomicBoolean steeringPriorityUpdated = new AtomicBoolean();
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    DashContentSteeringTracker.Callback callback =
        serviceLocationPriority -> {
          baseUrlExclusionList.updateServiceLocationSteeringPriority(serviceLocationPriority);
          steeringPriorityUpdated.set(true);
        };
    DashContentSteeringTracker contentSteeringTracker =
        createDashContentSteeringTracker(manifest, steeringManifest, callback);
    contentSteeringTracker.start(
        Uri.parse("https://example.com/steering"),
        ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher());
    runMainLooperUntil(steeringPriorityUpdated::get);
    assertThat(contentSteeringTracker.getCurrentServiceLocationPriority())
        .containsExactly("b", "a", "c", "d")
        .inOrder();

    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    // Sets a high bitrate estimate so that all track formats are eligible.
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .setInitialBitrateEstimate(10_000_000)
                    .build()));
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            contentSteeringTracker);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    ArgumentCaptor<MediaChunkIterator[]> iteratorsCaptor =
        ArgumentCaptor.forClass(MediaChunkIterator[].class);
    verify(adaptiveTrackSelection)
        .updateSelectedTrack(anyLong(), anyLong(), anyLong(), any(), iteratorsCaptor.capture());
    MediaChunkIterator[] iterators = iteratorsCaptor.getValue();
    assertThat(iterators).hasLength(2);
    int trackIndexForFormat0 = adaptiveTrackSelection.indexOf(format0);
    int trackIndexForFormat1 = adaptiveTrackSelection.indexOf(format1);
    // Format 0 has service location "b" whose steering priority is relatively the highest, which is
    // at index 0 in the global steering priority list ["b",
    // "a", "c", "d"].
    assertThat(iterators[trackIndexForFormat0].getLocationSteeringPriorityIndex()).isEqualTo(0);
    // Format 1 has service location "b" whose steering priority is relatively the highest, which is
    // at index 0 in the global steering priority list ["b",
    // "a", "c", "d"].
    assertThat(iterators[trackIndexForFormat1].getLocationSteeringPriorityIndex()).isEqualTo(0);
    // Verify output chunk is from preferred track 1 (format 1) and service location "b". As
    // the two formats are both eligible and have the same steering priority, then the one with
    // higher track format priority (higher bitrate) is selected.
    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.trackFormat).isEqualTo(format1);
    assertThat(output.chunk.dataSpec.location).isEqualTo("b");
    assertThat(output.chunk.dataSpec.uri)
        .isEqualTo(Uri.parse("http://video.com/baseUrl/b/video_0_1300000.m4s"));

    contentSteeringTracker.release();
  }

  @Test
  public void
      getNextChunk_withContentSteeringAndOnlyOneEligibleTrackFormatWhoseSteeringPriorityIsNotTheHighest_getsChunkWithTheEligibleTrackFormat()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"d\", \"c\", \"b\", \"a\"]}";
    AtomicBoolean steeringPriorityUpdated = new AtomicBoolean();
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    DashContentSteeringTracker.Callback callback =
        serviceLocationPriority -> {
          baseUrlExclusionList.updateServiceLocationSteeringPriority(serviceLocationPriority);
          steeringPriorityUpdated.set(true);
        };
    DashContentSteeringTracker contentSteeringTracker =
        createDashContentSteeringTracker(manifest, steeringManifest, callback);
    contentSteeringTracker.start(
        Uri.parse("https://example.com/steering"),
        ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher());
    runMainLooperUntil(steeringPriorityUpdated::get);
    assertThat(contentSteeringTracker.getCurrentServiceLocationPriority())
        .containsExactly("d", "c", "b", "a")
        .inOrder();

    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    // Sets a bitrate estimate which makes only one of the track formats eligible.
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .setInitialBitrateEstimate(1_000_000)
                    .build()));
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            contentSteeringTracker);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    ArgumentCaptor<MediaChunkIterator[]> iteratorsCaptor =
        ArgumentCaptor.forClass(MediaChunkIterator[].class);
    verify(adaptiveTrackSelection)
        .updateSelectedTrack(anyLong(), anyLong(), anyLong(), any(), iteratorsCaptor.capture());
    MediaChunkIterator[] iterators = iteratorsCaptor.getValue();
    assertThat(iterators).hasLength(2);
    int trackIndexForFormat0 = adaptiveTrackSelection.indexOf(format0);
    int trackIndexForFormat1 = adaptiveTrackSelection.indexOf(format1);
    // Format 0 has service location "c" whose steering priority is relatively the highest, which is
    // at index 1 in the global steering priority list ["d",
    // "c", "b", "a"].
    assertThat(iterators[trackIndexForFormat0].getLocationSteeringPriorityIndex()).isEqualTo(1);
    // Format 1 has service location "d" whose steering priority is relatively the highest, which is
    // at index 0 in the global steering priority list ["d",
    // "c", "b", "a"].
    assertThat(iterators[trackIndexForFormat1].getLocationSteeringPriorityIndex()).isEqualTo(0);
    // Verify output chunk is from preferred track 0 (format 0) and service location "c".
    // Even format 1 has higher steering priority, its chunk is not selected because its track
    // format is not eligible.
    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.trackFormat).isEqualTo(format0);
    assertThat(output.chunk.dataSpec.location).isEqualTo("c");
    assertThat(output.chunk.dataSpec.uri)
        .isEqualTo(Uri.parse("http://video.com/baseUrl/c/video_0_500000.m4s"));

    contentSteeringTracker.release();
  }

  @Test
  public void
      getNextChunk_withoutContentSteeringAndMultipleTrackFormatsEligible_getsChunkWithHighestTrackFormatPriority()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    // Sets a high bitrate estimate so that all track formats are eligible.
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .setInitialBitrateEstimate(10_000_000)
                    .build()));
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    ArgumentCaptor<MediaChunkIterator[]> iteratorsCaptor =
        ArgumentCaptor.forClass(MediaChunkIterator[].class);
    verify(adaptiveTrackSelection)
        .updateSelectedTrack(anyLong(), anyLong(), anyLong(), any(), iteratorsCaptor.capture());
    MediaChunkIterator[] iterators = iteratorsCaptor.getValue();
    assertThat(iterators).hasLength(2);
    int trackIndexForFormat0 = adaptiveTrackSelection.indexOf(format0);
    int trackIndexForFormat1 = adaptiveTrackSelection.indexOf(format1);
    assertThat(iterators[trackIndexForFormat0].getLocationSteeringPriorityIndex())
        .isEqualTo(Integer.MAX_VALUE);
    assertThat(iterators[trackIndexForFormat1].getLocationSteeringPriorityIndex())
        .isEqualTo(Integer.MAX_VALUE);
    // Verify output chunk is from preferred track 1 (format 1) and service location "b". As
    // the two formats are both eligible, then the one with higher track format priority (higher
    // bitrate) is selected.
    // Within the track 1, the location "b" is selected because its BaseUrl.priority value is the
    // lowest.
    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.trackFormat).isEqualTo(format1);
    assertThat(output.chunk.dataSpec.location).isEqualTo("b");
    assertThat(output.chunk.dataSpec.uri)
        .isEqualTo(Uri.parse("http://video.com/baseUrl/b/video_0_1300000.m4s"));
  }

  @Test
  public void
      getNextChunk_withoutContentSteeringAndOnlyOneEligibleTrackFormat_getsChunkWithTheEligibleTrackFormat()
          throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    // Sets a bitrate estimate which makes only one of the track formats eligible.
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .setInitialBitrateEstimate(1_000_000)
                    .build()));
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();

    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);

    ArgumentCaptor<MediaChunkIterator[]> iteratorsCaptor =
        ArgumentCaptor.forClass(MediaChunkIterator[].class);
    verify(adaptiveTrackSelection)
        .updateSelectedTrack(anyLong(), anyLong(), anyLong(), any(), iteratorsCaptor.capture());
    MediaChunkIterator[] iterators = iteratorsCaptor.getValue();
    assertThat(iterators).hasLength(2);
    int trackIndexForFormat0 = adaptiveTrackSelection.indexOf(format0);
    int trackIndexForFormat1 = adaptiveTrackSelection.indexOf(format1);
    assertThat(iterators[trackIndexForFormat0].getLocationSteeringPriorityIndex())
        .isEqualTo(Integer.MAX_VALUE);
    assertThat(iterators[trackIndexForFormat1].getLocationSteeringPriorityIndex())
        .isEqualTo(Integer.MAX_VALUE);
    // Verify output chunk is from preferred track 0 (format 0) and service location "a".
    // Within track 0, the location "a" is selected because its BaseUrl.priority is the lowest.
    assertThat(output.chunk).isNotNull();
    assertThat(output.chunk.trackFormat).isEqualTo(format0);
    assertThat(output.chunk.dataSpec.location).isEqualTo("a");
    assertThat(output.chunk.dataSpec.uri)
        .isEqualTo(Uri.parse("http://video.com/baseUrl/a/video_0_500000.m4s"));
  }

  @Test
  public void updateManifest_representationWithZeroSegments_doesNotThrow() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    DashManifest emptyManifest =
        parser.parse(
            Uri.EMPTY,
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                "media/dash/empty-segment-timeline/sample.mpd"));
    DashManifest nonEmptyManifest =
        parser.parse(
            Uri.EMPTY,
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), "media/dash/multi-track/sample.mpd"));

    DefaultDashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            emptyManifest,
            new BaseUrlExclusionList(),
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            new FixedTrackSelection(
                new TrackGroup(
                    emptyManifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format),
                /* track= */ 0),
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);

    // Update from empty to non-empty manifest.
    chunkSource.updateManifest(nonEmptyManifest, /* newPeriodIndex= */ 0);
    chunkSource.maybeThrowError();

    // Update from non-empty to empty manifest.
    chunkSource.updateManifest(emptyManifest, /* newPeriodIndex= */ 0);
    chunkSource.maybeThrowError();
  }

  @Test
  public void onChunkLoadError_withoutContentSteering_locationFallbackFirstWhenAvailable()
      throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .build()));
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    // Before the chunk load error, there are 2 priority levels available.
    assertThat(baseUrlExclusionList.getPriorityCountAfterExclusion(baseUrls)).isEqualTo(2);
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    List<LoadErrorHandlingPolicy.FallbackOptions> capturedOptions = new ArrayList<>();
    LoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              LoadErrorHandlingPolicy.FallbackOptions fallbackOptions,
              LoadErrorInfo loadErrorInfo) {
            capturedOptions.add(fallbackOptions);
            return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
          }
        };

    chunkSource.onChunkLoadError(
        checkNotNull(output.chunk),
        /* cancelable= */ true,
        createFakeLoadErrorInfo(
            output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
        loadErrorHandlingPolicy);

    assertThat(capturedOptions).hasSize(1);
    LoadErrorHandlingPolicy.FallbackOptions options = capturedOptions.get(0);
    assertThat(options.locationSteeringActive).isFalse();
    assertThat(options.numberOfLocations).isEqualTo(2);
    assertThat(options.numberOfExcludedLocations).isEqualTo(0);
    assertThat(options.numberOfTracks).isEqualTo(2);
    assertThat(options.numberOfExcludedTracks).isEqualTo(0);
    // After the chunk load error, one priority level is excluded.
    assertThat(baseUrlExclusionList.getPriorityCountAfterExclusion(baseUrls)).isEqualTo(1);
    // No track fallback.
    verify(adaptiveTrackSelection, never()).excludeTrack(anyInt(), anyLong());
  }

  @Test
  public void onChunkLoadError_withoutContentSteering_trackFallbackIfLocationFallbackIsUnavailable()
      throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .build()));
    // Exclude priority 2 beforehand to make location fallback impossible for Track 0.
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    baseUrlExclusionList.exclude(baseUrls.get(1), DEFAULT_LOCATION_EXCLUSION_MS);
    assertThat(baseUrlExclusionList.getPriorityCountAfterExclusion(baseUrls)).isEqualTo(1);
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            /* contentSteeringTracker= */ null);
    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    List<LoadErrorHandlingPolicy.FallbackOptions> capturedOptions = new ArrayList<>();
    LoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              LoadErrorHandlingPolicy.FallbackOptions fallbackOptions,
              LoadErrorInfo loadErrorInfo) {
            capturedOptions.add(fallbackOptions);
            return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
          }
        };

    chunkSource.onChunkLoadError(
        checkNotNull(output.chunk),
        /* cancelable= */ true,
        createFakeLoadErrorInfo(
            output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
        loadErrorHandlingPolicy);

    assertThat(capturedOptions).hasSize(1);
    LoadErrorHandlingPolicy.FallbackOptions options = capturedOptions.get(0);
    assertThat(options.locationSteeringActive).isFalse();
    assertThat(options.numberOfLocations).isEqualTo(2);
    assertThat(options.numberOfExcludedLocations).isEqualTo(1);
    assertThat(options.numberOfTracks).isEqualTo(2);
    assertThat(options.numberOfExcludedTracks).isEqualTo(0);
    // After the chunk load error, no more priority level is excluded.
    assertThat(baseUrlExclusionList.getPriorityCountAfterExclusion(baseUrls)).isEqualTo(1);
    // One track is excluded.
    verify(adaptiveTrackSelection).excludeTrack(anyInt(), anyLong());
  }

  @Test
  public void onChunkLoadError_withContentSteering_trackFallbackFirstWhenAvailable()
      throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"b\", \"a\", \"c\", \"d\"]}";
    AtomicBoolean steeringPriorityUpdated = new AtomicBoolean();
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    DashContentSteeringTracker.Callback callback =
        serviceLocationPriority -> {
          baseUrlExclusionList.updateServiceLocationSteeringPriority(serviceLocationPriority);
          steeringPriorityUpdated.set(true);
        };
    DashContentSteeringTracker contentSteeringTracker =
        createDashContentSteeringTracker(manifest, steeringManifest, callback);
    contentSteeringTracker.start(
        Uri.parse("https://example.com/steering"),
        ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher());
    runMainLooperUntil(steeringPriorityUpdated::get);
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .build()));
    // Before the chunk load error, all 3 locations (a, b, and c) are available.
    assertThat(baseUrlExclusionList.getServiceLocationCountAfterExclusion(baseUrls)).isEqualTo(3);
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            contentSteeringTracker);
    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    List<LoadErrorHandlingPolicy.FallbackOptions> capturedOptions = new ArrayList<>();
    LoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              LoadErrorHandlingPolicy.FallbackOptions fallbackOptions,
              LoadErrorInfo loadErrorInfo) {
            capturedOptions.add(fallbackOptions);
            return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
          }
        };

    chunkSource.onChunkLoadError(
        checkNotNull(output.chunk),
        /* cancelable= */ true,
        createFakeLoadErrorInfo(
            output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
        loadErrorHandlingPolicy);

    assertThat(capturedOptions).hasSize(1);
    LoadErrorHandlingPolicy.FallbackOptions options = capturedOptions.get(0);
    assertThat(options.locationSteeringActive).isTrue();
    assertThat(options.numberOfLocations).isEqualTo(3);
    assertThat(options.numberOfExcludedLocations).isEqualTo(0);
    // Both Track 0 and Track 1 have current service location "b".
    assertThat(options.numberOfTracks).isEqualTo(2);
    assertThat(options.numberOfExcludedTracks).isEqualTo(0);
    // After the chunk load error, no location is excluded.
    assertThat(baseUrlExclusionList.getServiceLocationCountAfterExclusion(baseUrls)).isEqualTo(3);
    // One track is excluded.
    verify(adaptiveTrackSelection).excludeTrack(anyInt(), anyLong());

    contentSteeringTracker.release();
  }

  @Test
  public void onChunkLoadError_withContentSteering_locationFallbackIfTrackFallbackUnavailable()
      throws Exception {
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(),
                    SAMPLE_MPD_VOD_LOCATION_AND_TRACK_FALLBACK));
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"a\", \"b\", \"c\", \"d\"]}";
    AtomicBoolean steeringPriorityUpdated = new AtomicBoolean();
    BaseUrlExclusionList baseUrlExclusionList =
        new BaseUrlExclusionList(new Random(/* seed= */ 1234));
    DashContentSteeringTracker.Callback callback =
        serviceLocationPriority -> {
          baseUrlExclusionList.updateServiceLocationSteeringPriority(serviceLocationPriority);
          steeringPriorityUpdated.set(true);
        };
    DashContentSteeringTracker contentSteeringTracker =
        createDashContentSteeringTracker(manifest, steeringManifest, callback);
    contentSteeringTracker.start(
        Uri.parse("https://example.com/steering"),
        ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher());
    runMainLooperUntil(steeringPriorityUpdated::get);
    Format format0 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    Format format1 = manifest.getPeriod(0).adaptationSets.get(0).representations.get(1).format;
    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    AdaptiveTrackSelection adaptiveTrackSelection =
        spy(
            new AdaptiveTrackSelection(
                new TrackGroup(format0, format1),
                new int[] {0, 1},
                new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
                    .build()));
    // Before the chunk load error, all 3 locations (a, b, and c) are available.
    assertThat(baseUrlExclusionList.getServiceLocationCountAfterExclusion(baseUrls)).isEqualTo(3);
    DashChunkSource chunkSource =
        new DefaultDashChunkSource(
            new BundledChunkExtractor.Factory(),
            new LoaderErrorThrower.Placeholder(),
            manifest,
            baseUrlExclusionList,
            /* periodIndex= */ 0,
            /* adaptationSetIndices= */ new int[] {0},
            adaptiveTrackSelection,
            C.TRACK_TYPE_VIDEO,
            new FakeDataSource(),
            /* elapsedRealtimeOffsetMs= */ 0,
            /* maxSegmentsPerLoad= */ 1,
            /* enableEventMessageTrack= */ false,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* playerTrackEmsgHandler= */ null,
            PlayerId.UNSET,
            /* cmcdConfiguration= */ null,
            contentSteeringTracker);
    ChunkHolder output = new ChunkHolder();
    chunkSource.getNextChunk(
        new LoadingInfo.Builder().setPlaybackPositionUs(0).build(),
        /* loadPositionUs= */ 0,
        /* queue= */ ImmutableList.of(),
        output);
    List<LoadErrorHandlingPolicy.FallbackOptions> capturedOptions = new ArrayList<>();
    LoadErrorHandlingPolicy loadErrorHandlingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              LoadErrorHandlingPolicy.FallbackOptions fallbackOptions,
              LoadErrorInfo loadErrorInfo) {
            capturedOptions.add(fallbackOptions);
            return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo);
          }
        };

    chunkSource.onChunkLoadError(
        checkNotNull(output.chunk),
        /* cancelable= */ true,
        createFakeLoadErrorInfo(
            output.chunk.dataSpec, /* httpResponseCode= */ 404, /* errorCount= */ 1),
        loadErrorHandlingPolicy);

    assertThat(capturedOptions).hasSize(1);
    LoadErrorHandlingPolicy.FallbackOptions options = capturedOptions.get(0);
    assertThat(options.locationSteeringActive).isTrue();
    assertThat(options.numberOfLocations).isEqualTo(3);
    assertThat(options.numberOfExcludedLocations).isEqualTo(0);
    // Only Track 0 has current service location "a". Track 1 only has "b".
    assertThat(options.numberOfTracks).isEqualTo(1);
    assertThat(options.numberOfExcludedTracks).isEqualTo(0);
    // After the chunk load error, location "a" is excluded.
    assertThat(baseUrlExclusionList.getServiceLocationCountAfterExclusion(baseUrls)).isEqualTo(2);
    // No track is excluded.
    verify(adaptiveTrackSelection, never()).excludeTrack(anyInt(), anyLong());

    contentSteeringTracker.release();
  }

  private DashChunkSource createDashChunkSource(
      int numberOfTracks, @Nullable CmcdConfiguration cmcdConfiguration) throws IOException {
    return createDashChunkSource(
        numberOfTracks, cmcdConfiguration, /* contentSteeringTracker= */ null);
  }

  private DashChunkSource createDashChunkSource(
      int numberOfTracks,
      @Nullable CmcdConfiguration cmcdConfiguration,
      @Nullable DashContentSteeringTracker contentSteeringTracker)
      throws IOException {
    checkArgument(numberOfTracks < 6);
    DashManifest manifest =
        new DashManifestParser()
            .parse(
                Uri.parse("https://example.com/test.mpd"),
                TestUtil.getInputStream(
                    ApplicationProvider.getApplicationContext(), SAMPLE_MPD_VOD_LOCATION_FALLBACK));
    int[] adaptationSetIndices = new int[] {0};
    int[] selectedTracks = new int[numberOfTracks];
    Format[] formats = new Format[numberOfTracks];
    for (int i = 0; i < numberOfTracks; i++) {
      selectedTracks[i] = i;
      formats[i] =
          manifest
              .getPeriod(0)
              .adaptationSets
              .get(adaptationSetIndices[0])
              .representations
              .get(i)
              .format;
    }
    AdaptiveTrackSelection adaptiveTrackSelection =
        new AdaptiveTrackSelection(
            new TrackGroup(formats),
            selectedTracks,
            new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext()).build());
    return new DefaultDashChunkSource(
        new BundledChunkExtractor.Factory(),
        new LoaderErrorThrower.Placeholder(),
        manifest,
        new BaseUrlExclusionList(new Random(/* seed= */ 1234)),
        /* periodIndex= */ 0,
        /* adaptationSetIndices= */ adaptationSetIndices,
        adaptiveTrackSelection,
        C.TRACK_TYPE_VIDEO,
        new FakeDataSource(),
        /* elapsedRealtimeOffsetMs= */ 0,
        /* maxSegmentsPerLoad= */ 1,
        /* enableEventMessageTrack= */ false,
        /* closedCaptionFormats= */ ImmutableList.of(),
        /* playerTrackEmsgHandler= */ null,
        PlayerId.UNSET,
        cmcdConfiguration,
        contentSteeringTracker);
  }

  private LoadErrorHandlingPolicy.LoadErrorInfo createFakeLoadErrorInfo(
      DataSpec dataSpec, int httpResponseCode, int errorCount) {
    LoadEventInfo loadEventInfo =
        new LoadEventInfo.Builder(/* loadTaskId= */ 0, dataSpec, SystemClock.elapsedRealtime())
            .build();
    MediaLoadData mediaLoadData = new MediaLoadData(C.DATA_TYPE_MEDIA);
    HttpDataSource.InvalidResponseCodeException invalidResponseCodeException =
        new HttpDataSource.InvalidResponseCodeException(
            httpResponseCode,
            /* responseMessage= */ null,
            /* cause= */ null,
            ImmutableMap.of(),
            dataSpec,
            new byte[0]);
    return new LoadErrorHandlingPolicy.LoadErrorInfo(
        loadEventInfo, mediaLoadData, invalidResponseCodeException, errorCount);
  }

  private static DashContentSteeringTracker createDashContentSteeringTracker(
      DashManifest manifest,
      String steeringManifestJson,
      DashContentSteeringTracker.Callback callback) {
    FakeDataSet fakeDataSet =
        new FakeDataSet()
            .newDefaultData()
            .appendReadData(steeringManifestJson.getBytes(UTF_8))
            .endData();
    return new DashContentSteeringTracker(
        () -> new FakeDataSource(fakeDataSet),
        /* downloadExecutorSupplier= */ null,
        callback,
        /* mediaTransferListener= */ null,
        manifest);
  }

  private static DashManifest createTimelineManifest(
      boolean dynamic,
      @Nullable String availabilityTimeOffset,
      long segmentDurationUs,
      int segmentCount)
      throws IOException {
    checkArgument(segmentCount > 0);
    String totalDuration =
        Duration.ofMillis(Util.usToMs(segmentDurationUs * segmentCount)).toString();
    String mpdAttributes =
        dynamic
            ? "type=\"dynamic\" minimumUpdatePeriod=\"PT4M\" timeShiftBufferDepth=\""
                + totalDuration
                + "\""
            : "type=\"static\" mediaPresentationDuration=\"" + totalDuration + "\"";
    String offsetAttribute =
        availabilityTimeOffset == null
            ? ""
            : " availabilityTimeOffset=\"" + availabilityTimeOffset + "\"";
    String mpdXml =
        "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" "
            + mpdAttributes
            + " availabilityStartTime=\"2020-01-01T00:00:00Z\">\n"
            + "  <Period start=\"PT0S\">\n"
            + "    <AdaptationSet contentType=\"video\">\n"
            + "      <Representation id=\"0\" mimeType=\"video/mp4\">\n"
            + "        <SegmentTemplate timescale=\"1000000\""
            + offsetAttribute
            + " startNumber=\"1\" media=\"chunk-$Number%05d$.mp4\">\n"
            + "          <SegmentTimeline>\n"
            + "            <S t=\"0\" d=\""
            + segmentDurationUs
            + "\" r=\""
            + (segmentCount - 1)
            + "\"/>\n"
            + "          </SegmentTimeline>\n"
            + "        </SegmentTemplate>\n"
            + "      </Representation>\n"
            + "    </AdaptationSet>\n"
            + "  </Period>\n"
            + "</MPD>";
    return new DashManifestParser()
        .parse(
            Uri.parse("https://example.com/test.mpd"),
            new ByteArrayInputStream(mpdXml.getBytes(UTF_8)));
  }

  private static DefaultDashChunkSource createSingleTrackChunkSource(DashManifest manifest) {
    Format format = manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).format;
    return new DefaultDashChunkSource(
        new BundledChunkExtractor.Factory(),
        new LoaderErrorThrower.Placeholder(),
        manifest,
        new BaseUrlExclusionList(),
        /* periodIndex= */ 0,
        /* adaptationSetIndices= */ new int[] {0},
        new FixedTrackSelection(new TrackGroup(format), /* track= */ 0),
        C.TRACK_TYPE_VIDEO,
        new FakeDataSource(),
        /* elapsedRealtimeOffsetMs= */ 0,
        /* maxSegmentsPerLoad= */ 1,
        /* enableEventMessageTrack= */ false,
        /* closedCaptionFormats= */ ImmutableList.of(),
        /* playerTrackEmsgHandler= */ null,
        PlayerId.UNSET,
        /* cmcdConfiguration= */ null,
        /* contentSteeringTracker= */ null);
  }
}
