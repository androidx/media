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
package androidx.media3.exoplayer.hls.playlist;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import androidx.media3.exoplayer.util.ReleasableExecutor;
import androidx.media3.test.utils.TestUtil;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableSet;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;

/** Unit test for {@link DefaultHlsPlaylistTracker}. */
@RunWith(AndroidJUnit4.class)
public class DefaultHlsPlaylistTrackerTest {

  private static final String SAMPLE_M3U8_LIVE_MULTIVARIANT =
      "media/m3u8/live_low_latency_multivariant";
  private static final String SAMPLE_M3U8_LIVE_MULTIVARIANT_MEDIA_URI_WITH_PARAM =
      "media/m3u8/live_low_latency_multivariant_media_uri_with_param";
  private static final String SAMPLE_M3U8_LIVE_MULTIVARIANT_WITH_AUDIO_RENDITIONS =
      "media/m3u8/live_low_latency_multivariant_with_audio_renditions";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL =
      "media/m3u8/live_low_latency_media_can_skip_until";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_FULL_RELOAD_AFTER_ERROR =
      "media/m3u8/live_low_latency_media_can_skip_until_full_reload_after_error";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_DATERANGES =
      "media/m3u8/live_low_latency_media_can_skip_dateranges";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED =
      "media/m3u8/live_low_latency_media_can_skip_skipped";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED_MEDIA_SEQUENCE_NO_OVERLAPPING =
          "media/m3u8/live_low_latency_media_can_skip_skipped_media_sequence_no_overlapping";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP =
      "media/m3u8/live_low_latency_media_can_not_skip";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP_NEXT =
      "media/m3u8/live_low_latency_media_can_not_skip_next";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD =
      "media/m3u8/live_low_latency_media_can_block_reload";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_NEXT =
      "media/m3u8/live_low_latency_media_can_block_reload_next";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY =
      "media/m3u8/live_low_latency_media_can_block_reload_low_latency";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_NEXT =
      "media/m3u8/live_low_latency_media_can_block_reload_low_latency_next";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT =
      "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_audio";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_NEXT =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_next";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_NEXT2 =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_next2";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO_NEXT =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_audio_next";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO_NEXT2 =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_audio_next2";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_preload";
  private static final String
      SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD_NEXT =
          "media/m3u8/live_low_latency_media_can_block_reload_low_latency_full_segment_preload_next";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD =
      "media/m3u8/live_low_latency_media_can_skip_until_and_block_reload";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD_NEXT =
      "media/m3u8/live_low_latency_media_can_skip_until_and_block_reload_next";
  private static final String SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD_NEXT_SKIPPED =
      "media/m3u8/live_low_latency_media_can_skip_until_and_block_reload_next_skipped";
  private static final String SAMPLE_M3U8_MULTIVARIANT_WITH_REDUNDANT_VARIANTS_AND_RENDITIONS =
      "media/m3u8/multivariant_with_redundant_variants_and_renditions";
  private static final String SAMPLE_M3U8_MEDIA_PLAYLIST = "media/m3u8/media_playlist";
  private static final String SAMPLE_M3U8_MULTIVARIANT_WITH_CONTENT_STEERING =
      "media/m3u8/multivariant_with_content_steering";
  private static final String CDN_A_PLAYLIST =
      "#EXTM3U\n"
          + "#EXT-X-VERSION:3\n"
          + "#EXT-X-TARGETDURATION:10\n"
          + "#EXTINF:10,\n"
          + "a-segment1.ts\n";
  private static final String CDN_B_PLAYLIST =
      "#EXTM3U\n"
          + "#EXT-X-VERSION:3\n"
          + "#EXT-X-TARGETDURATION:10\n"
          + "#EXTINF:10,\n"
          + "b-segment1.ts\n";

  private static final String CDN_A_CLONE_PLAYLIST =
      "#EXTM3U\n"
          + "#EXT-X-VERSION:3\n"
          + "#EXT-X-TARGETDURATION:10\n"
          + "#EXTINF:10,\n"
          + "a-clone-segment1.ts\n";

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

