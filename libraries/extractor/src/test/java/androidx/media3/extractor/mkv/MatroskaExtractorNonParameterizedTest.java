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
import static org.junit.Assert.assertThrows;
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
import java.io.EOFException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Non-parameterized tests for {@link MatroskaExtractor}. */
@RunWith(AndroidJUnit4.class)
public class MatroskaExtractorNonParameterizedTest {

  private static final String SAMPLE_FILE = "media/mkv/sample.mkv";

  // The first SeekHead of this file names a second SeekHead, which names a third one, which names
  // the Cues. The second and third SeekHead are the last 42 bytes of the file, 21 bytes each, and
  // end with a Seek entry whose SeekID is 10 bytes and whose SeekPosition is 3 bytes from the end.
  private static final String CHAINED_SEEK_HEADS_FILE =
      "media/mkv/sample_with_chained_seek_heads.mkv";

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

  @Test
  public void read_withChainedSeekHeadsAndSeekForCuesDisabled_requestsNoSeek() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    MatroskaExtractor extractor =
        new MatroskaExtractor(
            SubtitleParser.Factory.UNSUPPORTED, MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input =
        new FakeExtractorInput.Builder()
            .setData(TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE))
            .build();
    PositionHolder positionHolder = new PositionHolder();

    int readResult = RESULT_CONTINUE;
    while (readResult != RESULT_END_OF_INPUT) {
      readResult = extractor.read(input, positionHolder);
      // Chunked playback sets this flag and cannot seek.
      assertThat(readResult).isNotEqualTo(RESULT_SEEK);
    }

    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(dump(output))
        .isEqualTo(dump(extractAllSamplesFromSampleWithoutSeekingForCues(context)));
  }

  @Test
  public void read_withSeekHeadNamingEarlierSeekHead_outputsUnseekableSeekMap() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Make the third SeekHead name the second SeekHead instead of the Cues.
    writeUnsignedInt(fileBytes, fileBytes.length - 10, 0x114D9B74);
    writeUnsignedInt24(
        fileBytes, fileBytes.length - 3, fileBytes.length - 42 - SEGMENT_CONTENT_POSITION);

    FakeExtractorOutput output =
        extractAllSamples(
            fileBytes, /* simulateUnknownLength= */ false, /* simulateIOErrors= */ false);

    assertUnseekableWithAllSamples(context, output);
  }

  @Test
  public void read_withSeekHeadNamingSeekHeadBeyondEndOfInput_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] chainedSeekHeadsFileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Cut the file where its second SeekHead starts, and make the first SeekHead name a position
    // beyond the cut, which is still within the Segment.
    byte[] fileBytes =
        Arrays.copyOf(chainedSeekHeadsFileBytes, chainedSeekHeadsFileBytes.length - 42);
    writeUnsignedInt24(fileBytes, 100, fileBytes.length + 10 - SEGMENT_CONTENT_POSITION);

    // The input fails the test if it is asked to move beyond the end of the file.
    FakeExtractorOutput output =
        extractAllSamples(
            fileBytes, /* simulateUnknownLength= */ false, /* simulateIOErrors= */ false);

    assertUnseekableWithAllSamples(context, output);
  }

  @Test
  public void read_withSeekHeadNamingCuesAndSeekHead_doesNotSeekToSeekHead() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Make the last entry of the first SeekHead, which names the Tags, name the Cues at byte 107445
    // instead, so that the first SeekHead names both the Cues and a second SeekHead.
    writeUnsignedInt(fileBytes, 109, 0x1C53BB6B);
    writeUnsignedInt24(fileBytes, 116, 107445 - SEGMENT_CONTENT_POSITION);
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(fileBytes).build();
    PositionHolder positionHolder = new PositionHolder();
    List<Long> seekPositions = new ArrayList<>();

    int readResult = RESULT_CONTINUE;
    while (readResult != RESULT_END_OF_INPUT) {
      readResult = extractor.read(input, positionHolder);
      if (readResult == RESULT_SEEK) {
        seekPositions.add(positionHolder.position);
        input.setPosition((int) positionHolder.position);
      }
    }

    // The only seeks are to the Cues and back to the content of the Cluster, at byte 5569.
    assertThat(seekPositions).containsExactly(107445L, 5569L).inOrder();
    assertThat(output.seekMap.isSeekable()).isTrue();
  }

  @Test
  public void read_withSeekHeadNamingSeekHeadBeyondEndOfSegment_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Make the second SeekHead name a third SeekHead beyond the end of the Segment and of the file.
    writeUnsignedInt24(fileBytes, fileBytes.length - 24, 0xFFFFFF);

    // The input fails the test if it is asked to move beyond the end of the file.
    FakeExtractorOutput output =
        extractAllSamples(
            fileBytes, /* simulateUnknownLength= */ true, /* simulateIOErrors= */ false);

    assertUnseekableWithAllSamples(context, output);
  }

  @Test
  public void read_withSeekHeadNamingElementThatIsNotSeekHead_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] chainedSeekHeadsFileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    ImmutableMap<String, Integer> positions =
        ImmutableMap.<String, Integer>builder()
            .put("Void", 119)
            .put("Tracks", 4275)
            .put("Cluster", 5562)
            .put("inside the Cluster", 5600)
            .put("Cues", 107445)
            .put("last byte of the file", chainedSeekHeadsFileBytes.length - 1)
            .buildOrThrow();
    String expectedDump = dump(extractAllSamplesFromSampleWithoutSeekingForCues(context));

    for (boolean simulateUnknownLength : new boolean[] {false, true}) {
      for (boolean simulateIOErrors : new boolean[] {false, true}) {
        for (Map.Entry<String, Integer> position : positions.entrySet()) {
          byte[] fileBytes = chainedSeekHeadsFileBytes.clone();
          // Make the second SeekHead name the position as the third SeekHead.
          writeUnsignedInt24(
              fileBytes, fileBytes.length - 24, position.getValue() - SEGMENT_CONTENT_POSITION);

          FakeExtractorOutput output =
              extractAllSamples(fileBytes, simulateUnknownLength, simulateIOErrors);

          String description =
              position.getKey()
                  + (simulateUnknownLength ? ", unknown input length" : "")
                  + (simulateIOErrors ? ", read errors" : "");
          assertWithMessage(description).that(output.seekMap.isSeekable()).isFalse();
          assertWithMessage(description).that(dump(output)).isEqualTo(expectedDump);
        }
      }
    }
  }

  @Test
  public void read_withChainedSeekHeadsNamingCuesAtCluster_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Make the third SeekHead name the Cluster, at byte 5562, as the Cues.
    writeUnsignedInt24(fileBytes, fileBytes.length - 3, 5562 - SEGMENT_CONTENT_POSITION);

    FakeExtractorOutput output =
        extractAllSamples(
            fileBytes, /* simulateUnknownLength= */ false, /* simulateIOErrors= */ false);

    assertUnseekableWithAllSamples(context, output);
  }

  @Test
  public void read_withSeekHeadNamingSeekHeadThatCannotBeRead_outputsUnseekableSeekMap()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] chainedSeekHeadsFileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Cut the file in front of the SeekPosition that ends the third SeekHead.
    byte[] cutShortFileBytes =
        Arrays.copyOf(chainedSeekHeadsFileBytes, chainedSeekHeadsFileBytes.length - 6);
    // Write a SeekHead whose Seek entry has a Void in place of its SeekPosition into the Void at
    // bytes 119 to 4151, and make the first SeekHead name it instead of the second SeekHead.
    byte[] malformedFileBytes = chainedSeekHeadsFileBytes.clone();
    byte[] malformedSeekHead =
        TestUtil.createByteArray(
            0x11, 0x4D, 0x9B, 0x74, 0x90, 0x4D, 0xBB, 0x8D, 0x53, 0xAB, 0x84, 0x1C, 0x53, 0xBB,
            0x6B, 0xEC, 0x84, 0, 0, 0, 0);
    System.arraycopy(malformedSeekHead, 0, malformedFileBytes, 200, malformedSeekHead.length);
    writeUnsignedInt24(malformedFileBytes, 100, 200 - SEGMENT_CONTENT_POSITION);
    // Write a SeekHead whose size reaches to the end of the file, followed by a Void up to byte
    // 4151, into the same Void, and make the first SeekHead name it.
    byte[] oversizedFileBytes = chainedSeekHeadsFileBytes.clone();
    byte[] oversizedSeekHead =
        TestUtil.createByteArray(0x11, 0x4D, 0x9B, 0x74, 0x21, 0xA7, 0x53, 0xEC, 0x4F, 0x65);
    System.arraycopy(oversizedSeekHead, 0, oversizedFileBytes, 200, oversizedSeekHead.length);
    writeUnsignedInt24(oversizedFileBytes, 100, 200 - SEGMENT_CONTENT_POSITION);
    ImmutableMap<String, byte[]> files =
        ImmutableMap.of(
            "cut short", cutShortFileBytes,
            "Seek entry without SeekPosition", malformedFileBytes,
            "size reaching into the elements after it", oversizedFileBytes);
    String expectedDump = dump(extractAllSamplesFromSampleWithoutSeekingForCues(context));

    for (boolean simulateUnknownLength : new boolean[] {false, true}) {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        FakeExtractorOutput output =
            extractAllSamples(
                file.getValue(), simulateUnknownLength, /* simulateIOErrors= */ false);

        String description =
            file.getKey() + (simulateUnknownLength ? ", unknown input length" : "");
        assertWithMessage(description).that(output.seekMap.isSeekable()).isFalse();
        assertWithMessage(description).that(dump(output)).isEqualTo(expectedDump);
      }
    }
  }

  @Test
  public void read_withSeekHeadNamingSeekHeadCutInsideElement_outputsAllSamplesBeforeFailing()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] chainedSeekHeadsFileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);
    // Cut the file inside the SeekPosition that ends the third SeekHead.
    byte[] fileBytes =
        Arrays.copyOf(chainedSeekHeadsFileBytes, chainedSeekHeadsFileBytes.length - 2);
    FakeExtractorOutput output = new FakeExtractorOutput();

    // Reading the cut SeekHead where it lies, after the last Cluster, fails as it does when no
    // SeekHead is followed.
    assertThrows(
        EOFException.class,
        () ->
            extractAllSamples(
                fileBytes,
                /* simulateUnknownLength= */ false,
                /* simulateIOErrors= */ false,
                output));

    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.trackOutputs.get(1).getSampleCount()).isEqualTo(30);
    assertThat(output.trackOutputs.get(2).getSampleCount()).isEqualTo(29);
  }

  @Test
  public void read_withSeekHeadChainAtAndBeyondLimit_stopsFollowingAfterLimit() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] chainedSeekHeadsFileBytes = TestUtil.getByteArray(context, CHAINED_SEEK_HEADS_FILE);

    FakeExtractorOutput atLimitOutput = new FakeExtractorOutput();
    int atLimitSeeks =
        extractAllSamples(
            buildChainedSeekHeadsFile(chainedSeekHeadsFileBytes, /* followedCount= */ 32),
            /* simulateUnknownLength= */ false,
            /* simulateIOErrors= */ false,
            /* maxSeeks= */ 40,
            atLimitOutput);
    FakeExtractorOutput beyondLimitOutput = new FakeExtractorOutput();
    int beyondLimitSeeks =
        extractAllSamples(
            buildChainedSeekHeadsFile(chainedSeekHeadsFileBytes, /* followedCount= */ 33),
            /* simulateUnknownLength= */ false,
            /* simulateIOErrors= */ false,
            /* maxSeeks= */ 40,
            beyondLimitOutput);

    // 32 SeekHead seeks + seek back + seek to Cues + seek back.
    assertThat(atLimitSeeks).isEqualTo(35);
    assertThat(atLimitOutput.seekMap.isSeekable()).isTrue();
    // 32 SeekHead seeks + seek back; the 33rd SeekHead is not followed.
    assertThat(beyondLimitSeeks).isEqualTo(33);
    assertUnseekableWithAllSamples(context, beyondLimitOutput);
  }

  /**
   * Returns a copy of {@code chainedSeekHeadsFileBytes} whose first SeekHead leads through {@code
   * followedCount} chained SeekHeads written into the Void at bytes 200..4151, with the last one
   * naming the Cues.
   */
  private static byte[] buildChainedSeekHeadsFile(
      byte[] chainedSeekHeadsFileBytes, int followedCount) {
    byte[] fileBytes = chainedSeekHeadsFileBytes.clone();
    byte[] seekHeadLink =
        Arrays.copyOfRange(
            chainedSeekHeadsFileBytes,
            chainedSeekHeadsFileBytes.length - 42,
            chainedSeekHeadsFileBytes.length - 21);
    byte[] cuesLink =
        Arrays.copyOfRange(
            chainedSeekHeadsFileBytes,
            chainedSeekHeadsFileBytes.length - 21,
            chainedSeekHeadsFileBytes.length);
    int chainStart = 200;
    writeUnsignedInt24(fileBytes, 100, chainStart - SEGMENT_CONTENT_POSITION);
    for (int i = 0; i < followedCount; i++) {
      int position = chainStart + i * seekHeadLink.length;
      if (i < followedCount - 1) {
        System.arraycopy(seekHeadLink, 0, fileBytes, position, seekHeadLink.length);
        writeUnsignedInt24(
            fileBytes,
            position + seekHeadLink.length - 3,
            position + seekHeadLink.length - SEGMENT_CONTENT_POSITION);
      } else {
        System.arraycopy(cuesLink, 0, fileBytes, position, cuesLink.length);
      }
    }
    return fileBytes;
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
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractAllSamples(fileBytes, simulateUnknownLength, simulateIOErrors, output);
    return output;
  }

  private static void extractAllSamples(
      byte[] fileBytes,
      boolean simulateUnknownLength,
      boolean simulateIOErrors,
      FakeExtractorOutput output)
      throws Exception {
    extractAllSamples(
        fileBytes, simulateUnknownLength, simulateIOErrors, /* maxSeeks= */ 10, output);
  }

  private static int extractAllSamples(
      byte[] fileBytes,
      boolean simulateUnknownLength,
      boolean simulateIOErrors,
      int maxSeeks,
      FakeExtractorOutput output)
      throws Exception {
    MatroskaExtractor extractor = new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED);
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
        assertThat(++seekCount).isAtMost(maxSeeks);
        input.setPosition((int) positionHolder.position);
      }
    }
    return seekCount;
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

  /**
   * Asserts that the output is that of the sample file with an unseekable seek map: 30 video and 29
   * audio samples, equal to what is output when the extractor does not seek for the Cues.
   */
  private static void assertUnseekableWithAllSamples(Context context, FakeExtractorOutput output)
      throws Exception {
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.trackOutputs.get(1).getSampleCount()).isEqualTo(30);
    assertThat(output.trackOutputs.get(2).getSampleCount()).isEqualTo(29);
    assertThat(dump(output))
        .isEqualTo(dump(extractAllSamplesFromSampleWithoutSeekingForCues(context)));
  }

  private static void writeUnsignedInt(byte[] data, int offset, int value) {
    for (int i = 0; i < 4; i++) {
      data[offset + i] = (byte) (value >>> (8 * (3 - i)));
    }
  }

  private static void writeUnsignedInt24(byte[] data, int offset, int value) {
    for (int i = 0; i < 3; i++) {
      data[offset + i] = (byte) (value >>> (8 * (2 - i)));
    }
  }
}
