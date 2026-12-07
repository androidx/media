/*
 * Copyright 2025 The Android Open Source Project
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
package androidx.media3.extractor.mkv;

import static androidx.media3.extractor.Extractor.RESULT_CONTINUE;
import static androidx.media3.extractor.Extractor.RESULT_END_OF_INPUT;
import static androidx.media3.extractor.Extractor.RESULT_SEEK;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.content.Context;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.ForwardingSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.Dumper;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorInput.SimulatedIOException;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;
import com.google.common.primitives.Bytes;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link MatroskaExtractor}. */
@RunWith(RobolectricTestParameterInjector.class)
public class MatroskaExtractorTest {

  private static final String SAMPLE_FILE = "media/mkv/sample.mkv";

  // In the sample file, the content of the Segment starts at byte 52 and the SeekHead entry for the
  // Cues holds their position, relative to the Segment content, in the 3 bytes from byte 100.
  private static final int SEGMENT_CONTENT_POSITION = 52;
  private static final int SAMPLE_CUES_SEEK_POSITION_OFFSET = 100;


  @Test
  public void seek_afterSeekMapSent_seekMapRemainsValid() throws Exception {
    String fileName = "media/mkv/sample.mkv";
    byte[] fileBytes = TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), fileName);
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(fileBytes).build();
    PositionHolder positionHolder = new PositionHolder();

    while (output.seekMap == null) {
      int readResult = extractor.read(input, positionHolder);
      if (readResult == RESULT_SEEK) {
        input.setPosition((int) positionHolder.position);
      }
    }
    TrackAwareSeekMap trackAwareSeekMap = (TrackAwareSeekMap) output.seekMap;
    assertThat(trackAwareSeekMap.isSeekable()).isTrue();

    int videoTrackId = 1;
    long timeStampUs = trackAwareSeekMap.getDurationUs() / 2;
    SeekPoint expectedGenericSeekPoint = trackAwareSeekMap.getSeekPoints(timeStampUs).first;
    SeekPoint expectedTrackSpecificSeekPoint =
        trackAwareSeekMap.getSeekPoints(timeStampUs, videoTrackId).first;

    extractor.seek(expectedGenericSeekPoint.position, expectedGenericSeekPoint.timeUs);

    assertThat(trackAwareSeekMap.isSeekable()).isTrue();
    assertThat(trackAwareSeekMap.getSeekPoints(timeStampUs).first)
        .isEqualTo(expectedGenericSeekPoint);
    assertThat(trackAwareSeekMap.getSeekPoints(timeStampUs, videoTrackId).first)
        .isEqualTo(expectedTrackSpecificSeekPoint);
  }

  // https://github.com/androidx/media/issues/3562
  @Test
  public void read_withStray0x80InInfo_skipsElement() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromFile(
            extractor, context, "media/mkv/sample_with_stray_0x80_in_info.mkv");

    DumpFileAsserts.assertOutput(
        context, output, "extractordumps/mkv/sample_with_chapters.mkv.0.dump");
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
    MatroskaExtractor extractor = new MatroskaExtractor(subtitleParserFactory);
    TestUtil.extractAllSamplesFromFile(
        extractor, ApplicationProvider.getApplicationContext(), "media/mkv/sample_with_srt.mkv");
    SubtitleParser subtitleParser = Iterables.getOnlyElement(createdParsers);

    extractor.seek(/* position= */ 0, /* timeUs= */ 0);

    verify(subtitleParser).reset();
  }

  private enum FourCcTestCase {
    DIVX_UPPER("DIVX", MimeTypes.VIDEO_DIVX),
    DIVX_LOWER("divx", MimeTypes.VIDEO_DIVX),
    DIVX_MIXED("DiVx", MimeTypes.VIDEO_DIVX),
    H263_UPPER("H263", MimeTypes.VIDEO_H263),
    H263_LOWER("h263", MimeTypes.VIDEO_H263),
    UNKNOWN("UNKN", MimeTypes.VIDEO_UNKNOWN);

    private final String fourCc;
    private final String expectedMimeType;

    FourCcTestCase(String fourCc, String expectedMimeType) {
      this.fourCc = fourCc;
      this.expectedMimeType = expectedMimeType;
    }
  }

  @Test
  public void read_fourCcTrack_setsExpectedMimeType(@TestParameter FourCcTestCase testCase)
      throws Exception {
    byte[] mkvBytes = buildMkvWithFourCcTrack(createFourCcCodecPrivate(testCase.fourCc));
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, mkvBytes);

    Format format = output.trackOutputs.get(1).lastFormat;
    assertThat(format).isNotNull();
    assertThat(format.sampleMimeType).isEqualTo(testCase.expectedMimeType);
    assertThat(format.initializationData).isEmpty();
  }

  @Test
  public void read_vc1FourCcTrack_matchesCaseInsensitively(
      @TestParameter({"WVC1", "wvc1", "wVc1"}) String fourCc) throws Exception {
    byte[] expectedInitData = new byte[] {0, 0, 1, 0x0F, 1};
    byte[] mkvBytes = buildMkvWithFourCcTrack(createFourCcCodecPrivate(fourCc, expectedInitData));
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, mkvBytes);

    Format format = output.trackOutputs.get(1).lastFormat;
    assertThat(format).isNotNull();
    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.VIDEO_VC1);
    assertThat(format.initializationData).hasSize(1);
    assertThat(format.initializationData.get(0)).isEqualTo(expectedInitData);
  }

  @Test
  public void read_vc1FourCcWithoutInitData_throwsParserException(
      @TestParameter({"20", "40", "45"}) int codecPrivateLength) {
    byte[] codecPrivate = Arrays.copyOf(createFourCcCodecPrivate("wvc1"), codecPrivateLength);
    byte[] mkvBytes = buildMkvWithFourCcTrack(codecPrivate);
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);

    assertThrows(
        ParserException.class, () -> TestUtil.extractAllSamplesFromByteArray(extractor, mkvBytes));
  }

  @Test
  public void read_truncatedFourCcCodecPrivate_throwsParserException(
      @TestParameter({"15", "19"}) int codecPrivateLength) {
    byte[] mkvBytes = buildMkvWithFourCcTrack(new byte[codecPrivateLength]);
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);

    assertThrows(
        ParserException.class, () -> TestUtil.extractAllSamplesFromByteArray(extractor, mkvBytes));
  }

  private static byte[] createFourCcCodecPrivate(String fourCc, byte... extraData) {
    byte[] fourCcBytes = fourCc.getBytes(US_ASCII);
    checkArgument(fourCcBytes.length == 4);
    // 40-byte BITMAPINFOHEADER with the 4-byte biCompression FourCC at offset 16.
    byte[] bitmapInfoHeader = new byte[40];
    System.arraycopy(
        fourCcBytes, /* srcPos= */ 0, bitmapInfoHeader, /* destPos= */ 16, fourCcBytes.length);
    return Bytes.concat(bitmapInfoHeader, extraData);
  }

  private static byte[] buildMkvWithFourCcTrack(byte[] codecPrivate) {
    byte[] ebmlHeader =
        ebmlElement(
            /* id= */ new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3}, // EBML
            ebmlElement(
                /* id= */ new byte[] {0x42, (byte) 0x82}, // DocType
                "matroska".getBytes(US_ASCII)));
    byte[] trackEntry =
        ebmlElement(
            /* id= */ new byte[] {(byte) 0xAE}, // TrackEntry
            Bytes.concat(
                ebmlElement(/* id= */ new byte[] {(byte) 0xD7}, new byte[] {1}), // TrackNumber = 1
                ebmlElement(
                    /* id= */ new byte[] {(byte) 0x83}, new byte[] {1}), // TrackType = video
                ebmlElement(
                    /* id= */ new byte[] {(byte) 0x86}, // CodecID
                    "V_MS/VFW/FOURCC".getBytes(US_ASCII)),
                ebmlElement(
                    /* id= */ new byte[] {0x63, (byte) 0xA2}, codecPrivate))); // CodecPrivate
    byte[] tracks =
        ebmlElement(/* id= */ new byte[] {0x16, 0x54, (byte) 0xAE, 0x6B}, trackEntry); // Tracks
    byte[] segment =
        ebmlElement(/* id= */ new byte[] {0x18, 0x53, (byte) 0x80, 0x67}, tracks); // Segment
    return Bytes.concat(ebmlHeader, segment);
  }

  private static byte[] ebmlElement(byte[] id, byte[] payload) {
    checkArgument(payload.length < 0x3FFF);
    byte[] sizeBytes =
        payload.length < 0x7F
            ? new byte[] {(byte) (0x80 | payload.length)}
            : new byte[] {(byte) (0x40 | (payload.length >> 8)), (byte) payload.length};
    return Bytes.concat(id, sizeBytes, payload);
  }

  @Test
  public void read_withSeekHeadNamingCuesAtElementThatIsNotCues_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] sampleFileBytes = TestUtil.getByteArray(context, SAMPLE_FILE);
    String expectedDump = dump(extractAllSamplesFromSampleWithoutSeekingForCues(context));
    ImmutableMap<String, Integer> positions =
        ImmutableMap.<String, Integer>builder()
            .put("Void", 119)
            .put("Tracks", 4275)
            .put("Cluster", 5562)
            .put("inside the Cluster", 5600)
            .put("Tags", 107467)
            .put("last byte of the file", sampleFileBytes.length - 1)
            .put("end of the file", sampleFileBytes.length)
            .buildOrThrow();

    for (boolean simulateUnknownLength : new boolean[] {false, true}) {
      for (boolean simulateIOErrors : new boolean[] {false, true}) {
        for (Map.Entry<String, Integer> position : positions.entrySet()) {
          byte[] fileBytes = sampleFileBytes.clone();
          writeSampleCuesPosition(fileBytes, position.getValue());

          FakeExtractorOutput output =
              extractAllSamples(fileBytes, simulateUnknownLength, simulateIOErrors);

          String description =
              position.getKey()
                  + (simulateUnknownLength ? ", unknown input length" : "")
                  + (simulateIOErrors ? ", read errors" : "");
          assertWithMessage(description).that(output.seekMap.isSeekable()).isFalse();
          assertWithMessage(description).that(output.tracksEnded).isTrue();
          assertWithMessage(description)
              .that(output.trackOutputs.get(1).getSampleCount())
              .isEqualTo(30);
          assertWithMessage(description)
              .that(output.trackOutputs.get(2).getSampleCount())
              .isEqualTo(29);
          assertWithMessage(description).that(dump(output)).isEqualTo(expectedDump);
        }
      }
    }
  }

  @Test
  public void read_withSeekHeadNamingCuesBeyondEndOfInput_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] sampleFileBytes = TestUtil.getByteArray(context, SAMPLE_FILE);
    String expectedDump = dump(extractAllSamplesFromSampleWithoutSeekingForCues(context));
    byte[] fileBytes = sampleFileBytes.clone();
    writeSampleCuesPosition(fileBytes, sampleFileBytes.length + 1000);

    FakeExtractorOutput output =
        extractAllSamples(
            fileBytes, /* simulateUnknownLength= */ false, /* simulateIOErrors= */ false);

    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    assertThat(dump(output)).isEqualTo(expectedDump);
  }

  /** Makes the SeekHead of the sample file name {@code position} as the start of the Cues. */
  private static void writeSampleCuesPosition(byte[] sampleFileBytes, int position) {
    int relativePosition = position - SEGMENT_CONTENT_POSITION;
    for (int i = 0; i < 3; i++) {
      sampleFileBytes[SAMPLE_CUES_SEEK_POSITION_OFFSET + i] =
          (byte) (relativePosition >>> (8 * (2 - i)));
    }
  }

  /**
   * Extracts all samples, failing instead of looping forever if the extractor keeps asking for
   * seeks. A read that fails with a simulated error is repeated from the same position.
   */
  private static FakeExtractorOutput extractAllSamples(
      byte[] fileBytes, boolean simulateUnknownLength, boolean simulateIOErrors) throws Exception {
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input =
        new FakeExtractorInput.Builder()
            .setData(fileBytes)
            .setSimulateUnknownLength(simulateUnknownLength)
            .setSimulateIOErrors(simulateIOErrors)
            .build();
    PositionHolder positionHolder = new PositionHolder();
    int seekCount = 0;
    int readResult = RESULT_CONTINUE;
    while (readResult != RESULT_END_OF_INPUT) {
      try {
        readResult = extractor.read(input, positionHolder);
      } catch (SimulatedIOException e) {
        continue;
      }
      if (readResult == RESULT_SEEK) {
        assertThat(++seekCount).isAtMost(10);
        input.setPosition((int) positionHolder.position);
      }
    }
    return output;
  }

  /**
   * Returns the output for the sample file when the extractor does not seek for its Cues, which is
   * the output expected for the same media when the Cues cannot be found.
   */
  private static FakeExtractorOutput extractAllSamplesFromSampleWithoutSeekingForCues(
      Context context) throws Exception {
    return TestUtil.extractAllSamplesFromFile(
        new MatroskaExtractor(
            SubtitleParser.Factory.UNSUPPORTED, MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES),
        context,
        SAMPLE_FILE);
  }

  private static String dump(FakeExtractorOutput output) {
    return new Dumper().add(output).toString();
  }
}
