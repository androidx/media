/*
 * Copyright 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.extractor.mp4;

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.TrackOutput.CryptoData;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.ForwardingSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.primitives.Bytes;
import com.google.common.primitives.Ints;
import com.google.common.primitives.Longs;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Non-parameterized tests for {@link Mp4Extractor}. */
@RunWith(AndroidJUnit4.class)
public final class Mp4ExtractorNonParameterizedTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void sniff_reportsUnsupportedBrandsFailure() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample_unsupported_brands.mp4");

    boolean sniffResult = extractor.sniff(input);
    ImmutableList<SniffFailure> sniffFailures = extractor.getSniffFailureDetails();

    assertThat(sniffResult).isFalse();
    SniffFailure sniffFailure = Iterables.getOnlyElement(sniffFailures);
    assertThat(sniffFailure).isInstanceOf(UnsupportedBrandsSniffFailure.class);
    UnsupportedBrandsSniffFailure unsupportedBrandsSniffFailure =
        (UnsupportedBrandsSniffFailure) sniffFailure;
    assertThat(unsupportedBrandsSniffFailure.majorBrand).isEqualTo(1767992930);
    assertThat(unsupportedBrandsSniffFailure.compatibleBrands.asList())
        .containsExactly(1919903851, 1835102819, 1953459817, 1801548922)
        .inOrder();
  }

  @Test
  public void sniff_reportsWrongFragmentationFailure() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample_fragmented.mp4");

    boolean sniffResult = extractor.sniff(input);
    ImmutableList<SniffFailure> sniffFailures = extractor.getSniffFailureDetails();

    assertThat(sniffResult).isFalse();
    SniffFailure sniffFailure = Iterables.getOnlyElement(sniffFailures);
    assertThat(sniffFailure).isInstanceOf(IncorrectFragmentationSniffFailure.class);
    IncorrectFragmentationSniffFailure incorrectFragmentationSniffFailure =
        (IncorrectFragmentationSniffFailure) sniffFailure;
    assertThat(incorrectFragmentationSniffFailure.fileIsFragmented).isTrue();
  }

  @Test
  public void sniff_returnsTrueWithoutPeekingLargeStbl() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("large_stbl_truncated_after_moov.m4b");

    assertThat(extractor.sniff(input)).isTrue();
    assertThat(input.getMaxPeekLimit()).isLessThan(500);
  }

  @Test
  public void extract_withMalformedFreeBox_succeeds() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample_malformed_free_box.mp4";
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    assertThat(output.numberOfTracks).isEqualTo(2);
  }

  @Test
  public void getSeekPoints_withEmptyTracks_returnsValidInformation() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample_empty_track.mp4");
    FakeExtractorOutput output =
        new FakeExtractorOutput(
            (id, type) -> new FakeTrackOutput(type, /* deduplicateConsecutiveFormats= */ true));
    PositionHolder seekPositionHolder = new PositionHolder();
    extractor.init(output);
    int readResult = Extractor.RESULT_CONTINUE;
    while (readResult != Extractor.RESULT_END_OF_INPUT) {
      readResult = extractor.read(input, seekPositionHolder);
      if (readResult == Extractor.RESULT_SEEK) {
        long seekPosition = seekPositionHolder.position;
        input.setPosition((int) seekPosition);
      }
    }
    ImmutableList.Builder<Long> trackSeekTimesUs = ImmutableList.builder();
    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) output.seekMap;
    long testPositionUs = seekMap.getDurationUs() / 2;

    for (int i = 0; i < output.numberOfTracks; i++) {
      int trackId = output.trackOutputs.keyAt(i);
      trackSeekTimesUs.add(seekMap.getSeekPoints(testPositionUs, trackId).first.timeUs);
    }
    long extractorSeekTimeUs = seekMap.getSeekPoints(testPositionUs).first.timeUs;

    assertThat(output.numberOfTracks).isEqualTo(2);
    assertThat(extractorSeekTimeUs).isIn(trackSeekTimesUs.build());
  }

  @Test
  public void
      extract_fileHavingNoAuxiliaryTracksWithReadAuxiliaryTracksFlag_extractsPrimaryVideoTracks()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);

    FakeExtractorOutput primaryTracksOutput =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    DumpFileAsserts.assertOutput(
        context, primaryTracksOutput, "extractordumps/mp4/sample.mp4.0.dump");
  }

  @Test
  public void extract_fileHavingAuxiliaryTracksWithReadAuxiliaryTracksFlag_extractsAuxiliaryTracks()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample_with_fake_auxiliary_tracks.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);

    FakeExtractorOutput auxiliaryTracksOutput =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    String dumpFilePath = getDumpFilePath(inputFilePath, "_with_flag_read_auxiliary_tracks");
    DumpFileAsserts.assertOutput(context, auxiliaryTracksOutput, dumpFilePath);
  }

  @Test
  public void seek_toStartAfterExtractingAuxiliaryTracks_reExtractsAuxiliaryTracks()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String nonInterleavedFilePath = "media/mp4/sample_with_fake_auxiliary_tracks.mp4";
    String interleavedFilePath =
        "media/mp4/sample_with_fake_auxiliary_tracks_interleaved_with_primary_video_tracks.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);

    FakeExtractorOutput initialOutput =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, nonInterleavedFilePath);
    mp4Extractor.seek(/* position= */ 0, /* timeUs= */ 0);
    FakeExtractorOutput outputAfterSeek =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, nonInterleavedFilePath);
    mp4Extractor.seek(/* position= */ 0, /* timeUs= */ 0);
    FakeExtractorOutput interleavedOutputAfterSeek =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, interleavedFilePath);

    String nonInterleavedDumpPath =
        getDumpFilePath(nonInterleavedFilePath, "_with_flag_read_auxiliary_tracks");
    DumpFileAsserts.assertOutput(context, initialOutput, nonInterleavedDumpPath);
    DumpFileAsserts.assertOutput(context, outputAfterSeek, nonInterleavedDumpPath);
    DumpFileAsserts.assertOutput(
        context,
        interleavedOutputAfterSeek,
        getDumpFilePath(interleavedFilePath, "_with_flag_read_auxiliary_tracks"));
  }

  @Test
  public void seek_toNonZeroPositionWithAuxiliaryTracks_extractsRemainingSamples()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] data = TestUtil.getByteArray(context, "media/mp4/sample_with_fake_auxiliary_tracks.mp4");
    FakeExtractorOutput expectedOutput =
        TestUtil.extractAllSamplesFromByteArray(
            new Mp4Extractor(
                new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS),
            data);
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);
    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(mp4Extractor, data);
    SeekMap.SeekPoints seekPoints = output.seekMap.getSeekPoints(/* timeUs= */ 0);
    output.clearTrackOutputs();
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(data).build();
    input.setPosition((int) seekPoints.first.position);

    mp4Extractor.seek(seekPoints.first.position, seekPoints.first.timeUs);
    PositionHolder positionHolder = new PositionHolder();
    int readResult = Extractor.RESULT_CONTINUE;
    while (readResult != Extractor.RESULT_END_OF_INPUT) {
      readResult = mp4Extractor.read(input, positionHolder);
      if (readResult == Extractor.RESULT_SEEK) {
        input.setPosition((int) positionHolder.position);
      }
    }

    assertThat(seekPoints.first.position).isGreaterThan(0);
    assertThat(output.numberOfTracks).isEqualTo(expectedOutput.numberOfTracks);
    for (int trackIndex = 0; trackIndex < expectedOutput.numberOfTracks; trackIndex++) {
      FakeTrackOutput expectedTrack = expectedOutput.trackOutputs.valueAt(trackIndex);
      FakeTrackOutput actualTrack = output.trackOutputs.valueAt(trackIndex);
      actualTrack.assertSampleCount(expectedTrack.getSampleCount());
      for (int sampleIndex = 0; sampleIndex < expectedTrack.getSampleCount(); sampleIndex++) {
        actualTrack.assertSample(
            sampleIndex,
            expectedTrack.getSampleData(sampleIndex),
            expectedTrack.getSampleTimeUs(sampleIndex),
            expectedTrack.getSampleFlags(sampleIndex),
            expectedTrack.getSampleCryptoData(sampleIndex));
      }
    }
  }

  @Test
  public void
      extract_fileHavingAuxiliaryTracksInterleavedWithPrimaryVideoTracksWithReadAuxiliaryTracksFlag_extractsAuxiliaryTracks()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath =
        "media/mp4/sample_with_fake_auxiliary_tracks_interleaved_with_primary_video_tracks.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);

    FakeExtractorOutput auxiliaryTracksOutput =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    String dumpFilePath = getDumpFilePath(inputFilePath, "_with_flag_read_auxiliary_tracks");
    DumpFileAsserts.assertOutput(context, auxiliaryTracksOutput, dumpFilePath);
  }

  @Test
  public void extract_withOmitTrackSampleTableFlag_extractsCorrectMetadata() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(),
            /* flags= */ Mp4Extractor.FLAG_OMIT_TRACK_SAMPLE_TABLE);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.getDurationUs()).isEqualTo(1024000);
    assertThat(output.seekMap.isSeekable()).isTrue();
    assertThat(output.numberOfTracks).isEqualTo(2);

    // Check Video Track Format
    Format videoFormat = output.trackOutputs.get(0).lastFormat;
    assertThat(videoFormat.sampleMimeType).isEqualTo("video/avc");
    assertThat(videoFormat.width).isEqualTo(1080);
    assertThat(videoFormat.height).isEqualTo(720);

    // Check Audio Track Format
    Format audioFormat = output.trackOutputs.get(1).lastFormat;
    assertThat(audioFormat.sampleMimeType).isEqualTo("audio/mp4a-latm");
    assertThat(audioFormat.channelCount).isEqualTo(1);
    assertThat(audioFormat.sampleRate).isEqualTo(44100);

    // Importantly, check that no actual sample data was output
    assertThat(output.trackOutputs.get(0).getSampleCount()).isEqualTo(0);
    assertThat(output.trackOutputs.get(1).getSampleCount()).isEqualTo(0);
  }

  @Test
  public void extract_withOmitTrackSampleTableFlagAndNoStssBox_extractsCorrectMetadata()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample_without_stss.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            new DefaultSubtitleParserFactory(),
            /* flags= */ Mp4Extractor.FLAG_OMIT_TRACK_SAMPLE_TABLE);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.getDurationUs()).isEqualTo(1001000);
    assertThat(output.seekMap.isSeekable()).isTrue();
    assertThat(output.numberOfTracks).isEqualTo(1);
    // Check Video Track Format
    Format videoFormat = output.trackOutputs.get(0).lastFormat;
    assertThat(videoFormat.sampleMimeType).isEqualTo("video/avc");
    assertThat(videoFormat.width).isEqualTo(1080);
    assertThat(videoFormat.height).isEqualTo(720);
    // Importantly, check that no actual sample data was output
    assertThat(output.trackOutputs.get(0).getSampleCount()).isEqualTo(0);
  }

  @Test
  public void extract_withOmitTrackSampleTableFlagAndMpegAudio_emitsContainerLevelFormat()
      throws Exception {
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_OMIT_TRACK_SAMPLE_TABLE);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_mp2_audio.mp4");

    assertThat(output.numberOfTracks).isEqualTo(1);
    FakeTrackOutput audioTrack = output.trackOutputs.get(0);
    assertThat(audioTrack.lastFormat).isNotNull();
    assertThat(audioTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_MPEG);
    assertThat(audioTrack.lastFormat.channelCount).isEqualTo(1);
    assertThat(audioTrack.lastFormat.sampleRate).isEqualTo(44_100);
    assertThat(audioTrack.getSampleCount()).isEqualTo(0);
  }

  @Test
  public void extract_withOmitTrackSampleTableFlagAndDtsAudio_emitsContainerLevelFormat()
      throws Exception {
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_OMIT_TRACK_SAMPLE_TABLE);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_dts_express.mp4");

    assertThat(output.numberOfTracks).isEqualTo(1);
    FakeTrackOutput audioTrack = output.trackOutputs.get(0);
    assertThat(audioTrack.lastFormat).isNotNull();
    assertThat(audioTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_DTS);
    assertThat(audioTrack.lastFormat.channelCount).isEqualTo(6);
    assertThat(audioTrack.lastFormat.sampleRate).isEqualTo(48_000);
    assertThat(audioTrack.getSampleCount()).isEqualTo(0);
  }

  @Test
  public void extract_withPoorlyMuxedIt35Track_extractsMetadataBeforeVideo() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample_with_it35_track.mp4");

    List<Integer> extractedTrackTypes = new ArrayList<>();
    List<Long> extractedTimeUs = new ArrayList<>();
    ExtractorOutput output =
        new ExtractorOutput() {
          @Override
          public TrackOutput track(int id, int type) {
            return new TrackOutput() {
              private final byte[] scratch = new byte[4096];

              @Override
              public void format(Format format) {}

              @Override
              public int sampleData(
                  DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                  throws IOException {
                return input.read(scratch, 0, Math.min(length, scratch.length));
              }

              @Override
              public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
                data.skipBytes(length);
              }

              @Override
              public void sampleMetadata(
                  long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
                extractedTrackTypes.add(type);
                extractedTimeUs.add(timeUs);
              }
            };
          }

          @Override
          public void endTracks() {}

          @Override
          public void seekMap(SeekMap seekMap) {}
        };

    extractor.init(output);
    PositionHolder seekPositionHolder = new PositionHolder();
    int readResult = Extractor.RESULT_CONTINUE;

    while (readResult != Extractor.RESULT_END_OF_INPUT) {
      readResult = extractor.read(input, seekPositionHolder);
      if (readResult == Extractor.RESULT_SEEK) {
        input.setPosition((int) seekPositionHolder.position);
      }
    }

    // There are 30 video samples and 30 metadata samples in sample_with_it35_track.mp4.
    assertThat(extractedTrackTypes).hasSize(60);
    // Verify that IT35 metadata samples are loaded BEFORE any video samples that share or
    // exceed their timestamp.
    // Which means: If a metadata sample is loaded AFTER a video sample, its timestamp
    // must strictly EXCEED the video sample's timestamp.
    for (int i = 0; i < extractedTrackTypes.size(); i++) {
      if (extractedTrackTypes.get(i) == C.TRACK_TYPE_VIDEO) {
        long videoTimeUs = extractedTimeUs.get(i);
        for (int j = i + 1; j < extractedTrackTypes.size(); j++) {
          if (extractedTrackTypes.get(j) == C.TRACK_TYPE_METADATA) {
            long metadataTimeUs = extractedTimeUs.get(j);
            assertThat(metadataTimeUs).isGreaterThan(videoTimeUs);
          }
        }
      }
    }
  }

  @Test
  public void extract_withUuidBox_extractsXmpMetadata() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/sample_with_xmp_uuid.mp4";
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_XMP_METADATA);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);
    mp4Extractor.seek(/* position= */ 0, /* timeUs= */ 0);
    FakeExtractorOutput outputAfterSeek =
        TestUtil.extractAllSamplesFromFile(mp4Extractor, context, inputFilePath);

    String dumpFilePath = getDumpFilePath(inputFilePath, "_with_flag_read_xmp_metadata");
    DumpFileAsserts.assertOutput(context, output, dumpFilePath);
    DumpFileAsserts.assertOutput(context, outputAfterSeek, dumpFilePath);
  }

  @Test
  public void extract_trackDuration_prefersMdhdOnlyWhenNoEditListIsApplied() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/h265_4k_bframes_emulation_prevention.mp4");

    // Video track has an edit list: tkhd = 3_738_600 us, mdhd = 3_738_577 us.
    assertThat(output.trackOutputs.get(0).getDurationUs()).isEqualTo(3_738_600L);
    // Audio track has no edit list: tkhd = 3_711_900 us, mdhd = 3_711_937 us.
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(3_711_937L);
  }

  @Test
  public void extract_withIgnoreEditLists_prefersMdhdTrackDuration() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/h265_4k_bframes_emulation_prevention.mp4");

    // Video track's edit list is ignored: tkhd = 3_738_600 us, mdhd = 3_738_577 us.
    assertThat(output.trackOutputs.get(0).getDurationUs()).isEqualTo(3_738_577L);
  }

  @Test
  public void
      extract_mdhdShorterThanTkhdByMoreThanOneMovieTimescaleTick_fallsBackToTkhdTrackDuration()
          throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_mebx_hagc_track.mp4");
    int mdhdTypeIndex = Bytes.indexOf(data, "mdhd".getBytes(US_ASCII));
    // Both tracks have tkhd = 1_003_000 us (movieTimescale = 1_000), mdhd = 1_002_785 us
    // (11_520 / 11_488), and no edit list. Overwrite the first track's version 0 mdhd duration
    // with 5_744 (500_000 us at 11_488 Hz), which is shorter than tkhd by more than 1
    // movieTimescale tick (1_000 us).
    System.arraycopy(Ints.toByteArray(5_744), 0, data, mdhdTypeIndex + 20, 4);
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(mp4Extractor, data);

    assertThat(output.trackOutputs.get(0).getDurationUs()).isEqualTo(1_003_000L);
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(1_002_785L);
  }

  @Test
  public void extract_mdhdShorterThanTkhdWithIgnoreShortMdhdFlagDisabled_prefersMdhdTrackDuration()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_IGNORE_SHORT_MP4_MDHD_DURATION);
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_mebx_hagc_track.mp4");
    int mdhdTypeIndex = Bytes.indexOf(data, "mdhd".getBytes(US_ASCII));
    System.arraycopy(Ints.toByteArray(5_744), 0, data, mdhdTypeIndex + 20, 4);
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(mp4Extractor, data);

    assertThat(output.trackOutputs.get(0).getDurationUs()).isEqualTo(500_000L);
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(1_002_785L);
  }

  @Test
  public void extract_mebxHagcTrackWithFlagEmitRawMebxData_emitsRawMebxTrackAndBoxedSamples()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_EMIT_RAW_MEBX_DATA);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/sample_with_mebx_hagc_track.mp4");

    assertThat(output.numberOfTracks).isEqualTo(2);
    FakeTrackOutput metadataTrack = output.trackOutputs.get(1);
    assertThat(metadataTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_MEBX);
    assertThat(metadataTrack.lastFormat.initializationData).hasSize(1);
    assertThat(metadataTrack.lastFormat.initializationData.get(0)).hasLength(38);
    assertThat(metadataTrack.getSampleCount()).isEqualTo(30);
    // Each boxed sample is 253 bytes ([253 (4B)][0x00000001 (4B)][245-byte payload]).
    assertThat(metadataTrack.getSampleData(0)).hasLength(253);
  }

  @Test
  public void extract_mebxHagcTrackWithFlagDisableHagcMetadata_ignoresMebxHagcTrack()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_DISABLE_HAGC_METADATA);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/sample_with_mebx_hagc_track.mp4");

    assertThat(output.numberOfTracks).isEqualTo(1);
    assertThat(output.trackOutputs.get(0).lastFormat.sampleMimeType).isEqualTo(MimeTypes.VIDEO_AV1);
  }

  @Test
  public void extract_aacWithEditListAndShortenedLastSample_populatesEncoderDelayAndPadding()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/bbb_1ch_16kHz_aac.mp4");

    assertThat(output.numberOfTracks).isEqualTo(1);
    FakeTrackOutput audioTrack = output.trackOutputs.get(0);
    assertThat(audioTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
    assertThat(audioTrack.lastFormat.encoderDelay).isEqualTo(1_024);
    assertThat(audioTrack.lastFormat.encoderPadding).isEqualTo(384);
  }

  @Test
  public void extract_editListWithCoarseMovieTimescale_populatesEncoderDelay() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/sample_edit_list_only_preroll_sync_sample.mp4");

    assertThat(output.numberOfTracks).isEqualTo(2);
    FakeTrackOutput audioTrack = output.trackOutputs.get(1);
    assertThat(audioTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
    assertThat(audioTrack.getSampleCount()).isEqualTo(26);
    assertThat(audioTrack.lastFormat.encoderDelay).isEqualTo(1_440);
    assertThat(audioTrack.lastFormat.encoderPadding).isEqualTo(0);
  }

  @Test
  public void seek_resetsSubtitleParser() throws Exception {
    List<SubtitleParser> createdParsers = new ArrayList<>();
    SubtitleParser.Factory subtitleParserFactory =
        new ForwardingSubtitleParserFactory(new DefaultSubtitleParserFactory()) {
          @Override
          public SubtitleParser create(Format format) {
            SubtitleParser parser = mock(SubtitleParser.class, delegatesTo(super.create(format)));
            createdParsers.add(parser);
            return parser;
          }
        };
    Mp4Extractor extractor = new Mp4Extractor(subtitleParserFactory);
    TestUtil.extractAllSamplesFromFile(
        extractor, ApplicationProvider.getApplicationContext(), "media/mp4/sample_with_vobsub.mp4");
    SubtitleParser subtitleParser = Iterables.getOnlyElement(createdParsers);

    extractor.seek(/* position= */ 0, /* timeUs= */ 0);

    verify(subtitleParser).reset();
  }

  @Test
  public void extract_leafAtomExceedsIntMax_throwsParserException() {
    byte[] inputData =
        Bytes.concat(Ints.toByteArray(0x80000000), "ftyp".getBytes(US_ASCII), new byte[8]);
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isFalse();
  }

  @Test
  public void extract_leafAtomWithExtendedSize_throwsParserException() {
    byte[] inputData =
        Bytes.concat(
            Ints.toByteArray(Mp4Box.DEFINES_LARGE_SIZE),
            "ftyp".getBytes(US_ASCII),
            Longs.toByteArray(24),
            new byte[8]);
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isFalse();
  }

  private static String getDumpFilePath(String inputFilePath, String suffix) {
    return inputFilePath.replaceFirst("media", "extractordumps") + suffix;
  }

  private static FakeExtractorInput createInputForSample(String sample) throws IOException {
    return new FakeExtractorInput.Builder()
        .setData(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(), "media/mp4/" + sample))
        .build();
  }
}
