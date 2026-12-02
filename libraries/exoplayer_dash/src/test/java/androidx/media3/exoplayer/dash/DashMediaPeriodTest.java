/*
 * Copyright (C) 2018 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.net.Uri;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.TrackGroup;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.dash.PlayerEmsgHandler.PlayerEmsgCallback;
import androidx.media3.exoplayer.dash.manifest.AdaptationSet;
import androidx.media3.exoplayer.dash.manifest.DashManifest;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.CompositeSequenceableLoaderFactory;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.source.chunk.BaseMediaChunk;
import androidx.media3.exoplayer.source.chunk.BaseMediaChunkOutput;
import androidx.media3.exoplayer.source.chunk.ChunkHolder;
import androidx.media3.exoplayer.source.chunk.ChunkSampleStream;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoaderErrorThrower;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.MediaPeriodAsserts;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;

/** Unit tests for {@link DashMediaPeriod}. */
@RunWith(AndroidJUnit4.class)
public final class DashMediaPeriodTest {

  @Test
  public void getStreamKeys_isCompatibleWithDashManifestFilter() throws IOException {
    // Test manifest which covers various edge cases:
    //  - Multiple periods.
    //  - Single and multiple representations per adaptation set.
    //  - Switch descriptors combining multiple adaptations sets.
    //  - Embedded track groups.
    // All cases are deliberately combined in one test to catch potential indexing problems which
    // only occur in combination.
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_stream_keys");

    // Ignore embedded metadata as we don't want to select primary group just to get embedded track.
    MediaPeriodAsserts.assertGetStreamKeysAndManifestFilterIntegration(
        DashMediaPeriodTest::createDashMediaPeriod,
        manifest,
        /* periodIndex= */ 1,
        /* ignoredMimeType= */ "application/x-emsg");
  }

