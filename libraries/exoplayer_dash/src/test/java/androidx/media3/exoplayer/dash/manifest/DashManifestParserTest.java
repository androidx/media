/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.exoplayer.dash.manifest;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.net.Uri;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.Label;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSourceInputStream;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.dash.DashSegmentIndex;
import androidx.media3.exoplayer.dash.manifest.Representation.MultiSegmentRepresentation;
import androidx.media3.exoplayer.dash.manifest.Representation.SingleSegmentRepresentation;
import androidx.media3.exoplayer.dash.manifest.SegmentBase.SegmentTimelineElement;
import androidx.media3.extractor.metadata.emsg.EventMessage;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.FakeDataSet;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

/** Unit tests for {@link DashManifestParser}. */
@RunWith(RobolectricTestParameterInjector.class)
public class DashManifestParserTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @TestParameter
  @BindFlag(Flags.FLAG_PARSE_DASH_ALTERNATIVE_MPD_EVENTS)
  private boolean parseDashAlternativeMpdEvents;

  private static final String SAMPLE_MPD_LIVE = "media/mpd/sample_mpd_live";
  private static final String SAMPLE_MPD_LIVE_LOCATION_REDIRECT_RELATIVE =
      "media/mpd/sample_mpd_live_location_redirect_relative";
  private static final String SAMPLE_MPD_LIVE_LOCATION_REDIRECT_ABSOLUTE =
      "media/mpd/sample_mpd_live_location_redirect_absolute";
  private static final String SAMPLE_MPD_UNKNOWN_MIME_TYPE =
      "media/mpd/sample_mpd_unknown_mime_type";
  private static final String SAMPLE_MPD_SEGMENT_TEMPLATE = "media/mpd/sample_mpd_segment_template";
  private static final String SAMPLE_MPD_EVENT_STREAM = "media/mpd/sample_mpd_event_stream";
  private static final String SAMPLE_MPD_IMAGES = "media/mpd/sample_mpd_images";
  private static final String SAMPLE_MPD_SELECTION_PRIORITY =
      "media/mpd/sample_mpd_selection_priority";
  private static final String SAMPLE_MPD_LABELS = "media/mpd/sample_mpd_labels";
  private static final String SAMPLE_MPD_ASSET_IDENTIFIER = "media/mpd/sample_mpd_asset_identifier";
  private static final String SAMPLE_MPD_TEXT = "media/mpd/sample_mpd_text";
  private static final String SAMPLE_MPD_TEXT_PRESENTATION_TIME_OFFSET =
      "media/mpd/sample_mpd_text_presentation_time_offset";
  private static final String SAMPLE_MPD_TRICK_PLAY = "media/mpd/sample_mpd_trick_play";
  private static final String SAMPLE_MPD_ESSENTIAL_SUPPLEMENTAL_PROPERTIES =
      "media/mpd/sample_mpd_essential_supplemental_properties";
  private static final String SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_BASE_URL =
      "media/mpd/sample_mpd_availabilityTimeOffset_baseUrl";
  private static final String SAMPLE_MPD_MULTIPLE_BASE_URLS =
      "media/mpd/sample_mpd_multiple_baseUrls";
  private static final String SAMPLE_MPD_RELATIVE_BASE_URLS_DVB_PROFILE_NOT_DECLARED =
      "media/mpd/sample_mpd_relative_baseUrls_dvb_profile_not_declared";
  private static final String SAMPLE_MPD_RELATIVE_BASE_URLS_DVB_PROFILE_DECLARED =
      "media/mpd/sample_mpd_relative_baseUrls_dvb_profile_declared";
  private static final String SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_SEGMENT_TEMPLATE =
      "media/mpd/sample_mpd_availabilityTimeOffset_segmentTemplate";
  private static final String SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_SEGMENT_LIST =
      "media/mpd/sample_mpd_availabilityTimeOffset_segmentList";
  private static final String SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY =
      "media/mpd/sample_mpd_service_description_low_latency";
  private static final String SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY_ONLY_PLAYBACK_RATES =
      "media/mpd/sample_mpd_service_description_low_latency_only_playback_rates";
  private static final String SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY_ONLY_TARGET_LATENCY =
      "media/mpd/sample_mpd_service_description_low_latency_only_target_latency";
  private static final String SAMPLE_MPD_CLEAR_KEY_LICENSE_URL =
      "media/mpd/sample_mpd_clear_key_license_url";
  private static final String SAMPLE_MPD_DASHIF_LICENSE_URL =
      "media/mpd/sample_mpd_dashif_license_url";
  private static final String SAMPLE_MPD_DOLBY_VISION = "media/mpd/sample_mpd_dolby";
  private static final String SAMPLE_MPD_SUPPLEMENTAL_CODECS =
      "media/mpd/sample_mpd_supplemental_codecs";
  private static final String SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE =
      "media/mpd/sample_mpd_multiple_locations_relative";
  private static final String SAMPLE_MPD_MULTIPLE_LOCATIONS_ABSOLUTE =
      "media/mpd/sample_mpd_multiple_locations_absolute";
  private static final String SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION =
      "media/mpd/sample_mpd_content_steering_with_default_service_location";
  private static final String SAMPLE_MPD_ALTERNATIVE_MPD_INSERT =
      "media/mpd/sample_mpd_alternative_mpd_insert";
  private static final String SAMPLE_MPD_ALTERNATIVE_MPD_REPLACE =
      "media/mpd/sample_mpd_alternative_mpd_replace";

  private static final String NEXT_TAG_NAME = "Next";
  private static final String NEXT_TAG = "<" + NEXT_TAG_NAME + "/>";

  @Test
  public void parse_withUpstreamError_throwsUpstreamException() {
    DashManifestParser parser = new DashManifestParser();
    IOException expectedException = new IOException("expected");
    Uri uri = Uri.parse("http://test.test");
    DataSourceInputStream inputStream =
        new DataSourceInputStream(
            new FakeDataSource(
                new FakeDataSet()
                    .newData(uri)
                    .appendReadError(expectedException)
                    .appendReadData(TestUtil.buildTestData(/* length= */ 100))
                    .endData()),
            new DataSpec(uri));

    IOException thrownException =
        assertThrows(IOException.class, () -> parser.parse(uri, inputStream));
    assertThat(thrownException).isEqualTo(expectedException);
  }

  @Test
  public void parse_withMalformedManifest_throwsParserExceptionForMalformedContent() {
    DashManifestParser parser = new DashManifestParser();
    Uri uri = Uri.parse("http://test.test");
    DataSourceInputStream inputStream =
        new DataSourceInputStream(
            new FakeDataSource(new FakeDataSet().setRandomData(uri, /* length= */ 100)),
            new DataSpec(uri));

    ParserException thrownException =
        assertThrows(ParserException.class, () -> parser.parse(uri, inputStream));
    assertThat(thrownException.contentIsMalformed).isTrue();
  }

  /** Simple test to ensure the sample manifests parse without any exceptions being thrown. */
  @Test
  public void parseMediaPresentationDescription() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    parser.parse(
        Uri.parse("https://example.com/test.mpd"),
        TestUtil.getInputStream(ApplicationProvider.getApplicationContext(), SAMPLE_MPD_LIVE));
    parser.parse(
        Uri.parse("https://example.com/test.mpd"),
        TestUtil.getInputStream(
            ApplicationProvider.getApplicationContext(), SAMPLE_MPD_UNKNOWN_MIME_TYPE));
  }

  @Test
  public void parseMediaPresentationDescription_segmentTemplate() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_SEGMENT_TEMPLATE));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);

    Period period = manifest.getPeriod(0);
    assertThat(period).isNotNull();
    assertThat(period.adaptationSets).hasSize(2);

    for (AdaptationSet adaptationSet : period.adaptationSets) {
      assertThat(adaptationSet).isNotNull();
      for (Representation representation : adaptationSet.representations) {
        if (representation instanceof Representation.MultiSegmentRepresentation) {
          Representation.MultiSegmentRepresentation multiSegmentRepresentation =
              (Representation.MultiSegmentRepresentation) representation;
          long firstSegmentIndex = multiSegmentRepresentation.getFirstSegmentNum();
          RangedUri uri = multiSegmentRepresentation.getSegmentUrl(firstSegmentIndex);
          assertThat(uri.resolveUriString(representation.baseUrls.get(0).url))
              .contains("redirector.googlevideo.com");
        }
      }
    }
  }

  @Test
  public void parseMediaPresentationDescription_eventStream() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_EVENT_STREAM));

    Period period = manifest.getPeriod(0);
    assertThat(period.eventStreams).hasSize(5);

    // assert text-only event stream
    EventStream eventStream1 = period.eventStreams.get(0);
    assertThat(eventStream1.events.length).isEqualTo(1);
    EventMessage expectedEvent1 =
        new EventMessage(
            "urn:uuid:XYZY", "call", 10000, 0, "+ 1 800 10101010".getBytes(StandardCharsets.UTF_8));
    assertThat(eventStream1.events[0]).isEqualTo(expectedEvent1);
    assertThat(eventStream1.presentationTimesUs[0]).isEqualTo(0);

    // assert event stream with presentationTimeOffset
    EventStream eventStream2 = period.eventStreams.get(1);
    assertThat(eventStream2.events.length).isEqualTo(1);
    EventMessage expectedEvent2 =
        new EventMessage(
            "urn:uuid:with-pto", "pto-4s", 10000, 0, "pt=1s".getBytes(StandardCharsets.UTF_8));
    assertThat(eventStream2.events[0]).isEqualTo(expectedEvent2);
    assertThat(eventStream2.presentationTimesUs[0]).isEqualTo(1000000);

    // assert CData-structured event stream
    EventStream eventStream3 = period.eventStreams.get(2);
    assertThat(eventStream3.events.length).isEqualTo(1);
    EventMessage expectedEvent3 =
        new EventMessage(
            "urn:dvb:iptv:cpm:2014",
            "",
            1500000,
            1,
            Util.getUtf8Bytes(
                "<![CDATA[<BroadcastEvent>\n"
                    + "      <Program crid=\"crid://broadcaster.example.com/ABCDEF\"/>\n"
                    + "      <InstanceDescription>\n"
                    + "      <Title xml:lang=\"en\">The title</Title>\n"
                    + "      <Synopsis xml:lang=\"en\" length=\"medium\">"
                    + "The description</Synopsis>\n"
                    + "      <ParentalGuidance>\n"
                    + "      <mpeg7:ParentalRating href=\"urn:dvb:iptv:rating:2014:15\"/>\n"
                    + "      <mpeg7:Region>GB</mpeg7:Region>\n"
                    + "      </ParentalGuidance>\n"
                    + "      </InstanceDescription>\n"
                    + "      </BroadcastEvent>]]>"));

    assertThat(eventStream3.events[0]).isEqualTo(expectedEvent3);
    assertThat(eventStream3.presentationTimesUs[0]).isEqualTo(300000000);

    // assert xml-structured event stream
    EventStream eventStream4 = period.eventStreams.get(3);
    assertThat(eventStream4.events.length).isEqualTo(1);
    EventMessage expectedEvent4 =
        new EventMessage(
            "urn:scte:scte35:2014:xml+bin",
            "",
            1000000,
            2,
            Util.getUtf8Bytes(
                "<scte35:Signal>\n"
                    + "         <scte35:Binary>\n"
                    + "         /DAIAAAAAAAAAAAQAAZ/I0VniQAQAgBDVUVJQAAAAH+cAAAAAA==\n"
                    + "         </scte35:Binary>\n"
                    + "       </scte35:Signal>"));
    assertThat(eventStream4.events[0]).isEqualTo(expectedEvent4);
    assertThat(eventStream4.presentationTimesUs[0]).isEqualTo(1000000000);

    // assert alternative MPD xml-structured event stream
    EventStream eventStream5 = period.eventStreams.get(4);
    assertThat(eventStream5.events).hasLength(1);
    EventMessage expectedEvent5 =
        new EventMessage(
            "urn:mpeg:dash:event:alternativeMPD:insert:2025",
            "insert",
            5000,
            3,
            Util.getUtf8Bytes(
                "<InsertPresentation uri=\"https://ads.example.com/ad.mpd\""
                    + " maxDuration=\"10000\">\n"
                    + "         <SupplementalProperty schemeIdUri=\"urn:example:prop\""
                    + " value=\"val\" />\n"
                    + "       </InsertPresentation>"));
    assertThat(eventStream5.events[0]).isEqualTo(expectedEvent5);
    assertThat(eventStream5.presentationTimesUs[0]).isEqualTo(2000000);
    if (parseDashAlternativeMpdEvents) {
      assertThat(period.alternativeMpdEvents).hasSize(1);
    } else {
      assertThat(period.alternativeMpdEvents).isEmpty();
    }
  }

  @Test
  public void parseMediaPresentationDescription_programInformation() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(ApplicationProvider.getApplicationContext(), SAMPLE_MPD_LIVE));
    ProgramInformation expectedProgramInformation =
        new ProgramInformation(
            "MediaTitle", "MediaSource", "MediaCopyright", "www.example.com", "enUs");
    assertThat(manifest.programInformation).isEqualTo(expectedProgramInformation);
  }

  @Test
  public void parseMediaPresentationDescription_locationRedirectRelative() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/a/b/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_LIVE_LOCATION_REDIRECT_RELATIVE));
    Uri expectedLocation = Uri.parse("https://example.com/a/relative/redirect.mpd");
    assertThat(manifest.locations).hasSize(1);
    assertThat(manifest.locations.get(0).url).isEqualTo(expectedLocation);
  }

  @Test
  public void parseMediaPresentationDescription_locationRedirectAbsolute() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/a/b/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_LIVE_LOCATION_REDIRECT_ABSOLUTE));
    Uri expectedLocation = Uri.parse("https://example2.com/absolute/redirect.mpd");
    assertThat(manifest.locations).hasSize(1);
    assertThat(manifest.locations.get(0).url).isEqualTo(expectedLocation);
  }

  @Test
  public void parseMediaPresentationDescription_images() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_IMAGES));

    AdaptationSet adaptationSet = manifest.getPeriod(0).adaptationSets.get(0);
    Format format0 = adaptationSet.representations.get(0).format;
    Format format1 = adaptationSet.representations.get(1).format;

    assertThat(format0.sampleMimeType).isEqualTo("image/jpeg");
    assertThat(format0.width).isEqualTo(320);
    assertThat(format0.height).isEqualTo(180);
    assertThat(format0.tileCountHorizontal).isEqualTo(12);
    assertThat(format0.tileCountVertical).isEqualTo(16);
    assertThat(format1.sampleMimeType).isEqualTo("image/jpeg");
    assertThat(format1.width).isEqualTo(640);
    assertThat(format1.height).isEqualTo(360);
    assertThat(format1.tileCountHorizontal).isEqualTo(2);
    assertThat(format1.tileCountVertical).isEqualTo(4);
  }

  @Test
  public void parseMediaPresentationDescription_selectionPriority() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_SELECTION_PRIORITY));

    AdaptationSet adaptationSet = manifest.getPeriod(0).adaptationSets.get(0);
    assertThat(adaptationSet.representations.get(0).format.selectionPriority).isEqualTo(3f);
    assertThat(adaptationSet.representations.get(1).format.selectionPriority).isEqualTo(5f);

    AdaptationSet defaultedAdaptationSet = manifest.getPeriod(0).adaptationSets.get(1);
    assertThat(defaultedAdaptationSet.representations.get(0).format.selectionPriority)
        .isEqualTo(1f);
  }

  @Test
  public void parseMediaPresentationDescription_labels() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_LABELS));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    assertThat(adaptationSets.get(0).representations.get(0).format.label).isEqualTo("audio label");
    assertThat(adaptationSets.get(1).representations.get(0).format.label).isEqualTo("video label");
    assertThat(adaptationSets.get(0).representations.get(0).format.labels).hasSize(1);
    assertThat(adaptationSets.get(0).representations.get(0).format.labels.get(0).value)
        .isEqualTo("audio label");
    assertThat(adaptationSets.get(1).representations.get(0).format.labels).hasSize(1);
    assertThat(adaptationSets.get(1).representations.get(0).format.labels.get(0).value)
        .isEqualTo("video label");
  }

  @Test
  public void parseMediaPresentationDescription_text() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(ApplicationProvider.getApplicationContext(), SAMPLE_MPD_TEXT));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    Format format = adaptationSets.get(0).representations.get(0).format;
    assertThat(format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_MP4);
    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_TTML);
    assertThat(format.codecs).isEqualTo("stpp.ttml.im1t");
    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_SUBTITLE);
    assertThat(format.selectionFlags).isEqualTo(C.SELECTION_FLAG_FORCED);
    assertThat(adaptationSets.get(1).type).isEqualTo(C.TRACK_TYPE_TEXT);

    // Ensure that forced-subtitle and forced_subtitle are both parsed as a 'forced' text track.
    // https://github.com/google/ExoPlayer/issues/9727
    format = adaptationSets.get(1).representations.get(0).format;
    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_SUBTITLE);
    assertThat(format.selectionFlags).isEqualTo(C.SELECTION_FLAG_FORCED);

    format = adaptationSets.get(2).representations.get(0).format;
    assertThat(format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_TTML);
    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_TTML);
    assertThat(format.codecs).isNull();
    assertThat(format.roleFlags).isEqualTo(0);
    assertThat(adaptationSets.get(2).type).isEqualTo(C.TRACK_TYPE_TEXT);
  }

  @Test
  public void parseMediaPresentationDescription_unsegmentedText_ignoresPresentationTimeOffset()
      throws IOException {
    // DASH-IF "Standalone Text Timing": @presentationTimeOffset SHALL NOT be present and SHALL be
    // ignored by clients if present for stand-alone text files without segmentation or ISOBMFF
    // encapsulation.
    // https://dashif.org/Guidelines-TimingModel/#standalone-text-timing
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_TEXT_PRESENTATION_TIME_OFFSET));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // Unsegmented standalone TTML - @presentationTimeOffset must be ignored.
    Representation standaloneTtml = adaptationSets.get(0).representations.get(0);
    assertThat(standaloneTtml).isInstanceOf(SingleSegmentRepresentation.class);
    assertThat(standaloneTtml.format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_TTML);
    assertThat(standaloneTtml.presentationTimeOffsetUs).isEqualTo(0);

    // Unsegmented standalone WebVTT - @presentationTimeOffset must be ignored.
    Representation standaloneVtt = adaptationSets.get(1).representations.get(0);
    assertThat(standaloneVtt).isInstanceOf(SingleSegmentRepresentation.class);
    assertThat(standaloneVtt.format.containerMimeType).isEqualTo(MimeTypes.TEXT_VTT);
    assertThat(standaloneVtt.presentationTimeOffsetUs).isEqualTo(0);

    // Unsegmented text muxed in mp4 - @presentationTimeOffset must be honored.
    Representation unsegmentedMp4 = adaptationSets.get(6).representations.get(0);
    assertThat(unsegmentedMp4).isInstanceOf(SingleSegmentRepresentation.class);
    assertThat(unsegmentedMp4.format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_MP4);
    assertThat(unsegmentedMp4.presentationTimeOffsetUs).isEqualTo(6_000_000);
  }

  @Test
  public void parseMediaPresentationDescription_segmentedText_honorsPresentationTimeOffset()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_TEXT_PRESENTATION_TIME_OFFSET));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    // Segmented TTML (SegmentTemplate) - @presentationTimeOffset must be honored.
    Representation segmentedTtml = adaptationSets.get(2).representations.get(0);
    assertThat(segmentedTtml.format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_TTML);
    assertThat(segmentedTtml.presentationTimeOffsetUs).isEqualTo(2_000_000);
    DashSegmentIndex ttmlIndex = (MultiSegmentRepresentation) segmentedTtml;
    assertThat(ttmlIndex.getTimeUs(ttmlIndex.getFirstSegmentNum())).isEqualTo(0);

    // Segmented WebVTT (SegmentTemplate) - @presentationTimeOffset must be honored.
    Representation segmentedVttTemplate = adaptationSets.get(3).representations.get(0);
    assertThat(segmentedVttTemplate.format.containerMimeType).isEqualTo(MimeTypes.TEXT_VTT);
    assertThat(segmentedVttTemplate.presentationTimeOffsetUs).isEqualTo(3_000_000);
    DashSegmentIndex vttTemplateIndex = (MultiSegmentRepresentation) segmentedVttTemplate;
    assertThat(vttTemplateIndex.getTimeUs(vttTemplateIndex.getFirstSegmentNum())).isEqualTo(0);

    // Segmented WebVTT (SegmentList) - @presentationTimeOffset must be honored.
    Representation segmentedVttList = adaptationSets.get(4).representations.get(0);
    assertThat(segmentedVttList.format.containerMimeType).isEqualTo(MimeTypes.TEXT_VTT);
    assertThat(segmentedVttList.presentationTimeOffsetUs).isEqualTo(4_000_000);
    DashSegmentIndex vttListIndex = (MultiSegmentRepresentation) segmentedVttList;
    assertThat(vttListIndex.getTimeUs(vttListIndex.getFirstSegmentNum())).isEqualTo(0);

    // Segmented text muxed in mp4 - @presentationTimeOffset must be honored.
    Representation mp4Representation = adaptationSets.get(5).representations.get(0);
    assertThat(mp4Representation.format.containerMimeType).isEqualTo(MimeTypes.APPLICATION_MP4);
    assertThat(mp4Representation.presentationTimeOffsetUs).isEqualTo(5_000_000);
    DashSegmentIndex mp4Index = (MultiSegmentRepresentation) mp4Representation;
    assertThat(mp4Index.getTimeUs(mp4Index.getFirstSegmentNum())).isEqualTo(0);
  }

  @Test
  public void parseMediaPresentationDescription_trickPlay() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_TRICK_PLAY));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    AdaptationSet adaptationSet = adaptationSets.get(0);
    assertThat(adaptationSet.essentialProperties).isEmpty();
    assertThat(adaptationSet.supplementalProperties).isEmpty();
    assertThat(adaptationSet.representations.get(0).format.roleFlags).isEqualTo(0);

    adaptationSet = adaptationSets.get(1);
    assertThat(adaptationSet.essentialProperties).isEmpty();
    assertThat(adaptationSet.supplementalProperties).isEmpty();
    assertThat(adaptationSet.representations.get(0).format.roleFlags).isEqualTo(0);

    adaptationSet = adaptationSets.get(2);
    assertThat(adaptationSet.essentialProperties).hasSize(1);
    assertThat(adaptationSet.essentialProperties.get(0).schemeIdUri)
        .isEqualTo("http://dashif.org/guidelines/trickmode");
    assertThat(adaptationSet.essentialProperties.get(0).value).isEqualTo("0");
    assertThat(adaptationSet.supplementalProperties).isEmpty();
    assertThat(adaptationSet.representations.get(0).format.roleFlags)
        .isEqualTo(C.ROLE_FLAG_TRICK_PLAY);

    adaptationSet = adaptationSets.get(3);
    assertThat(adaptationSet.essentialProperties).isEmpty();
    assertThat(adaptationSet.supplementalProperties).hasSize(1);
    assertThat(adaptationSet.supplementalProperties.get(0).schemeIdUri)
        .isEqualTo("http://dashif.org/guidelines/trickmode");
    assertThat(adaptationSet.supplementalProperties.get(0).value).isEqualTo("1");
    assertThat(adaptationSet.representations.get(0).format.roleFlags)
        .isEqualTo(C.ROLE_FLAG_TRICK_PLAY);
  }

  @Test
  public void parseMediaPresentationDescription_dolbyVisionProfile10() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_DOLBY_VISION));

    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;

    AdaptationSet adaptationSet = adaptationSets.get(0);
    assertThat(adaptationSet.representations).hasSize(2);
    Representation representation = adaptationSet.representations.get(0);
    assertThat(representation).isNotNull();
    assertThat(representation.format.colorInfo).isNotNull();
    assertThat(representation.format.colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_BT2020);
    assertThat(representation.format.colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_ST2084);
    assertThat(representation.format.colorInfo.colorRange).isEqualTo(C.COLOR_RANGE_FULL);
    assertThat(adaptationSet.supplementalProperties).hasSize(1);
    assertThat(adaptationSet.supplementalProperties.get(0).schemeIdUri)
        .isEqualTo("urn:dolby:dash:dolby-vision:2018");
    assertThat(adaptationSet.supplementalProperties.get(0).value).isEqualTo("10.1");
  }

  @Test
  public void parseSegmentTimeline_repeatCount() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<SegmentTimeline><S d=\"96000\" r=\"2\"/><S d=\"48000\" r=\"0\"/></SegmentTimeline>"
                + NEXT_TAG));
    xpp.next();

    List<SegmentTimelineElement> elements =
        parser.parseSegmentTimeline(xpp, /* timescale= */ 48000, /* periodDurationMs= */ 10000);

    assertThat(elements)
        .containsExactly(
            new SegmentTimelineElement(/* startTime= */ 0, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 96000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 192000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 288000, /* duration= */ 48000))
        .inOrder();
    assertNextTag(xpp);
  }

  @Test
  public void parseSegmentTimeline_singleUndefinedRepeatCount() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<SegmentTimeline><S d=\"96000\" r=\"-1\"/></SegmentTimeline>" + NEXT_TAG));
    xpp.next();

    List<SegmentTimelineElement> elements =
        parser.parseSegmentTimeline(xpp, /* timescale= */ 48000, /* periodDurationMs= */ 10000);

    assertThat(elements)
        .containsExactly(
            new SegmentTimelineElement(/* startTime= */ 0, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 96000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 192000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 288000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 384000, /* duration= */ 96000))
        .inOrder();
    assertNextTag(xpp);
  }

  @Test
  public void parseSegmentTimeline_timeOffsetsAndUndefinedRepeatCount() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<SegmentTimeline><S t=\"0\" "
                + "d=\"96000\" r=\"-1\"/><S t=\"192000\" d=\"48000\" r=\"-1\"/>"
                + "</SegmentTimeline>"
                + NEXT_TAG));
    xpp.next();

    List<SegmentTimelineElement> elements =
        parser.parseSegmentTimeline(xpp, /* timescale= */ 48000, /* periodDurationMs= */ 10000);

    assertThat(elements)
        .containsExactly(
            new SegmentTimelineElement(/* startTime= */ 0, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 96000, /* duration= */ 96000),
            new SegmentTimelineElement(/* startTime= */ 192000, /* duration= */ 48000),
            new SegmentTimelineElement(/* startTime= */ 240000, /* duration= */ 48000),
            new SegmentTimelineElement(/* startTime= */ 288000, /* duration= */ 48000),
            new SegmentTimelineElement(/* startTime= */ 336000, /* duration= */ 48000),
            new SegmentTimelineElement(/* startTime= */ 384000, /* duration= */ 48000),
            new SegmentTimelineElement(/* startTime= */ 432000, /* duration= */ 48000))
        .inOrder();
    assertNextTag(xpp);
  }

  @Test
  public void parseLabel() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(new StringReader("<Label lang=\"en\">test label</Label>" + NEXT_TAG));
    xpp.next();

    Label label = parser.parseLabel(xpp);
    assertThat(label.language).isEqualTo("en");
    assertThat(label.value).isEqualTo("test label");
    assertNextTag(xpp);
  }

  @Test
  public void parseLabel_noLang() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(new StringReader("<Label>test label</Label>" + NEXT_TAG));
    xpp.next();

    Label label = parser.parseLabel(xpp);
    assertThat(label.language).isNull();
    assertNextTag(xpp);
  }

  @Test
  public void parseLabel_noText() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(new StringReader("<Label/>" + NEXT_TAG));
    xpp.next();

    Label label = parser.parseLabel(xpp);
    assertThat(label.value).isNotNull();
    assertThat(label.value).isEmpty();
    assertNextTag(xpp);
  }

  @Test
  public void parseCea608AccessibilityChannel() {
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC1=eng")))
        .isEqualTo(1);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC2=eng")))
        .isEqualTo(2);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC3=eng")))
        .isEqualTo(3);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC4=eng")))
        .isEqualTo(4);

    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors(null)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC0=eng")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("CC5=eng")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea608AccessibilityChannel(
                buildCea608AccessibilityDescriptors("Wrong format")))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  public void parseCea708AccessibilityChannel() {
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("1=lang:eng")))
        .isEqualTo(1);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("2=lang:eng")))
        .isEqualTo(2);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("3=lang:eng")))
        .isEqualTo(3);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("62=lang:eng")))
        .isEqualTo(62);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("63=lang:eng")))
        .isEqualTo(63);

    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors(null)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("0=lang:eng")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("64=lang:eng")))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            DashManifestParser.parseCea708AccessibilityChannel(
                buildCea708AccessibilityDescriptors("Wrong format")))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  public void parsePeriodAssetIdentifier() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_ASSET_IDENTIFIER));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);

    Period period = manifest.getPeriod(0);
    assertThat(period).isNotNull();
    @Nullable Descriptor assetIdentifier = period.assetIdentifier;
    assertThat(assetIdentifier).isNotNull();

    assertThat(assetIdentifier.schemeIdUri).isEqualTo("urn:org:dashif:asset-id:2013");
    assertThat(assetIdentifier.value).isEqualTo("md:cid:EIDR:10.5240%2f0EFB-02CD-126E-8092-1E49-W");
    assertThat(assetIdentifier.id).isEqualTo("uniqueId");
  }

  @Test
  public void parseEssentialAndSupplementalProperties() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_ESSENTIAL_SUPPLEMENTAL_PROPERTIES));

    // Verify test setup.
    assertThat(manifest.getPeriodCount()).isEqualTo(1);
    assertThat(manifest.getPeriod(0).adaptationSets).hasSize(1);
    AdaptationSet adaptationSet = manifest.getPeriod(0).adaptationSets.get(0);
    assertThat(adaptationSet.representations).hasSize(2);
    Representation representation0 = adaptationSet.representations.get(0);
    Representation representation1 = adaptationSet.representations.get(1);
    assertThat(representation0).isInstanceOf(SingleSegmentRepresentation.class);
    assertThat(representation1).isInstanceOf(MultiSegmentRepresentation.class);

    // Verify parsed properties.
    assertThat(adaptationSet.essentialProperties).hasSize(1);
    assertThat(adaptationSet.essentialProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:essential-scheme:2050");
    assertThat(adaptationSet.essentialProperties.get(0).value).isEqualTo("adaptationEssential");
    assertThat(adaptationSet.supplementalProperties).hasSize(1);
    assertThat(adaptationSet.supplementalProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:supplemental-scheme:2050");
    assertThat(adaptationSet.supplementalProperties.get(0).value)
        .isEqualTo("adaptationSupplemental");

    assertThat(representation0.essentialProperties).hasSize(2);
    assertThat(representation0.essentialProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:essential-scheme:2050");
    assertThat(representation0.essentialProperties.get(0).value).isEqualTo("adaptationEssential");
    assertThat(representation0.essentialProperties.get(1).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:essential-scheme:2050");
    assertThat(representation0.essentialProperties.get(1).value)
        .isEqualTo("representationEssential");
    assertThat(representation0.supplementalProperties).hasSize(2);
    assertThat(representation0.supplementalProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:supplemental-scheme:2050");
    assertThat(representation0.supplementalProperties.get(0).value)
        .isEqualTo("adaptationSupplemental");
    assertThat(representation0.supplementalProperties.get(1).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:supplemental-scheme:2050");
    assertThat(representation0.supplementalProperties.get(1).value)
        .isEqualTo("representationSupplemental");

    assertThat(representation1.essentialProperties).hasSize(2);
    assertThat(representation0.essentialProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:essential-scheme:2050");
    assertThat(representation0.essentialProperties.get(0).value).isEqualTo("adaptationEssential");
    assertThat(representation1.essentialProperties.get(1).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:essential-scheme:2050");
    assertThat(representation1.essentialProperties.get(1).value)
        .isEqualTo("representationEssential");
    assertThat(representation1.supplementalProperties).hasSize(2);
    assertThat(representation0.supplementalProperties.get(0).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:supplemental-scheme:2050");
    assertThat(representation0.supplementalProperties.get(0).value)
        .isEqualTo("adaptationSupplemental");
    assertThat(representation1.supplementalProperties.get(1).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:supplemental-scheme:2050");
    assertThat(representation1.supplementalProperties.get(1).value)
        .isEqualTo("representationSupplemental");
  }

  @Test
  public void availabilityTimeOffset_staticManifest_setToTimeUnset() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(ApplicationProvider.getApplicationContext(), SAMPLE_MPD_TEXT));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);
    List<AdaptationSet> adaptationSets = manifest.getPeriod(0).adaptationSets;
    assertThat(adaptationSets).hasSize(3);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets.get(0))).isEqualTo(C.TIME_UNSET);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets.get(1))).isEqualTo(C.TIME_UNSET);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets.get(2))).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void availabilityTimeOffset_dynamicManifest_valuesInBaseUrl_setsCorrectValues()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_BASE_URL));

    assertThat(manifest.getPeriodCount()).isEqualTo(2);
    List<AdaptationSet> adaptationSets0 = manifest.getPeriod(0).adaptationSets;
    List<AdaptationSet> adaptationSets1 = manifest.getPeriod(1).adaptationSets;
    assertThat(adaptationSets0).hasSize(4);
    assertThat(adaptationSets1).hasSize(1);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(0))).isEqualTo(5_000_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(1))).isEqualTo(4_321_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(2))).isEqualTo(9_876_543);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(3))).isEqualTo(C.TIME_UNSET);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets1.get(0))).isEqualTo(0);
  }

  @Test
  public void availabilityTimeOffset_dynamicManifest_valuesInSegmentTemplate_setsCorrectValues()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_SEGMENT_TEMPLATE));

    assertThat(manifest.getPeriodCount()).isEqualTo(2);
    List<AdaptationSet> adaptationSets0 = manifest.getPeriod(0).adaptationSets;
    List<AdaptationSet> adaptationSets1 = manifest.getPeriod(1).adaptationSets;
    assertThat(adaptationSets0).hasSize(4);
    assertThat(adaptationSets1).hasSize(1);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(0))).isEqualTo(2_000_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(1))).isEqualTo(3_210_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(2))).isEqualTo(1_230_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(3))).isEqualTo(100_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets1.get(0))).isEqualTo(9_999_000);
  }

  @Test
  public void availabilityTimeOffset_dynamicManifest_valuesInSegmentList_setsCorrectValues()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_SEGMENT_LIST));

    assertThat(manifest.getPeriodCount()).isEqualTo(2);
    List<AdaptationSet> adaptationSets0 = manifest.getPeriod(0).adaptationSets;
    List<AdaptationSet> adaptationSets1 = manifest.getPeriod(1).adaptationSets;
    assertThat(adaptationSets0).hasSize(4);
    assertThat(adaptationSets1).hasSize(1);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(0))).isEqualTo(2_000_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(1))).isEqualTo(3_210_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(2))).isEqualTo(1_230_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets0.get(3))).isEqualTo(100_000);
    assertThat(getAvailabilityTimeOffsetUs(adaptationSets1.get(0))).isEqualTo(9_999_000);
  }

  @Test
  public void baseUrl_absoluteBaseUrls_usesClosestBaseUrl() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_BASE_URL));

    List<AdaptationSet> adaptationSets0 = manifest.getPeriod(0).adaptationSets;
    assertThat(adaptationSets0.get(0).representations.get(0).baseUrls.get(0).serviceLocation)
        .isEqualTo("period0");
    assertThat(adaptationSets0.get(0).representations.get(0).baseUrls.get(0).priority).isEqualTo(2);
    assertThat(adaptationSets0.get(0).representations.get(0).baseUrls.get(0).weight).isEqualTo(20);
    assertThat(adaptationSets0.get(1).representations.get(0).baseUrls.get(0).serviceLocation)
        .isEqualTo("adaptationSet1");
    assertThat(adaptationSets0.get(1).representations.get(0).baseUrls.get(0).priority).isEqualTo(3);
    assertThat(adaptationSets0.get(1).representations.get(0).baseUrls.get(0).weight).isEqualTo(30);
    assertThat(adaptationSets0.get(2).representations.get(0).baseUrls.get(0).serviceLocation)
        .isEqualTo("representation2");
    assertThat(adaptationSets0.get(2).representations.get(0).baseUrls.get(0).priority).isEqualTo(4);
    assertThat(adaptationSets0.get(2).representations.get(0).baseUrls.get(0).weight).isEqualTo(40);
    assertThat(adaptationSets0.get(3).representations.get(0).baseUrls.get(0).serviceLocation)
        .isEqualTo("http://video-foo.com/baseUrl/adaptationSet3");
    assertThat(adaptationSets0.get(3).representations.get(0).baseUrls.get(0).priority).isEqualTo(1);
    assertThat(adaptationSets0.get(3).representations.get(0).baseUrls.get(0).weight).isEqualTo(1);
    assertThat(adaptationSets0.get(3).representations.get(0).baseUrls.get(0).url)
        .isEqualTo("http://video-foo.com/baseUrl/representation3");
  }

  @Test
  public void baseUrl_multipleBaseUrls_correctParsingAndUnfolding() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_MULTIPLE_BASE_URLS));

    ImmutableList<BaseUrl> audioBaseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    assertThat(audioBaseUrls).hasSize(6);
    assertThat(audioBaseUrls.get(0).url).endsWith("/baseUrl/a/media/audio");
    assertThat(audioBaseUrls.get(1).url).endsWith("/baseUrl/b/media/audio");
    assertThat(audioBaseUrls.get(2).url).endsWith("/baseUrl/c/media/audio");
    assertThat(audioBaseUrls.get(3).url).endsWith("/baseUrl/a/files/audio");
    assertThat(audioBaseUrls.get(4).url).endsWith("/baseUrl/b/files/audio");
    assertThat(audioBaseUrls.get(5).url).endsWith("/baseUrl/c/files/audio");
    assertThat(audioBaseUrls.get(0).serviceLocation).isEqualTo("a");
    assertThat(audioBaseUrls.get(1).serviceLocation).isEqualTo("b");
    assertThat(audioBaseUrls.get(2).serviceLocation).isEqualTo("c");
    assertThat(audioBaseUrls.get(3).serviceLocation).isEqualTo("a");
    assertThat(audioBaseUrls.get(4).serviceLocation).isEqualTo("b");
    assertThat(audioBaseUrls.get(5).serviceLocation).isEqualTo("c");
    ImmutableList<BaseUrl> videoBaseUrls =
        manifest.getPeriod(0).adaptationSets.get(1).representations.get(0).baseUrls;
    assertThat(videoBaseUrls).hasSize(7);
    assertThat(videoBaseUrls.get(0).url).endsWith("/baseUrl/a/media/video");
    assertThat(videoBaseUrls.get(1).url).endsWith("/baseUrl/b/media/video");
    assertThat(videoBaseUrls.get(2).url).endsWith("/baseUrl/c/media/video");
    assertThat(videoBaseUrls.get(3).url).endsWith("/baseUrl/a/files/video");
    assertThat(videoBaseUrls.get(4).url).endsWith("/baseUrl/b/files/video");
    assertThat(videoBaseUrls.get(5).url).endsWith("/baseUrl/c/files/video");
    assertThat(videoBaseUrls.get(6).url).endsWith("/baseUrl/d/alternative/");
    assertThat(videoBaseUrls.get(0).serviceLocation).isEqualTo("a");
    assertThat(videoBaseUrls.get(1).serviceLocation).isEqualTo("b");
    assertThat(videoBaseUrls.get(2).serviceLocation).isEqualTo("c");
    assertThat(videoBaseUrls.get(3).serviceLocation).isEqualTo("a");
    assertThat(videoBaseUrls.get(4).serviceLocation).isEqualTo("b");
    assertThat(videoBaseUrls.get(5).serviceLocation).isEqualTo("c");
    assertThat(videoBaseUrls.get(6).serviceLocation).isEqualTo("d");
    ImmutableList<BaseUrl> textBaseUrls =
        manifest.getPeriod(0).adaptationSets.get(2).representations.get(0).baseUrls;
    assertThat(textBaseUrls).hasSize(1);
    assertThat(textBaseUrls.get(0).url).endsWith("/baseUrl/e/text/");
    assertThat(textBaseUrls.get(0).serviceLocation).isEqualTo("e");
  }

  @Test
  public void baseUrl_relativeBaseUrlsNoDvbNamespace_hasDifferentPrioritiesAndServiceLocation()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_RELATIVE_BASE_URLS_DVB_PROFILE_NOT_DECLARED));

    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    assertThat(baseUrls.get(0).priority).isEqualTo(BaseUrl.PRIORITY_UNSET);
    assertThat(baseUrls.get(1).priority).isEqualTo(BaseUrl.PRIORITY_UNSET);
    assertThat(baseUrls.get(0).serviceLocation).isNotEqualTo(baseUrls.get(1).serviceLocation);
  }

  @Test
  public void baseUrl_relativeBaseUrlsWithDvbNamespace_inheritsPrioritiesAndServiceLocation()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_RELATIVE_BASE_URLS_DVB_PROFILE_DECLARED));

    ImmutableList<BaseUrl> baseUrls =
        manifest.getPeriod(0).adaptationSets.get(0).representations.get(0).baseUrls;
    assertThat(baseUrls.get(0).priority).isEqualTo(baseUrls.get(1).priority);
    assertThat(baseUrls.get(0).serviceLocation).isEqualTo(baseUrls.get(1).serviceLocation);
  }

  @Test
  public void serviceDescriptionElement_allValuesSet() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY));

    assertThat(manifest.serviceDescription).isNotNull();
    assertThat(manifest.serviceDescription.targetOffsetMs).isEqualTo(20_000);
    assertThat(manifest.serviceDescription.minOffsetMs).isEqualTo(1_000);
    assertThat(manifest.serviceDescription.maxOffsetMs).isEqualTo(30_000);
    assertThat(manifest.serviceDescription.minPlaybackSpeed).isEqualTo(0.1f);
    assertThat(manifest.serviceDescription.maxPlaybackSpeed).isEqualTo(99f);
  }

  @Test
  public void serviceDescriptionElement_onlyPlaybackRates_latencyValuesUnset() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY_ONLY_PLAYBACK_RATES));

    assertThat(manifest.serviceDescription).isNotNull();
    assertThat(manifest.serviceDescription.targetOffsetMs).isEqualTo(C.TIME_UNSET);
    assertThat(manifest.serviceDescription.minOffsetMs).isEqualTo(C.TIME_UNSET);
    assertThat(manifest.serviceDescription.maxOffsetMs).isEqualTo(C.TIME_UNSET);
    assertThat(manifest.serviceDescription.minPlaybackSpeed).isEqualTo(0.1f);
    assertThat(manifest.serviceDescription.maxPlaybackSpeed).isEqualTo(99f);
  }

  @Test
  public void serviceDescriptionElement_onlyTargetLatency_playbackRatesAndMinMaxLatencyUnset()
      throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_SERVICE_DESCRIPTION_LOW_LATENCY_ONLY_TARGET_LATENCY));

    assertThat(manifest.serviceDescription).isNotNull();
    assertThat(manifest.serviceDescription.targetOffsetMs).isEqualTo(20_000);
    assertThat(manifest.serviceDescription.minOffsetMs).isEqualTo(C.TIME_UNSET);
    assertThat(manifest.serviceDescription.maxOffsetMs).isEqualTo(C.TIME_UNSET);
    assertThat(manifest.serviceDescription.minPlaybackSpeed).isEqualTo(C.RATE_UNSET);
    assertThat(manifest.serviceDescription.maxPlaybackSpeed).isEqualTo(C.RATE_UNSET);
  }

  @Test
  public void serviceDescriptionElement_noServiceDescription_isNullInManifest() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_AVAILABILITY_TIME_OFFSET_SEGMENT_LIST));

    assertThat(manifest.serviceDescription).isNull();
  }

  @Test
  public void contentProtections_withClearKeyLicenseUrl() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_CLEAR_KEY_LICENSE_URL));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);
    Period period = manifest.getPeriod(0);
    assertThat(period.adaptationSets).hasSize(2);
    AdaptationSet adaptationSet0 = period.adaptationSets.get(0);
    AdaptationSet adaptationSet1 = period.adaptationSets.get(1);
    assertThat(adaptationSet0.representations).hasSize(1);
    assertThat(adaptationSet1.representations).hasSize(1);
    Representation representation0 = adaptationSet0.representations.get(0);
    Representation representation1 = adaptationSet1.representations.get(0);
    assertThat(representation0.format.drmInitData.schemeType).isEqualTo("cenc");
    assertThat(representation1.format.drmInitData.schemeType).isEqualTo("cenc");
    assertThat(representation0.format.drmInitData.schemeDataCount).isEqualTo(1);
    assertThat(representation1.format.drmInitData.schemeDataCount).isEqualTo(1);
    DrmInitData.SchemeData schemeData0 = representation0.format.drmInitData.get(0);
    DrmInitData.SchemeData schemeData1 = representation1.format.drmInitData.get(0);
    assertThat(schemeData0.uuid).isEqualTo(C.CLEARKEY_UUID);
    assertThat(schemeData1.uuid).isEqualTo(C.CLEARKEY_UUID);
    assertThat(schemeData0.licenseServerUrl).isEqualTo("https://testserver1.test/AcquireLicense");
    assertThat(schemeData1.licenseServerUrl).isEqualTo("https://testserver2.test/AcquireLicense");
  }

  @Test
  public void contentProtection_withDashIfLicenseUrl() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_DASHIF_LICENSE_URL));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);
    Period period = manifest.getPeriod(0);
    assertThat(period.adaptationSets).hasSize(2);
    AdaptationSet adaptationSet0 = period.adaptationSets.get(0);
    AdaptationSet adaptationSet1 = period.adaptationSets.get(1);
    assertThat(adaptationSet0.representations).hasSize(1);
    assertThat(adaptationSet1.representations).hasSize(1);
    Representation representation0 = adaptationSet0.representations.get(0);
    Representation representation1 = adaptationSet1.representations.get(0);
    assertThat(representation0.format.drmInitData.schemeType).isEqualTo("cenc");
    assertThat(representation1.format.drmInitData.schemeType).isEqualTo("cenc");
    assertThat(representation0.format.drmInitData.schemeDataCount).isEqualTo(2);
    assertThat(representation1.format.drmInitData.schemeDataCount).isEqualTo(2);
    DrmInitData.SchemeData schemeData0 = representation0.format.drmInitData.get(0);
    DrmInitData.SchemeData schemeData1 = representation1.format.drmInitData.get(0);
    assertThat(schemeData0.uuid).isEqualTo(C.WIDEVINE_UUID);
    assertThat(schemeData1.uuid).isEqualTo(C.WIDEVINE_UUID);
    assertThat(schemeData0.licenseServerUrl).isEqualTo("https://testserver1.test/AcquireLicense");
    assertThat(schemeData1.licenseServerUrl).isEqualTo("https://testserver2.test/AcquireLicense");
  }

  @Test
  public void supplementalCodecs() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_SUPPLEMENTAL_CODECS));

    assertThat(manifest.getPeriodCount()).isEqualTo(1);
    Period period = manifest.getPeriod(0);
    Representation representation =
        Iterables.getOnlyElement(Iterables.getOnlyElement(period.adaptationSets).representations);
    assertThat(representation.format.sampleMimeType).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(representation.format.codecs).isEqualTo("dvh1.08.03");
  }

  @SuppressWarnings("deprecation") // Verify deprecated field is parsed correctly.
  @Test
  public void parse_multipleLocationsWithAbsoluteUrls_parsedCorrectly() throws IOException {
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_MULTIPLE_LOCATIONS_ABSOLUTE));

    assertThat(manifest.locations).hasSize(2);
    assertThat(manifest.locations.get(0).url)
        .isEqualTo(Uri.parse("https://example.com/location1/manifest.mpd"));
    assertThat(manifest.locations.get(0).serviceLocation)
        .isEqualTo("https://example.com/location1/manifest.mpd");
    assertThat(manifest.locations.get(1).url)
        .isEqualTo(Uri.parse("https://example.com/location2/manifest.mpd"));
    assertThat(manifest.locations.get(1).serviceLocation).isEqualTo("loc2");
    // Verify backward compatibility location field (points to the last location).
    assertThat(manifest.location)
        .isEqualTo(Uri.parse("https://example.com/location2/manifest.mpd"));
  }

  @SuppressWarnings("deprecation") // Verify deprecated field is parsed correctly.
  @Test
  public void parse_multipleLocationsWithRelativeUrls_parsedCorrectly() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_MULTIPLE_LOCATIONS_RELATIVE));

    assertThat(manifest.locations).hasSize(2);
    assertThat(manifest.locations.get(0).url)
        .isEqualTo(Uri.parse("https://example.com/location1/manifest.mpd"));
    assertThat(manifest.locations.get(0).serviceLocation)
        .isEqualTo("https://example.com/location1/manifest.mpd");
    assertThat(manifest.locations.get(1).url)
        .isEqualTo(Uri.parse("https://example.com/location2/manifest.mpd"));
    assertThat(manifest.locations.get(1).serviceLocation).isEqualTo("loc2");
    // Verify backward compatibility location field (points to the last location).
    assertThat(manifest.location)
        .isEqualTo(Uri.parse("https://example.com/location2/manifest.mpd"));
  }

  @Test
  public void parse_contentSteering_parsedCorrectly() throws IOException {
    DashManifestParser parser = new DashManifestParser();
    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(),
                SAMPLE_MPD_CONTENT_STEERING_WITH_DEFAULT_SERVICE_LOCATION));

    assertThat(manifest.contentSteering).isNotNull();
    assertThat(manifest.contentSteering.steeringServerUri)
        .isEqualTo(Uri.parse("https://example.com/steering"));
    assertThat(manifest.contentSteering.defaultServiceLocation).containsExactly("loc2", "loc4");
    assertThat(manifest.contentSteering.queryBeforeStart).isTrue();
  }

  @Test
  public void parseProducerReferenceTime_capturedType_parsedCorrectly() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<ProducerReferenceTime id=\"1\" inband=\"true\" type=\"captured\""
                + " wallClockTime=\"2026-08-28T10:00:00.000Z\" presentationTime=\"1000\"/>"
                + NEXT_TAG));
    xpp.next();

    ProducerReferenceTime prt = parser.parseProducerReferenceTime(xpp);

    assertThat(prt.id).isEqualTo(1);
    assertThat(prt.inband).isTrue();
    assertThat(prt.type).isEqualTo(ProducerReferenceTime.TYPE_CAPTURED);
    assertThat(prt.wallClockTimeMs).isEqualTo(Util.parseXsDateTime("2026-08-28T10:00:00.000Z"));
    assertThat(prt.presentationTime).isEqualTo(1000);
    assertThat(prt.applicationScheme).isNull();
    assertThat(prt.utcTiming).isNull();
    assertNextTag(xpp);
  }

  @Test
  public void parseProducerReferenceTime_withUtcTimingAndDefaults_parsedCorrectly()
      throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<ProducerReferenceTime id=\"2\" wallClockTime=\"2026-08-28T10:00:00.000Z\""
                + " presentationTime=\"0\">"
                + "<UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:http-xsdate:2014\""
                + " value=\"https://time.example.com\"/>"
                + "</ProducerReferenceTime>"
                + NEXT_TAG));
    xpp.next();

    ProducerReferenceTime prt = parser.parseProducerReferenceTime(xpp);

    assertThat(prt.id).isEqualTo(2);
    assertThat(prt.inband).isFalse();
    assertThat(prt.type).isEqualTo(ProducerReferenceTime.TYPE_ENCODER);
    assertThat(prt.wallClockTimeMs).isEqualTo(Util.parseXsDateTime("2026-08-28T10:00:00.000Z"));
    assertThat(prt.presentationTime).isEqualTo(0);
    assertThat(prt.utcTiming)
        .isEqualTo(
            new UtcTimingElement("urn:mpeg:dash:utc:http-xsdate:2014", "https://time.example.com"));
    assertNextTag(xpp);
  }

  @Test
  public void parseUtcTiming_withSchemeAndValue_returnsUtcTimingElement() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:direct:2014\""
                + " value=\"2026-08-28T10:00:00.000Z\"/>"));
    xpp.next();

    @Nullable UtcTimingElement utcTiming = parser.parseUtcTiming(xpp);

    assertThat(utcTiming)
        .isEqualTo(
            new UtcTimingElement("urn:mpeg:dash:utc:direct:2014", "2026-08-28T10:00:00.000Z"));
  }

  @Test
  public void parseUtcTiming_missingValue_returnsNull() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(new StringReader("<UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:direct:2014\"/>"));
    xpp.next();

    @Nullable UtcTimingElement utcTiming = parser.parseUtcTiming(xpp);

    assertThat(utcTiming).isNull();
  }

  @Test
  public void parseUtcTiming_missingSchemeIdUri_returnsNull() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(new StringReader("<UTCTiming value=\"2026-08-28T10:00:00.000Z\"/>"));
    xpp.next();

    @Nullable UtcTimingElement utcTiming = parser.parseUtcTiming(xpp);

    assertThat(utcTiming).isNull();
  }

  @Test
  public void parseProducerReferenceTime_applicationType_parsedCorrectly() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<ProducerReferenceTime id=\"3\" type=\"application\""
                + " applicationScheme=\"urn:custom:scheme\""
                + " wallClockTime=\"2026-08-28T10:00:00.000Z\" presentationTime=\"500\"/>"
                + NEXT_TAG));
    xpp.next();

    ProducerReferenceTime prt = parser.parseProducerReferenceTime(xpp);

    assertThat(prt.id).isEqualTo(3);
    assertThat(prt.type).isEqualTo(ProducerReferenceTime.TYPE_APPLICATION);
    assertThat(prt.applicationScheme).isEqualTo("urn:custom:scheme");
    assertThat(prt.wallClockTimeMs).isEqualTo(Util.parseXsDateTime("2026-08-28T10:00:00.000Z"));
    assertThat(prt.presentationTime).isEqualTo(500);
    assertNextTag(xpp);
  }

  @Test
  public void parseAdaptationSet_withProducerReferenceTime_parsedCorrectly() throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<AdaptationSet id=\"0\" contentType=\"video\">"
                + "<ProducerReferenceTime id=\"1\" type=\"captured\""
                + " wallClockTime=\"2026-08-28T10:00:00.000Z\" presentationTime=\"0\"/>"
                + "<Representation id=\"1\" bandwidth=\"1000\"/>"
                + "</AdaptationSet>"
                + NEXT_TAG));
    xpp.next();

    AdaptationSet adaptationSet =
        parser.parseAdaptationSet(
            xpp,
            /* parentBaseUrls= */ ImmutableList.of(new BaseUrl("https://example.com")),
            /* segmentBase= */ null,
            /* periodDurationMs= */ C.TIME_UNSET,
            /* baseUrlAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* segmentBaseAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* periodStartUnixTimeMs= */ C.TIME_UNSET,
            /* timeShiftBufferDepthMs= */ C.TIME_UNSET,
            /* dvbProfileDeclared= */ false);

    assertThat(adaptationSet.producerReferenceTimes).hasSize(1);
    ProducerReferenceTime prt = adaptationSet.producerReferenceTimes.get(0);
    assertThat(prt.id).isEqualTo(1);
    assertThat(prt.type).isEqualTo(ProducerReferenceTime.TYPE_CAPTURED);
    assertThat(prt.wallClockTimeMs).isEqualTo(Util.parseXsDateTime("2026-08-28T10:00:00.000Z"));
    assertNextTag(xpp);
  }

  @Test
  public void parseAdaptationSet_withCicpHdr10EssentialProperties_populatesColorInfo()
      throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<AdaptationSet id=\"0\" contentType=\"video\" mimeType=\"video/mp4\""
                + " codecs=\"hev1.2.4.L153.B0\">"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:ColourPrimaries\""
                + " value=\"9\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\""
                + " value=\"16\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:MatrixCoefficients\""
                + " value=\"9\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:VideoFullRangeFlag\""
                + " value=\"0\"/>"
                + "<Representation id=\"1\" bandwidth=\"1000\" width=\"3840\" height=\"2160\"/>"
                + "</AdaptationSet>"
                + NEXT_TAG));
    xpp.next();

    AdaptationSet adaptationSet =
        parser.parseAdaptationSet(
            xpp,
            /* parentBaseUrls= */ ImmutableList.of(new BaseUrl("https://example.com")),
            /* segmentBase= */ null,
            /* periodDurationMs= */ C.TIME_UNSET,
            /* baseUrlAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* segmentBaseAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* periodStartUnixTimeMs= */ C.TIME_UNSET,
            /* timeShiftBufferDepthMs= */ C.TIME_UNSET,
            /* dvbProfileDeclared= */ false);

    assertThat(adaptationSet.representations).hasSize(1);
    ColorInfo colorInfo = adaptationSet.representations.get(0).format.colorInfo;
    assertThat(colorInfo).isNotNull();
    assertThat(colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_BT2020);
    assertThat(colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_ST2084);
    assertThat(colorInfo.colorRange).isEqualTo(C.COLOR_RANGE_LIMITED);
    assertNextTag(xpp);
  }

  @Test
  public void parseAdaptationSet_withCicpHlgSupplementalProperties_populatesColorInfo()
      throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<AdaptationSet id=\"0\" contentType=\"video\" mimeType=\"video/mp4\""
                + " codecs=\"hev1.2.4.L153.B0\">"
                + "<SupplementalProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:ColourPrimaries\""
                + " value=\"9\"/>"
                + "<SupplementalProperty"
                + " schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\" value=\"18\"/>"
                + "<Representation id=\"1\" bandwidth=\"1000\" width=\"3840\" height=\"2160\"/>"
                + "</AdaptationSet>"
                + NEXT_TAG));
    xpp.next();

    AdaptationSet adaptationSet =
        parser.parseAdaptationSet(
            xpp,
            /* parentBaseUrls= */ ImmutableList.of(new BaseUrl("https://example.com")),
            /* segmentBase= */ null,
            /* periodDurationMs= */ C.TIME_UNSET,
            /* baseUrlAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* segmentBaseAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* periodStartUnixTimeMs= */ C.TIME_UNSET,
            /* timeShiftBufferDepthMs= */ C.TIME_UNSET,
            /* dvbProfileDeclared= */ false);

    assertThat(adaptationSet.representations).hasSize(1);
    ColorInfo colorInfo = adaptationSet.representations.get(0).format.colorInfo;
    assertThat(colorInfo).isNotNull();
    assertThat(colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_BT2020);
    assertThat(colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_HLG);
    assertThat(colorInfo.colorRange).isEqualTo(Format.NO_VALUE);
    assertNextTag(xpp);
  }

  @Test
  public void
      parseAdaptationSet_withMatrixCoefficientsFallbackAndRepresentationOverride_populatesColorInfo()
          throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<AdaptationSet id=\"0\" contentType=\"video\" mimeType=\"video/mp4\""
                + " codecs=\"hev1.2.4.L153.B0\">"
                + "<SupplementalProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:MatrixCoefficients\""
                + " value=\"9\"/>"
                + "<SupplementalProperty"
                + " schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\" value=\"18\"/>"
                + "<Representation id=\"1\" bandwidth=\"1000\" width=\"3840\" height=\"2160\">"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\""
                + " value=\"16\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:VideoFullRangeFlag\""
                + " value=\"1\"/>"
                + "</Representation>"
                + "</AdaptationSet>"
                + NEXT_TAG));
    xpp.next();

    AdaptationSet adaptationSet =
        parser.parseAdaptationSet(
            xpp,
            /* parentBaseUrls= */ ImmutableList.of(new BaseUrl("https://example.com")),
            /* segmentBase= */ null,
            /* periodDurationMs= */ C.TIME_UNSET,
            /* baseUrlAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* segmentBaseAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* periodStartUnixTimeMs= */ C.TIME_UNSET,
            /* timeShiftBufferDepthMs= */ C.TIME_UNSET,
            /* dvbProfileDeclared= */ false);

    assertThat(adaptationSet.representations).hasSize(1);
    ColorInfo colorInfo = adaptationSet.representations.get(0).format.colorInfo;
    assertThat(colorInfo).isNotNull();
    assertThat(colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_BT2020);
    assertThat(colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_ST2084);
    assertThat(colorInfo.colorRange).isEqualTo(C.COLOR_RANGE_FULL);
    assertNextTag(xpp);
  }

  @Test
  public void parseAdaptationSet_withIncompleteOrMalformedCicpProperties_leavesColorInfoNull()
      throws Exception {
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<AdaptationSet id=\"0\" contentType=\"video\" mimeType=\"video/mp4\""
                + " codecs=\"hev1.2.4.L153.B0\">"
                + "<Representation id=\"1\" bandwidth=\"1000\" width=\"3840\" height=\"2160\">"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:ColourPrimaries\""
                + " value=\"9\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\""
                + " value=\"invalid\"/>"
                + "</Representation>"
                + "<Representation id=\"2\" bandwidth=\"1000\" width=\"3840\" height=\"2160\">"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:ColourPrimaries\""
                + " value=\"1\"/>"
                + "<EssentialProperty schemeIdUri=\"urn:mpeg:mpegB:cicp:TransferCharacteristics\""
                + " value=\"16\"/>"
                + "</Representation>"
                + "</AdaptationSet>"
                + NEXT_TAG));
    xpp.next();

    AdaptationSet adaptationSet =
        parser.parseAdaptationSet(
            xpp,
            /* parentBaseUrls= */ ImmutableList.of(new BaseUrl("https://example.com")),
            /* segmentBase= */ null,
            /* periodDurationMs= */ C.TIME_UNSET,
            /* baseUrlAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* segmentBaseAvailabilityTimeOffsetUs= */ C.TIME_UNSET,
            /* periodStartUnixTimeMs= */ C.TIME_UNSET,
            /* timeShiftBufferDepthMs= */ C.TIME_UNSET,
            /* dvbProfileDeclared= */ false);

    assertThat(adaptationSet.representations).hasSize(2);
    assertThat(adaptationSet.representations.get(0).format.colorInfo).isNull();
    assertThat(adaptationSet.representations.get(1).format.colorInfo).isNull();
    assertNextTag(xpp);
  }

  @Test
  public void parseMediaPresentationDescription_withAlternativeMpdInsert_parsesEventsAndDefaults()
      throws IOException {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/dir/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_ALTERNATIVE_MPD_INSERT));

    assertThat(manifest.getPeriodCount()).isEqualTo(2);
    Period period0 = manifest.getPeriod(0);
    // Both non-alternative and alternative MPD EventStreams are retained in period.eventStreams.
    assertThat(period0.eventStreams).hasSize(3);
    assertThat(period0.eventStreams.get(0).schemeIdUri).isEqualTo("urn:uuid:XYZY");
    assertThat(period0.eventStreams.get(1).schemeIdUri)
        .isEqualTo(AlternativeMpdEvent.SCHEME_ID_URI_INSERT);
    assertThat(period0.eventStreams.get(1).events).hasLength(2);
    assertThat(
            new String(period0.eventStreams.get(1).events[0].messageData, StandardCharsets.UTF_8))
        .contains("<InsertPresentation uri=\"https://ads.example.com/ad1.mpd\"");
    assertThat(
            new String(period0.eventStreams.get(1).events[1].messageData, StandardCharsets.UTF_8))
        .contains("<InsertPresentation uri=\"ads/ad3.mpd#t=0,15\"");
    assertThat(period0.eventStreams.get(2).schemeIdUri)
        .isEqualTo(AlternativeMpdEvent.SCHEME_ID_URI_INSERT);
    assertThat(period0.eventStreams.get(2).value).isEqualTo("stream-2");
    assertThat(period0.eventStreams.get(2).presentationTimesUs)
        .asList()
        .containsExactly(20_000_000L);
    assertThat(period0.eventStreams.get(2).events).hasLength(1);
    assertThat(
            new String(period0.eventStreams.get(2).events[0].messageData, StandardCharsets.UTF_8))
        .contains("<SupplementalProperty schemeIdUri=\"urn:example:prop1\"");
    assertThat(period0.alternativeMpdEvents).hasSize(3);
    // Event 1: all defaults.
    AlternativeMpdEvent event0 = period0.alternativeMpdEvents.get(0);
    assertThat(event0.type).isEqualTo(AlternativeMpdEvent.TYPE_INSERT);
    assertThat(event0.id).isEqualTo(1);
    assertThat(event0.isUpdate).isFalse();
    assertThat(event0.eventStreamValue).isEmpty();
    assertThat(event0.presentationTimeUs).isEqualTo(10_000_000);
    assertThat(event0.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(event0.uri).isEqualTo(Uri.parse("https://ads.example.com/ad1.mpd"));
    assertThat(event0.earliestResolutionTimeOffsetUs).isEqualTo(60_000_000);
    assertThat(event0.serviceDescriptionId).isNull();
    assertThat(event0.maxDurationUs).isEqualTo(C.TIME_UNSET);
    assertThat(event0.executeOnce).isFalse();
    assertThat(event0.noJump).isEqualTo(AlternativeMpdEvent.NO_JUMP_NONE);
    assertThat(event0.skipAfterUs).isEqualTo(0);
    assertThat(event0.supplementalProperties).isEmpty();
    assertThat(event0.returnOffsetUs).isEqualTo(C.TIME_UNSET);
    assertThat(event0.clip).isTrue();
    assertThat(event0.startWithOffset).isFalse();
    // Event 2 (sorted before Event 3 by presentationTimeUs = (25000 - 5000) * 1000 = 20_000_000):
    // all attributes set, status="update" ignored for insert.
    AlternativeMpdEvent expectedEvent1 =
        new AlternativeMpdEvent.Builder(
                AlternativeMpdEvent.TYPE_INSERT,
                /* id= */ 2,
                Uri.parse("https://ads.example.com/ad2.mpd"))
            .setEventStreamValue("stream-2")
            .setPresentationTimeUs(20_000_000)
            .setDurationUs(10_000_000)
            .setEarliestResolutionTimeOffsetUs(15_000_000)
            .setServiceDescriptionId("sd-1")
            .setMaxDurationUs(30_000_000)
            .setExecuteOnce(true)
            .setNoJump(AlternativeMpdEvent.NO_JUMP_ALL)
            .setSkipAfterUs(5_000_000)
            .setSupplementalProperties(
                ImmutableList.of(
                    new Descriptor("urn:example:prop1", "val1", "p1"),
                    new Descriptor("urn:example:prop2", "val2", /* id= */ null)))
            .build();
    assertThat(period0.alternativeMpdEvents.get(1)).isEqualTo(expectedEvent1);
    assertThat(period0.alternativeMpdEvents.get(1).isUpdate).isFalse();
    // Event 3: relative URI resolved against document URI, #t= fragment preserved.
    AlternativeMpdEvent expectedEvent2 =
        new AlternativeMpdEvent.Builder(
                AlternativeMpdEvent.TYPE_INSERT,
                /* id= */ 3,
                Uri.parse("https://example.com/dir/ads/ad3.mpd#t=0,15"))
            .setPresentationTimeUs(40_000_000)
            .setDurationUs(5_000_000)
            .build();
    assertThat(period0.alternativeMpdEvents.get(2)).isEqualTo(expectedEvent2);
    // Period 1: relative URI resolved against Period BaseURL, #t= fragment preserved.
    Period period1 = manifest.getPeriod(1);
    assertThat(period1.eventStreams).hasSize(1);
    assertThat(period1.eventStreams.get(0).schemeIdUri)
        .isEqualTo(AlternativeMpdEvent.SCHEME_ID_URI_INSERT);
    assertThat(period1.eventStreams.get(0).events).hasLength(1);
    assertThat(period1.alternativeMpdEvents)
        .containsExactly(
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 10,
                    Uri.parse("https://cdn.example.com/ads/ad4.mpd#t=5,20"))
                .setPresentationTimeUs(5_000_000)
                .setNoJump(AlternativeMpdEvent.NO_JUMP_LATEST)
                .build());
  }

  @Test
  public void parseMediaPresentationDescription_withAlternativeMpdReplace_parsesReplaceAttributes()
      throws IOException {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();

    DashManifest manifest =
        parser.parse(
            Uri.parse("https://example.com/test.mpd"),
            TestUtil.getInputStream(
                ApplicationProvider.getApplicationContext(), SAMPLE_MPD_ALTERNATIVE_MPD_REPLACE));

    Period period = manifest.getPeriod(0);
    assertThat(period.eventStreams).hasSize(2);
    assertThat(period.eventStreams.get(0).schemeIdUri)
        .isEqualTo(AlternativeMpdEvent.SCHEME_ID_URI_REPLACE);
    assertThat(period.eventStreams.get(0).value).isEqualTo("replace-main");
    assertThat(period.eventStreams.get(0).events).hasLength(3);
    assertThat(new String(period.eventStreams.get(0).events[0].messageData, StandardCharsets.UTF_8))
        .contains("<ReplacePresentation uri=\"https://ads.example.com/replace1.mpd\"");
    assertThat(period.eventStreams.get(1).schemeIdUri)
        .isEqualTo("urn:mpeg:dash:event:alternative:replace:2025");
    assertThat(period.eventStreams.get(1).events).hasLength(1);
    assertThat(period.alternativeMpdEvents).hasSize(4);
    AlternativeMpdEvent expectedEvent0 =
        new AlternativeMpdEvent.Builder(
                AlternativeMpdEvent.TYPE_REPLACE,
                /* id= */ 1,
                Uri.parse("https://ads.example.com/replace1.mpd"))
            .setIsUpdate(true)
            .setEventStreamValue("replace-main")
            .setPresentationTimeUs(30_000_000)
            .setDurationUs(10_000_000)
            .setEarliestResolutionTimeOffsetUs(15_000_000)
            .setServiceDescriptionId("sd-replace")
            .setMaxDurationUs(30_000_000)
            .setReturnOffsetUs(25_000_000)
            .setClip(false)
            .setStartWithOffset(true)
            .setExecuteOnce(true)
            .setNoJump(AlternativeMpdEvent.NO_JUMP_LATEST)
            .setSkipAfterUs(10_000_000)
            .setSupplementalProperties(
                ImmutableList.of(new Descriptor("urn:example:foo", "bar", /* id= */ null)))
            .build();
    assertThat(period.alternativeMpdEvents.get(0)).isEqualTo(expectedEvent0);
    // Event 2: maxDuration="2251799813685247" -> C.TIME_UNSET, replace defaults.
    AlternativeMpdEvent event1 = period.alternativeMpdEvents.get(1);
    assertThat(event1.type).isEqualTo(AlternativeMpdEvent.TYPE_REPLACE);
    assertThat(event1.id).isEqualTo(2);
    assertThat(event1.isUpdate).isFalse();
    assertThat(event1.presentationTimeUs).isEqualTo(60_000_000);
    assertThat(event1.maxDurationUs).isEqualTo(C.TIME_UNSET);
    assertThat(event1.returnOffsetUs).isEqualTo(C.TIME_UNSET);
    assertThat(event1.clip).isTrue();
    assertThat(event1.startWithOffset).isFalse();
    // Event 3: maxDuration="0" -> 0.
    AlternativeMpdEvent event2 = period.alternativeMpdEvents.get(2);
    assertThat(event2.id).isEqualTo(3);
    assertThat(event2.maxDurationUs).isEqualTo(0);
    // Event 4: Table 61 scheme URI variant and legacy startAtOffset="true".
    AlternativeMpdEvent event3 = period.alternativeMpdEvents.get(3);
    assertThat(event3.type).isEqualTo(AlternativeMpdEvent.TYPE_REPLACE);
    assertThat(event3.id).isEqualTo(4);
    assertThat(event3.presentationTimeUs).isEqualTo(120_000_000);
    assertThat(event3.startWithOffset).isTrue();
  }

  @Test
  public void
      parseEventStream_withMalformedEvents_retainsInEventStreamAndDropsFromAlternativeMpdEvents()
          throws Exception {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<EventStream schemeIdUri=\"urn:mpeg:dash:event:alternativeMPD:insert:2025\">"
                + "<Event presentationTime=\"10\">"
                + "<InsertPresentation uri=\"https://ads.example.com/missing_id.mpd\"/>"
                + "</Event>"
                + "<Event id=\"2\" presentationTime=\"20\">"
                + "<InsertPresentation/>"
                + "</Event>"
                + "<Event id=\"3\" presentationTime=\"30\"/>"
                + "<Event id=\"4\" presentationTime=\"40\">"
                + "<ReplacePresentation uri=\"https://ads.example.com/mismatched.mpd\"/>"
                + "</Event>"
                + "<Event id=\"5\" presentationTime=\"50\">"
                + "<InsertPresentation uri=\"https://ads.example.com/valid.mpd\"/>"
                + "</Event>"
                + "</EventStream>"
                + NEXT_TAG));
    xpp.next();

    Pair<EventStream, List<AlternativeMpdEvent>> parsedEventStream =
        parser.parseEventStream(xpp, "https://example.com/test.mpd");

    assertThat(parsedEventStream.first.events).hasLength(5);
    assertThat(parsedEventStream.first.presentationTimesUs)
        .asList()
        .containsExactly(10_000_000L, 20_000_000L, 30_000_000L, 40_000_000L, 50_000_000L)
        .inOrder();
    assertThat(parsedEventStream.second)
        .containsExactly(
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 5,
                    Uri.parse("https://ads.example.com/valid.mpd"))
                .setPresentationTimeUs(50_000_000)
                .build());
    assertNextTag(xpp);
  }

  @Test
  public void parseEventStream_withUnknownChildrenAndAttributes_skipsUnknownAndParsesFirstMatch()
      throws Exception {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<EventStream schemeIdUri=\"urn:mpeg:dash:event:alternativeMPD:insert:2025\">"
                + "<Event xmlns:ext=\"urn:ext\" id=\"7\" presentationTime=\"5\">"
                + "<ext:Event><ext:Nested/></ext:Event>"
                + "<InsertPresentation uri=\"https://ads.example.com/first.mpd\""
                + " earliestResolutionTimeOffset=\"-5\""
                + " noJump=\"-3\" skipAfter=\"-PT5S\" ext:customAttr=\"ignored\">"
                + "<ext:VendorExtension foo=\"bar\"><ext:Deep/></ext:VendorExtension>"
                + "<SupplementalProperty schemeIdUri=\"urn:example:s\" value=\"v\"/>"
                + "</InsertPresentation>"
                + "<InsertPresentation uri=\"https://ads.example.com/second_ignored.mpd\"/>"
                + "</Event>"
                + "<Event id=\"8\" presentationTime=\"10\">"
                + "<InsertPresentation uri=\"https://ads.example.com/unknown_no_jump.mpd\""
                + " noJump=\"99\"/>"
                + "</Event>"
                + "</EventStream>"
                + NEXT_TAG));
    xpp.next();

    Pair<EventStream, List<AlternativeMpdEvent>> parsedEventStream =
        parser.parseEventStream(xpp, "https://example.com/test.mpd");

    assertThat(parsedEventStream.first.events).hasLength(2);
    assertThat(new String(parsedEventStream.first.events[0].messageData, StandardCharsets.UTF_8))
        .contains("<InsertPresentation uri=\"https://ads.example.com/first.mpd\"");
    assertThat(parsedEventStream.second)
        .containsExactly(
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 7,
                    Uri.parse("https://ads.example.com/first.mpd"))
                .setPresentationTimeUs(5_000_000)
                .setNoJump(AlternativeMpdEvent.NO_JUMP_NONE)
                .setSkipAfterUs(0)
                .setSupplementalProperties(
                    ImmutableList.of(new Descriptor("urn:example:s", "v", /* id= */ null)))
                .build(),
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 8,
                    Uri.parse("https://ads.example.com/unknown_no_jump.mpd"))
                .setPresentationTimeUs(10_000_000)
                .setNoJump(AlternativeMpdEvent.NO_JUMP_NONE)
                .build())
        .inOrder();
    assertNextTag(xpp);
  }

  @Test
  public void parseEventStream_withFractionalEarliestResolutionTimeOffset_parsesAndRoundsToMicros()
      throws Exception {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<EventStream schemeIdUri=\"urn:mpeg:dash:event:alternativeMPD:insert:2025\""
                + " timescale=\"1\">"
                + "<Event id=\"1\" presentationTime=\"10\">"
                + "<InsertPresentation uri=\"https://ads.example.com/ad.mpd\""
                + " earliestResolutionTimeOffset=\"1.5\"/>"
                + "</Event>"
                + "</EventStream>"
                + NEXT_TAG));
    xpp.next();

    Pair<EventStream, List<AlternativeMpdEvent>> parsedEventStream =
        parser.parseEventStream(xpp, "https://example.com/test.mpd");

    assertThat(parsedEventStream.second)
        .containsExactly(
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 1,
                    Uri.parse("https://ads.example.com/ad.mpd"))
                .setPresentationTimeUs(10_000_000)
                .setEarliestResolutionTimeOffsetUs(1_500_000)
                .build());
    assertNextTag(xpp);
  }

  @Test
  public void
      parseEventStream_withMessageDataAttributeAndPresentationElement_usesMessageDataAndParsesAlternativeMpdEvent()
          throws Exception {
    assumeTrue(parseDashAlternativeMpdEvents);
    DashManifestParser parser = new DashManifestParser();
    XmlPullParser xpp = XmlPullParserFactory.newInstance().newPullParser();
    xpp.setInput(
        new StringReader(
            "<EventStream schemeIdUri=\"urn:mpeg:dash:event:alternativeMPD:insert:2025\""
                + " value=\"insert\">"
                + "<Event id=\"1\" presentationTime=\"2\" duration=\"5\""
                + " messageData=\"custom-payload\">"
                + "<InsertPresentation uri=\"https://ads.example.com/ad.mpd\"/>"
                + "</Event>"
                + "</EventStream>"
                + NEXT_TAG));
    xpp.next();

    Pair<EventStream, List<AlternativeMpdEvent>> parsedEventStream =
        parser.parseEventStream(xpp, "https://example.com/test.mpd");

    assertThat(parsedEventStream.first.events).hasLength(1);
    assertThat(parsedEventStream.first.events[0])
        .isEqualTo(
            new EventMessage(
                AlternativeMpdEvent.SCHEME_ID_URI_INSERT,
                "insert",
                /* durationMs= */ 5000,
                /* id= */ 1,
                Util.getUtf8Bytes("custom-payload")));
    assertThat(parsedEventStream.second)
        .containsExactly(
            new AlternativeMpdEvent.Builder(
                    AlternativeMpdEvent.TYPE_INSERT,
                    /* id= */ 1,
                    Uri.parse("https://ads.example.com/ad.mpd"))
                .setEventStreamValue("insert")
                .setPresentationTimeUs(2_000_000)
                .setDurationUs(5_000_000)
                .build());
    assertNextTag(xpp);
  }

  private static List<Descriptor> buildCea608AccessibilityDescriptors(String value) {
    return Collections.singletonList(new Descriptor("urn:scte:dash:cc:cea-608:2015", value, null));
  }

  private static List<Descriptor> buildCea708AccessibilityDescriptors(String value) {
    return Collections.singletonList(new Descriptor("urn:scte:dash:cc:cea-708:2015", value, null));
  }

  private static void assertNextTag(XmlPullParser xpp) throws Exception {
    xpp.next();
    assertThat(xpp.getEventType()).isEqualTo(XmlPullParser.START_TAG);
    assertThat(xpp.getName()).isEqualTo(NEXT_TAG_NAME);
  }

  private static long getAvailabilityTimeOffsetUs(AdaptationSet adaptationSet) {
    assertThat(adaptationSet.representations).isNotEmpty();
    DashSegmentIndex index = adaptationSet.representations.get(0).getIndex();
    assertThat(index).isNotNull();
    return index.getAvailabilityTimeOffsetUs();
  }
}
