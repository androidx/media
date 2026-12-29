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
import androidx.media3.container.BoxUtils;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ForwardingExtractorInput;
import androidx.media3.extractor.ForwardingExtractorOutput;
import androidx.media3.extractor.ForwardingTrackOutput;
import androidx.media3.extractor.NoOpExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.TrackOutput.CryptoData;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.ForwardingSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.primitives.Bytes;
import com.google.common.primitives.Ints;
import com.google.common.primitives.Longs;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link Mp4Extractor}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class Mp4ExtractorTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @TestParameter
  @BindFlag(Flags.FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES)
  private boolean lazyAccumulatedSampleSizes;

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
  public void extract_withReadAuxiliaryTracksFlag_extractsAuxiliaryTracks(
      @TestParameter({
            "sample_with_fake_auxiliary_tracks.mp4",
            "sample_with_fake_auxiliary_tracks_interleaved_with_primary_video_tracks.mp4"
          })
          String inputFileName)
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    String inputFilePath = "media/mp4/" + inputFileName;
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
  public void extract_trackDurationWithEditList_prefersMdhdOnlyWhenEditListIgnored(
      @TestParameter boolean ignoreEditLists) throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Mp4Extractor mp4Extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            ignoreEditLists ? Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS : 0);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            mp4Extractor, context, "media/mp4/h265_4k_bframes_emulation_prevention.mp4");

    // Video track has an edit list: tkhd = 3_738_600 us, mdhd = 3_738_577 us.
    assertThat(output.trackOutputs.get(0).getDurationUs())
        .isEqualTo(ignoreEditLists ? 3_738_577L : 3_738_600L);
    // Audio track has no edit list: tkhd = 3_711_900 us, mdhd = 3_711_937 us.
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(3_711_937L);
  }

  @Test
  public void extract_mdhdShorterThanTkhd_fallsBackToTkhdOnlyWhenFlagEnabled(
      @TestParameter boolean ignoreShortMdhdDuration) throws Exception {
    if (ignoreShortMdhdDuration) {
      Flags.enableFlag(Flags.FLAG_IGNORE_SHORT_MP4_MDHD_DURATION);
    } else {
      Flags.disableFlag(Flags.FLAG_IGNORE_SHORT_MP4_MDHD_DURATION);
    }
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

    assertThat(output.trackOutputs.get(0).getDurationUs())
        .isEqualTo(ignoreShortMdhdDuration ? 1_003_000L : 500_000L);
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

  @Test
  public void extract_readAheadExceedsLimit_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has three 6 MB samples starting at offset 1,000; Track 1 has three 100-byte samples
    // starting at offset 20,000,000 (>= 256 KB away, requiring a source reload). After reading two
    // 6 MB samples (12 MB > 10 MB MAXIMUM_READ_AHEAD_BYTES_STREAM), the extractor must reload to
    // read Track 1 before reading Track 0's third sample.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(/* trackId= */ 1, /* sampleSize= */ 6_000_000, /* chunkOffset= */ 1_000),
            createTrakBox(/* trackId= */ 2, /* sampleSize= */ 100, /* chunkOffset= */ 20_000_000));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(0, 0, 1, 1, 1, 0).inOrder();
    assertThat(extractor.hasAccumulatedSampleSizes()).isTrue();
  }

  @Test
  public void extract_readAheadBelowLimit_defersAccumulatedSampleSizes() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has three 3 MB samples starting at offset 1,000; Track 1 has three 100-byte samples
    // starting at offset 20,000,000 (>= 256 KB away, requiring a source reload). Total read-ahead
    // (9 MB) stays below 10 MB (MAXIMUM_READ_AHEAD_BYTES_STREAM), so accumulatedSampleSizes is not
    // allocated when FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES is enabled.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(/* trackId= */ 1, /* sampleSize= */ 3_000_000, /* chunkOffset= */ 1_000),
            createTrakBox(/* trackId= */ 2, /* sampleSize= */ 100, /* chunkOffset= */ 20_000_000));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(0, 0, 0, 1, 1, 1).inOrder();
    assertThat(extractor.hasAccumulatedSampleSizes()).isEqualTo(!lazyAccumulatedSampleSizes);
  }

  @Test
  public void extract_outOfOrderPreferredTimestamps_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has samples with sizes [100, 12_000_000, 100] and CTTS presentation timestamps
    // [0, 300_000, 100_000] us starting at offset 2,000. Track 1 has two 100-byte samples with
    // timestamps [0, 200_000] us at offsets 1,000 and 20,000,000. After reading Track 0 sample 1
    // (12 MB at 300_000 us), Track 0 sample 2 has an earlier timestamp (100_000 us) than Track 1
    // sample 1 (200_000 us), but Track 1 sample 1 has a smaller accumulated sample size (200 bytes
    // vs 12,000,300 bytes) and must be reloaded first.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 0, 3, 100, 12_000_000, 100),
                createFullBox(Mp4Box.TYPE_stco, 1, 2_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 3, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 3, 100),
                createVersionedFullBox(
                    Mp4Box.TYPE_ctts, /* version= */ 1, 3, 1, 0, 1, 200, 1, -100)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 100, 2),
                createFullBox(Mp4Box.TYPE_stco, 2, 1_000, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 2, 200)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(1, 0, 0, 1, 0).inOrder();
  }

  @Test
  public void extract_outOfOrderNonPreferredTimestamps_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has samples at offsets [1_000, 12_001_300] and timestamps [0, 400_000] us. Track 1
    // has samples at offset 1_100 with sizes [12_000_000, 100, 100] and CTTS timestamps
    // [350_000, 100_000, 400_000] us. Track 2 has samples at offsets [12_001_200, 20_000_000] and
    // timestamps [0, 150_000] us. When Track 0 sample 1 (400_000 us) becomes preferred at offset
    // 12_001_300, Track 1's most recently read sample has timestamp 100_000 us (< 150_000 us) but
    // is preceded by a 12 MB sample at 350_000 us, so Track 2 must be reloaded first.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 400),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 100, 2),
                createFullBox(Mp4Box.TYPE_stco, 2, 1_000, 12_001_300),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 2, 400)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 0, 3, 12_000_000, 100, 100),
                createFullBox(Mp4Box.TYPE_stco, 2, 1_100, 12_001_400),
                createFullBox(Mp4Box.TYPE_stsc, 2, 1, 2, 1, 2, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 3, 100),
                createVersionedFullBox(
                    Mp4Box.TYPE_ctts, /* version= */ 1, 3, 1, 350, 1, 0, 1, 200)),
            createTrakBox(
                /* trackId= */ 3,
                createFullBox(Mp4Box.TYPE_stsz, 100, 2),
                createFullBox(Mp4Box.TYPE_stco, 2, 12_001_200, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 2, 1, 150, 1, 50)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(0, 1, 1, 2, 2, 0, 1).inOrder();
  }

  @Test
  public void extract_laggingTrackWithLargeUnreadSamples_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has two 100-byte samples at 0 us and 300,000 us starting at offset 1,000. Track 1
    // has two 6 MB samples at 0 us and 100,000 us starting at offset 20,000,000. After reading
    // Track 0's first 100-byte sample, Track 1's two unread 6 MB samples (12 MB total) precede
    // Track 0's second sample (300,000 us), so the extractor must reload to read Track 1 first.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 100, 2),
                createFullBox(Mp4Box.TYPE_stco, 1, 1_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 2, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 2, 300)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 6_000_000, 2),
                createFullBox(Mp4Box.TYPE_stco, 1, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 2, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 2, 100)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(0, 1, 1, 0).inOrder();
  }

  @Test
  public void extract_manySmallSamplesExceedingMaxReadAhead_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has 71 samples of 150 KB each starting at offset 1,000; 65 samples (the read-ahead
    // scan limit) is 9.75 MB (< 10 MB), while 70 samples is 10.5 MB (> 10 MB
    // MAXIMUM_READ_AHEAD_BYTES_STREAM). Track 1 has one 100-byte sample at offset 20,000,000.
    // After reading 70 samples of Track 0, the extractor must reload to Track 1 before reading
    // Track 0's 71st sample.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 150_000, 71),
                createFullBox(Mp4Box.TYPE_stco, 1, 1_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 71, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 71, 1)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 100, 1),
                createFullBox(Mp4Box.TYPE_stco, 1, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 1, 100)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).hasSize(72);
    assertThat(extractedTrackIds.subList(0, 70)).doesNotContain(1);
    assertThat(extractedTrackIds.subList(70, 72)).containsExactly(1, 0).inOrder();
  }

  @Test
  public void extract_equalTimestampsHigherIndex_reloadsLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Track 0 has 3 samples at timestamps [0, 100_000, 100_000] us and sizes
    // [100, 12_000_000, 100] starting at offset 1,000. Track 1 (higher track index) has 1
    // 100-byte sample at timestamp 100_000 us and offset 20,000,000. On equal timestamps, the
    // higher track index precedes in accumulated sample sizes, so Track 1 must be reloaded before
    // Track 0's third sample.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 0, 3, 100, 12_000_000, 100),
                createFullBox(Mp4Box.TYPE_stco, 1, 1_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 3, 1),
                createFullBox(Mp4Box.TYPE_stts, 3, 1, 100, 1, 0, 1, 100)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 100, 1),
                createFullBox(Mp4Box.TYPE_stco, 1, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 1, 100),
                createVersionedFullBox(Mp4Box.TYPE_ctts, /* version= */ 1, 1, 1, 100)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(0, 0, 1, 0).inOrder();
  }

  @Test
  public void extract_equalTimestampsLowerIndex_doesNotReloadLaggingTrack() throws Exception {
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    // Same layout as above with track indices swapped: Track 0 (lower track index) is at offset
    // 20,000,000 with timestamp 100_000 us, while Track 1 (higher track index) is at offset 1,000.
    // On equal timestamps, Track 1 precedes Track 0 in accumulated sample sizes, so Track 0 does
    // not lag and Track 1 finishes before reloading Track 0.
    byte[] moov =
        createBox(
            Mp4Box.TYPE_moov,
            createFullBox(Mp4Box.TYPE_mvhd, 0, 0, 1_000, 300),
            createTrakBox(
                /* trackId= */ 1,
                createFullBox(Mp4Box.TYPE_stsz, 100, 1),
                createFullBox(Mp4Box.TYPE_stco, 1, 20_000_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1),
                createFullBox(Mp4Box.TYPE_stts, 1, 1, 100),
                createVersionedFullBox(Mp4Box.TYPE_ctts, /* version= */ 1, 1, 1, 100)),
            createTrakBox(
                /* trackId= */ 2,
                createFullBox(Mp4Box.TYPE_stsz, 0, 3, 100, 12_000_000, 100),
                createFullBox(Mp4Box.TYPE_stco, 1, 1_000),
                createFullBox(Mp4Box.TYPE_stsc, 1, 1, 3, 1),
                createFullBox(Mp4Box.TYPE_stts, 3, 1, 100, 1, 0, 1, 100)));

    List<Integer> extractedTrackIds = extractTrackIdsFromMoov(extractor, moov);

    assertThat(extractedTrackIds).containsExactly(1, 1, 1, 0).inOrder();
    assertThat(extractor.hasAccumulatedSampleSizes()).isEqualTo(!lazyAccumulatedSampleSizes);
  }

  private static List<Integer> extractTrackIdsFromMoov(Mp4Extractor extractor, byte[] moov)
      throws IOException {
    FakeExtractorInput headerInput = new FakeExtractorInput.Builder().setData(moov).build();
    long[] virtualPosition = new long[1];
    ExtractorInput input =
        new ForwardingExtractorInput(headerInput) {
          @Override
          public long getPosition() {
            return virtualPosition[0] >= moov.length ? virtualPosition[0] : super.getPosition();
          }

          @Override
          public void skipFully(int length) throws IOException {
            if (virtualPosition[0] < moov.length) {
              virtualPosition[0] = super.getPosition();
            }
            virtualPosition[0] += length;
          }
        };
    List<Integer> extractedTrackIds = new ArrayList<>();
    ExtractorOutput output =
        new ForwardingExtractorOutput(new NoOpExtractorOutput()) {
          @Override
          public TrackOutput track(int id, int type) {
            return new ForwardingTrackOutput(super.track(id, type)) {
              @Override
              public int sampleData(DataReader input, int length, boolean allowEndOfInput)
                  throws IOException {
                ((ExtractorInput) input).skipFully(length);
                return length;
              }

              @Override
              public void sampleMetadata(
                  long timeUs, int flags, int size, int offset, @Nullable CryptoData cryptoData) {
                extractedTrackIds.add(id);
              }
            };
          }
        };
    extractor.init(output);
    PositionHolder seekPositionHolder = new PositionHolder();
    int readResult = Extractor.RESULT_CONTINUE;
    while (readResult != Extractor.RESULT_END_OF_INPUT) {
      readResult = extractor.read(input, seekPositionHolder);
      if (readResult == Extractor.RESULT_SEEK) {
        virtualPosition[0] = seekPositionHolder.position;
      }
    }
    return extractedTrackIds;
  }

  private static byte[] createTrakBox(int trackId, int sampleSize, int chunkOffset) {
    return createTrakBox(
        trackId,
        createFullBox(Mp4Box.TYPE_stsz, sampleSize, 3),
        createFullBox(Mp4Box.TYPE_stco, 1, chunkOffset),
        createFullBox(Mp4Box.TYPE_stsc, 1, 1, 3, 1),
        createFullBox(Mp4Box.TYPE_stts, 1, 3, 100));
  }

  private static byte[] createTrakBox(int trackId, byte[]... stblChildren) {
    byte[] tkhd =
        ByteBuffer.allocate(92)
            .putInt(92)
            .putInt(Mp4Box.TYPE_tkhd)
            .putInt(/* index= */ 20, trackId)
            .array();
    byte[] mdhd = createFullBox(Mp4Box.TYPE_mdhd, 0, 0, 1_000, 300, 0);
    byte[] hdlr = createFullBox(Mp4Box.TYPE_hdlr, 0, 0x6d657461); // 'meta'
    byte[] stsd = createFullBox(Mp4Box.TYPE_stsd, 1, Mp4Box.HEADER_SIZE, Mp4Box.TYPE_camm);
    byte[][] allStblChildren = new byte[stblChildren.length + 1][];
    allStblChildren[0] = stsd;
    System.arraycopy(stblChildren, 0, allStblChildren, 1, stblChildren.length);
    byte[] stbl = createBox(Mp4Box.TYPE_stbl, allStblChildren);
    byte[] minf = createBox(Mp4Box.TYPE_minf, stbl);
    byte[] mdia = createBox(Mp4Box.TYPE_mdia, mdhd, hdlr, minf);
    return createBox(Mp4Box.TYPE_trak, tkhd, mdia);
  }

  private static byte[] createBox(int type, byte[]... payloads) {
    int size = Mp4Box.HEADER_SIZE;
    for (byte[] payload : payloads) {
      size += payload.length;
    }
    ByteBuffer buffer = ByteBuffer.allocate(size).putInt(size).putInt(type);
    for (byte[] payload : payloads) {
      buffer.put(payload);
    }
    return buffer.array();
  }

  private static byte[] createFullBox(int type, int... fields) {
    return createVersionedFullBox(type, /* version= */ 0, fields);
  }

  private static byte[] createVersionedFullBox(int type, int version, int... fields) {
    int size = Mp4Box.FULL_HEADER_SIZE + fields.length * Integer.BYTES;
    ByteBuffer buffer = ByteBuffer.allocate(size).putInt(size).putInt(type).putInt(version << 24);
    for (int field : fields) {
      buffer.putInt(field);
    }
    return buffer.array();
  }

  @Test
  public void extract_childAtomExceedsEnclosingContainer_throwsParserException(
      @TestParameter({"mvhd", "trak"}) String childBoxType,
      @TestParameter boolean useExtendedContainerSize) {
    // A moov box whose child box (leaf mvhd or container trak) declares 1 byte past the moov end
    // position, followed by padding so it still fits within overall input length.
    byte[] oversizedChild =
        Bytes.concat(Ints.toByteArray(17), childBoxType.getBytes(US_ASCII), new byte[8]);
    byte[] moov =
        useExtendedContainerSize
            ? Bytes.concat(
                Ints.toByteArray(Mp4Box.DEFINES_LARGE_SIZE),
                "moov".getBytes(US_ASCII),
                Longs.toByteArray(Mp4Box.LONG_HEADER_SIZE + oversizedChild.length),
                oversizedChild)
            : BoxUtils.wrapIntoBox("moov", oversizedChild);
    byte[] inputData = Bytes.concat(moov, new byte[100]);
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void extract_truncatedLeafAtom_throwsEofException() {
    byte[] inputData = Bytes.concat(Ints.toByteArray(64), "ftyp".getBytes(US_ASCII), new byte[8]);
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    assertThrows(
        EOFException.class, () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));
  }

  @Test
  public void extract_containerExceedsInputLength_allowsInBoundsChildAtom() throws Exception {
    // An axte container extending past EOF (e.g., truncated auxiliary mdat) does not allocate a
    // buffer, so its in-bounds child atom should still be read without throwing ParserException.
    byte[] inputData =
        Bytes.concat(
            Ints.toByteArray(0x40000000),
            "axte".getBytes(US_ASCII),
            BoxUtils.wrapIntoBox("ftyp", "isom".getBytes(US_ASCII), Ints.toByteArray(0)));
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(inputData).build();
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    extractor.init(new FakeExtractorOutput());

    int result = extractor.read(input, new PositionHolder());

    assertThat(result).isEqualTo(Extractor.RESULT_END_OF_INPUT);
    assertThat(input.getPosition()).isEqualTo(inputData.length);
  }

  @Test
  public void extract_containerWithExtendedSizeOverflow_throwsParserException() {
    // Leading 8-byte free box shifts input position to 24 after the 16-byte extended moov header,
    // so position + (Long.MAX_VALUE - 16) overflows long.
    byte[] inputData =
        Bytes.concat(
            BoxUtils.wrapIntoBox("free"),
            Ints.toByteArray(Mp4Box.DEFINES_LARGE_SIZE),
            "moov".getBytes(US_ASCII),
            Longs.toByteArray(Long.MAX_VALUE));
    Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void extract_auxiliaryTracksWithMalformedMdta_throwsParserException() throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_fake_auxiliary_tracks.mp4");
    int axteIndex = Bytes.indexOf(data, "axte".getBytes(US_ASCII));
    int keysIndex =
        axteIndex
            + Bytes.indexOf(
                Arrays.copyOfRange(data, axteIndex, data.length), "keys".getBytes(US_ASCII));
    // Corrupt the entryCount in axte.moov.meta.keys so parseMdtaFromMeta returns null.
    System.arraycopy(Ints.toByteArray(Integer.MAX_VALUE), 0, data, keysIndex + 8, 4);
    Mp4Extractor extractor =
        new Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS);

    ParserException exception =
        assertThrows(
            ParserException.class, () -> TestUtil.extractAllSamplesFromByteArray(extractor, data));

    assertThat(exception.contentIsMalformed).isTrue();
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