  @Test
  public void adaptationSetSwitchingProperty_mergesTrackGroups() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_switching_property");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect the three adaptation sets with the switch descriptor to be merged, retaining the
    // representations in their original order.
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "3000000000",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format,
                adaptationSets.get(2).representations.get(0).format,
                adaptationSets.get(2).representations.get(1).format,
                adaptationSets.get(3).representations.get(0).format),
            new TrackGroup(
                /* id= */ "3000000003", adaptationSets.get(1).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void
      adaptationSetSwitchingProperty_withIncompatibleFormats_mergesOnlyCompatibleTrackGroups()
          throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_switching_property_incompatible");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // Only the two matching pairs of adaptation sets should be merged.
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(/* id= */ "0", adaptationSets.get(0).representations.get(0).format),
            new TrackGroup(
                /* id= */ "1",
                adaptationSets.get(1).representations.get(0).format,
                adaptationSets.get(3).representations.get(0).format),
            new TrackGroup(
                /* id= */ "2",
                adaptationSets.get(2).representations.get(0).format,
                adaptationSets.get(4).representations.get(0).format),
            new TrackGroup(/* id= */ "5", adaptationSets.get(5).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void trickPlayProperty_mergesTrackGroups() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_trick_play_property");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect the trick play adaptation sets to be merged with the ones to which they refer,
    // retaining representations in their original order.
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "3000000000",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format,
                adaptationSets.get(1).representations.get(0).format),
            new TrackGroup(
                /* id= */ "3000000002",
                adaptationSets.get(2).representations.get(0).format,
                adaptationSets.get(2).representations.get(1).format,
                adaptationSets.get(3).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void trickPlayProperty_withMultipleIds_mergesTrackGroups() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_trick_play_property_multiple_ids");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "3000000000",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format,
                adaptationSets.get(1).representations.get(0).format,
                adaptationSets.get(2).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void trickPlayProperty_withIncompatibleFormats_mergesOnlyCompatibleTrackGroups()
      throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_trick_play_property_incompatible");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect the trick play adaptation sets to be merged with the ones to which they refer,
    // retaining representations in their original order, except when their properties differ.
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "3000000000",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format,
                adaptationSets.get(1).representations.get(0).format),
            new TrackGroup(
                /* id= */ "3000000002",
                adaptationSets.get(2).representations.get(0).format,
                adaptationSets.get(2).representations.get(1).format),
            new TrackGroup(
                /* id= */ "3000000003", adaptationSets.get(3).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void adaptationSetSwitchingProperty_andTrickPlayProperty_mergesTrackGroups()
      throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_switching_and_trick_play_property");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect all adaptation sets to be merged into one group, retaining representations in their
    // original order.
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "3000000000",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format,
                adaptationSets.get(1).representations.get(0).format,
                adaptationSets.get(2).representations.get(0).format,
                adaptationSets.get(2).representations.get(1).format,
                adaptationSets.get(3).representations.get(0).format));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void cea608AccessibilityDescriptor_createsCea608TrackGroup() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_cea_608_accessibility");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect three track groups. The first containing the video representations,
    // and the other two containing the embedded CEA-608 tracks.
    Format.Builder cea608FormatBuilder =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608);
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "123",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "123:cc:1",
                cea608FormatBuilder
                    .setId("123:cea608:1")
                    .setLanguage("eng")
                    .setAccessibilityChannel(1)
                    .setPrimaryTrackGroupId("123")
                    .build()),
            new TrackGroup(
                /* id= */ "123:cc:3",
                cea608FormatBuilder
                    .setId("123:cea608:3")
                    .setLanguage("deu")
                    .setAccessibilityChannel(3)
                    .setPrimaryTrackGroupId("123")
                    .build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void cea708AccessibilityDescriptor_createsCea708TrackGroup() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_cea_708_accessibility");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // We expect three track groups. The first containing the video representations,
    // and the other two containing the embedded CEA-708 tracks.
    Format.Builder cea608FormatBuilder =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA708);
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "123",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "123:cc:1",
                cea608FormatBuilder
                    .setId("123:cea708:1")
                    .setLanguage("eng")
                    .setAccessibilityChannel(1)
                    .setPrimaryTrackGroupId("123")
                    .build()),
            new TrackGroup(
                /* id= */ "123:cc:2",
                cea608FormatBuilder
                    .setId("123:cea708:2")
                    .setLanguage("deu")
                    .setAccessibilityChannel(2)
                    .setPrimaryTrackGroupId("123")
                    .build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void getTrackGroups_cea608WithoutValue_usesFallbackId() throws IOException {
    String manifestXml =
        TestUtil.getString(
                ApplicationProvider.getApplicationContext(),
                "media/mpd/sample_mpd_cea_608_accessibility")
            .replace(" value=\"CC1=eng;CC3=deu\"", "");
    DashManifest manifest = parseManifestXml(manifestXml);
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "123",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "123:cc",
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.APPLICATION_CEA608)
                    .setId("123:cea608")
                    .setPrimaryTrackGroupId("123")
                    .build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void getTrackGroups_duplicateCea608Channels_keepsFirst() throws IOException {
    String manifestXml =
        TestUtil.getString(
                ApplicationProvider.getApplicationContext(),
                "media/mpd/sample_mpd_cea_608_accessibility")
            .replace("CC1=eng;CC3=deu", "CC3=deu;CC1=eng;CC3=fra");
    DashManifest manifest = parseManifestXml(manifestXml);
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    Format.Builder cea608FormatBuilder =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608);
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "123",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "123:cc:3",
                cea608FormatBuilder
                    .setId("123:cea608:3")
                    .setLanguage("deu")
                    .setAccessibilityChannel(3)
                    .setPrimaryTrackGroupId("123")
                    .build()),
            new TrackGroup(
                /* id= */ "123:cc:1",
                cea608FormatBuilder
                    .setId("123:cea608:1")
                    .setLanguage("eng")
                    .setAccessibilityChannel(1)
                    .setPrimaryTrackGroupId("123")
                    .build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void getTrackGroups_duplicateCea608WithInvalidEntry_usesFallback() throws IOException {
    String manifestXml =
        TestUtil.getString(
                ApplicationProvider.getApplicationContext(),
                "media/mpd/sample_mpd_cea_608_accessibility")
            .replace("CC1=eng;CC3=deu", "CC1=eng;CC1=deu;invalid");
    DashManifest manifest = parseManifestXml(manifestXml);
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "123",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "123:cc",
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.APPLICATION_CEA608)
                    .setId("123:cea608")
                    .setPrimaryTrackGroupId("123")
                    .build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void inbandEventStream_createsEmsgTrackGroups() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_inband_event_stream");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;
    // We expect 4 sets: 2 video sets, and 2 embedded EMSG tracks (one for each video set).
    Format.Builder emsgFormatBuilder =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_EMSG);
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(
                /* id= */ "100",
                adaptationSets.get(0).representations.get(0).format,
                adaptationSets.get(0).representations.get(1).format),
            new TrackGroup(
                /* id= */ "100:emsg",
                emsgFormatBuilder.setId("100:emsg").setPrimaryTrackGroupId("100").build()),
            new TrackGroup(/* id= */ "101", adaptationSets.get(1).representations.get(0).format),
            new TrackGroup(
                /* id= */ "101:emsg",
                emsgFormatBuilder.setId("101:emsg").setPrimaryTrackGroupId("101").build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void getTrackGroups_withAlternativeMpdEventStream_createsEmsgTrackGroups()
      throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_alternative_mpd_replace");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;
    Format.Builder emsgFormatBuilder =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_EMSG);
    TrackGroupArray expectedTrackGroups =
        new TrackGroupArray(
            new TrackGroup(/* id= */ "0", adaptationSets.get(0).representations.get(0).format),
            new TrackGroup(
                /* id= */ "urn:mpeg:dash:event:alternativeMPD:replace:2025/replace-main:0",
                emsgFormatBuilder
                    .setId("urn:mpeg:dash:event:alternativeMPD:replace:2025/replace-main")
                    .build()),
            new TrackGroup(
                /* id= */ "urn:mpeg:dash:event:alternative:replace:2025/:1",
                emsgFormatBuilder.setId("urn:mpeg:dash:event:alternative:replace:2025/").build()));

    MediaPeriodAsserts.assertTrackGroups(dashMediaPeriod, expectedTrackGroups);
  }

  @Test
  public void buildSampleStream_enclosesAllClosedCaptions() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_cea_608_accessibility");
    DashChunkSource.Factory factory = mock(DashChunkSource.Factory.class);
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, factory, 0);

    ExoTrackSelection primaryTrackSelection =
        new FixedTrackSelection(dashMediaPeriod.getTrackGroups().get(0), /* track= */ 0);

    ImmutableList<Format> closedCaptionsFormats =
        ImmutableList.of(
            dashMediaPeriod
                .getTrackGroups()
                .get(1)
                .getFormat(0)
                .buildUpon()
                .setPrimaryTrackGroupId(null)
                .build(),
            dashMediaPeriod
                .getTrackGroups()
                .get(2)
                .getFormat(0)
                .buildUpon()
                .setPrimaryTrackGroupId(null)
                .build());

    SampleStream[] streams = new SampleStream[4];
    long unused =
        dashMediaPeriod.selectTracks(
            new ExoTrackSelection[] {primaryTrackSelection},
            new boolean[4],
            streams,
            new boolean[4],
            /* positionUs= */ 0L);

    // Mockito's ArgumentCaptor.forClass(List.class) erases the generic type List<Format>,
    // so we must cast it and suppress the unchecked warning.
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Format>> closedCaptionFormatsCaptor = ArgumentCaptor.forClass(List.class);

    verify(factory)
        .createDashChunkSource(
            any(),
            any(),
            any(),
            anyInt(),
            any(),
            any(),
            anyInt(),
            anyLong(),
            anyBoolean(),
            closedCaptionFormatsCaptor.capture(),
            any(),
            any(),
            any(),
            any(),
            any());

    assertThat(closedCaptionFormatsCaptor.getValue())
        .containsExactlyElementsIn(closedCaptionsFormats)
        .inOrder();
  }

  @Test
  public void selectTracks_withEmptySegmentTimeline_doesNotCrash() throws IOException {
    DashManifest manifest = parseManifest("media/dash/empty-segment-timeline/sample.mpd");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    ExoTrackSelection trackSelection =
        new FixedTrackSelection(dashMediaPeriod.getTrackGroups().get(0), /* track= */ 0);
    SampleStream[] sampleStreams = new SampleStream[1];

    long unused =
        dashMediaPeriod.selectTracks(
            new ExoTrackSelection[] {trackSelection},
            new boolean[1],
            sampleStreams,
            new boolean[1],
            /* positionUs= */ 0L);

    assertThat(sampleStreams[0]).isNotNull();
  }

  @Test
  public void selectTracks_syncAudioTrack_reportsZeroStreamFlags() throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_vod");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    TrackGroupArray trackGroups = dashMediaPeriod.getTrackGroups();
    // Track group 0 is video (avc1), track group 1 is audio (mp4a.40.2).
    ExoTrackSelection videoSelection = new FixedTrackSelection(trackGroups.get(0), /* track= */ 0);
    ExoTrackSelection audioSelection = new FixedTrackSelection(trackGroups.get(1), /* track= */ 0);
    SampleStream[] sampleStreams = new SampleStream[2];

    long unused =
        dashMediaPeriod.selectTracks(
            new ExoTrackSelection[] {videoSelection, audioSelection},
            new boolean[2],
            sampleStreams,
            new boolean[2],
            /* positionUs= */ 1_000_000L);

    // Video stream with mid-segment resumption (first chunk start 0 < seek position 1s) has
    // preroll.
    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    // Sync audio track discards samples up to start time; reports 0.
    assertThat(sampleStreams[1].getFlags()).isEqualTo(0);
  }

  @Test
  public void selectTracks_midSegmentResumption_videoApv_reportsFlagHasPreroll()
      throws IOException {
    String apvManifestXml =
        TestUtil.getString(ApplicationProvider.getApplicationContext(), "media/mpd/sample_mpd_vod")
            .replace("mimeType=\"video/mp4\"", "mimeType=\"" + MimeTypes.VIDEO_APV + "\"")
            .replace("codecs=\"avc1.4d401e\"", "");
    DashManifest manifest = parseManifestXml(apvManifestXml);
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    TrackGroupArray trackGroups = dashMediaPeriod.getTrackGroups();
    ExoTrackSelection selection = new FixedTrackSelection(trackGroups.get(0), /* track= */ 0);
    SampleStream[] sampleStreams = new SampleStream[1];

    long unused =
        dashMediaPeriod.selectTracks(
            new ExoTrackSelection[] {selection},
            new boolean[1],
            sampleStreams,
            new boolean[1],
            /* positionUs= */ 1_000_000L);

    // Even though APV only contains sync frames, it is a video format and SampleQueue does not
    // discard samples to start time; preroll flag must be reported.
    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  @Test
  public void setUsesStreamPrerollFlags_afterSelectTracks_clearsInitialDiscontinuity()
      throws IOException {
    DashManifest manifest = parseManifest("media/mpd/sample_mpd_vod");
    DashMediaPeriod dashMediaPeriod = createDashMediaPeriod(manifest, /* periodIndex= */ 0);
    TrackGroupArray trackGroups = dashMediaPeriod.getTrackGroups();
    ExoTrackSelection videoSelection = new FixedTrackSelection(trackGroups.get(0), /* track= */ 0);
    SampleStream[] sampleStreams = new SampleStream[1];
    long unused =
        dashMediaPeriod.selectTracks(
            new ExoTrackSelection[] {videoSelection},
            new boolean[1],
            sampleStreams,
            new boolean[1],
            /* positionUs= */ 1_000_000L);
    @SuppressWarnings("unchecked") // Safe because primary DASH streams are ChunkSampleStreams.
    ChunkSampleStream<DashChunkSource> chunkSampleStream =
        (ChunkSampleStream<DashChunkSource>) sampleStreams[0];
    doAnswer(
            invocation -> {
              ChunkHolder holder = invocation.getArgument(3);
              holder.chunk =
                  new BaseMediaChunk(
                      new FakeDataSource(),
                      new DataSpec(Uri.EMPTY),
                      videoSelection.getSelectedFormat(),
                      C.SELECTION_REASON_UNKNOWN,
                      /* trackSelectionData= */ null,
                      /* startTimeUs= */ 0,
                      /* endTimeUs= */ 2_000_000L,
                      /* clippedStartTimeUs= */ C.TIME_UNSET,
                      /* clippedEndTimeUs= */ C.TIME_UNSET,
                      /* chunkIndex= */ 0) {
                    @Override
                    public void init(BaseMediaChunkOutput output) {
                      super.init(output);
                      output
                          .track(/* id= */ 0, C.TRACK_TYPE_VIDEO)
                          .format(videoSelection.getSelectedFormat());
                    }

                    @Override
                    public void cancelLoad() {}

                    @Override
                    public void load() {}

                    @Override
                    public boolean isLoadCompleted() {
                      return false;
                    }
                  };
              return null;
            })
        .when(chunkSampleStream.getChunkSource())
        .getNextChunk(any(), anyLong(), any(), any());
    boolean unusedContinueLoading =
        chunkSampleStream.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(1_000_000L).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResultBefore = chunkSampleStream.readData(formatHolder, buffer, /* readFlags= */ 0);

    dashMediaPeriod.setUsesStreamPrerollFlags();
    int readResultAfter = chunkSampleStream.readData(formatHolder, buffer, /* readFlags= */ 0);
    chunkSampleStream.release();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(readResultBefore).isEqualTo(C.RESULT_NOTHING_READ);
    assertThat(readResultAfter).isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(dashMediaPeriod.supportsStreamPrerollFlags()).isTrue();
    assertThat(dashMediaPeriod.readDiscontinuity()).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
  }

  private static DashMediaPeriod createDashMediaPeriod(DashManifest manifest, int periodIndex) {
    return createDashMediaPeriod(manifest, mock(DashChunkSource.Factory.class), periodIndex);
  }

  private static DashMediaPeriod createDashMediaPeriod(
      DashManifest manifest, DashChunkSource.Factory chunkSourceFactory, int periodIndex) {
    MediaPeriodId mediaPeriodId = new MediaPeriodId(/* periodUid= */ new Object());
    when(chunkSourceFactory.getOutputTextFormat(any()))
        .then(invocation -> invocation.getArguments()[0]);
    when(chunkSourceFactory.createDashChunkSource(
            any(),
            any(),
            any(),
            anyInt(),
            any(),
            any(),
            anyInt(),
            anyLong(),
            anyBoolean(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any()))
        .thenReturn(mock(DashChunkSource.class));
    return new DashMediaPeriod(
        /* id= */ periodIndex,
        manifest,
        new BaseUrlExclusionList(),
        periodIndex,
        chunkSourceFactory,
        mock(TransferListener.class),
        /* cmcdConfiguration= */ null,
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher()
            .withParameters(/* windowIndex= */ 0, mediaPeriodId),
        mock(LoadErrorHandlingPolicy.class),
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(/* windowIndex= */ 0, mediaPeriodId),
        /* elapsedRealtimeOffsetMs= */ 0,
        mock(LoaderErrorThrower.class),
        mock(Allocator.class),
        mock(CompositeSequenceableLoaderFactory.class),
        mock(PlayerEmsgCallback.class),
        PlayerId.UNSET,
        /* downloadExecutorSupplier= */ null,
        /* contentSteeringTracker= */ null);
  }

  private static DashManifest parseManifest(String fileName) throws IOException {
    InputStream inputStream =
        TestUtil.getInputStream(ApplicationProvider.getApplicationContext(), fileName);
    return new DashManifestParser().parse(Uri.EMPTY, inputStream);
  }

  private static DashManifest parseManifestXml(String manifestXml) throws IOException {
    return new DashManifestParser()
        .parse(Uri.EMPTY, new ByteArrayInputStream(manifestXml.getBytes(UTF_8)));
  }
}
