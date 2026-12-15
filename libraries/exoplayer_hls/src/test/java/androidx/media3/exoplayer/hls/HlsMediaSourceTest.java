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
package androidx.media3.exoplayer.hls;

import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.ParserException;
import androidx.media3.common.Player;
import androidx.media3.common.StreamKey;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeDataSet;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.TestUtil;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link HlsMediaSource}. */
@RunWith(AndroidJUnit4.class)
public class HlsMediaSourceTest {

  @Rule
  public ShadowMediaCodecConfig mediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Test
  public void loadLivePlaylist_noTargetLiveOffsetDefined_fallbackToThreeTargetDuration()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds but not hold back or part hold back.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24";
    // The playlist finishes 1 second before the current time, therefore there's a live edge
    // offset of 1 second.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from target duration (3 * 4 = 12 seconds) and then expressed
    // in relation to the live edge (12 + 1 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(13000);
    assertThat(window.liveConfiguration.minPlaybackSpeed).isEqualTo(1f);
    assertThat(window.liveConfiguration.maxPlaybackSpeed).isEqualTo(1f);
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void loadLivePlaylist_holdBackInPlaylist_targetLiveOffsetFromHoldBack()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds and a hold back of 12 seconds.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12";
    // The playlist finishes 1 second before the current time, therefore there's a live edge
    // offset of 1 second.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from hold back and then expressed in relation to the live
    // edge (+1 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(13000);
    assertThat(window.liveConfiguration.minPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.liveConfiguration.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void
      loadLivePlaylist_partHoldBackWithoutPartInformationInPlaylist_targetLiveOffsetFromHoldBack()
          throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a part hold back but not EXT-X-PART-INF. We should pick up the hold back.
    // The duration of the playlist is 16 seconds so that the defined hold back is within the live
    // window.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from hold back and then expressed in relation to the live
    // edge (+1 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(13000);
    assertThat(window.liveConfiguration.minPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.liveConfiguration.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void
      loadLivePlaylist_partHoldBackWithPartInformationInPlaylist_targetLiveOffsetFromPartHoldBack()
          throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 4 seconds, part hold back and EXT-X-PART-INF defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXT-X-PART-INF:PART-TARGET=0.5\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:05.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from part hold back and then expressed in relation to the
    // live edge (+1 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(4000);
    assertThat(window.liveConfiguration.minPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.liveConfiguration.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(window.defaultPositionUs).isEqualTo(0);
  }

  @Test
  public void loadLivePlaylist_withParts_defaultPositionPointsAtClosestIndependentPart()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 7 seconds, part hold back and EXT-X-PART-INF defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=2\n"
            + "#EXT-X-PART-INF:PART-TARGET=0.5\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.0.ts\",INDEPENDENT=YES\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.1.ts\"\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.2.ts\",INDEPENDENT=YES\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.3.ts\"\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.4.ts\",INDEPENDENT=YES\n"
            + "#EXT-X-PART:DURATION=0.5000,URI=\"fileSequence1.5.ts\"";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:08.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from part hold back and then expressed in relation to the
    // live edge (+1 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(3000);
    // The default position points the closest preceding independent part.
    assertThat(window.defaultPositionUs).isEqualTo(5000000);
  }

  @Test
  public void loadLivePlaylist_withNonPreciseStartTime_targetLiveOffsetFromStartTime()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds, and part hold back, hold back and start time
    // defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-START:TIME-OFFSET=-10\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3\n";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from start time (16 - 10 = 6) and then expressed in relation
    // to the live edge (17 - 6 = 11 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(11000);
    // The default position points to the segment containing the start time.
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void
      loadLivePlaylist_withNonPreciseStartTimeAndUserDefinedLiveOffset_startsFromPrecedingSegment()
          throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds, and part hold back, hold back and start time
    // defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-START:TIME-OFFSET=-10\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3\n";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(3000).build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(3000);
    // The default position points to the segment containing the start time.
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void loadLivePlaylist_withPreciseStartTime_targetLiveOffsetFromStartTime()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds, and part hold back, hold back and start time
    // defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-START:TIME-OFFSET=-10,PRECISE=YES\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = MediaItem.fromUri(playlistUri);
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from start time (16 - 10 = 6) and then expressed in relation
    // to the live edge (17 - 7 = 11 seconds).
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(11000);
    // The default position points to the start time.
    assertThat(window.defaultPositionUs).isEqualTo(6000000);
  }