  @Test
  public void start_playlistCanNotSkip_requestsFullUpdate()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"multivariant.m3u8", "/media0/playlist.m3u8", "/media0/playlist.m3u8"},
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP_NEXT));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist firstFullPlaylist = mediaPlaylists.get(0);
    assertThat(firstFullPlaylist.mediaSequence).isEqualTo(10);
    assertThat(firstFullPlaylist.segments.get(0).url).isEqualTo("fileSequence10.ts");
    assertThat(firstFullPlaylist.segments.get(5).url).isEqualTo("fileSequence15.ts");
    assertThat(firstFullPlaylist.segments).hasSize(6);
    HlsMediaPlaylist secondFullPlaylist = mediaPlaylists.get(1);
    assertThat(secondFullPlaylist.mediaSequence).isEqualTo(11);
    assertThat(secondFullPlaylist.segments.get(0).url).isEqualTo("fileSequence11.ts");
    assertThat(secondFullPlaylist.segments.get(5).url).isEqualTo("fileSequence16.ts");
    assertThat(secondFullPlaylist.segments).hasSize(6);
    assertThat(secondFullPlaylist.segments).containsNoneIn(firstFullPlaylist.segments);
  }

  @Test
  public void start_playlistCanSkip_requestsDeltaUpdateAndExpandsSkippedSegments()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/media0/playlist.m3u8", "/media0/playlist.m3u8?_HLS_skip=YES"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist initialPlaylistWithAllSegments = mediaPlaylists.get(0);
    assertThat(initialPlaylistWithAllSegments.mediaSequence).isEqualTo(10);
    assertThat(initialPlaylistWithAllSegments.segments).hasSize(6);
    HlsMediaPlaylist mergedPlaylist = mediaPlaylists.get(1);
    assertThat(mergedPlaylist.mediaSequence).isEqualTo(11);
    assertThat(mergedPlaylist.segments).hasSize(6);
    // First 2 segments of the merged playlist need to be copied from the previous playlist.
    assertThat(mergedPlaylist.segments.get(0).url)
        .isEqualTo(initialPlaylistWithAllSegments.segments.get(1).url);
    assertThat(mergedPlaylist.segments.get(0).relativeStartTimeUs).isEqualTo(0);
    assertThat(mergedPlaylist.segments.get(1).url)
        .isEqualTo(initialPlaylistWithAllSegments.segments.get(2).url);
    assertThat(mergedPlaylist.segments.get(1).relativeStartTimeUs).isEqualTo(4000000);
  }

  @Test
  public void start_playlistCanSkip_missingSegments_reloadsWithoutSkipping()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_skip=YES",
              "/media0/playlist.m3u8"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED_MEDIA_SEQUENCE_NO_OVERLAPPING),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_FULL_RELOAD_AFTER_ERROR));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist initialPlaylistWithAllSegments = mediaPlaylists.get(0);
    assertThat(initialPlaylistWithAllSegments.mediaSequence).isEqualTo(10);
    assertThat(initialPlaylistWithAllSegments.segments).hasSize(6);
    HlsMediaPlaylist mergedPlaylist = mediaPlaylists.get(1);
    assertThat(mergedPlaylist.mediaSequence).isEqualTo(20);
    assertThat(mergedPlaylist.segments).hasSize(6);
  }

  @Test
  public void start_playlistCanSkipDataRanges_requestsDeltaUpdateV2()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/media0/playlist.m3u8", "/media0/playlist.m3u8?_HLS_skip=v2"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_DATERANGES),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    // Finding the media sequence of the second playlist request asserts that the second request has
    // been made with the correct uri parameter appended.
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(11);
  }

  @Test
  public void start_playlistCanSkipAndUriWithParams_preservesOriginalParams()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8?param1=1&param2=2",
              "/media0/playlist.m3u8?param1=1&param2=2&_HLS_skip=YES"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT_MEDIA_URI_WITH_PARAM),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_SKIPPED));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    // Finding the media sequence of the second playlist request asserts that the second request has
    // been made with the original uri parameters preserved and the additional param concatenated
    // correctly.
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(11);
  }

  @Test
  public void start_playlistCanBlockReload_requestBlockingReloadWithCorrectMediaSequence()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/media0/playlist.m3u8", "/media0/playlist.m3u8?_HLS_msn=14"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_NEXT));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(11);
  }

  @Test
  public void
      start_playlistCanBlockReloadLowLatency_requestBlockingReloadWithCorrectMediaSequenceAndPart()
          throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=14&_HLS_part=1"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_NEXT));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(0).segments).hasSize(4);
    assertThat(mediaPlaylists.get(0).trailingParts).hasSize(2);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).segments).hasSize(4);
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(3);
  }

  @Test
  public void start_playlistCanBlockReloadLowLatencyFullSegment_correctMsnAndPartParams()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=14&_HLS_part=0"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_NEXT));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(0).segments).hasSize(4);
    assertThat(mediaPlaylists.get(0).trailingParts).isEmpty();
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).segments).hasSize(4);
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(1);
  }

  @Test
  public void start_playlistCanBlockReloadLowLatencyFullSegmentWithPreloadPart_ignoresPreloadPart()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=14&_HLS_part=0"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD_NEXT));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(0).segments).hasSize(4);
    assertThat(mediaPlaylists.get(0).trailingParts).hasSize(1);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).segments).hasSize(4);
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(2);
  }

  @Test
  public void start_lowLatencyScheduleReloadForPlayingButNonPrimaryPlaylist() throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/english/audio-playlist.m3u8",
              "/english/audio-playlist.m3u8?_HLS_msn=14&_HLS_part=0",
              "/english/audio-playlist.m3u8?_HLS_msn=14&_HLS_part=1",
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT_WITH_AUDIO_RENDITIONS),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO_NEXT),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_AUDIO_NEXT2));

    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ null);
    AtomicInteger playlistChangedCounter = new AtomicInteger();
    AtomicReference<TimeoutException> audioPlaylistRefreshExceptionRef = new AtomicReference<>();
    defaultHlsPlaylistTracker.addListener(
        new HlsPlaylistTracker.PlaylistEventListener() {
          @Override
          public void onPlaylistChanged() {
            playlistChangedCounter.addAndGet(1);
            // Upon the first call of onPlaylistChanged(), we simulate the situation that the first
            // audio rendition is chosen for playback.
            Uri url = defaultHlsPlaylistTracker.getMultivariantPlaylist().audios.get(0).url;
            if (!defaultHlsPlaylistTracker.isSnapshotValid(url)) {
              defaultHlsPlaylistTracker.refreshPlaylist(url);
              try {
                // Make sure that the audio playlist has been refreshed and we've got a playlist
                // snapshot of it.
                RobolectricUtil.runMainLooperUntil(
                    () -> defaultHlsPlaylistTracker.isSnapshotValid(url));
              } catch (TimeoutException e) {
                audioPlaylistRefreshExceptionRef.set(e);
              }
              // Simulate the operations in HlsChunkSource where we keep loading and get a playlist
              // snapshot of the given url when there is a valid snapshot available.
              defaultHlsPlaylistTracker.getPlaylistSnapshot(url, /* isForPlayback= */ true);
              // We have to force the expected audio playlists to load in the first call of
              // onPlaylistChanged(), as once this method returned for "/media0/playlist.m3u8", the
              // DefaultHlsPlaylistTracker will continue reloading the primary playlist, and it's
              // hard to make the order of loading primary and audio playlists deterministic. Thus,
              // we will verify if audio playlists are reloaded as expected first, and ignore the
              // reloading of primary playlists, whose behaviour was already verified in the other
              // tests.
              try {
                RobolectricUtil.runMainLooperUntil(() -> playlistChangedCounter.get() >= 4);
              } catch (TimeoutException e) {
                audioPlaylistRefreshExceptionRef.set(e);
              }
            }
          }

          @Override
          public boolean onPlaylistError(
              Uri url, LoadErrorHandlingPolicy.LoadErrorInfo loadErrorInfo, boolean forceRetry) {
            return false;
          }
        });

    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistChangedCounter.get() >= 4);
    defaultHlsPlaylistTracker.stop();

    assertThat(audioPlaylistRefreshExceptionRef.get()).isNull();
    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void start_lowLatencyNotScheduleReloadForNonPlayingPlaylist() throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media1/playlist.m3u8",
              "/media1/playlist.m3u8",
              "/media1/playlist.m3u8?_HLS_msn=14&_HLS_part=0",
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_PRELOAD_NEXT));

    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ null);
    List<HlsMediaPlaylist> mediaPlaylists = new ArrayList<>();
    AtomicInteger playlistCounter = new AtomicInteger();
    AtomicReference<TimeoutException> primaryPlaylistChangeExceptionRef = new AtomicReference<>();
    defaultHlsPlaylistTracker.addListener(
        new HlsPlaylistTracker.PlaylistEventListener() {
          @Override
          public void onPlaylistChanged() {
            // Upon the first call of onPlaylistChanged(), we simulate the situation that the
            // primary playlist url changes.
            Uri url = defaultHlsPlaylistTracker.getMultivariantPlaylist().mediaPlaylistUrls.get(1);
            if (defaultHlsPlaylistTracker.isSnapshotValid(url)) {
              return;
            }
            defaultHlsPlaylistTracker.refreshPlaylist(url);
            try {
              // Make sure that the playlist for the new url has been refreshed and set it as the
              // current primary playlist, before this method returns.
              RobolectricUtil.runMainLooperUntil(() ->
                  defaultHlsPlaylistTracker.getPlaylistSnapshot(url, /* isForPlayback= */ true)
                      != null);
            } catch (TimeoutException e) {
              primaryPlaylistChangeExceptionRef.set(e);
            }
          }

          @Override
          public boolean onPlaylistError(
              Uri url, LoadErrorHandlingPolicy.LoadErrorInfo loadErrorInfo, boolean forceRetry) {
            return false;
          }
        });

    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {
          mediaPlaylists.add(mediaPlaylist);
          playlistCounter.addAndGet(1);
        },
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistCounter.get() >= 2);
    defaultHlsPlaylistTracker.stop();

    assertThat(primaryPlaylistChangeExceptionRef.get()).isNull();
    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(0).segments).hasSize(4);
    assertThat(mediaPlaylists.get(0).trailingParts).hasSize(1);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).segments).hasSize(4);
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(2);
  }

  @Test
  public void start_refreshScheduledButNotExecutedForNonPlayingPlaylist() throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media1/playlist.m3u8",
              "/media1/playlist.m3u8",
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP_NEXT));
    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ null);
    AtomicInteger playlistChangedCounter = new AtomicInteger();
    defaultHlsPlaylistTracker.addListener(
        new HlsPlaylistTracker.PlaylistEventListener() {
          @Override
          public void onPlaylistChanged() {
            playlistChangedCounter.addAndGet(1);
          }

          @Override
          public boolean onPlaylistError(
              Uri url, LoadErrorHandlingPolicy.LoadErrorInfo loadErrorInfo, boolean forceRetry) {
            return false;
          }
        });

    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    // Wait for playlist A (media0) to load. Since A is the initial primary playlist, it will
    // schedule a refresh with a 4-second delay (based on target duration) once it finishes loading.
    Uri playlistUrlA = Uri.parse(mockWebServer.url("/media0/playlist.m3u8").toString());
    RobolectricUtil.runMainLooperUntil(
        () -> defaultHlsPlaylistTracker.isSnapshotValid(playlistUrlA));
    // Explicitly activate playlist A for playback.
    defaultHlsPlaylistTracker.getPlaylistSnapshot(playlistUrlA, /* isForPlayback= */ true);
    // Refresh B (media1) and wait for it to load.
    Uri playlistUrlB = Uri.parse(mockWebServer.url("/media1/playlist.m3u8").toString());
    defaultHlsPlaylistTracker.refreshPlaylist(playlistUrlB);
    RobolectricUtil.runMainLooperUntil(
        () -> defaultHlsPlaylistTracker.isSnapshotValid(playlistUrlB));
    // Make playlist B primary and active.
    defaultHlsPlaylistTracker.getPlaylistSnapshot(playlistUrlB, /* isForPlayback= */ true);
    // Explicitly deactivate playlist A for playback, simulating the track change. The Playlist A
    // is now non-primary and inactive, but its refresh task is still pending in the looper queue
    // with the original 4-second delay.
    defaultHlsPlaylistTracker.deactivatePlaylistForPlayback(playlistUrlA);
    // Keep running the looper until the scheduled refresh tasks got run. Both A and B's refresh
    // tasks will run by the looper. But A is no longer primary or active, so its task should skip
    // the actual loading.
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000, () -> playlistChangedCounter.get() >= 3);
    defaultHlsPlaylistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void
      start_refreshPlaylistWithAllowingDeliveryDirectives_requestWithCorrectDeliveryDirectives()
          throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=14&_HLS_part=0",
              "/media0/playlist.m3u8?_HLS_msn=14&_HLS_part=1"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_NEXT),
            getMockResponse(
                SAMPLE_M3U8_LIVE_MEDIA_CAN_BLOCK_RELOAD_LOW_LATENCY_FULL_SEGMENT_NEXT2));

    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ null);
    List<HlsMediaPlaylist> mediaPlaylists = new ArrayList<>();
    AtomicInteger playlistCounter = new AtomicInteger();
    AtomicReference<TimeoutException> playlistRefreshExceptionRef = new AtomicReference<>();
    defaultHlsPlaylistTracker.addListener(
        new HlsPlaylistTracker.PlaylistEventListener() {
          @Override
          public void onPlaylistChanged() {
            // Upon the first call of onPlaylistChanged(), we call refreshPlaylist(Uri) on the
            // same url.
            defaultHlsPlaylistTracker.refreshPlaylist(
                defaultHlsPlaylistTracker.getMultivariantPlaylist().mediaPlaylistUrls.get(0));
            try {
              // Make sure that playlist reload triggered by refreshPlaylist(Uri) call comes before
              // the one triggered by the regular scheduling, to ensure the playlists to be
              // verified are in the expected order.
              RobolectricUtil.runMainLooperUntil(() -> playlistCounter.get() >= 2);
            } catch (TimeoutException e) {
              playlistRefreshExceptionRef.set(e);
            }
          }

          @Override
          public boolean onPlaylistError(
              Uri url, LoadErrorHandlingPolicy.LoadErrorInfo loadErrorInfo, boolean forceRetry) {
            return false;
          }
        });

    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {
          mediaPlaylists.add(mediaPlaylist);
          playlistCounter.addAndGet(1);
        },
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistCounter.get() >= 3);
    defaultHlsPlaylistTracker.stop();

    assertThat(playlistRefreshExceptionRef.get()).isNull();
    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(0).segments).hasSize(4);
    assertThat(mediaPlaylists.get(0).trailingParts).isEmpty();
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).segments).hasSize(4);
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(1);
    assertThat(mediaPlaylists.get(2).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(2).segments).hasSize(4);
    assertThat(mediaPlaylists.get(2).trailingParts).hasSize(2);
  }

  @Test
  public void start_httpBadRequest_forcesFullNonBlockingPlaylistRequest()
      throws IOException, TimeoutException, InterruptedException {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=16&_HLS_skip=YES",
              "/media0/playlist.m3u8",
              "/media0/playlist.m3u8?_HLS_msn=17&_HLS_skip=YES"
            },
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD),
            new MockResponse().setResponseCode(400),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD_NEXT),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_SKIP_UNTIL_AND_BLOCK_RELOAD_NEXT_SKIPPED));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 3);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).mediaSequence).isEqualTo(10);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(11);
    assertThat(mediaPlaylists.get(2).mediaSequence).isEqualTo(12);
  }

  @Test
  public void
      start_withRedundantVariantsAndRenditions_fallbackToRedundantStreamWhenFirstPrimaryPlaylistFailedToLoad()
          throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/multivariant.m3u8", "/media/high.m3u8", "/media-b/high.m3u8"},
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_REDUNDANT_VARIANTS_AND_RENDITIONS),
            new MockResponse().setResponseCode(404),
            getMockResponse(SAMPLE_M3U8_MEDIA_PLAYLIST));

    List<HlsMediaPlaylist> unusedMediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 1);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void
      start_withRedundantVariantsAndRenditions_fallbackToAnotherTrackWhenLocationFallbackIsImpossible()
          throws Exception {
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/media/high.m3u8", "/media-b/high.m3u8", "/media/low.m3u8"
            },
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_REDUNDANT_VARIANTS_AND_RENDITIONS),
            new MockResponse().setResponseCode(404),
            new MockResponse().setResponseCode(404),
            getMockResponse(SAMPLE_M3U8_MEDIA_PLAYLIST));

    List<HlsMediaPlaylist> unusedMediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 1);

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void start_playlistUpdateWithoutInitSegment_persistsInitSegmentFromPreviousPlaylist()
      throws Exception {
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-MEDIA-SEQUENCE:1\n"
            + "#EXT-X-MAP:URI=\"init0.mp4\"\n"
            + "#EXTINF:10.0,\n"
            + "file0.mp4\n"
            + "#EXT-X-DISCONTINUITY\n"
            + "#EXT-X-MAP:URI=\"init1.mp4\"\n"
            + "#EXTINF:10.0,\n"
            + "file1.mp4\n";
    String playlistUpdate =
        "#EXTM3U\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-MEDIA-SEQUENCE:2\n"
            + "#EXTINF:10.0,\n"
            + "file2.mp4\n";

    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/multivariant.m3u8", "/media0/playlist.m3u8", "/media0/playlist.m3u8"},
            getMockResponse(SAMPLE_M3U8_LIVE_MULTIVARIANT),
            new MockResponse().setResponseCode(200).setBody(playlist),
            new MockResponse().setResponseCode(200).setBody(playlistUpdate));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist.Segment segment0 = mediaPlaylists.get(0).segments.get(0);
    HlsMediaPlaylist.Segment segment1 = mediaPlaylists.get(0).segments.get(1);
    HlsMediaPlaylist.Segment segment2 = mediaPlaylists.get(1).segments.get(0);
    assertThat(segment0.url).isEqualTo("file0.mp4");
    assertThat(segment0.initializationSegment.url).isEqualTo("init0.mp4");
    assertThat(segment1.url).isEqualTo("file1.mp4");
    assertThat(segment1.initializationSegment.url).isEqualTo("init1.mp4");
    assertThat(segment2.url).isEqualTo("file2.mp4");
    assertThat(segment2.initializationSegment.url).isEqualTo("init1.mp4");
  }

  @Test
  public void start_withContentSteering_switchesToMostPrioritizedPathway() throws Exception {
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"CDN-B\", \"CDN-A\"]}";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/steering?_HLS_pathway=CDN-A&_HLS_throughput=500000",
              "/cdn-a/720p.m3u8",
              "/cdn-b/720p.m3u8"
            },
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_CONTENT_STEERING),
            new MockResponse().setResponseCode(200).setBody(steeringManifest),
            new MockResponse().setResponseCode(200).setBody(CDN_A_PLAYLIST),
            new MockResponse().setResponseCode(200).setBody(CDN_B_PLAYLIST));
    MediaSourceEventListener mockListener = mock(MediaSourceEventListener.class);
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), mockListener);
    BandwidthMeter bandwidthMeter =
        new DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext())
            .setInitialBitrateEstimate(500_000L)
            .build();

    // Use the directExecutor() to ensure the order of the playlist arrivals.
    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            () -> ReleasableExecutor.from(directExecutor(), e -> {}),
            eventDispatcher,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2,
            bandwidthMeter);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).segments.get(0).url).endsWith("a-segment1.ts");
    assertThat(mediaPlaylists.get(1).segments.get(0).url).endsWith("b-segment1.ts");
    ArgumentCaptor<LoadEventInfo> loadStartedCaptor = ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadStartedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    ArgumentCaptor<LoadEventInfo> loadCompletedCaptor =
        ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadCompletedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    verify(mockListener, times(4))
        .onLoadStarted(
            anyInt(),
            any(),
            loadStartedCaptor.capture(),
            loadStartedMediaLoadDataCaptor.capture(),
            anyInt());
    verify(mockListener, times(4))
        .onLoadCompleted(
            anyInt(),
            any(),
            loadCompletedCaptor.capture(),
            loadCompletedMediaLoadDataCaptor.capture());
    verify(mockListener, never()).onLoadError(anyInt(), any(), any(), any(), any(), anyBoolean());
    verifySteeredPathwayIds(
        loadStartedCaptor.getAllValues(),
        loadStartedMediaLoadDataCaptor.getAllValues(),
        "CDN-A",
        "CDN-B");
    verifySteeredPathwayIds(
        loadCompletedCaptor.getAllValues(),
        loadCompletedMediaLoadDataCaptor.getAllValues(),
        "CDN-A",
        "CDN-B");
  }

  @Test
  public void
      start_withContentSteeringAndPrimaryPlaylistLoadFailures_switchesTrackFirstAndThenSwitchesToLessPrioritizedPathway()
          throws Exception {
    String steeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"CDN-A\", \"CDN-B\"]}";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/steering?_HLS_pathway=CDN-A",
              "/cdn-a/720p.m3u8",
              "/cdn-a/360p.m3u8",
              "/cdn-b/360p.m3u8"
            },
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_CONTENT_STEERING),
            new MockResponse().setResponseCode(200).setBody(steeringManifest),
            new MockResponse().setResponseCode(404),
            new MockResponse().setResponseCode(404),
            new MockResponse().setResponseCode(200).setBody(CDN_B_PLAYLIST));
    MediaSourceEventListener mockListener = mock(MediaSourceEventListener.class);
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), mockListener);

    // Use the directExecutor() to ensure the order of the playlist arrivals.
    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            () -> ReleasableExecutor.from(directExecutor(), e -> {}),
            eventDispatcher,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 1);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).segments.get(0).url).isEqualTo("b-segment1.ts");
    ArgumentCaptor<LoadEventInfo> loadStartedCaptor = ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadStartedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    ArgumentCaptor<LoadEventInfo> loadCompletedCaptor =
        ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadCompletedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    ArgumentCaptor<LoadEventInfo> loadErrorCaptor = ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadErrorMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    verify(mockListener, times(5))
        .onLoadStarted(
            anyInt(),
            any(),
            loadStartedCaptor.capture(),
            loadStartedMediaLoadDataCaptor.capture(),
            anyInt());
    verify(mockListener, times(3))
        .onLoadCompleted(
            anyInt(),
            any(),
            loadCompletedCaptor.capture(),
            loadCompletedMediaLoadDataCaptor.capture());
    verify(mockListener, times(2))
        .onLoadError(
            anyInt(),
            any(),
            loadErrorCaptor.capture(),
            loadErrorMediaLoadDataCaptor.capture(),
            any(),
            anyBoolean());
    verifySteeredPathwayIds(
        loadStartedCaptor.getAllValues(),
        loadStartedMediaLoadDataCaptor.getAllValues(),
        "CDN-A",
        "CDN-B");
    verifySteeredPathwayIds(
        loadCompletedCaptor.getAllValues(),
        loadCompletedMediaLoadDataCaptor.getAllValues(),
        "CDN-B");
    verifySteeredPathwayIds(
        loadErrorCaptor.getAllValues(), loadErrorMediaLoadDataCaptor.getAllValues(), "CDN-A");
  }

  @Test
  public void start_withContentSteeringAndPathwayClones_switchesToClonedPathway() throws Exception {
    String steeringManifest =
        "{\n"
            + "  \"VERSION\": 1,\n"
            + "  \"TTL\": 300,\n"
            + "  \"PATHWAY-PRIORITY\": [\"CDN-A-CLONE\", \"CDN-A\"],\n"
            + "  \"PATHWAY-CLONES\": [\n"
            + "    {\n"
            + "      \"BASE-ID\": \"CDN-A\",\n"
            + "      \"ID\": \"CDN-A-CLONE\",\n"
            + "      \"URI-REPLACEMENT\": {\n"
            + "        \"PARAMS\": {\n"
            + "          \"param1\": \"value1\"\n"
            + "        }\n"
            + "      }\n"
            + "    }\n"
            + "  ]\n"
            + "}";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/steering?_HLS_pathway=CDN-A",
              "/cdn-a/720p.m3u8",
              "/cdn-a/720p.m3u8?param1=value1"
            },
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_CONTENT_STEERING),
            new MockResponse().setResponseCode(200).setBody(steeringManifest),
            new MockResponse().setResponseCode(200).setBody(CDN_A_PLAYLIST),
            new MockResponse().setResponseCode(200).setBody(CDN_A_CLONE_PLAYLIST));
    MediaSourceEventListener mockListener = mock(MediaSourceEventListener.class);
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), mockListener);

    // Use the directExecutor() to ensure the order of the playlist arrivals.
    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            /* dataSourceFactory= */ new DefaultHttpDataSource.Factory(),
            () -> ReleasableExecutor.from(directExecutor(), e -> {}),
            eventDispatcher,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).segments.get(0).url).endsWith("a-segment1.ts");
    assertThat(mediaPlaylists.get(1).segments.get(0).url).endsWith("a-clone-segment1.ts");
    ArgumentCaptor<LoadEventInfo> loadStartedCaptor = ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadStartedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    ArgumentCaptor<LoadEventInfo> loadCompletedCaptor =
        ArgumentCaptor.forClass(LoadEventInfo.class);
    ArgumentCaptor<MediaLoadData> loadCompletedMediaLoadDataCaptor =
        ArgumentCaptor.forClass(MediaLoadData.class);
    verify(mockListener, times(4))
        .onLoadStarted(
            anyInt(),
            any(),
            loadStartedCaptor.capture(),
            loadStartedMediaLoadDataCaptor.capture(),
            anyInt());
    verify(mockListener, times(4))
        .onLoadCompleted(
            anyInt(),
            any(),
            loadCompletedCaptor.capture(),
            loadCompletedMediaLoadDataCaptor.capture());
    verify(mockListener, never()).onLoadError(anyInt(), any(), any(), any(), any(), anyBoolean());
    verifySteeredPathwayIds(
        loadStartedCaptor.getAllValues(),
        loadStartedMediaLoadDataCaptor.getAllValues(),
        "CDN-A",
        "CDN-A-CLONE");
    verifySteeredPathwayIds(
        loadCompletedCaptor.getAllValues(),
        loadCompletedMediaLoadDataCaptor.getAllValues(),
        "CDN-A",
        "CDN-A-CLONE");
  }

  @Test
  public void
      start_withContentSteeringAndActiveNonPrimaryPlaylist_activatesNewPathwayAndDeactivatesOld()
          throws Exception {
    String initialSteeringManifest =
        "{\"VERSION\": 1, \"TTL\": 1, \"PATHWAY-PRIORITY\": [\"CDN-A\", \"CDN-B\"]}";
    String updatedSteeringManifest =
        "{\"VERSION\": 1, \"TTL\": 300, \"PATHWAY-PRIORITY\": [\"CDN-B\", \"CDN-A\"]}";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/steering?_HLS_pathway=CDN-A",
              "/cdn-a/720p.m3u8",
              "/cdn-a/audio.m3u8",
              "/steering?_HLS_pathway=CDN-A",
              "/cdn-b/audio.m3u8",
              "/cdn-b/audio.m3u8"
            },
            getMockResponse(SAMPLE_M3U8_MULTIVARIANT_WITH_CONTENT_STEERING),
            new MockResponse().setResponseCode(200).setBody(initialSteeringManifest),
            getMockResponse(SAMPLE_M3U8_MEDIA_PLAYLIST),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP),
            new MockResponse().setResponseCode(200).setBody(updatedSteeringManifest),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP),
            getMockResponse(SAMPLE_M3U8_LIVE_MEDIA_CAN_NOT_SKIP_NEXT));

    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    Uri cdnA720pUrl = Uri.parse(mockWebServer.url("/cdn-a/720p.m3u8").toString());
    Uri cdnAAudioUrl = Uri.parse(mockWebServer.url("/cdn-a/audio.m3u8").toString());
    Uri cdnBAudioUrl = Uri.parse(mockWebServer.url("/cdn-b/audio.m3u8").toString());
    RobolectricUtil.runMainLooperUntil(
        () -> defaultHlsPlaylistTracker.isSnapshotValid(cdnA720pUrl));

    // Refresh and activate the non-primary audio rendition on CDN-A for playback.
    defaultHlsPlaylistTracker.refreshPlaylist(cdnAAudioUrl);
    RobolectricUtil.runMainLooperUntil(
        () -> defaultHlsPlaylistTracker.isSnapshotValid(cdnAAudioUrl));
    defaultHlsPlaylistTracker.getPlaylistSnapshot(cdnAAudioUrl, /* isForPlayback= */ true);

    // Advance the looper so the steering manifest reloads at t=1s (switching to CDN-B, which
    // immediately loads /cdn-b/audio.m3u8), skips the deactivated /cdn-a/audio.m3u8 refresh at
    // t=2s, and refreshes the newly active /cdn-b/audio.m3u8 at t=3s.
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              defaultHlsPlaylistTracker.getPlaylistSnapshot(
                  cdnBAudioUrl, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 11;
        });
    defaultHlsPlaylistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
  }

  @Test
  public void onLoadError_whenRetriesExhausted_reportsCanceledTrue() throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setBody(
                new Buffer()
                    .writeUtf8("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\nmedia.m3u8\n")));
    mockWebServer.enqueue(new MockResponse().setResponseCode(500));
    mockWebServer.enqueue(new MockResponse().setResponseCode(500));
    mockWebServer.enqueue(new MockResponse().setResponseCode(500));
    mockWebServer.enqueue(new MockResponse().setResponseCode(500));
    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 3) {
              @Override
              public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
                return 0;
              }
            },
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ () ->
                ReleasableExecutor.from(directExecutor(), e -> {}));
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    List<Boolean> wasCanceledEvents = new ArrayList<>();
    eventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadError(
              int windowIndex,
              MediaSource.@Nullable MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData,
              IOException error,
              boolean wasCanceled) {
            wasCanceledEvents.add(wasCanceled);
          }
        });
    ParsingLoadable<HlsPlaylist> multivariantLoadable =
        new ParsingLoadable.Builder<>(
                new DefaultHttpDataSource.Factory().createDataSource(),
                Uri.parse("http://example.com/multivariant.m3u8"),
                C.DATA_TYPE_MANIFEST,
                new HlsPlaylistParser())
            .build();

    defaultHlsPlaylistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        eventDispatcher,
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> wasCanceledEvents.contains(true));
    Loader.LoadErrorAction actionWithinLimit =
        defaultHlsPlaylistTracker.onLoadError(
            multivariantLoadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 3);
    Loader.LoadErrorAction actionExhausted =
        defaultHlsPlaylistTracker.onLoadError(
            multivariantLoadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 4);
    defaultHlsPlaylistTracker.stop();

    assertThat(actionWithinLimit.isRetry()).isTrue();
    assertThat(actionExhausted).isEqualTo(Loader.DONT_RETRY_FATAL);
    assertThat(wasCanceledEvents).containsExactly(false, false, false, true, false, true).inOrder();
  }

  @Test
  public void refresh_dateTimeRemoved_shiftsStartTimeAndKeepsDateTimeFlag() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n";
    String secondMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence12.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/multivariant.m3u8", "/playlist.m3u8", "/playlist.m3u8"},
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondMediaPlaylist));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist firstSnapshot = mediaPlaylists.get(0);
    HlsMediaPlaylist secondSnapshot = mediaPlaylists.get(1);
    assertThat(firstSnapshot.hasProgramDateTime).isTrue();
    assertThat(secondSnapshot.hasProgramDateTime).isTrue();
    assertThat(secondSnapshot.startTimeUs).isEqualTo(firstSnapshot.startTimeUs + 4_000_000L);
  }

  @Test
  public void refresh_primaryGapWithoutDateTime_clearsDateTimeAndRecovers() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n";
    String secondMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:15\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence15.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence16.ts\n";
    String thirdMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:16\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence16.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence17.ts\n";
    String fourthMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:17\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:01:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence17.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence18.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/playlist.m3u8",
              "/playlist.m3u8",
              "/playlist.m3u8",
              "/playlist.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(thirdMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(fourthMediaPlaylist));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 4);

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist firstSnapshot = mediaPlaylists.get(0);
    HlsMediaPlaylist secondSnapshot = mediaPlaylists.get(1);
    HlsMediaPlaylist thirdSnapshot = mediaPlaylists.get(2);
    HlsMediaPlaylist fourthSnapshot = mediaPlaylists.get(3);
    assertThat(firstSnapshot.hasProgramDateTime).isTrue();
    assertThat(secondSnapshot.hasProgramDateTime).isFalse();
    assertThat(secondSnapshot.startTimeUs).isEqualTo(firstSnapshot.startTimeUs);
    assertThat(thirdSnapshot.hasProgramDateTime).isFalse();
    assertThat(thirdSnapshot.startTimeUs).isEqualTo(secondSnapshot.startTimeUs + 4_000_000L);
    assertThat(fourthSnapshot.hasProgramDateTime).isTrue();
    assertThat(fourthSnapshot.startTimeUs)
        .isEqualTo(Util.msToUs(Util.parseXsDateTime("2020-01-01T00:01:00.000Z")));
  }

  @Test
  public void refresh_audioGapBeforePrimary_alignsStartTimeAndClearsDateTime() throws Exception {
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"en\",URI=\"/audio.m3u8\"\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1280000,AUDIO=\"audio\"\n"
            + "/video.m3u8\n";
    String firstVideoPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "v10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v11.ts\n";
    String firstAudioPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "a10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "a11.ts\n";
    String secondAudioPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:15\n"
            + "#EXTINF:4.00000,\n"
            + "a15.ts\n"
            + "#EXTINF:4.00000,\n"
            + "a16.ts\n";
    String secondVideoPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:15\n"
            + "#EXTINF:4.00000,\n"
            + "v15.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v16.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/video.m3u8", "/audio.m3u8", "/audio.m3u8", "/video.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstVideoPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstAudioPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondAudioPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondVideoPlaylist));
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    Uri videoUri = Uri.parse(mockWebServer.url("/video.m3u8").toString());
    Uri audioUri = Uri.parse(mockWebServer.url("/audio.m3u8").toString());

    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(videoUri));
    playlistTracker.refreshPlaylist(audioUri);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(audioUri));
    playlistTracker.getPlaylistSnapshot(audioUri, /* isForPlayback= */ true);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(audioUri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 15;
        });
    HlsMediaPlaylist audioAfterGap =
        playlistTracker.getPlaylistSnapshot(audioUri, /* isForPlayback= */ false);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(videoUri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 15;
        });
    HlsMediaPlaylist videoAfterGap =
        playlistTracker.getPlaylistSnapshot(videoUri, /* isForPlayback= */ false);
    long initialStartTimeUs = playlistTracker.getInitialStartTimeUs();
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    assertThat(audioAfterGap).isNotNull();
    assertThat(audioAfterGap.hasProgramDateTime).isFalse();
    assertThat(audioAfterGap.startTimeUs).isEqualTo(initialStartTimeUs);
    assertThat(videoAfterGap).isNotNull();
    assertThat(videoAfterGap.hasProgramDateTime).isFalse();
    assertThat(videoAfterGap.startTimeUs).isEqualTo(initialStartTimeUs);
  }

  @Test
  public void refresh_nonPrimaryGapAtPrimaryStart_clearsDateTime() throws Exception {
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"en\",URI=\"/audio.m3u8\"\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1280000,AUDIO=\"audio\"\n"
            + "/video.m3u8\n";
    String firstVideoPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "v10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v11.ts\n";
    String firstAudioPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "a10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "a11.ts\n";
    String secondVideoPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:12\n"
            + "#EXTINF:4.00000,\n"
            + "v12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v13.ts\n";
    String secondAudioPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:15\n"
            + "#EXTINF:4.00000,\n"
            + "a15.ts\n"
            + "#EXTINF:4.00000,\n"
            + "a16.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/video.m3u8", "/audio.m3u8", "/video.m3u8", "/audio.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstVideoPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstAudioPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondVideoPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondAudioPlaylist));
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    Uri videoUri = Uri.parse(mockWebServer.url("/video.m3u8").toString());
    Uri audioUri = Uri.parse(mockWebServer.url("/audio.m3u8").toString());

    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(videoUri));
    playlistTracker.refreshPlaylist(audioUri);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(audioUri));
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(videoUri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 12;
        });
    playlistTracker.refreshPlaylist(audioUri);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(audioUri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 15;
        });
    HlsMediaPlaylist videoAfterAdvance =
        playlistTracker.getPlaylistSnapshot(videoUri, /* isForPlayback= */ false);
    HlsMediaPlaylist audioAfterGap =
        playlistTracker.getPlaylistSnapshot(audioUri, /* isForPlayback= */ false);
    long initialStartTimeUs = playlistTracker.getInitialStartTimeUs();
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    assertThat(videoAfterAdvance).isNotNull();
    assertThat(videoAfterAdvance.hasProgramDateTime).isTrue();
    assertThat(videoAfterAdvance.startTimeUs).isEqualTo(initialStartTimeUs + 8_000_000L);
    assertThat(audioAfterGap).isNotNull();
    assertThat(audioAfterGap.hasProgramDateTime).isFalse();
    assertThat(audioAfterGap.startTimeUs).isEqualTo(initialStartTimeUs + 8_000_000L);
  }

  @Test
  public void refresh_staleVariantGapWithoutDateTime_usesPrimaryStartAndFlag() throws Exception {
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1280000\n"
            + "/variant0.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2560000\n"
            + "/variant1.m3u8\n";
    String firstVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "v0_10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_12.ts\n";
    String firstVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "v1_10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_11.ts\n";
    String secondVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:12\n"
            + "#EXTINF:4.00000,\n"
            + "v0_12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_13.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_14.ts\n";
    String thirdVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:13\n"
            + "#EXTINF:4.00000,\n"
            + "v0_13.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_14.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_15.ts\n";
    String secondVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:13\n"
            + "#EXTINF:4.00000,\n"
            + "v1_13.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_14.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/variant0.m3u8",
              "/variant1.m3u8",
              "/variant0.m3u8",
              "/variant0.m3u8",
              "/variant1.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(firstVariant1Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(thirdVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant1Playlist));
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    Uri variant0Uri = Uri.parse(mockWebServer.url("/variant0.m3u8").toString());
    Uri variant1Uri = Uri.parse(mockWebServer.url("/variant1.m3u8").toString());

    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylist -> {},
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(variant0Uri));
    playlistTracker.refreshPlaylist(variant1Uri);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(variant1Uri));
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant0Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 13;
        });
    playlistTracker.refreshPlaylist(variant1Uri);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 13;
        });
    HlsMediaPlaylist variant1Refreshed =
        playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
    long initialStartTimeUs = playlistTracker.getInitialStartTimeUs();
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    assertThat(variant1Refreshed).isNotNull();
    assertThat(variant1Refreshed.hasProgramDateTime).isTrue();
    assertThat(variant1Refreshed.startTimeUs).isEqualTo(initialStartTimeUs + 12_000_000L);
  }

  @Test
  public void refresh_neverHadDateTime_keepsFlagFalseAndAdvancesStartTime() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n";
    String secondMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence12.ts\n";
    String thirdMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:12\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence13.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/playlist.m3u8", "/playlist.m3u8", "/playlist.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(thirdMediaPlaylist));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 3);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(0).hasProgramDateTime).isFalse();
    assertThat(mediaPlaylists.get(0).startTimeUs).isEqualTo(0L);
    assertThat(mediaPlaylists.get(1).hasProgramDateTime).isFalse();
    assertThat(mediaPlaylists.get(1).startTimeUs).isEqualTo(4_000_000L);
    assertThat(mediaPlaylists.get(2).hasProgramDateTime).isFalse();
    assertThat(mediaPlaylists.get(2).startTimeUs).isEqualTo(8_000_000L);
  }

  @Test
  public void switchVariant_afterDateTimeRemoved_keepsDateTimeAndAdvances() throws Exception {
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1280000\n"
            + "/variant0.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2560000\n"
            + "/variant1.m3u8\n";
    String firstVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXTINF:4.00000,\n"
            + "v0_10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_11.ts\n";
    String secondVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "v0_11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_12.ts\n";
    String firstVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "v1_11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_12.ts\n";
    String secondVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:12\n"
            + "#EXTINF:4.00000,\n"
            + "v1_12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_13.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/variant0.m3u8",
              "/variant0.m3u8",
              "/variant1.m3u8",
              "/variant1.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(firstVariant1Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant1Playlist));
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    List<HlsMediaPlaylist> primaryPlaylists = new ArrayList<>();
    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        primaryPlaylists::add,
        BandwidthMeter.NO_OP);
    Uri variant0Uri = Uri.parse(mockWebServer.url("/variant0.m3u8").toString());
    Uri variant1Uri = Uri.parse(mockWebServer.url("/variant1.m3u8").toString());
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant0Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 11;
        });

    playlistTracker.refreshPlaylist(variant1Uri);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(variant1Uri));
    HlsMediaPlaylist variant1InitialSnapshot =
        playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ true);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 12;
        });
    HlsMediaPlaylist variant1RefreshedSnapshot =
        playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
    long initialStartTimeUs = playlistTracker.getInitialStartTimeUs();
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    assertThat(variant1InitialSnapshot).isNotNull();
    assertThat(variant1InitialSnapshot.hasProgramDateTime).isTrue();
    assertThat(variant1InitialSnapshot.startTimeUs).isEqualTo(initialStartTimeUs + 4_000_000L);
    assertThat(variant1RefreshedSnapshot).isNotNull();
    assertThat(variant1RefreshedSnapshot.hasProgramDateTime).isTrue();
    assertThat(variant1RefreshedSnapshot.startTimeUs).isEqualTo(initialStartTimeUs + 8_000_000L);
    assertThat(primaryPlaylists.get(primaryPlaylists.size() - 1))
        .isEqualTo(variant1RefreshedSnapshot);
  }

  @Test
  public void switchVariant_withoutProgramDateTime_keepsDateTimeFalse() throws Exception {
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1280000\n"
            + "/variant0.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2560000\n"
            + "/variant1.m3u8\n";
    String firstVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXTINF:4.00000,\n"
            + "v0_10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_11.ts\n";
    String secondVariant0Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "v0_11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v0_12.ts\n";
    String firstVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "v1_11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_12.ts\n";
    String secondVariant1Playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:12\n"
            + "#EXTINF:4.00000,\n"
            + "v1_12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "v1_13.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8",
              "/variant0.m3u8",
              "/variant0.m3u8",
              "/variant1.m3u8",
              "/variant1.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant0Playlist),
            new MockResponse().setResponseCode(200).setBody(firstVariant1Playlist),
            new MockResponse().setResponseCode(200).setBody(secondVariant1Playlist));
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            () -> ReleasableExecutor.from(directExecutor(), e -> {}));
    List<HlsMediaPlaylist> primaryPlaylists = new ArrayList<>();
    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        primaryPlaylists::add,
        BandwidthMeter.NO_OP);
    Uri variant0Uri = Uri.parse(mockWebServer.url("/variant0.m3u8").toString());
    Uri variant1Uri = Uri.parse(mockWebServer.url("/variant1.m3u8").toString());
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant0Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 11;
        });

    playlistTracker.refreshPlaylist(variant1Uri);
    RobolectricUtil.runMainLooperUntil(() -> playlistTracker.isSnapshotValid(variant1Uri));
    HlsMediaPlaylist variant1InitialSnapshot =
        playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ true);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000,
        () -> {
          HlsMediaPlaylist snapshot =
              playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
          return snapshot != null && snapshot.mediaSequence == 12;
        });
    HlsMediaPlaylist variant1RefreshedSnapshot =
        playlistTracker.getPlaylistSnapshot(variant1Uri, /* isForPlayback= */ false);
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    assertThat(variant1InitialSnapshot).isNotNull();
    assertThat(variant1InitialSnapshot.hasProgramDateTime).isFalse();
    assertThat(variant1InitialSnapshot.startTimeUs).isEqualTo(4_000_000L);
    assertThat(variant1RefreshedSnapshot).isNotNull();
    assertThat(variant1RefreshedSnapshot.hasProgramDateTime).isFalse();
    assertThat(variant1RefreshedSnapshot.startTimeUs).isEqualTo(8_000_000L);
    assertThat(primaryPlaylists.get(primaryPlaylists.size() - 1))
        .isEqualTo(variant1RefreshedSnapshot);
  }

  @Test
  public void refresh_statelessParserWithParts_doesNotDoubleCountParts() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String partOnlyPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-PART-INF:PART-TARGET=1.0\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXT-X-PART:DURATION=1.00000,URI=\"part10.0.ts\"\n";
    String oneSegmentWithTrailingPartPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-PART-INF:PART-TARGET=1.0\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXT-X-PART:DURATION=1.00000,URI=\"part11.0.ts\"\n";
    String nextSegmentPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {
              "/multivariant.m3u8", "/playlist.m3u8", "/playlist.m3u8", "/playlist.m3u8"
            },
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(partOnlyPlaylist),
            new MockResponse().setResponseCode(200).setBody(oneSegmentWithTrailingPartPlaylist),
            new MockResponse().setResponseCode(200).setBody(nextSegmentPlaylist));
    // Force tracker-level start-time derivation without parser-level previousPlaylist history.
    HlsPlaylistParserFactory statelessParserFactory =
        new HlsPlaylistParserFactory() {
          @Override
          public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser() {
            return new HlsPlaylistParser();
          }

          @Override
          public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(
              HlsMultivariantPlaylist multivariant,
              @Nullable HlsMediaPlaylist previousMediaPlaylist) {
            return new HlsPlaylistParser();
          }
        };
    DefaultHlsPlaylistTracker playlistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> new DefaultHttpDataSource.Factory().createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            statelessParserFactory,
            /* cmcdConfiguration= */ null,
            /* downloadExecutorSupplier= */ null);
    List<HlsMediaPlaylist> mediaPlaylists = new ArrayList<>();

    playlistTracker.start(
        Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
        new MediaSourceEventListener.EventDispatcher(),
        mediaPlaylists::add,
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000, () -> mediaPlaylists.size() >= 3);
    playlistTracker.stop();

    assertRequestUrlsCalled(httpUrls);
    HlsMediaPlaylist firstSnapshot = mediaPlaylists.get(0);
    HlsMediaPlaylist secondSnapshot = mediaPlaylists.get(1);
    HlsMediaPlaylist thirdSnapshot = mediaPlaylists.get(2);
    assertThat(firstSnapshot.hasProgramDateTime).isTrue();
    assertThat(secondSnapshot.hasProgramDateTime).isTrue();
    assertThat(secondSnapshot.startTimeUs).isEqualTo(firstSnapshot.startTimeUs);
    assertThat(thirdSnapshot.hasProgramDateTime).isTrue();
    assertThat(thirdSnapshot.startTimeUs).isEqualTo(firstSnapshot.startTimeUs + 4_000_000L);
  }

  @Test
  public void start_mediaSequenceJumpOverIntMax_doesNotThrow() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n";
    String secondMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-MEDIA-SEQUENCE:3000000000\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3000000000.ts\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/multivariant.m3u8", "/playlist.m3u8", "/playlist.m3u8"},
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondMediaPlaylist));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(1).mediaSequence).isEqualTo(3_000_000_000L);
    assertThat(mediaPlaylists.get(1).discontinuitySequence).isEqualTo(0);
    assertThat(mediaPlaylists.get(1).startTimeUs).isEqualTo(0L);
  }

  @Test
  public void refresh_loadedPlaylistWithOnlyParts_doesNotThrow() throws Exception {
    String multivariantPlaylist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1280000\n/playlist.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n";
    String secondMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-VERSION:6\n"
            + "#EXT-X-PART-INF:PART-TARGET=1.0\n"
            + "#EXT-X-MEDIA-SEQUENCE:11\n"
            + "#EXT-X-PART:DURATION=1.00000,URI=\"part11.0.ts\"\n";
    List<HttpUrl> httpUrls =
        enqueueWebServerResponses(
            new String[] {"/multivariant.m3u8", "/playlist.m3u8", "/playlist.m3u8"},
            new MockResponse().setResponseCode(200).setBody(multivariantPlaylist),
            new MockResponse().setResponseCode(200).setBody(firstMediaPlaylist),
            new MockResponse().setResponseCode(200).setBody(secondMediaPlaylist));

    List<HlsMediaPlaylist> mediaPlaylists =
        runPlaylistTrackerAndCollectMediaPlaylists(
            new DefaultHttpDataSource.Factory(),
            /* downloadExecutorSupplier= */ null,
            Uri.parse(mockWebServer.url("/multivariant.m3u8").toString()),
            /* awaitedMediaPlaylistCount= */ 2);

    assertRequestUrlsCalled(httpUrls);
    assertThat(mediaPlaylists.get(1).segments).isEmpty();
    assertThat(mediaPlaylists.get(1).trailingParts).hasSize(1);
    assertThat(mediaPlaylists.get(1).discontinuitySequence).isEqualTo(0);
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

  private static List<HlsMediaPlaylist> runPlaylistTrackerAndCollectMediaPlaylists(
      DataSource.Factory dataSourceFactory,
      @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier,
      Uri multivariantPlaylistUri,
      int awaitedMediaPlaylistCount)
      throws TimeoutException {
    return runPlaylistTrackerAndCollectMediaPlaylists(
        dataSourceFactory,
        downloadExecutorSupplier,
        new MediaSourceEventListener.EventDispatcher(),
        multivariantPlaylistUri,
        awaitedMediaPlaylistCount);
  }

  private static List<HlsMediaPlaylist> runPlaylistTrackerAndCollectMediaPlaylists(
      DataSource.Factory dataSourceFactory,
      @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier,
      MediaSourceEventListener.EventDispatcher eventDispatcher,
      Uri multivariantPlaylistUri,
      int awaitedMediaPlaylistCount)
      throws TimeoutException {
    return runPlaylistTrackerAndCollectMediaPlaylists(
        dataSourceFactory,
        downloadExecutorSupplier,
        eventDispatcher,
        multivariantPlaylistUri,
        awaitedMediaPlaylistCount,
        BandwidthMeter.NO_OP);
  }

  private static List<HlsMediaPlaylist> runPlaylistTrackerAndCollectMediaPlaylists(
      DataSource.Factory dataSourceFactory,
      @Nullable Supplier<ReleasableExecutor> downloadExecutorSupplier,
      MediaSourceEventListener.EventDispatcher eventDispatcher,
      Uri multivariantPlaylistUri,
      int awaitedMediaPlaylistCount,
      BandwidthMeter bandwidthMeter)
      throws TimeoutException {

    DefaultHlsPlaylistTracker defaultHlsPlaylistTracker =
        new DefaultHlsPlaylistTracker(
            dataType -> dataSourceFactory.createDataSource(),
            new DefaultLoadErrorHandlingPolicy(),
            new DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration= */ null,
            downloadExecutorSupplier);

    List<HlsMediaPlaylist> mediaPlaylists = new ArrayList<>();
    AtomicInteger playlistCounter = new AtomicInteger();
    defaultHlsPlaylistTracker.start(
        multivariantPlaylistUri,
        eventDispatcher,
        mediaPlaylist -> {
          mediaPlaylists.add(mediaPlaylist);
          playlistCounter.addAndGet(1);
        },
        bandwidthMeter);

    RobolectricUtil.runMainLooperUntil(
        /* maxTimeDiffMs= */ 10_000, // Account for scheduled playlist refresh delays
        () -> playlistCounter.get() >= awaitedMediaPlaylistCount);

    defaultHlsPlaylistTracker.stop();
    return mediaPlaylists;
  }

  private static void verifySteeredPathwayIds(
      List<LoadEventInfo> loadEventInfos,
      List<MediaLoadData> mediaLoadDatas,
      String... expectedPathwayIds) {
    ImmutableSet.Builder<String> mediaPlaylistLoadingSteeredPathwayIds = ImmutableSet.builder();
    for (int i = 0; i < loadEventInfos.size(); i++) {
      LoadEventInfo eventInfo = loadEventInfos.get(i);
      MediaLoadData mediaLoadData = mediaLoadDatas.get(i);
      if (eventInfo.uri.getPath() != null
          && eventInfo.uri.getPath().endsWith("multivariant.m3u8")) {
        // The multivariant playlist load event is initiated before the content steering manifest
        // is parsed, so its steered pathway ID must be null.
        assertWithMessage("loadEventInfos[%s]: %s", i, loadEventInfoString(eventInfo))
            .that(eventInfo.steeredPathwayId)
            .isNull();
      } else if (mediaLoadData.dataType == C.DATA_TYPE_STEERING_MANIFEST) {
        // Content steering manifest load events are decoupled from any specific steered pathway,
        // so their steered pathway ID must be null.
        assertWithMessage("loadEventInfos[%s]: %s", i, loadEventInfoString(eventInfo))
            .that(eventInfo.steeredPathwayId)
            .isNull();
      } else if (eventInfo.steeredPathwayId != null) {
        // Collect the steered pathway IDs from the media playlist requests.
        mediaPlaylistLoadingSteeredPathwayIds.add(eventInfo.steeredPathwayId);
      }
    }
    assertThat(mediaPlaylistLoadingSteeredPathwayIds.build())
        .containsExactlyElementsIn(expectedPathwayIds);
  }

  private static String loadEventInfoString(LoadEventInfo loadEventInfo) {
    return "LoadEventInfo{uri=" + loadEventInfo.uri + "}";
  }

  private static MockResponse getMockResponse(String assetFile) throws IOException {
    return new MockResponse().setResponseCode(200).setBody(new Buffer().write(getBytes(assetFile)));
  }

  private static byte[] getBytes(String filename) throws IOException {
    return TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), filename);
  }
}
