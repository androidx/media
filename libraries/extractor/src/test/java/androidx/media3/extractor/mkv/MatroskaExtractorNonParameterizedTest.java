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
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.content.Context;
import androidx.media3.common.Format;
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
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Non-parameterized tests for {@link MatroskaExtractor}. */
@RunWith(AndroidJUnit4.class)
public class MatroskaExtractorNonParameterizedTest {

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