  @Test
  public void loadLivePlaylist_withPreciseStartTimeAndUserDefinedLiveOffset_startsFromStartTime()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds, and part hold back, hold back and start time
    // defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-START:TIME-OFFSET=-10,PRECISE=YES\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3";
    // The playlist finishes 1 second before the current time.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:17.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(3000).build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(3000);
    // The default position points to the start time.
    assertThat(window.defaultPositionUs).isEqualTo(6000000);
  }

  @Test
  public void loadLivePlaylist_targetLiveOffsetInMediaItem_targetLiveOffsetPickedFromMediaItem()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a hold back of 12 seconds and a part hold back of 3 seconds.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12,PART-HOLD-BACK=3";
    // The playlist finishes 1 second before the current time. This should not affect the target
    // live offset set in the media item.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:05.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(1000).build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is picked from the media item and not adjusted.
    assertThat(window.liveConfiguration).isEqualTo(mediaItem.liveConfiguration);
    assertThat(window.defaultPositionUs).isEqualTo(0);
  }

  @Test
  public void loadLivePlaylist_noHoldBackInPlaylistAndNoPlaybackSpeedInMediaItem_usesUnitSpeed()
      throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has no hold back defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts";
    // The playlist finishes 1 second before the current time. This should not affect the target
    // live offset set in the media item.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:05.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(1000).build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration.minPlaybackSpeed).isEqualTo(1f);
    assertThat(window.liveConfiguration.maxPlaybackSpeed).isEqualTo(1f);
    assertThat(window.defaultPositionUs).isEqualTo(0);
  }

  @Test
  public void
      loadLivePlaylist_noHoldBackInPlaylistAndPlaybackSpeedInMediaItem_usesMediaItemConfiguration()
          throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has no hold back defined.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts";
    // The playlist finishes 1 second before the current time. This should not affect the target
    // live offset set in the media item.
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:05.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(1000)
                    .setMinPlaybackSpeed(0.94f)
                    .setMaxPlaybackSpeed(1.02f)
                    .build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration).isEqualTo(mediaItem.liveConfiguration);
    assertThat(window.defaultPositionUs).isEqualTo(0);
  }

  @Test
  public void
      loadLivePlaylist_targetLiveOffsetLargerThanLiveWindow_targetLiveOffsetIsWithinLiveWindow()
          throws TimeoutException, ParserException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 8 seconds and a hold back of 12 seconds.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.0+00:00\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24";
    // The playlist finishes 1 second before the live edge, therefore the live window duration is
    // 9 seconds (8 + 1).
    SystemClock.setCurrentTimeMillis(Util.parseXsDateTime("2020-01-01T00:00:09.0+00:00"));
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(20_000).build())
            .build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(mediaItem.liveConfiguration.targetOffsetMs)
        .isGreaterThan(Util.usToMs(window.durationUs));
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(9000);
  }

  @Test
  public void
      loadLivePlaylist_withoutProgramDateTime_targetLiveOffsetFromPlaylistNotAdjustedToLiveEdge()
          throws TimeoutException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    // The playlist has a duration of 16 seconds and a hold back of 12 seconds.
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK=12";
    // The playlist finishes 8 seconds before the current time.
    SystemClock.setCurrentTimeMillis(20000);
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is not adjusted to the live edge because the list does not have
    // program date time.
    assertThat(window.liveConfiguration.targetOffsetMs).isEqualTo(12000);
    assertThat(window.defaultPositionUs).isEqualTo(4000000);
  }

  @Test
  public void loadOnDemandPlaylist_withPreciseStartTime_setsDefaultPosition()
      throws TimeoutException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-START:TIME-OFFSET=15.000,PRECISE=YES"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence2.ts\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is not adjusted to the live edge because the list does not have
    // program date time.
    assertThat(window.liveConfiguration).isNull();
    assertThat(window.defaultPositionUs).isEqualTo(15000000);
  }

  @Test
  public void loadOnDemandPlaylist_withNonPreciseStartTime_setsDefaultPosition()
      throws TimeoutException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-START:TIME-OFFSET=15.000"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence2.ts\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    // The target live offset is not adjusted to the live edge because the list does not have
    // program date time.
    assertThat(window.liveConfiguration).isNull();
    assertThat(window.defaultPositionUs).isEqualTo(10000000);
  }

  @Test
  public void
      loadOnDemandPlaylist_withStartTimeBeforeTheBeginning_setsDefaultPositionToTheBeginning()
          throws TimeoutException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-START:TIME-OFFSET=-35.000"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence2.ts\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration).isNull();
    assertThat(window.defaultPositionUs).isEqualTo(0);
  }

  @Test
  public void loadOnDemandPlaylist_withStartTimeAfterTheNed_setsDefaultPositionToTheEnd()
      throws TimeoutException {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-START:TIME-OFFSET=35.000"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:10.0,\n"
            + "fileSequence2.ts\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    Timeline.Window window = timeline.getWindow(0, new Timeline.Window());
    assertThat(window.liveConfiguration).isNull();
    assertThat(window.defaultPositionUs).isEqualTo(20000000);
  }

  @Test
  public void
      loadMultivariantPlaylist_withMultipleNamedAudioAndSubtitleRenditions_createsExpectedTracks()
          throws TimeoutException {
    String multivariantUri = "fake://foo.bar/media0/playlist.m3u8";
    String firstMediaPlaylistUri = "https://test.test/test1.m3u8";
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-INDEPENDENT-SEGMENTS"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=20000,CODECS=\"avc1.4d401f,mp4a.40.2\","
            + "RESOLUTION=640x360,AUDIO=\"audio_1\",SUBTITLES=\"subtitles_1\"\n"
            + "https://test.test/test1.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=30000,CODECS=\"avc1.4d401f,mp4a.40.2\","
            + "RESOLUTION=1024x768,AUDIO=\"audio_2\",SUBTITLES=\"subtitles_2\"\n"
            + "https://test.test/test2.m3u8\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"en\",NAME=\"English\","
            + "GROUP-ID=\"audio_1\",URI=\"https://test.test/audio1en.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"en\",NAME=\"English\","
            + "GROUP-ID=\"audio_2\",URI=\"https://test.test/audio2en.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"fr\",NAME=\"français\","
            + "GROUP-ID=\"audio_1\",URI=\"https://test.test/audio1fr.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"fr\",NAME=\"français\","
            + "GROUP-ID=\"audio_2\",URI=\"https://test.test/audio2fr.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"de\",NAME=\"Deutsch\","
            + "GROUP-ID=\"subtitles_1\",URI=\"https://test.test/subtitles1sw.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"de\",NAME=\"Deutsch\","
            + "GROUP-ID=\"subtitles_2\",URI=\"https://test.test/subtitles2sw.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"zh\",NAME=\"中国人\","
            + "GROUP-ID=\"subtitles_1\",URI=\"https://test.test/subtitles1zh.m3u8\"\n"
            + "#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"zh\",NAME=\"中国人\","
            + "GROUP-ID=\"subtitles_2\",URI=\"https://test.test/subtitles2zh.m3u8\"\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXTINF:10.0,\n"
            + "segment.mp4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory =
        createHlsMediaSourceFactory(
            multivariantUri, multivariantPlaylist, firstMediaPlaylistUri, firstMediaPlaylist);
    MediaItem mediaItem = new MediaItem.Builder().setUri(multivariantUri).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);

    TrackGroupArray trackGroupArray = prepareAndWaitForTracks(mediaSource);

    assertThat(trackGroupArray.length).isEqualTo(8);
    ImmutableList<TrackGroup> groups =
        ImmutableList.of(
            trackGroupArray.get(0),
            trackGroupArray.get(1),
            trackGroupArray.get(2),
            trackGroupArray.get(3),
            trackGroupArray.get(4),
            trackGroupArray.get(5),
            trackGroupArray.get(6),
            trackGroupArray.get(7));
    assertThat(groups.stream().mapToInt(group -> group.type))
        .containsExactly(
            C.TRACK_TYPE_VIDEO,
            C.TRACK_TYPE_AUDIO,
            C.TRACK_TYPE_AUDIO,
            C.TRACK_TYPE_TEXT,
            C.TRACK_TYPE_TEXT,
            C.TRACK_TYPE_METADATA,
            C.TRACK_TYPE_METADATA,
            C.TRACK_TYPE_METADATA);
    assertThat(
            groups.stream()
                .filter(group -> group.type != C.TRACK_TYPE_METADATA)
                .mapToInt(group -> group.length))
        .containsExactly(2, 1, 1, 1, 1);
    assertThat(
            groups.stream()
                .filter(group -> group.type == C.TRACK_TYPE_AUDIO)
                .map(group -> group.getFormat(0).language))
        .containsExactly("en", "fr");
    assertThat(
            groups.stream()
                .filter(group -> group.type == C.TRACK_TYPE_TEXT)
                .map(group -> group.getFormat(0).language))
        .containsExactly("de", "zh");
  }

  @Test
  public void loadMultivariantPlaylist_withVideoRange_setsColorInfoOnVideoTracks()
      throws TimeoutException {
    String multivariantUri = "fake://foo.bar/media0/playlist.m3u8";
    String firstMediaPlaylistUri = "https://test.test/pq.m3u8";
    String multivariantPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-INDEPENDENT-SEGMENTS\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=8000000,CODECS=\"hvc1.2.4.L153.B0\","
            + "RESOLUTION=3840x2160,VIDEO-RANGE=PQ\n"
            + "https://test.test/pq.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=6000000,CODECS=\"hvc1.2.4.L153.B0\","
            + "RESOLUTION=3840x2160,VIDEO-RANGE=HLG\n"
            + "https://test.test/hlg.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=4000000,CODECS=\"hvc1.1.4.L153.B0\","
            + "RESOLUTION=3840x2160,VIDEO-RANGE=SDR\n"
            + "https://test.test/sdr.m3u8\n";
    String firstMediaPlaylist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXTINF:10.0,\n"
            + "segment.mp4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource mediaSource =
        createHlsMediaSourceFactory(
                multivariantUri, multivariantPlaylist, firstMediaPlaylistUri, firstMediaPlaylist)
            .createMediaSource(MediaItem.fromUri(multivariantUri));

    TrackGroupArray trackGroupArray = prepareAndWaitForTracks(mediaSource);

    TrackGroup videoGroup = trackGroupArray.get(0);
    assertThat(videoGroup.type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(videoGroup.length).isEqualTo(3);
    assertThat(videoGroup.getFormat(0).colorInfo)
        .isEqualTo(new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build());
    assertThat(videoGroup.getFormat(1).colorInfo)
        .isEqualTo(new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_HLG).build());
    assertThat(videoGroup.getFormat(2).colorInfo).isNull();
  }

  @Test
  public void refreshPlaylist_targetLiveOffsetRemainsInWindow()
      throws TimeoutException, IOException {
    String playlistUri1 = "fake://foo.bar/media0/playlist1.m3u8";
    // The playlist has a duration of 16 seconds and a hold back of 12 seconds.
    String playlist1 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK:12";
    // The second playlist defines a different hold back.
    String playlistUri2 = "fake://foo.bar/media0/playlist2.m3u8";
    String playlist2 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:4\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence4.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence5.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence6.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence7.ts\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK:14";
    // The third playlist has a duration of 8 seconds.
    String playlistUri3 = "fake://foo.bar/media0/playlist3.m3u8";
    String playlist3 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:4\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence8.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence9.ts\n"
            + "#EXTINF:4.00000,\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK:12";
    // The third playlist has a duration of 16 seconds but the target live offset should remain at
    // 8 seconds.
    String playlistUri4 = "fake://foo.bar/media0/playlist4.m3u8";
    String playlist4 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:4\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:4\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence10.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence11.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence12.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence13.ts\n"
            + "#EXTINF:4.00000,\n"
            + "#EXT-X-SERVER-CONTROL:HOLD-BACK:12";

    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri1, playlist1);
    MediaItem mediaItem = new MediaItem.Builder().setUri(playlistUri1).build();
    HlsMediaSource mediaSource = factory.createMediaSource(mediaItem);
    HlsMediaPlaylist secondPlaylist = parseHlsMediaPlaylist(playlistUri2, playlist2);
    HlsMediaPlaylist thirdPlaylist = parseHlsMediaPlaylist(playlistUri3, playlist3);
    HlsMediaPlaylist fourthPlaylist = parseHlsMediaPlaylist(playlistUri4, playlist4);
    List<Timeline> timelines = new ArrayList<>();
    MediaSource.MediaSourceCaller mediaSourceCaller = (source, timeline) -> timelines.add(timeline);

    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelines.size() == 1);
    mediaSource.onPrimaryPlaylistRefreshed(secondPlaylist);
    runMainLooperUntil(() -> timelines.size() == 2);
    mediaSource.onPrimaryPlaylistRefreshed(thirdPlaylist);
    runMainLooperUntil(() -> timelines.size() == 3);
    mediaSource.onPrimaryPlaylistRefreshed(fourthPlaylist);
    runMainLooperUntil(() -> timelines.size() == 4);

    Timeline.Window window = new Timeline.Window();
    assertThat(timelines.get(0).getWindow(0, window).liveConfiguration.targetOffsetMs)
        .isEqualTo(12000);
    assertThat(timelines.get(1).getWindow(0, window).liveConfiguration.targetOffsetMs)
        .isEqualTo(12000);
    assertThat(timelines.get(2).getWindow(0, window).liveConfiguration.targetOffsetMs)
        .isEqualTo(8000);
    assertThat(timelines.get(3).getWindow(0, window).liveConfiguration.targetOffsetMs)
        .isEqualTo(8000);
  }

  @Test
  public void refresh_dateTimeRemoved_updatesWindowStartAndPeriodPos() throws Exception {
    String playlistUri = "fake://foo.bar/media0/playlist.m3u8";
    String playlist1 =
        "#EXTM3U\n"
            + "#EXT-X-PROGRAM-DATE-TIME:2020-01-01T00:00:00.000Z\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence0.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence1.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n";
    String playlist2 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:2\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-MEDIA-SEQUENCE:2\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence2.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence3.ts\n"
            + "#EXT-X-DISCONTINUITY\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence4.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence5.ts\n";
    String playlist3 =
        "#EXTM3U\n"
            + "#EXT-X-TARGETDURATION:60\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-DISCONTINUITY-SEQUENCE:1\n"
            + "#EXT-X-MEDIA-SEQUENCE:4\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence4.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence5.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence6.ts\n"
            + "#EXTINF:4.00000,\n"
            + "fileSequence7.ts\n";
    FakeDataSet fakeDataSet = new FakeDataSet().setData(playlistUri, Util.getUtf8Bytes(playlist1));
    HlsMediaSource mediaSource =
        new HlsMediaSource.Factory(dataType ->
                new FakeDataSource.Factory().setFakeDataSet(fakeDataSet).createDataSource())
            .setElapsedRealTimeOffsetMs(0)
            .createMediaSource(MediaItem.fromUri(playlistUri));
    List<Timeline> timelines = new ArrayList<>();
    MediaSource.MediaSourceCaller mediaSourceCaller = (source, timeline) -> timelines.add(timeline);

    mediaSource.prepareSource(mediaSourceCaller, PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> timelines.size() == 1);
    fakeDataSet.setData(playlistUri, Util.getUtf8Bytes(playlist2));
    runMainLooperUntil(/* maxTimeDiffMs= */ 10_000, () -> timelines.size() == 2);
    fakeDataSet.setData(playlistUri, Util.getUtf8Bytes(playlist3));
    runMainLooperUntil(/* maxTimeDiffMs= */ 10_000, () -> timelines.size() == 3);
    mediaSource.releaseSource(mediaSourceCaller);

    long initialWindowStartTimeMs = Util.parseXsDateTime("2020-01-01T00:00:00.000Z");
    Timeline.Window window = new Timeline.Window();
    Timeline.Period period = new Timeline.Period();
    Timeline timeline0 = timelines.get(0);
    assertThat(timeline0.getWindow(0, window).windowStartTimeMs)
        .isEqualTo(initialWindowStartTimeMs);
    assertThat(window.positionInFirstPeriodUs).isEqualTo(0L);
    assertThat(timeline0.getPeriod(0, period).positionInWindowUs).isEqualTo(0L);
    Timeline timeline1 = timelines.get(1);
    assertThat(timeline1.getWindow(0, window).windowStartTimeMs)
        .isEqualTo(initialWindowStartTimeMs + 8_000L);
    assertThat(window.positionInFirstPeriodUs).isEqualTo(8_000_000L);
    assertThat(timeline1.getPeriod(0, period).positionInWindowUs).isEqualTo(-8_000_000L);
    Timeline timeline2 = timelines.get(2);
    assertThat(timeline2.getWindow(0, window).windowStartTimeMs)
        .isEqualTo(initialWindowStartTimeMs + 16_000L);
    assertThat(window.positionInFirstPeriodUs).isEqualTo(16_000_000L);
    assertThat(timeline2.getPeriod(0, period).positionInWindowUs).isEqualTo(-16_000_000L);
  }

  @Test
  public void canUpdateMediaItem_withIrrelevantFieldsChanged_returnsTrue() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2000).build())
            .build();
    MediaItem updatedMediaItem =
        TestUtil.buildFullyCustomizedMediaItem()
            .buildUpon()
            .setUri(playlistUri)
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2000).build())
            .build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_withNullLocalConfiguration_returnsFalse() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setMediaId("id").build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedUri_returnsFalse() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem = new MediaItem.Builder().setUri(playlistUri).build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setUri("http://test2.test").build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedStreamKeys_returnsFalse() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 1, /* streamIndex= */ 0)))
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setStreamKeys(
                ImmutableList.of(new StreamKey(/* groupIndex= */ 2, /* streamIndex= */ 2)))
            .build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedDrmConfiguration_returnsFalse() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).build())
            .build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void canUpdateMediaItem_withChangedLiveConfiguration_returnsFalse() {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2000).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setUri(playlistUri)
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5000).build())
            .build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void updateMediaItem_createsTimelineWithUpdatedItem() throws Exception {
    String playlistUri = "http://test.test";
    MediaItem initialMediaItem = new MediaItem.Builder().setUri(playlistUri).setTag("tag1").build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setUri(playlistUri).setTag("tag2").build();
    String playlist =
        "#EXTM3U\n"
            + "#EXT-X-PLAYLIST-TYPE:VOD\n"
            + "#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-ENDLIST";
    HlsMediaSource.Factory factory = createHlsMediaSourceFactory(playlistUri, playlist);
    HlsMediaSource mediaSource = factory.createMediaSource(initialMediaItem);

    mediaSource.updateMediaItem(updatedMediaItem);
    Timeline timeline = prepareAndWaitForTimeline(mediaSource);

    assertThat(timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window()).mediaItem)
        .isEqualTo(updatedMediaItem);
  }

  @Test
  public void selectTracks_withOptionalMetadataTracks_appliesUpdatesSuccessfully()
      throws Exception {
    Context applicationContext = ApplicationProvider.getApplicationContext();
    ExoPlayer player =
        new ExoPlayer.Builder(applicationContext)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaItem(MediaItem.fromUri("asset:///media/cmaf/multi-segment/playlist.m3u8"));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    Tracks tracksAllEnabled = player.getCurrentTracks();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    Tracks tracksDisabledAudio = player.getCurrentTracks();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    Tracks tracksDisabledAudioAndVideo = player.getCurrentTracks();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    Tracks tracksDisabledVideo = player.getCurrentTracks();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    Tracks tracksAllEnabled2 = player.getCurrentTracks();
    player.release();
    surface.release();

    String videoGroupId =
        tracksAllEnabled.getGroups().stream()
            .filter(group -> group.getType() == C.TRACK_TYPE_VIDEO)
            .map(group -> group.getMediaTrackGroup().id)
            .findFirst()
            .get();
    String audioGroupId =
        tracksAllEnabled.getGroups().stream()
            .filter(group -> group.getType() == C.TRACK_TYPE_AUDIO)
            .map(group -> group.getMediaTrackGroup().id)
            .findFirst()
            .get();
    assertThat(tracksAllEnabled.isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    assertThat(tracksAllEnabled.isTypeSelected(C.TRACK_TYPE_VIDEO)).isTrue();
    assertThat(tracksAllEnabled.isTypeSelected(C.TRACK_TYPE_METADATA)).isTrue();
    assertThat(
            tracksAllEnabled.getGroups().stream()
                .filter(group -> group.isSelected() && group.getType() == C.TRACK_TYPE_METADATA))
        .hasSize(2);
    assertThat(tracksDisabledAudio.isTypeSelected(C.TRACK_TYPE_AUDIO)).isFalse();
    assertThat(tracksDisabledAudio.isTypeSelected(C.TRACK_TYPE_VIDEO)).isTrue();
    assertThat(tracksDisabledAudio.isTypeSelected(C.TRACK_TYPE_METADATA)).isTrue();
    assertThat(
            tracksDisabledAudio.getGroups().stream()
                .filter(group -> group.isSelected() && group.getType() == C.TRACK_TYPE_METADATA)
                .map(group -> group.getTrackFormat(0).primaryTrackGroupId))
        .containsExactly(videoGroupId);
    assertThat(tracksDisabledAudioAndVideo.isTypeSelected(C.TRACK_TYPE_AUDIO)).isFalse();
    assertThat(tracksDisabledAudioAndVideo.isTypeSelected(C.TRACK_TYPE_VIDEO)).isFalse();
    assertThat(tracksDisabledAudioAndVideo.isTypeSelected(C.TRACK_TYPE_METADATA)).isFalse();
    assertThat(tracksDisabledVideo.isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    assertThat(tracksDisabledVideo.isTypeSelected(C.TRACK_TYPE_VIDEO)).isFalse();
    assertThat(tracksDisabledVideo.isTypeSelected(C.TRACK_TYPE_METADATA)).isTrue();
    assertThat(
            tracksDisabledVideo.getGroups().stream()
                .filter(group -> group.isSelected() && group.getType() == C.TRACK_TYPE_METADATA)
                .map(group -> group.getTrackFormat(0).primaryTrackGroupId))
        .containsExactly(audioGroupId);
    assertThat(tracksAllEnabled2).isEqualTo(tracksAllEnabled);
  }

  private static HlsMediaSource.Factory createHlsMediaSourceFactory(
      String playlistUri, String playlist) {
    return createHlsMediaSourceFactory(
        playlistUri, playlist, /* playlistUri2= */ null, /* playlist2= */ null);
  }

  private static HlsMediaSource.Factory createHlsMediaSourceFactory(
      String playlistUri1,
      String playlist1,
      @Nullable String playlistUri2,
      @Nullable String playlist2) {
    FakeDataSet fakeDataSet = new FakeDataSet().setData(playlistUri1, Util.getUtf8Bytes(playlist1));
    if (playlistUri2 != null && playlist2 != null) {
      fakeDataSet.setData(playlistUri2, Util.getUtf8Bytes(playlist2));
    }
    return new HlsMediaSource.Factory(
            dataType -> new FakeDataSource.Factory().setFakeDataSet(fakeDataSet).createDataSource())
        .setElapsedRealTimeOffsetMs(0);
  }

  /** Prepares the media source and waits until the timeline is updated. */
  private static Timeline prepareAndWaitForTimeline(HlsMediaSource mediaSource)
      throws TimeoutException {
    AtomicReference<Timeline> receivedTimeline = new AtomicReference<>();
    mediaSource.prepareSource(
        (source, timeline) -> receivedTimeline.set(timeline), PlayerId.UNSET, BandwidthMeter.NO_OP);
    runMainLooperUntil(() -> receivedTimeline.get() != null);
    return receivedTimeline.get();
  }

  private static TrackGroupArray prepareAndWaitForTracks(HlsMediaSource mediaSource)
      throws TimeoutException {
    Timeline timeline = prepareAndWaitForTimeline(mediaSource);
    MediaPeriod mediaPeriod =
        mediaSource.createPeriod(
            new MediaSource.MediaPeriodId(
                timeline.getUidOfPeriod(/* periodIndex= */ 0), /* windowSequenceNumber= */ 0),
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* startPositionUs= */ 0);
    AtomicBoolean onPreparedCalled = new AtomicBoolean();
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            onPreparedCalled.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    runMainLooperUntil(onPreparedCalled::get);
    return mediaPeriod.getTrackGroups();
  }

  private static HlsMediaPlaylist parseHlsMediaPlaylist(String playlistUri, String playlist)
      throws IOException {
    return (HlsMediaPlaylist)
        new HlsPlaylistParser()
            .parse(Uri.parse(playlistUri), new ByteArrayInputStream(Util.getUtf8Bytes(playlist)));
  }
}
