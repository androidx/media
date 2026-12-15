/*
 * Copyright (C) 2017 The Android Open Source Project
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

import static androidx.media3.common.util.Util.createHandlerForCurrentLooper;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.lang.Math.min;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.net.Uri;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaItem.LiveConfiguration;
import androidx.media3.common.ParserException;
import androidx.media3.common.StreamKey;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.dash.manifest.DashManifest;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import androidx.media3.exoplayer.util.ReleasableExecutor;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link DashMediaSource}. */
@RunWith(AndroidJUnit4.class)
public final class DashMediaSourceTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private MockWebServer mockWebServer;
  private int enqueueCounter;
  private int assertedRequestCounter;

  @Before
  public void setUp() {
    mockWebServer = new MockWebServer();
    enqueueCounter = 0;
    assertedRequestCounter = 0;
  }

  @After
  public void tearDown() throws IOException {
    assertThat(assertedRequestCounter).isEqualTo(enqueueCounter);
    mockWebServer.shutdown();
  }

  private static final String SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION =
      "media/mpd/sample_mpd_live_without_live_configuration";
  private static final String
      SAMPLE_MPD_LIVE_WITH_SUGGESTED_PRESENTATION_DELAY_2S_MIN_BUFFER_TIME_500MS =
          "media/mpd/sample_mpd_live_with_suggested_presentation_delay_2s_min_buffer_time_500ms";
  private static final String SAMPLE_MPD_LIVE_WITH_COMPLETE_SERVICE_DESCRIPTION =
      "media/mpd/sample_mpd_live_with_complete_service_description";
  private static final String SAMPLE_MPD_LIVE_WITH_OFFSET_INSIDE_WINDOW =
      "media/mpd/sample_mpd_live_with_offset_inside_window";
  private static final String SAMPLE_MPD_LIVE_WITH_TIME_SHIFT_BUFFER_16_SECS =
      "media/mpd/sample_mpd_live_with_time_shift_buffer_16_secs";
  private static final String SAMPLE_MPD_LIVE_WITH_TIME_SHIFT_BUFFER_60_SECS =
      "media/mpd/sample_mpd_live_with_time_shift_buffer_60_secs";
  private static final String SAMPLE_MPD_LIVE_WITH_OFFSET_TOO_SHORT =
      "media/mpd/sample_mpd_live_with_offset_too_short";
  private static final String SAMPLE_MPD_LIVE_WITH_OFFSET_TOO_LONG =
      "media/mpd/sample_mpd_live_with_offset_too_long";
  private static final String SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE =
      "media/mpd/sample_mpd_multiple_locations_relative";
  private static final String SAMPLE_MPD_UPDATED_NO_LOCATIONS =
      "media/mpd/sample_mpd_updated_no_locations";
  private static final String SAMPLE_MPD_DIFFERENT_REPRESENTATION_AVAILABILITIES =
      "media/mpd/sample_mpd_different_representation_availabilities";
  private static final String SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION =
      "media/mpd/sample_mpd_content_steering_with_default_service_location";
  private static final String SAMPLE_MPD_CONTENT_STEERING_WITHOUT_DEFAULT_SERVICE_LOCATION =
      "media/mpd/sample_mpd_content_steering_without_default_service_location";
  private static final String SAMPLE_MPD_VOD_WITH_PRODUCER_REFERENCE_TIME =
      "media/mpd/sample_mpd_vod_with_producer_reference_time";

  @Test
  public void iso8601ParserParse() throws IOException {
    DashMediaSource.Iso8601Parser parser = new DashMediaSource.Iso8601Parser();
    // UTC.
    assertParseStringToLong(1512381697000L, parser, "2017-12-04T10:01:37Z");
    assertParseStringToLong(1512381697000L, parser, "2017-12-04T10:01:37+00:00");
    assertParseStringToLong(1512381697000L, parser, "2017-12-04T10:01:37+0000");
    assertParseStringToLong(1512381697000L, parser, "2017-12-04T10:01:37+00");
    // Positive timezone offsets.
    assertParseStringToLong(1512381697000L - 4980000L, parser, "2017-12-04T10:01:37+01:23");
    assertParseStringToLong(1512381697000L - 4980000L, parser, "2017-12-04T10:01:37+0123");
    assertParseStringToLong(1512381697000L - 3600000L, parser, "2017-12-04T10:01:37+01");
    // Negative timezone offsets with minus character.
    assertParseStringToLong(1512381697000L + 4980000L, parser, "2017-12-04T10:01:37-01:23");
    assertParseStringToLong(1512381697000L + 4980000L, parser, "2017-12-04T10:01:37-0123");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37-01:00");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37-0100");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37-01");
    // Negative timezone offsets with hyphen character.
    assertParseStringToLong(1512381697000L + 4980000L, parser, "2017-12-04T10:01:37−01:23");
    assertParseStringToLong(1512381697000L + 4980000L, parser, "2017-12-04T10:01:37−0123");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37−01:00");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37−0100");
    assertParseStringToLong(1512381697000L + 3600000L, parser, "2017-12-04T10:01:37−01");
  }

  @Test
  public void iso8601ParserParseMissingTimezone() throws IOException {
    DashMediaSource.Iso8601Parser parser = new DashMediaSource.Iso8601Parser();
    try {
      assertParseStringToLong(0, parser, "2017-12-04T10:01:37");
      fail();
    } catch (ParserException e) {
      // Expected.
    }
  }

  @Test
  public void replaceManifestUri_doesNotChangeMediaItem() {
    DashMediaSource.Factory factory = new DashMediaSource.Factory(new FileDataSource.Factory());
    MediaItem mediaItem = MediaItem.fromUri("http://www.google.com");
    DashMediaSource mediaSource = factory.createMediaSource(mediaItem);

    mediaSource.replaceManifestUri(Uri.EMPTY);

    assertThat(mediaSource.getMediaItem()).isEqualTo(mediaItem);
  }

  @Test
  public void factorySetFallbackTargetLiveOffsetMs_withMediaLiveTargetOffsetMs_usesMediaOffset() {
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2L).build())
            .build();
    DashMediaSource.Factory factory =
        new DashMediaSource.Factory(new FileDataSource.Factory())
            .setFallbackTargetLiveOffsetMs(1234L);

    MediaItem dashMediaItem = factory.createMediaSource(mediaItem).getMediaItem();

    assertThat(dashMediaItem.liveConfiguration.targetOffsetMs).isEqualTo(2L);
  }

  @Test
  public void factorySetFallbackTargetLiveOffsetMs_doesNotChangeMediaItem() {
    DashMediaSource.Factory factory =
        new DashMediaSource.Factory(new FileDataSource.Factory())
            .setFallbackTargetLiveOffsetMs(2000L);

    MediaItem dashMediaItem =
        factory.createMediaSource(MediaItem.fromUri(Uri.EMPTY)).getMediaItem();

    assertThat(dashMediaItem.liveConfiguration.targetOffsetMs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void prepare_withoutLiveConfiguration_withoutMediaItemLiveConfiguration_usesUnitSpeed()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs)
        .isEqualTo(DashMediaSource.DEFAULT_FALLBACK_TARGET_LIVE_OFFSET_MS);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(0L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(1f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(1f);
  }

  @Test
  public void prepare_withoutLiveConfiguration_withOnlyMediaItemTargetOffset_usesUnitSpeed()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(
                        new LiveConfiguration.Builder().setTargetOffsetMs(10_000L).build())
                    .build());

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(10_000L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(0L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(1f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(1f);
  }

  @Test
  public void prepare_withoutLiveConfiguration_withMediaItemSpeedLimits_usesDefaultFallbackValues()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(
                        new LiveConfiguration.Builder().setMinPlaybackSpeed(0.95f).build())
                    .build());

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs)
        .isEqualTo(DashMediaSource.DEFAULT_FALLBACK_TARGET_LIVE_OFFSET_MS);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(0L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(0.95f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
  }

  @Test
  public void
      prepare_withoutLiveConfiguration_withoutMediaItemTargetOffset_usesDefinedFallbackTargetOffset()
          throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(
                        new LiveConfiguration.Builder().setMinPlaybackSpeed(0.95f).build())
                    .build());

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(1234L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(0L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(0.95f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
  }

  @Test
  public void prepare_withoutLiveConfiguration_withMediaItemLiveProperties_usesMediaItem()
      throws Exception {
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(876L)
                    .setMinPlaybackSpeed(23f)
                    .setMaxPlaybackSpeed(42f)
                    .setMinOffsetMs(500L)
                    .setMaxOffsetMs(20_000L)
                    .build())
            .build();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(mediaItem);

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration).isEqualTo(mediaItem.liveConfiguration);
  }

  @Test
  public void prepare_withSuggestedPresentationDelayAndMinBufferTime_usesManifestValue()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(() ->
                createSampleMpdDataSource(
                    SAMPLE_MPD_LIVE_WITH_SUGGESTED_PRESENTATION_DELAY_2S_MIN_BUFFER_TIME_500MS))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(
                        new LiveConfiguration.Builder().setMaxPlaybackSpeed(1.05f).build())
                    .build());

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(2_000L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(500L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(1.05f);
  }

  @Test
  public void
      prepare_withSuggestedPresentationDelayAndMinBufferTime_withMediaItemLiveProperties_usesMediaItem()
          throws Exception {
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(876L)
                    .setMinPlaybackSpeed(23f)
                    .setMaxPlaybackSpeed(42f)
                    .setMinOffsetMs(600L)
                    .setMaxOffsetMs(999L)
                    .build())
            .build();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(() ->
                createSampleMpdDataSource(
                    SAMPLE_MPD_LIVE_WITH_SUGGESTED_PRESENTATION_DELAY_2S_MIN_BUFFER_TIME_500MS))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(mediaItem);

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(876L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(600L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(999L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(23f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(42f);
  }

  @Test
  public void prepare_withCompleteServiceDescription_usesManifestValue() throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_COMPLETE_SERVICE_DESCRIPTION))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(4_000L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(2_000L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(6_000L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(0.96f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(1.04f);
  }

  @Test
  public void prepare_withCompleteServiceDescription_withMediaItemLiveProperties_usesMediaItem()
      throws Exception {
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(876L)
                    .setMinPlaybackSpeed(23f)
                    .setMaxPlaybackSpeed(42f)
                    .setMinOffsetMs(100L)
                    .setMaxOffsetMs(999L)
                    .build())
            .build();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_COMPLETE_SERVICE_DESCRIPTION))
            .setFallbackTargetLiveOffsetMs(1234L)
            .createMediaSource(mediaItem);

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.targetOffsetMs).isEqualTo(876L);
    assertThat(liveConfiguration.minOffsetMs).isEqualTo(100L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(999L);
    assertThat(liveConfiguration.minPlaybackSpeed).isEqualTo(23f);
    assertThat(liveConfiguration.maxPlaybackSpeed).isEqualTo(42f);
  }

  @Test
  public void
      prepare_withMinMaxOffsetOverridesOutsideOfLiveWindow_adjustsOverridesToBeWithinWindow()
          throws Exception {
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder()
                    .setMinOffsetMs(0L)
                    .setMaxOffsetMs(1_000_000_000L)
                    .build())
            .build();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(() ->
                createSampleMpdDataSource(
                    SAMPLE_MPD_LIVE_WITH_SUGGESTED_PRESENTATION_DELAY_2S_MIN_BUFFER_TIME_500MS))
            .createMediaSource(mediaItem);

    MediaItem.LiveConfiguration liveConfiguration =
        prepareAndWaitForTimelineRefresh(mediaSource).liveConfiguration;

    assertThat(liveConfiguration.minOffsetMs).isEqualTo(500L);
    assertThat(liveConfiguration.maxOffsetMs).isEqualTo(58_000L);
  }

  @Test
  public void prepare_targetLiveOffsetInWindow_manifestTargetOffsetAndAlignedWindowStartPosition()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_OFFSET_INSIDE_WINDOW))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    // Expect the target live offset as defined in the manifest.
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(3000);
    // Expect the default position at the first segment start before the live edge.
    assertThat(window.getDefaultPositionMs()).isEqualTo(2_000);
  }

  @Test
  public void prepare_targetLiveOffsetTooLong_correctedTargetOffsetAndAlignedWindowStartPosition()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_OFFSET_TOO_LONG))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    // Expect the default position at the first segment start below the minimum live start position.
    assertThat(window.getDefaultPositionMs()).isEqualTo(4_000);
    // Expect the target live offset reaching from now time to the minimum live start position.
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(9000);
  }

  @Test
  public void prepare_targetLiveOffsetTooShort_correctedTargetOffsetAndAlignedWindowStartPosition()
      throws Exception {
    // Load manifest with now time far behind the start of the window.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_OFFSET_TOO_SHORT))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    // Expect the default position at the start of the last segment.
    assertThat(window.getDefaultPositionMs()).isEqualTo(12_000);
    // Expect the target live offset reaching from now time to the end of the window.
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(60_000 - 16_000);
  }

  @Test
  public void prepare_targetLiveOffsetConstrainedByManifest_resetByRelease() throws Exception {
    LiveConfiguration mediaItemLiveConfiguration =
        new LiveConfiguration.Builder().setTargetOffsetMs(25_000L).build();
    AtomicBoolean hasCreatedFirstDataSource = new AtomicBoolean();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(() -> {
              if (!hasCreatedFirstDataSource.getAndSet(true)) {
                // Delivers a manifest with a window duration shorter than the declared offset.
                return createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_TIME_SHIFT_BUFFER_16_SECS);
              }
              // Delivers a manifest with a window duration larger than the declared offset.
              return createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_TIME_SHIFT_BUFFER_60_SECS);
            })
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(mediaItemLiveConfiguration)
                    .build());
    List<Window> capturedWindows = new ArrayList<>();
    MediaSource.MediaSourceCaller mediaSourceCaller =
        (source, timeline) ->
            capturedWindows.add(timeline.getWindow(/* windowIndex= */ 0, new Window()));

    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);

    runMainLooperUntil(() -> capturedWindows.size() == 1);
    // Assert that the offset defined by the media item was overridden.
    assertThat(capturedWindows.get(0).liveConfiguration.targetOffsetMs).isEqualTo(9_000L);

    mediaSource.releaseSource(mediaSourceCaller);
    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);

    runMainLooperUntil(() -> capturedWindows.size() == 2);
    assertThat(capturedWindows.get(1).liveConfiguration.targetOffsetMs).isEqualTo(25_000L);
  }

  @Test
  public void prepare_locationsUpdatedAndCurrentLocationKept_staysOnCurrentLocation()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    String manifestString =
        new String(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE),
            UTF_8);
    byte[] initialManifest = manifestString.getBytes(UTF_8);
    byte[] updatedManifest =
        manifestString
            .replace("location1/manifest.mpd", "../location1/manifest.mpd")
            .replace("location2/manifest.mpd", "../location3/manifest.mpd")
            .getBytes(UTF_8);
    // We expect that the DashMediaSource stays sticky on the working location (location1) when it
    // is still declared in the updated manifest.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/location1/manifest.mpd", "/location1/manifest.mpd"},
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(initialManifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 3);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_locationsUpdatedAndCurrentLocationRemoved_switchesToNewLocation()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    String manifestString =
        new String(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE),
            UTF_8);
    byte[] initialManifest = manifestString.getBytes(UTF_8);
    byte[] updatedManifest =
        manifestString
            .replace("location1/manifest.mpd", "../location3/manifest.mpd")
            .replace("location2/manifest.mpd", "../location4/manifest.mpd")
            .getBytes(UTF_8);
    // We expect that the DashMediaSource switches to the new location (location3) when the
    // currently active location (location1) is removed from the updated manifest.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/location1/manifest.mpd", "/location3/manifest.mpd"},
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(initialManifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 3);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_locationsUpdatedAndAllNewLocationsExcluded_switchesToExcludedLocation()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    String manifestString =
        new String(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE),
            UTF_8);
    byte[] initialManifest = manifestString.getBytes(UTF_8);
    // The updated manifest has only one location which is location1/manifest.mpd.
    // Since this updated manifest is loaded from location2/manifest.mpd, we must use the relative
    // path "../location1/manifest.mpd" to resolve it to /location1/manifest.mpd.
    byte[] updatedManifest =
        manifestString
            .replace("location1/manifest.mpd", "../location1/manifest.mpd")
            .replace("<Location serviceLocation=\"loc2\">location2/manifest.mpd</Location>", "")
            .getBytes(UTF_8);
    // We expect that the DashMediaSource switches to the new location (location1) when the
    // currently active location (location2) is removed from the updated manifest.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/location1/manifest.mpd",
              "/location2/manifest.mpd",
              "/location1/manifest.mpd"
            },
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(initialManifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 3);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_manifestUpdatedViaRedirectionWithoutLocationElements_staysOnRedirectedUri()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    byte[] updatedManifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_UPDATED_NO_LOCATIONS);
    // We expect that the DashMediaSource stays on the redirected URI if the manifest
    // contains no Location elements. And the redirected URI is the only location option that even
    // there is load error, the DashMediaSource has no way to fallback but remains retrying.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/location1/manifest.mpd",
              "/redirected-location/manifest.mpd",
              "/redirected-location/manifest.mpd",
              "/redirected-location/manifest.mpd"
            },
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse()
                .setResponseCode(302)
                .setHeader(
                    "Location", mockWebServer.url("/redirected-location/manifest.mpd").toString()),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 3);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_manifestUpdatedNotViaRedirectionAndNoLocationElements_staysOnOriginalUri()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    byte[] updatedManifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_UPDATED_NO_LOCATIONS);
    // We expect that the DashMediaSource stays on the original requested URI if the manifest
    // contains no Location elements. And the original URI is the only location option that even
    // there is load error, the DashMediaSource has no way to fallback but remains retrying.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/location1/manifest.mpd",
              "/location1/manifest.mpd",
              "/location1/manifest.mpd"
            },
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(updatedManifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 3);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_replaceManifestUriCalledDuringLoading_refreshesFromReplacedUriOnly()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    // We expect that when the manifest URI is explicitly replaced during an active load (before
    // loading completes), the completed load does not overwrite the manually set URI, and the
    // manually set URI is the only location option, that even there is load error, the
    // DashMediaSource has no way to fallback but remains retrying.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/replaced/manifest.mpd", "/replaced/manifest.mpd"},
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    // Call replaceManifestUri immediately after starting preparation (while load is active).
    mediaSource.replaceManifestUri(
        Uri.parse(mockWebServer.url("/replaced/manifest.mpd").toString()));
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void prepare_manifestLoadFailedWithAnotherLocationAvailable_fallsbackToAvailableLocation()
      throws Exception {
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    // We expect that the DashMediaSource falls back to the next available location in
    // the manifest when the first manifest load attempt fails.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/location1/manifest.mpd", "/location2/manifest.mpd"},
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)));
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void
      prepare_manifestLoadFallbackWithDefaultPolicyAndAllLocationsExcluded_doesNotFallbackButRetries()
          throws Exception {
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    // We expect that the DashMediaSource does not exclude the last remaining location but retries
    // loading from it when the DefaultLoadErrorHandlingPolicy is used and all other locations
    // are excluded.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/location1/manifest.mpd",
              "/location2/manifest.mpd",
              "/location2/manifest.mpd"
            },
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)));
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void
      prepare_manifestLoadFailedWithCustomPolicyAndAllLocationsExcluded_fallsbackToEarliestExclusionExpiringLocation()
          throws Exception {
    byte[] manifest =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE);
    // We expect that the DashMediaSource falls back to the location whose exclusion duration
    // expires earliest when a custom LoadErrorHandlingPolicy allows excluding all locations.
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/location1/manifest.mpd",
              "/location2/manifest.mpd",
              "/location1/manifest.mpd"
            },
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(manifest)));
    AtomicInteger getFallbackSelectionCount = new AtomicInteger(0);
    LoadErrorHandlingPolicy customPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              FallbackOptions fallbackOptions, LoadErrorInfo loadErrorInfo) {
            int count = getFallbackSelectionCount.incrementAndGet();
            long exclusionDurationMs = count == 1 ? 5000 : 10000;
            return new FallbackSelection(FALLBACK_TYPE_LOCATION, exclusionDurationMs);
          }
        };
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setLoadErrorHandlingPolicy(customPolicy)
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void
      prepareWithContentSteering_onValidServiceLocationPriority_switchesToMostPreferredLocation()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson =
        "{\"VERSION\": 1, \"PATHWAY-PRIORITY\": [\"loc2\", \"loc1\"]}".getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/steering", "/manifest_loc2.mpd"},
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))));
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void
      prepareWithContentSteering_onEmptyServiceLocationPriority_selectCurrentLocationsWithDefaultLogic()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITHOUT_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson = "{\"VERSION\": 1, \"PATHWAY-PRIORITY\": []}".getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        enqueueWebServerResponses(
            // There is no default service location in the initial MPD ContentSteering element.
            // After the empty service location priority is received, the media source should stay
            // on the current manifest location, which is loc1 (the initial MPD lists locations
            // loc1 and loc2, then loc1 is selected as the current manifest location based on the
            // default selection logic).
            new String[] {"/manifest.mpd", "/steering", "/manifest_loc1.mpd"},
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))));
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void
      prepareWithContentSteering_onInvalidServiceLocationPriority_selectCurrentLocationsWithDefaultLogic()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITHOUT_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson =
        "{\"VERSION\": 1, \"PATHWAY-PRIORITY\": [\"unknown_loc1\", \"unknown_loc2\"]}"
            .getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        // There is no default service location in the initial MPD ContentSteering element.
        // After the invalid service location priority is received, the media source should stay on
        // the current manifest location, which is loc1 (the initial MPD lists locations
        // loc1 and loc2, then loc1 is selected as the current manifest location based on the
        // default selection logic).
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/steering", "/manifest_loc1.mpd"},
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))));
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();
    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void
      prepareWithContentSteering_onManifestLoadError_switchesToNextPreferredServiceLocation()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson =
        "{\"VERSION\": 1, \"PATHWAY-PRIORITY\": [\"loc2\", \"loc1\"]}".getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/steering", "/manifest_loc2.mpd", "/manifest_loc1.mpd"},
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse().setResponseCode(500),
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))));
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();
    AtomicBoolean steeringLoadCompleted = new AtomicBoolean();
    mediaSource.addEventListener(
        createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadCompleted(
              int windowIndex,
              MediaSource.MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData) {
            if (loadEventInfo.uri.getPath() != null
                && loadEventInfo.uri.getPath().startsWith("/steering")) {
              steeringLoadCompleted.set(true);
            }
          }
        });

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(50L, steeringLoadCompleted::get);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void
      prepareWithContentSteering_onManifestLoadErrorAndAllLocationsExcluded_fallsBackToEarliestExclusionExpiringLocation()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson =
        "{\"VERSION\": 1, \"PATHWAY-PRIORITY\": [\"loc2\", \"loc1\"]}".getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        enqueueWebServerResponses(
            new String[] {
              "/manifest.mpd",
              "/steering",
              "/manifest_loc2.mpd",
              "/manifest_loc1.mpd",
              "/manifest_loc2.mpd"
            },
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse().setResponseCode(500),
            new MockResponse().setResponseCode(500),
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))));
    AtomicInteger getFallbackSelectionCount = new AtomicInteger(0);
    LoadErrorHandlingPolicy customPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public FallbackSelection getFallbackSelectionFor(
              FallbackOptions fallbackOptions, LoadErrorInfo loadErrorInfo) {
            int count = getFallbackSelectionCount.incrementAndGet();
            long exclusionDurationMs = count == 1 ? 5000 : 10000;
            return new FallbackSelection(FALLBACK_TYPE_LOCATION, exclusionDurationMs);
          }
        };
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .setLoadErrorHandlingPolicy(customPolicy)
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> capturedTimelines.size() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void
      prepareWithContentSteering_currentServiceLocationNotInPriority_omitsSteeredLocationsQueryParam()
          throws Exception {
    String manifest =
        TestUtil.getString(
            ApplicationProvider.getApplicationContext(),
            SAMPLE_MPD_CONTENT_STEERING_WITHOUT_DEFAULT_SERVICE_LOCATION);
    byte[] steeringJson =
        "{\"VERSION\": 1, \"TTL\": 0, \"PATHWAY-PRIORITY\": [\"unknown_loc1\", \"unknown_loc2\"]}"
            .getBytes(UTF_8);
    List<HttpUrl> expectedUrls =
        enqueueWebServerResponses(
            new String[] {"/manifest.mpd", "/steering", "/steering"},
            new MockResponse()
                .setResponseCode(200)
                .setBody(new Buffer().write(manifest.getBytes(UTF_8))),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)),
            new MockResponse().setResponseCode(200).setBody(new Buffer().write(steeringJson)));
    // Use the directExecutor() to ensure the order of the manifest arrivals.
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
            .createMediaSource(
                MediaItem.fromUri(Uri.parse(mockWebServer.url("/manifest.mpd").toString())));
    List<Timeline> capturedTimelines = new ArrayList<>();
    AtomicInteger steeringLoadCompletedCount = new AtomicInteger();
    mediaSource.addEventListener(
        createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadCompleted(
              int windowIndex,
              MediaSource.MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData) {
            if (loadEventInfo.uri.getPath() != null
                && loadEventInfo.uri.getPath().startsWith("/steering")) {
              steeringLoadCompletedCount.incrementAndGet();
            }
          }
        });

    mediaSource.prepareSource(
        (source, timeline) -> capturedTimelines.add(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(
        () -> capturedTimelines.size() == 1 && steeringLoadCompletedCount.get() == 2);

    assertRequestUrlsCalled(expectedUrls);
  }

  @Test
  public void canUpdateMediaItem_withIrrelevantFieldsChanged_returnsTrue() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.test")
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .setLiveConfiguration(new LiveConfiguration.Builder().setTargetOffsetMs(2000).build())
            .build();
    MediaItem updatedMediaItem =
        TestUtil.buildFullyCustomizedMediaItem()
            .buildUpon()
            .setUri("http://test.test")
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .setLiveConfiguration(new LiveConfiguration.Builder().setTargetOffsetMs(2000).build())
            .build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_withNullLocalConfiguration_returnsFalse() {
    MediaItem initialMediaItem = new MediaItem.Builder().setUri("http://test.test").build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setMediaId("id").build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedUri_returnsFalse() {
    MediaItem initialMediaItem = new MediaItem.Builder().setUri("http://test.test").build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setUri("http://test2.test").build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedStreamKeys_returnsFalse() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.test")
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.test")
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 2, /* streamIndex= */ 2)))
            .build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedDrmConfiguration_returnsFalse() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.test")
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri("http://test.test")
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).build())
            .build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void updateMediaItem_createsTimelineWithUpdatedItem() throws Exception {
    MediaItem initialMediaItem =
        new MediaItem.Builder().setUri("http://test.test").setTag("tag1").build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder().setUri("http://test.test").setTag("tag2").build();
    MediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITHOUT_LIVE_CONFIGURATION))
            .createMediaSource(initialMediaItem);

    mediaSource.updateMediaItem(updatedMediaItem);
    Timeline.Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    assertThat(window.mediaItem).isEqualTo(updatedMediaItem);
  }

  @Test
  public void updateMediaItem_targetLiveOffsetConstrainedByManifest_resetByUpdatedMediaItem()
      throws Exception {
    // A live configuration with a target offset larger than the window duration.
    LiveConfiguration initialLiveConfiguration =
        new LiveConfiguration.Builder().setTargetOffsetMs(25_000L).build();
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_LIVE_WITH_TIME_SHIFT_BUFFER_16_SECS))
            .createMediaSource(
                new MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setLiveConfiguration(initialLiveConfiguration)
                    .build());
    List<Window> capturedWindows = new ArrayList<>();
    MediaSource.MediaSourceCaller mediaSourceCaller =
        (source, timeline) ->
            capturedWindows.add(timeline.getWindow(/* windowIndex= */ 0, new Window()));

    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);

    runMainLooperUntil(() -> capturedWindows.size() == 1);
    // Assert that the offset defined by the media item was overridden.
    assertThat(capturedWindows.get(0).liveConfiguration.targetOffsetMs).isEqualTo(9_000L);

    mediaSource.releaseSource(mediaSourceCaller);
    // Set a new live configuration with a target offset within the window duration.
    mediaSource.updateMediaItem(
        new MediaItem.Builder()
            .setUri(Uri.EMPTY)
            .setLiveConfiguration(new LiveConfiguration.Builder().setTargetOffsetMs(5_000L).build())
            .build());

    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);

    runMainLooperUntil(() -> capturedWindows.size() == 2);
    assertThat(capturedWindows.get(1).liveConfiguration.targetOffsetMs).isEqualTo(5_000L);
  }

  @Test
  public void prepare_withDifferentRepresentationAvailabilities_windowUsesNarrowestRange()
      throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_DIFFERENT_REPRESENTATION_AVAILABILITIES))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    // Video: Rep 1 covers [0, 60s], Rep 2 covers [10ms, 60.01s]
    // Audio: Rep 1 covers [0, 59.98s], Rep 2 covers [50ms, 60.03s]
    // The window uses the narrowest overlapping range: [50ms, 59.98s], duration = 59.93s.
    assertThat(window.positionInFirstPeriodUs).isEqualTo(50_000L);
    assertThat(window.getDurationMs()).isEqualTo(59_930L);
    assertThat(window.presentationStartTimeMs).isEqualTo(C.TIME_UNSET);
    assertThat(window.windowStartTimeMs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void prepare_vodWithProducerReferenceTime_populatesWindowStartTimes() throws Exception {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(
                () -> createSampleMpdDataSource(SAMPLE_MPD_VOD_WITH_PRODUCER_REFERENCE_TIME))
            .createMediaSource(MediaItem.fromUri(Uri.EMPTY));

    Window window = prepareAndWaitForTimelineRefresh(mediaSource);

    // Period p0 starts at 2s. Text AdaptationSet is ignored.
    // Video ProducerReferenceTime is at 13s (3s in period after 10s presentationTimeOffset) =
    // 5s in MPD, so presentationStartTimeMs = 2026-03-17T06:06:15.312Z - 5s =
    // 2026-03-17T06:06:10.312Z.
    // First segment starts at 10.5s (0.5s in period) = 2.5s in MPD, so windowStartTimeMs =
    // 2026-03-17T06:06:10.312Z + 2.5s = 2026-03-17T06:06:12.812Z.
    assertThat(window.isLive()).isFalse();
    assertThat(window.presentationStartTimeMs)
        .isEqualTo(Util.parseXsDateTime("2026-03-17T06:06:10.312Z"));
    assertThat(window.windowStartTimeMs)
        .isEqualTo(Util.parseXsDateTime("2026-03-17T06:06:12.812Z"));
  }

  @Test
  public void
      onManifestLoadError_whenRetriesExhausted_returnsDontRetryFatalAndReportsCanceledTrue() {
    DashMediaSource mediaSource =
        new DashMediaSource.Factory(new DefaultHttpDataSource.Factory())
            .setLoadErrorHandlingPolicy(
                new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 3))
            .createMediaSource(MediaItem.fromUri("http://example.com/manifest.mpd"));
    MediaSourceEventListener mockListener = mock(MediaSourceEventListener.class);
    mediaSource.addEventListener(createHandlerForCurrentLooper(), mockListener);
    ParsingLoadable<DashManifest> loadable =
        new ParsingLoadable.Builder<>(
                new DefaultHttpDataSource.Factory().createDataSource(),
                Uri.parse("http://example.com/manifest.mpd"),
                C.DATA_TYPE_MANIFEST,
                new DashManifestParser())
            .build();

    Loader.LoadErrorAction actionWithinLimit =
        mediaSource.onManifestLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 3);
    Loader.LoadErrorAction actionExhausted =
        mediaSource.onManifestLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 4);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(actionWithinLimit.isRetry()).isTrue();
    verify(mockListener)
        .onLoadError(anyInt(), any(), any(), any(), any(IOException.class), eq(false));
    assertThat(actionExhausted).isEqualTo(Loader.DONT_RETRY_FATAL);
    verify(mockListener)
        .onLoadError(anyInt(), any(), any(), any(), any(IOException.class), eq(true));
  }

  @Test
  public void prepare_evictsEqualStartPeriods_matchesByUniquePeriodId() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("next");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(3));
  }

  @Test
  public void prepare_evictsOverlappingPeriod_updatesActivePeriod() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S", /* includeAudio= */ false),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S", /* includeAudio= */ false),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S", /* includeAudio= */ true),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S", /* includeAudio= */ true));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S", /* includeAudio= */ true),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S", /* includeAudio= */ true),
            buildPeriodXml(/* id= */ "appended", /* start= */ "PT30S", /* includeAudio= */ false));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);
    List<Timeline> capturedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> capturedTimelines.add(timeline);
    @Nullable MediaPeriod contentPeriod = null;
    @Nullable MediaPeriod nextPeriod = null;

    try {
      mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
      waitForTimelineCountOrSourceError(mediaSource, capturedTimelines, /* expectedCount= */ 1);
      DefaultAllocator allocator =
          new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE);
      contentPeriod =
          mediaSource.createPeriod(
              new MediaSource.MediaPeriodId(capturedTimelines.get(0).getUidOfPeriod(2)),
              allocator,
              /* startPositionUs= */ 0L);
      prepareMediaPeriod(contentPeriod);
      SampleStream[] contentStreams = selectTrackGroup(contentPeriod, /* groupIndex= */ 1);
      nextPeriod =
          mediaSource.createPeriod(
              new MediaSource.MediaPeriodId(capturedTimelines.get(0).getUidOfPeriod(3)),
              allocator,
              /* startPositionUs= */ 0L);
      prepareMediaPeriod(nextPeriod);
      SampleStream[] nextStreams = selectTrackGroup(nextPeriod, /* groupIndex= */ 1);

      waitForTimelineCountOrSourceError(mediaSource, capturedTimelines, /* expectedCount= */ 2);

      Timeline initialTimeline = capturedTimelines.get(0);
      Timeline updatedTimeline = capturedTimelines.get(1);
      assertThat(contentStreams[0]).isNotNull();
      assertThat(nextStreams[0]).isNotNull();
      contentStreams[0].maybeThrowError();
      nextStreams[0].maybeThrowError();
      assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
      assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
      assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("next");
      assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
      assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(3));
    } finally {
      if (nextPeriod != null) {
        mediaSource.releasePeriod(nextPeriod);
      }
      if (contentPeriod != null) {
        mediaSource.releasePeriod(contentPeriod);
      }
      mediaSource.releaseSource(caller);
    }
  }

  @Test
  public void prepare_firstPeriodStartShifts_matchesByUniquePeriodId() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10.033S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(3));
  }

  @Test
  public void prepare_duplicateIdsInOldManifest_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "0", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "0", /* start= */ "PT5S"));
    String updatedManifest = buildDynamicMpd(buildPeriodXml(/* id= */ "0", /* start= */ "PT10S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(1);
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 2);
  }

  @Test
  public void prepare_duplicateIdsInNewManifest_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "dup", /* start= */ "PT5S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "dup", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "dup", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 2);
  }

  @Test
  public void prepare_nullFirstPeriodId_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ null, /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ null, /* start= */ "PT15S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_missingFirstPeriodId_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "a", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "b", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "c", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "d", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
  }

  @Test
  public void prepare_emptyFirstPeriodId_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "", /* start= */ "PT5S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "later", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 2);
  }

  @Test
  public void prepare_mismatchedOverlappingPeriodId_fallsBackToStartTime() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT5S"),
            buildPeriodXml(/* id= */ "oldNext", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "newNext", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_missingAdvertisedPeriod_throwsStaleException() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);
    List<Timeline> capturedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> capturedTimelines.add(timeline);

    try {
      mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);

      assertThrows(
          DashManifestStaleException.class,
          () ->
              waitForTimelineCountOrSourceError(
                  mediaSource, capturedTimelines, /* expectedCount= */ 2));
      assertThat(capturedTimelines).hasSize(1);
    } finally {
      mediaSource.releaseSource(caller);
    }
  }

  @Test
  public void prepare_behindManifestWithEvictedPeriod_retriesUntilFresh() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String freshManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "appended", /* start= */ "PT30S"));
    String behindManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(initialManifest, freshManifest, behindManifest, freshManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 3);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline freshTimeline = capturedTimelines.get(1);
    Timeline recoveredTimeline = capturedTimelines.get(2);
    assertThat(capturedTimelines).hasSize(3);
    assertThat(recoveredTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(recoveredTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(getPeriodId(recoveredTimeline, /* periodIndex= */ 1)).isEqualTo("next");
    assertThat(getPeriodId(recoveredTimeline, /* periodIndex= */ 2)).isEqualTo("appended");
    assertThat(recoveredTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(2));
    assertThat(recoveredTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(3));
    assertThat(recoveredTimeline.getUidOfPeriod(2)).isEqualTo(freshTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_noEvictionAndFirstStartShifts_keepsPeriodUids() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10.033S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(0));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(1));
  }

  @Test
  public void prepare_evictedPeriodIdReusedAtEnd_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 2)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_rolloverReusingOldFirstIdAtEnd_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 2);
  }

  @Test
  public void prepare_unmatchedFirstAndReusedIdAtEnd_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ null, /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ null, /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"),
            buildPeriodXml(/* id= */ null, /* start= */ "PT40S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(4);
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_rolloverReusingOldIdAtStart_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content1", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "next1", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "content2", /* start= */ "PT30S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT60S"),
            buildPeriodXml(/* id= */ "content4", /* start= */ "PT70S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("slate");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("content4");
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 4);
  }

  @Test
  public void prepare_behindManifestAfterTailPeriodIdReuse_retriesUntilFresh() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    String behindManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String freshManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"),
            buildPeriodXml(/* id= */ "content2", /* start= */ "PT40S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(initialManifest, behindManifest, freshManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 2)).isEqualTo("content2");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_evictsEqualStartWithBackwardShift_matchesById() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(buildPeriodXml(/* id= */ "content", /* start= */ "PT9.967S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(1);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
  }

  @Test
  public void prepare_behindOverlappingAfterTailIdReuse_retriesUntilFresh() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    String behindManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String freshManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"),
            buildPeriodXml(/* id= */ "content2", /* start= */ "PT40S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(initialManifest, behindManifest, freshManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 2)).isEqualTo("content2");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_twoPeriodBehindAfterTailIdReuse_retriesUntilFresh() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    String behindManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String freshManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"),
            buildPeriodXml(/* id= */ "content2", /* start= */ "PT40S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(initialManifest, behindManifest, freshManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("slate");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("content2");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
  }

  @Test
  public void prepare_overlappingEvictionWithTailIdReuse_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.4S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT10.5S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10.4S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT10.5S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.5S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 2)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
    assertThat(updatedTimeline.getUidOfPeriod(1)).isEqualTo(initialTimeline.getUidOfPeriod(2));
  }

  @Test
  public void prepare_twoPeriodEvictionWithTailIdReuse_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("content");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0)).isEqualTo(initialTimeline.getUidOfPeriod(1));
  }

  @Test
  public void prepare_singlePeriodRolloverReusingOldId_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content1", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "content2", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(buildPeriodXml(/* id= */ "slate", /* start= */ "PT60S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(1);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 3);
  }

  @Test
  public void prepare_rolloverToOverlappingReusingFirstId_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT20.2S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("ad");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 2);
  }

  @Test
  public void prepare_singlePeriodRolloverReusingFirstId_updatesTimeline() throws Exception {
    String initialManifest =
        buildDynamicMpd(buildPeriodXml(/* id= */ "slate", /* start= */ "PT0S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT30S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline initialTimeline = capturedTimelines.get(0);
    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(2);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("next");
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 1)).isEqualTo("slate");
    assertThat(updatedTimeline.getUidOfPeriod(0))
        .isEqualTo((int) initialTimeline.getUidOfPeriod(0) + 1);
  }

  @Test
  public void prepare_idMatchingDisabled_matchesByStartTime() throws Exception {
    Flags.disableFlag(Flags.FLAG_MATCH_DASH_PERIODS_BY_ID);
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "ad", /* start= */ "PT0S"),
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    String updatedManifest =
        buildDynamicMpd(buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"));
    DashMediaSource mediaSource =
        createDynamicDashMediaSource(
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 0),
            initialManifest,
            updatedManifest);
    List<Timeline> capturedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> capturedTimelines.add(timeline);

    try {
      mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);

      assertThrows(
          DashManifestStaleException.class,
          () ->
              waitForTimelineCountOrSourceError(
                  mediaSource, capturedTimelines, /* expectedCount= */ 2));
      assertThat(capturedTimelines).hasSize(1);
    } finally {
      mediaSource.releaseSource(caller);
    }
  }

  @Test
  public void prepare_idMatchingDisabled_acceptsPrependedPeriod() throws Exception {
    Flags.disableFlag(Flags.FLAG_MATCH_DASH_PERIODS_BY_ID);
    String initialManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    String updatedManifest =
        buildDynamicMpd(
            buildPeriodXml(/* id= */ "slate", /* start= */ "PT10.2S"),
            buildPeriodXml(/* id= */ "content", /* start= */ "PT10S"),
            buildPeriodXml(/* id= */ "next", /* start= */ "PT20S"));
    DashMediaSource mediaSource = createDynamicDashMediaSource(initialManifest, updatedManifest);

    List<Timeline> capturedTimelines =
        prepareAndCaptureTimelines(mediaSource, /* expectedTimelineCount= */ 2);

    Timeline updatedTimeline = capturedTimelines.get(1);
    assertThat(capturedTimelines).hasSize(2);
    assertThat(updatedTimeline.getPeriodCount()).isEqualTo(3);
    assertThat(getPeriodId(updatedTimeline, /* periodIndex= */ 0)).isEqualTo("slate");
  }

  private static List<Timeline> prepareAndCaptureTimelines(
      DashMediaSource mediaSource, int expectedTimelineCount) throws Exception {
    List<Timeline> capturedTimelines = new ArrayList<>();
    MediaSource.MediaSourceCaller caller = (source, timeline) -> capturedTimelines.add(timeline);
    try {
      mediaSource.prepareSource(caller, PlayerId.UNSET, BandwidthMeter.NO_OP);
      waitForTimelineCountOrSourceError(mediaSource, capturedTimelines, expectedTimelineCount);
    } finally {
      mediaSource.releaseSource(caller);
    }
    return capturedTimelines;
  }

  private static @Nullable Object getPeriodId(Timeline timeline, int periodIndex) {
    return timeline.getPeriod(periodIndex, new Timeline.Period(), /* setIds= */ true).id;
  }

  private static DashMediaSource createDynamicDashMediaSource(String... manifests) {
    return createDynamicDashMediaSource(new DefaultLoadErrorHandlingPolicy(), manifests);
  }

  private static DashMediaSource createDynamicDashMediaSource(
      LoadErrorHandlingPolicy loadErrorHandlingPolicy, String... manifests) {
    AtomicInteger index = new AtomicInteger();
    DataSource.Factory dataSourceFactory =
        () ->
            new ByteArrayDataSource(unusedUri ->
                Util.getUtf8Bytes(manifests[min(index.getAndIncrement(), manifests.length - 1)]));
    return new DashMediaSource.Factory(dataSourceFactory)
        .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        .setDownloadExecutor(() -> ReleasableExecutor.from(directExecutor(), e -> {}))
        .createMediaSource(MediaItem.fromUri("https://example.com/manifest.mpd"));
  }

  private static void waitForTimelineCountOrSourceError(
      DashMediaSource mediaSource, List<Timeline> timelines, int expectedCount) throws Exception {
    runMainLooperUntil(
        /* maxTimeDiffMs= */ 5000L,
        () -> {
          try {
            mediaSource.maybeThrowSourceInfoRefreshError();
            return timelines.size() >= expectedCount;
          } catch (IOException e) {
            return true;
          }
        });
    mediaSource.maybeThrowSourceInfoRefreshError();
  }

  private static void prepareMediaPeriod(MediaPeriod mediaPeriod) {
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {}

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0L);
  }

  private static SampleStream[] selectTrackGroup(MediaPeriod mediaPeriod, int groupIndex) {
    ExoTrackSelection selection =
        new FixedTrackSelection(mediaPeriod.getTrackGroups().get(groupIndex), /* track= */ 0);
    SampleStream[] streams = new SampleStream[1];
    long unused =
        mediaPeriod.selectTracks(
            new ExoTrackSelection[] {selection},
            new boolean[1],
            streams,
            new boolean[1],
            /* positionUs= */ 0L);
    return streams;
  }

  private static String buildDynamicMpd(String... periodXmls) {
    StringBuilder builder =
        new StringBuilder()
            .append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            .append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"dynamic\"")
            .append(" minimumUpdatePeriod=\"PT1S\"")
            .append(" availabilityStartTime=\"2020-01-01T00:00:00Z\"")
            .append(" minBufferTime=\"PT1S\">\n")
            .append("  <UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:direct:2014\"")
            .append(" value=\"2020-01-01T01:00:00Z\" />\n");
    for (String periodXml : periodXmls) {
      builder.append(periodXml).append('\n');
    }
    return builder.append("</MPD>").toString();
  }

  private static String buildPeriodXml(@Nullable String id, String start) {
    return buildPeriodXml(id, start, /* includeAudio= */ false);
  }

  private static String buildPeriodXml(@Nullable String id, String start, boolean includeAudio) {
    StringBuilder builder = new StringBuilder("<Period");
    if (id != null) {
      builder.append(" id=\"").append(id).append('"');
    }
    builder
        .append(" start=\"")
        .append(start)
        .append("\">")
        .append("<AdaptationSet mimeType=\"video/mp4\">")
        .append("<Representation id=\"v0\" bandwidth=\"100000\" width=\"640\" height=\"360\">")
        .append("<SegmentTemplate timescale=\"1\" startNumber=\"1\">")
        .append("<SegmentTimeline><S t=\"0\" d=\"10\" /></SegmentTimeline>")
        .append("</SegmentTemplate>")
        .append("</Representation>")
        .append("</AdaptationSet>");
    if (includeAudio) {
      builder
          .append("<AdaptationSet mimeType=\"audio/mp4\">")
          .append("<Representation id=\"a0\" bandwidth=\"64000\" audioSamplingRate=\"48000\">")
          .append("<SegmentTemplate timescale=\"1\" startNumber=\"1\">")
          .append("<SegmentTimeline><S t=\"0\" d=\"10\" /></SegmentTimeline>")
          .append("</SegmentTemplate>")
          .append("</Representation>")
          .append("</AdaptationSet>");
    }
    return builder.append("</Period>").toString();
  }

  private static Window prepareAndWaitForTimelineRefresh(MediaSource mediaSource) throws Exception {
    AtomicReference<Timeline.Window> windowReference = new AtomicReference<>();
    mediaSource.prepareSource(
        (source, timeline) ->
            windowReference.set(timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window())),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> windowReference.get() != null);
    return windowReference.get();
  }

  private static DataSource createSampleMpdDataSource(String fileName) {
    byte[] manifestData = new byte[0];
    try {
      manifestData = TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), fileName);
    } catch (IOException e) {
      fail(e.getMessage());
    }
    return new ByteArrayDataSource(manifestData);
  }

  private static void assertParseStringToLong(
      long expected, ParsingLoadable.Parser<Long> parser, String data) throws IOException {
    long actual = parser.parse(null, new ByteArrayInputStream(Util.getUtf8Bytes(data)));
    assertThat(actual).isEqualTo(expected);
  }

  private List<HttpUrl> enqueueWebServerResponses(String[] paths, MockResponse... mockResponses) {
    assertThat(paths).hasLength(mockResponses.length);
    for (MockResponse mockResponse : mockResponses) {
      enqueueCounter++;
      mockWebServer.enqueue(mockResponse);
    }
    List<HttpUrl> urls = new ArrayList<>();
    for (String path : paths) {
      urls.add(mockWebServer.url(path));
    }
    return urls;
  }

  private void assertRequestUrlsCalled(List<HttpUrl> httpUrls) throws InterruptedException {
    for (HttpUrl url : httpUrls) {
      assertedRequestCounter++;
      assertThat(url.toString()).endsWith(mockWebServer.takeRequest().getPath());
    }
  }
}
