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

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.common.util.Util;
import androidx.media3.container.BoxUtils;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.ForwardingSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.Dumper;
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
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link FragmentedMp4Extractor}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class FragmentedMp4ExtractorTest {

  private static final int SIDELOADED_TRACK_ID = 1;

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void sniff_reportsUnsupportedBrandsFailure() throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample_fragmented_unsupported_brands.mp4");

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
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("sample.mp4");

    boolean sniffResult = extractor.sniff(input);
    ImmutableList<SniffFailure> sniffFailures = extractor.getSniffFailureDetails();

    assertThat(sniffResult).isFalse();
    SniffFailure sniffFailure = Iterables.getOnlyElement(sniffFailures);
    assertThat(sniffFailure).isInstanceOf(IncorrectFragmentationSniffFailure.class);
    IncorrectFragmentationSniffFailure incorrectFragmentationSniffFailure =
        (IncorrectFragmentationSniffFailure) sniffFailure;
    assertThat(incorrectFragmentationSniffFailure.fileIsFragmented).isFalse();
  }

  @Test
  public void sniff_returnsFalseWithoutPeekingLargeStbl() throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput input = createInputForSample("large_stbl_truncated_after_moov.m4b");

    assertThat(extractor.sniff(input)).isFalse();
    assertThat(input.getMaxPeekLimit()).isLessThan(500);
  }

  @Test
  public void read_withNegativeVersion1TfdtBaseMediaDecodeTime_outputsShiftedSampleTimestamps()
      throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/mp4/sample_ac3_fragmented.mp4");
    int tfdtTypeIndex = Bytes.indexOf(data, "tfdt".getBytes(US_ASCII));
    // Overwrite the 64-bit version 1 baseMediaDecodeTime with -336 (-7000 us at 48 kHz).
    System.arraycopy(Longs.toByteArray(-336L), 0, data, tfdtTypeIndex + 8, 8);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);

    FakeTrackOutput trackOutput = output.trackOutputs.get(0);
    assertThat(trackOutput.getSampleCount()).isEqualTo(9);
    assertThat(trackOutput.getSampleTimeUs(0)).isEqualTo(-7_000L);
    assertThat(trackOutput.getSampleTimeUs(1)).isEqualTo(25_000L);
  }

  @Test
  public void read_withTimestampAdjusterAndEditListPreRoll_keepsPreRollBeforeFirstSampleTimestamp()
      throws Exception {
    // audio_init.mp4 has elst media_time=1024 (23_219 us at 44.1 kHz).
    byte[] data =
        Bytes.concat(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                "media/cmaf/multi-segment/audio_init.mp4"),
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                "media/cmaf/multi-segment/audio_1.m4s"));
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            /* flags= */ 0,
            new TimestampAdjuster(/* firstSampleTimestampUs= */ 1_000_000),
            /* sideloadedTrack= */ null,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* additionalEmsgTrackOutput= */ null);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);

    FakeTrackOutput trackOutput = output.trackOutputs.get(0);
    assertThat(trackOutput.getSampleCount()).isEqualTo(12);
    assertThat(trackOutput.getSampleTimeUs(0)).isEqualTo(1_000_000L - 23_219L);
    assertThat(trackOutput.getSampleTimeUs(1)).isEqualTo(1_000_000L);
    assertThat(trackOutput.getSampleTimeUs(2)).isEqualTo(1_000_000L + 23_219L);
  }

  @Test
  public void read_withTimestampAdjusterAndNegativeTfdt_keepsPreRollBeforeFirstSampleTimestamp()
      throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/mp4/sample_ac3_fragmented.mp4");
    int tfdtTypeIndex = Bytes.indexOf(data, "tfdt".getBytes(US_ASCII));
    // Set v1 tfdt baseMediaDecodeTime to -336 (-7000 us at 48 kHz).
    System.arraycopy(Longs.toByteArray(-336L), 0, data, tfdtTypeIndex + 8, 8);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            /* flags= */ 0,
            new TimestampAdjuster(/* firstSampleTimestampUs= */ 1_000_000),
            /* sideloadedTrack= */ null,
            /* closedCaptionFormats= */ ImmutableList.of(),
            /* additionalEmsgTrackOutput= */ null);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);

    FakeTrackOutput trackOutput = output.trackOutputs.get(0);
    assertThat(trackOutput.getSampleCount()).isEqualTo(9);
    assertThat(trackOutput.getSampleTimeUs(0)).isEqualTo(1_000_000L - 7_000L);
    assertThat(trackOutput.getSampleTimeUs(1)).isEqualTo(1_000_000L + 25_000L);
  }

  // https://github.com/androidx/media/issues/3471
  @Test
  public void read_withFragmentContainingEmptyTrun_outputsSamplesOfOtherFragments()
      throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/mp4/sample_ac3_fragmented.mp4");
    // Insert a fragment whose trun has sample_count=0, followed by an empty mdat, after the moov.
    int moovStart = Bytes.indexOf(data, "moov".getBytes(US_ASCII)) - 4;
    int moovEnd =
        moovStart + Ints.fromByteArray(Arrays.copyOfRange(data, moovStart, moovStart + 4));
    byte[] emptyFragment =
        Bytes.concat(
            BoxUtils.wrapIntoBox(
                "moof",
                BoxUtils.wrapIntoBox("mfhd", Ints.toByteArray(0), Ints.toByteArray(0)),
                BoxUtils.wrapIntoBox(
                    "traf",
                    BoxUtils.wrapIntoBox("tfhd", Ints.toByteArray(0x020000), Ints.toByteArray(1)),
                    BoxUtils.wrapIntoBox("tfdt", Ints.toByteArray(0), Ints.toByteArray(0)),
                    BoxUtils.wrapIntoBox("trun", Ints.toByteArray(0), Ints.toByteArray(0)))),
            BoxUtils.wrapIntoBox("mdat"));
    byte[] input =
        Bytes.concat(
            Arrays.copyOf(data, moovEnd),
            emptyFragment,
            Arrays.copyOfRange(data, moovEnd, data.length));
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, input);

    FakeTrackOutput trackOutput = output.trackOutputs.get(0);
    assertThat(trackOutput.getSampleCount()).isEqualTo(9);
    assertThat(trackOutput.getSampleTimeUs(0)).isEqualTo(0);
  }

  @Test
  public void read_withEmptyTrunBeforeNonEmptyTrunInSameFragment_outputsSamplesUnchanged()
      throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/mp4/sample_ac3_fragmented.mp4");
    int moofStart = Bytes.indexOf(data, "moof".getBytes(US_ASCII)) - 4;
    int trafStart = Bytes.indexOf(data, "traf".getBytes(US_ASCII)) - 4;
    int trunStart = Bytes.indexOf(data, "trun".getBytes(US_ASCII)) - 4;
    byte[] emptyTrun = BoxUtils.wrapIntoBox("trun", Ints.toByteArray(0), Ints.toByteArray(0));
    // Insert the empty trun before the existing one, growing the enclosing boxes and moving the
    // existing run's data_offset, which is relative to the moof, by the same amount.
    byte[] input =
        Bytes.concat(
            Arrays.copyOf(data, trunStart),
            emptyTrun,
            Arrays.copyOfRange(data, trunStart, data.length));
    ByteBuffer buffer = ByteBuffer.wrap(input);
    buffer.putInt(moofStart, buffer.getInt(moofStart) + emptyTrun.length);
    buffer.putInt(trafStart, buffer.getInt(trafStart) + emptyTrun.length);
    // The data_offset follows the existing trun's full box header and sample_count.
    int dataOffsetPosition = trunStart + emptyTrun.length + Mp4Box.FULL_HEADER_SIZE + 4;
    buffer.putInt(dataOffsetPosition, buffer.getInt(dataOffsetPosition) + emptyTrun.length);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED), input);

    FakeExtractorOutput expectedOutput =
        TestUtil.extractAllSamplesFromByteArray(
            new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED), data);
    assertThat(new Dumper().add(output).toString())
        .isEqualTo(new Dumper().add(expectedOutput).toString());
  }

  @Test
  public void extract_withoutMehdOrEditList_prefersMdhdTrackDuration() throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_partially_fragmented.mp4");

    // Both tracks have tkhd = 134_000 us (movieTimescale = 1_000) and no mehd or edit list.
    // Video track mdhd = 133_466 us (4004 / 30_000); audio track mdhd = 133_945 us (5907 / 44_100).
    assertThat(output.trackOutputs.get(0).getDurationUs()).isEqualTo(133_466L);
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(133_945L);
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
            "media/mp4/sample_partially_fragmented.mp4");
    int mdhdTypeIndex = Bytes.indexOf(data, "mdhd".getBytes(US_ASCII));
    // Overwrite the first (video) track's version 0 mdhd duration (no mehd or edit list) with
    // 3_000 (100_000 us at 30_000 Hz), which is shorter than tkhd (134_000 us) by more than 1
    // movieTimescale tick (1_000 us).
    System.arraycopy(Ints.toByteArray(3_000), 0, data, mdhdTypeIndex + 20, 4);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);

    assertThat(output.trackOutputs.get(0).getDurationUs())
        .isEqualTo(ignoreShortMdhdDuration ? 134_000L : 100_000L);
    assertThat(output.trackOutputs.get(1).getDurationUs()).isEqualTo(133_945L);
  }

  @Test
  public void extract_mebxHagcTrackWithFlagEmitRawMebxData_emitsRawMebxTrackAndBoxedSamples()
      throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_EMIT_RAW_MEBX_DATA);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_mebx_hagc_track_fragmented.mp4");

    assertThat(output.numberOfTracks).isEqualTo(2);
    FakeTrackOutput metadataTrack = output.trackOutputs.get(1);
    assertThat(metadataTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_MEBX);
    assertThat(metadataTrack.lastFormat.initializationData).hasSize(1);
    assertThat(metadataTrack.lastFormat.initializationData.get(0)).hasLength(38);
    assertThat(metadataTrack.getSampleCount()).isEqualTo(30);
    assertThat(metadataTrack.getSampleData(0)).hasLength(253);
  }

  @Test
  public void extract_mebxHagcTrackWithFlagDisableHagcMetadata_ignoresMebxHagcTrack()
      throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_DISABLE_HAGC_METADATA);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_mebx_hagc_track_fragmented.mp4");

    assertThat(output.numberOfTracks).isEqualTo(1);
    assertThat(output.trackOutputs.get(0).lastFormat.sampleMimeType).isEqualTo(MimeTypes.VIDEO_AV1);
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
    FragmentedMp4Extractor extractor = new FragmentedMp4Extractor(subtitleParserFactory);
    TestUtil.extractAllSamplesFromFile(
        extractor,
        ApplicationProvider.getApplicationContext(),
        "media/dash/webvtt-in-mp4/sample.text.mp4");
    SubtitleParser subtitleParser = Iterables.getOnlyElement(createdParsers);

    extractor.seek(/* position= */ 0, /* timeUs= */ 0);

    verify(subtitleParser).reset();
  }

  @Test
  public void read_withMfraMultiTrack_keysTrackAwareSeekMapByExtractorTrackId() throws Exception {
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP
                | FragmentedMp4Extractor.FLAG_ENABLE_EMSG_TRACK);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            extractor,
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_increasing_timestamps_320w_240h_fragmented.mp4");

    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) output.seekMap;
    int videoTrackId = output.trackOutputs.keyAt(0);
    int audioTrackId = output.trackOutputs.keyAt(1);
    int emsgTrackId = output.trackOutputs.keyAt(2);
    assertThat(seekMap.isSeekable(videoTrackId)).isTrue();
    assertThat(seekMap.isSeekable(audioTrackId)).isTrue();
    assertThat(seekMap.isSeekable(emsgTrackId)).isFalse();
    SeekMap.SeekPoints videoSeekPoints =
        new SeekMap.SeekPoints(new SeekPoint(33_333, 1284), new SeekPoint(900_000, 58_338));
    SeekMap.SeekPoints audioSeekPoints =
        new SeekMap.SeekPoints(new SeekPoint(870_729, 58_338), new SeekPoint(1_745_395, 127_815));
    assertThat(seekMap.getSeekPoints(880_000, videoTrackId)).isEqualTo(videoSeekPoints);
    assertThat(seekMap.getSeekPoints(880_000, audioTrackId)).isEqualTo(audioSeekPoints);
    assertThat(seekMap.getSeekPoints(880_000)).isEqualTo(videoSeekPoints);
    assertThat(seekMap.getSeekPoints(880_000, emsgTrackId)).isEqualTo(videoSeekPoints);
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 0))
        .isEqualTo(new SeekMap.SeekPoints(new SeekPoint(/* timeUs= */ 0, /* position= */ 1284)));
  }

  @Test
  public void read_withSideloadedTrackAndMfra_keysSeekMapByExtractorTrackId() throws Exception {
    byte[] input =
        createSideloadedMp4WithTfraEntries(
            /* entryTimesMs= */ new int[] {1_000}, /* entryOffsets= */ new int[] {0});
    FragmentedMp4Extractor extractor = createSideloadedExtractorWithMfra();

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, input);

    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) output.seekMap;
    int trackId = output.trackOutputs.keyAt(0);
    assertThat(seekMap.isSeekable(trackId)).isTrue();
    assertThat(seekMap.isSeekable(SIDELOADED_TRACK_ID)).isFalse();
    SeekMap.SeekPoints expectedSeekPoints = new SeekMap.SeekPoints(new SeekPoint(1_000_000, 0));
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 1_000_000, trackId))
        .isEqualTo(expectedSeekPoints);
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 1_000_000)).isEqualTo(expectedSeekPoints);
  }

  @Test
  public void read_withMfraAudioBeforeVideo_usesVideoAsPrimaryTrack() throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_with_increasing_timestamps_320w_240h_fragmented.mp4");
    int firstTrakStart = Bytes.indexOf(data, "trak".getBytes(US_ASCII)) - 4;
    int firstTrakEnd =
        firstTrakStart
            + Ints.fromByteArray(Arrays.copyOfRange(data, firstTrakStart, firstTrakStart + 4));
    int secondTrakEnd =
        firstTrakEnd + Ints.fromByteArray(Arrays.copyOfRange(data, firstTrakEnd, firstTrakEnd + 4));
    byte[] swappedData =
        Bytes.concat(
            Arrays.copyOf(data, firstTrakStart),
            Arrays.copyOfRange(data, firstTrakEnd, secondTrakEnd),
            Arrays.copyOfRange(data, firstTrakStart, firstTrakEnd),
            Arrays.copyOfRange(data, secondTrakEnd, data.length));
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, swappedData);

    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) output.seekMap;
    int audioTrackId = output.trackOutputs.keyAt(0);
    int videoTrackId = output.trackOutputs.keyAt(1);
    SeekMap.SeekPoints videoSeekPoints =
        new SeekMap.SeekPoints(new SeekPoint(33_333, 1284), new SeekPoint(900_000, 58_338));
    SeekMap.SeekPoints audioSeekPoints =
        new SeekMap.SeekPoints(new SeekPoint(870_729, 58_338), new SeekPoint(1_745_395, 127_815));
    assertThat(seekMap.getSeekPoints(880_000, audioTrackId)).isEqualTo(audioSeekPoints);
    assertThat(seekMap.getSeekPoints(880_000, videoTrackId)).isEqualTo(videoSeekPoints);
    assertThat(seekMap.getSeekPoints(880_000)).isEqualTo(videoSeekPoints);
  }

  // https://github.com/androidx/media/issues/3548
  @Test
  public void seek_toSingleTrackMoof_skipsInitialMoovSamples() throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_partially_fragmented.mp4");
    FakeExtractorOutput referenceOutput =
        TestUtil.extractAllSamplesFromByteArray(
            new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED), data);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP);
    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);
    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) checkNotNull(output.seekMap);
    // 877_000 us lands on an audio-only moof followed by 3 dual-track moofs and 8 audio-only moofs.
    SeekPoint seekPoint =
        seekMap.getSeekPoints(/* timeUs= */ 877_000, output.trackOutputs.keyAt(1)).first;
    output.clearTrackOutputs();

    extractor.seek(seekPoint.position, seekPoint.timeUs);
    readUntilEnd(extractor, data, seekPoint.position);

    assertTrackSamplesMatchSuffix(
        output.trackOutputs.valueAt(0),
        referenceOutput.trackOutputs.valueAt(0),
        /* expectedCount= */ 3);
    assertTrackSamplesMatchSuffix(
        output.trackOutputs.valueAt(1),
        referenceOutput.trackOutputs.valueAt(1),
        /* expectedCount= */ 12);
  }

  @Test
  public void seek_toInitialMdatAfterMoofSeek_outputsInitialMoovSamples() throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mp4/sample_partially_fragmented.mp4");
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP);
    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);
    String expectedDump = new Dumper().add(output).toString();
    TrackAwareSeekMap seekMap = (TrackAwareSeekMap) checkNotNull(output.seekMap);
    SeekPoint audioMoofPoint =
        seekMap.getSeekPoints(/* timeUs= */ 877_000, output.trackOutputs.keyAt(1)).first;
    extractor.seek(audioMoofPoint.position, audioMoofPoint.timeUs);
    readUntilEnd(extractor, data, audioMoofPoint.position);
    SeekPoint initialMdatPoint = seekMap.getSeekPoints(/* timeUs= */ 0).first;
    output.clearTrackOutputs();

    extractor.seek(initialMdatPoint.position, initialMdatPoint.timeUs);
    readUntilEnd(extractor, data, initialMdatPoint.position);

    assertThat(initialMdatPoint.position).isGreaterThan(0);
    assertThat(new Dumper().add(output).toString()).isEqualTo(expectedDump);
  }

  @Test
  public void getSeekPoints_beforeFirstTfra_returnsStartAndFirstFragment() throws Exception {
    byte[] input =
        createSideloadedMp4WithTfraEntries(
            /* entryTimesMs= */ new int[] {1_000}, /* entryOffsets= */ new int[] {100});
    FragmentedMp4Extractor extractor = createSideloadedExtractorWithMfra();

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, input);

    SeekMap seekMap = checkNotNull(output.seekMap);
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 0))
        .isEqualTo(new SeekMap.SeekPoints(new SeekPoint(/* timeUs= */ 0, /* position= */ 0)));
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 500_000))
        .isEqualTo(
            new SeekMap.SeekPoints(
                new SeekPoint(/* timeUs= */ 0, /* position= */ 0),
                new SeekPoint(/* timeUs= */ 1_000_000, /* position= */ 100)));
  }

  @Test
  public void read_unsortedTfraEntries_dropsOutOfOrderEntries() throws Exception {
    // Entry 2 (200 ms) is out of order after entry 1 (300 ms) and should be dropped.
    byte[] input =
        createSideloadedMp4WithTfraEntries(
            /* entryTimesMs= */ new int[] {100, 300, 200, 400},
            /* entryOffsets= */ new int[] {0, 300, 400, 500});
    FragmentedMp4Extractor extractor = createSideloadedExtractorWithMfra();

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, input);

    SeekMap seekMap = checkNotNull(output.seekMap);
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 250_000))
        .isEqualTo(
            new SeekMap.SeekPoints(
                new SeekPoint(/* timeUs= */ 100_000, /* position= */ 0),
                new SeekPoint(/* timeUs= */ 300_000, /* position= */ 300)));
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 300_000))
        .isEqualTo(
            new SeekMap.SeekPoints(new SeekPoint(/* timeUs= */ 300_000, /* position= */ 300)));
    assertThat(seekMap.getSeekPoints(/* timeUs= */ 350_000))
        .isEqualTo(
            new SeekMap.SeekPoints(
                new SeekPoint(/* timeUs= */ 300_000, /* position= */ 300),
                new SeekPoint(/* timeUs= */ 400_000, /* position= */ 500)));
  }

  @Test
  public void read_emptyTfra_outputsUnseekableSeekMap() throws Exception {
    byte[] data =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/mp4/sample_fragmented.mp4");
    int tfraTypeIndex = Bytes.indexOf(data, "tfra".getBytes(US_ASCII));
    // Set number_of_entry (after version/flags, track_ID, and length-size fields) to 0.
    ByteBuffer.wrap(data).putInt(tfraTypeIndex + 16, 0);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, data);

    assertThat(checkNotNull(output.seekMap).isSeekable()).isFalse();
  }

  private static FragmentedMp4Extractor createSideloadedExtractorWithMfra() {
    Track sideloadedTrack =
        new Track.Builder()
            .setId(SIDELOADED_TRACK_ID)
            .setType(C.TRACK_TYPE_VIDEO)
            .setTimescale(1_000)
            .setFormat(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
            .build();
    return new FragmentedMp4Extractor(
        SubtitleParser.Factory.UNSUPPORTED,
        FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP,
        /* timestampAdjuster= */ null,
        sideloadedTrack,
        /* closedCaptionFormats= */ ImmutableList.of(),
        /* additionalEmsgTrackOutput= */ null);
  }

  private static byte[] createSideloadedMp4WithTfraEntries(int[] entryTimesMs, int[] entryOffsets) {
    ByteBuffer entries = ByteBuffer.allocate(entryTimesMs.length * 11);
    for (int i = 0; i < entryTimesMs.length; i++) {
      entries.putInt(entryTimesMs[i]);
      entries.putInt(entryOffsets[i]);
      entries.put(new byte[] {1, 1, 1}); // traf_number, trun_number, sample_number
    }
    byte[] tfra =
        BoxUtils.wrapIntoBox(
            "tfra",
            Ints.toByteArray(0), // version and flags
            Ints.toByteArray(SIDELOADED_TRACK_ID), // track_ID
            Ints.toByteArray(0), // length_size_of_traf/trun/sample_num = 0 (1 byte each)
            Ints.toByteArray(entryTimesMs.length), // number_of_entry
            entries.array());
    int mfraSize = Mp4Box.HEADER_SIZE + tfra.length + /* mfroBoxSize= */ 16;
    byte[] mfra =
        BoxUtils.wrapIntoBox(
            "mfra",
            tfra,
            BoxUtils.wrapIntoBox("mfro", Ints.toByteArray(0), Ints.toByteArray(mfraSize)));
    return Bytes.concat(
        BoxUtils.wrapIntoBox(
            "moof",
            BoxUtils.wrapIntoBox("mfhd", Ints.toByteArray(0), Ints.toByteArray(1)),
            BoxUtils.wrapIntoBox(
                "traf",
                BoxUtils.wrapIntoBox(
                    "tfhd", Ints.toByteArray(0x020000), Ints.toByteArray(SIDELOADED_TRACK_ID)),
                BoxUtils.wrapIntoBox("trun", Ints.toByteArray(0), Ints.toByteArray(0)))),
        BoxUtils.wrapIntoBox("mdat"),
        mfra);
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
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void extract_truncatedLeafAtom_throwsEofException() {
    byte[] inputData = Bytes.concat(Ints.toByteArray(64), "sidx".getBytes(US_ASCII), new byte[8]);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);

    assertThrows(
        EOFException.class, () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));
  }

  @Test
  public void extract_upfrontSidxScanSidxExceedsIntMax_throwsParserException() {
    byte[] oversizedSidx =
        Bytes.concat(Ints.toByteArray(0x80000000), "sidx".getBytes(US_ASCII), new byte[8]);
    byte[] inputData =
        Bytes.concat(
            createMinimalSidxBox(/* earliestPresentationTime= */ 0),
            createMinimalSidxBox(/* earliestPresentationTime= */ 1000),
            oversizedSidx);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_MERGE_FRAGMENTED_SIDX);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isFalse();
  }

  @Test
  public void extract_upfrontSidxScanExtendedSizeSidx_throwsParserException() {
    byte[] extendedSizeSidx =
        Bytes.concat(
            Ints.toByteArray(Mp4Box.DEFINES_LARGE_SIZE),
            "sidx".getBytes(US_ASCII),
            Longs.toByteArray(24),
            new byte[8]);
    byte[] inputData =
        Bytes.concat(
            createMinimalSidxBox(/* earliestPresentationTime= */ 0),
            createMinimalSidxBox(/* earliestPresentationTime= */ 1000),
            extendedSizeSidx);
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_MERGE_FRAGMENTED_SIDX);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, inputData));

    assertThat(exception.contentIsMalformed).isFalse();
  }

  // https://github.com/androidx/media/issues/3681
  @Test
  public void extract_quickTimeV1Mp4aWithWaveEsds_extractsAudioTrack(
      @TestParameter boolean quickTimeInMajorBrand) throws Exception {
    byte[] ftyp =
        BoxUtils.wrapIntoBox(
            "ftyp",
            (quickTimeInMajorBrand ? "qt  " : "isom").getBytes(US_ASCII),
            Ints.toByteArray(0x00000200), // minor_version
            (quickTimeInMajorBrand ? "isom" : "qt  ").getBytes(US_ASCII));
    byte[] inputData = Bytes.concat(ftyp, createQuickTimeV1AacMoov());
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorInput sniffInput = new FakeExtractorInput.Builder().setData(inputData).build();

    boolean sniffed = extractor.sniff(sniffInput);
    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, inputData);

    assertThat(sniffed).isTrue();
    assertThat(output.numberOfTracks).isEqualTo(1);
    FakeTrackOutput audioTrack = output.trackOutputs.get(0);
    assertThat(audioTrack.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
    assertThat(audioTrack.lastFormat.codecs).isEqualTo("mp4a.40.2");
    assertThat(audioTrack.lastFormat.channelCount).isEqualTo(2);
    assertThat(audioTrack.lastFormat.sampleRate).isEqualTo(48_000);
    assertThat(audioTrack.lastFormat.initializationData).hasSize(1);
    assertThat(audioTrack.lastFormat.initializationData.get(0))
        .isEqualTo(new byte[] {0x11, (byte) 0x90});
  }

  @Test
  public void seek_beforeRepeatedMoovWithoutFtyp_preservesQuickTimeFlag() throws Exception {
    byte[] ftyp =
        BoxUtils.wrapIntoBox("ftyp", "qt  ".getBytes(US_ASCII), Ints.toByteArray(0x00000200));
    byte[] moov = createQuickTimeV1AacMoov();
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(extractor, Bytes.concat(ftyp, moov));
    output.clearTrackOutputs();
    output.trackOutputs.get(0).lastFormat = null;

    extractor.seek(/* position= */ 0, /* timeUs= */ 0);
    readUntilEnd(extractor, moov, /* startPosition= */ 0);

    assertThat(output.numberOfTracks).isEqualTo(1);
    assertThat(output.trackOutputs.get(0).lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
  }

  @Test
  public void seek_beforeRepeatedMoovWithIsomFtyp_clearsQuickTimeFlag() throws Exception {
    byte[] quickTimeFtyp =
        BoxUtils.wrapIntoBox("ftyp", "qt  ".getBytes(US_ASCII), Ints.toByteArray(0x00000200));
    byte[] isomFtyp =
        BoxUtils.wrapIntoBox("ftyp", "isom".getBytes(US_ASCII), Ints.toByteArray(0x00000200));
    byte[] moov = createQuickTimeV1AacMoov();
    FragmentedMp4Extractor extractor =
        new FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    extractor.init(new FakeExtractorOutput());
    readUntilEnd(extractor, Bytes.concat(quickTimeFtyp, moov), /* startPosition= */ 0);
    extractor.seek(/* position= */ 0, /* timeUs= */ 0);

    assertThrows(
        ParserException.class,
        () -> readUntilEnd(extractor, Bytes.concat(isomFtyp, moov), /* startPosition= */ 0));
  }

  private static byte[] createMinimalSidxBox(int earliestPresentationTime) {
    ByteBuffer payload = ByteBuffer.allocate(36);
    payload.putInt(0); // version = 0, flags = 0.
    payload.putInt(1); // reference_ID.
    payload.putInt(1000); // timescale.
    payload.putInt(earliestPresentationTime);
    payload.putInt(0); // first_offset.
    payload.putShort((short) 0); // reserved.
    payload.putShort((short) 1); // reference_count.
    payload.putInt(100); // reference_type = 0, referenced_size = 100.
    payload.putInt(1000); // subsegment_duration.
    payload.putInt(0x80000000); // starts_with_SAP = 1.
    return BoxUtils.wrapIntoBox("sidx", payload.array());
  }

  private static void assertTrackSamplesMatchSuffix(
      FakeTrackOutput actual, FakeTrackOutput expected, int expectedCount) {
    assertThat(actual.getSampleCount()).isEqualTo(expectedCount);
    int startIndex = expected.getSampleCount() - expectedCount;
    for (int i = 0; i < expectedCount; i++) {
      actual.assertSample(
          i,
          expected.getSampleData(startIndex + i),
          expected.getSampleTimeUs(startIndex + i),
          expected.getSampleFlags(startIndex + i),
          expected.getSampleCryptoData(startIndex + i));
    }
  }

  private static void readUntilEnd(Extractor extractor, byte[] data, long startPosition)
      throws IOException {
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(data).build();
    input.setPosition((int) startPosition);
    PositionHolder positionHolder = new PositionHolder();
    while (true) {
      int result = extractor.read(input, positionHolder);
      if (result == Extractor.RESULT_END_OF_INPUT) {
        return;
      }
      if (result == Extractor.RESULT_SEEK) {
        input.setPosition((int) positionHolder.position);
      }
    }
  }

  private static byte[] createQuickTimeV1AacMoov() {
    byte[] esds =
        BoxUtils.wrapIntoBox(
            "esds",
            Util.getBytesFromHexString(
                "00000000" // version and flags
                    + "0319000100" // ES_Descriptor
                    + "041140" // DecoderConfigDescriptor (AAC)
                    + "15000000" // streamType (audio) and bufferSizeDB
                    + "0001770000017700" // maxBitrate, avgBitrate (96000)
                    + "05021190" // DecoderSpecificInfo: AAC-LC, 48 kHz, 2 ch
                    + "060102")); // SLConfigDescriptor
    byte[] wave =
        BoxUtils.wrapIntoBox(
            "wave",
            BoxUtils.wrapIntoBox("frma", "mp4a".getBytes(US_ASCII)),
            BoxUtils.wrapIntoBox("mp4a", new byte[4]),
            esds,
            Ints.toByteArray(8),
            new byte[4]); // QuickTime wave terminator atom
    // QuickTime Sound Sample Description v1 header (44 bytes after the 8-byte box header).
    byte[] mp4aBody =
        ByteBuffer.allocate(44)
            .putShort(6, (short) 1) // data_reference_index
            .putShort(8, (short) 1) // sound description version = 1
            .putShort(16, (short) 2) // channelCount
            .putShort(18, (short) 16) // sampleSize
            .putShort(20, (short) -2) // compressionId
            .putInt(24, 48_000 << 16) // sampleRate (16.16 fixed-point)
            .putInt(28, 1024) // samplesPerPacket (QuickTime v1 extension)
            .putInt(40, 2) // bytesPerSample
            .array();
    byte[] stsd =
        BoxUtils.wrapIntoBox(
            "stsd", new byte[4], Ints.toByteArray(1), BoxUtils.wrapIntoBox("mp4a", mp4aBody, wave));
    byte[] stbl =
        BoxUtils.wrapIntoBox(
            "stbl",
            stsd,
            BoxUtils.wrapIntoBox("stts", new byte[8]),
            BoxUtils.wrapIntoBox("stsc", new byte[8]),
            BoxUtils.wrapIntoBox("stsz", new byte[12]),
            BoxUtils.wrapIntoBox("stco", new byte[8]));
    byte[] mdhd = BoxUtils.wrapIntoBox("mdhd", ByteBuffer.allocate(24).putInt(12, 48_000).array());
    byte[] hdlr =
        BoxUtils.wrapIntoBox("hdlr", new byte[8], "soun".getBytes(US_ASCII), new byte[12]);
    byte[] tkhd =
        BoxUtils.wrapIntoBox(
            "tkhd", ByteBuffer.allocate(84).putInt(0, 0x00000003).putInt(12, 1).array());
    byte[] mvhd = BoxUtils.wrapIntoBox("mvhd", ByteBuffer.allocate(100).putInt(12, 1_000).array());
    byte[] trex =
        BoxUtils.wrapIntoBox(
            "trex",
            ByteBuffer.allocate(24)
                .putInt(4, 1) // track_ID
                .putInt(8, 1) // default_sample_description_index
                .array());
    return BoxUtils.wrapIntoBox(
        "moov",
        mvhd,
        BoxUtils.wrapIntoBox(
            "trak",
            tkhd,
            BoxUtils.wrapIntoBox("mdia", mdhd, hdlr, BoxUtils.wrapIntoBox("minf", stbl))),
        BoxUtils.wrapIntoBox("mvex", trex));
  }

  private static FakeExtractorInput createInputForSample(String sample) throws IOException {
    return new FakeExtractorInput.Builder()
        .setData(
            TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(), "media/mp4/" + sample))
        .build();
  }
}
