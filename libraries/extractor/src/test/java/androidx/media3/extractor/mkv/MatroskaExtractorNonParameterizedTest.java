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

import static androidx.media3.extractor.Extractor.RESULT_END_OF_INPUT;
import static androidx.media3.extractor.Extractor.RESULT_SEEK;
import static com.google.common.truth.Truth.assertThat;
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
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.Iterables;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Non-parameterized tests for {@link MatroskaExtractor}. */
@RunWith(AndroidJUnit4.class)
public class MatroskaExtractorNonParameterizedTest {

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
  public void read_chainedSeekHeadWithDisableSeekForCuesFlag_doesNotSeekAndEmitsUnseekable()
      throws Exception {
    byte[] fileBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    MatroskaExtractor extractor =
        new MatroskaExtractor(
            SubtitleParser.Factory.UNSUPPORTED, MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);

    FakeExtractorOutput output = extractAllSamplesWithoutSeeking(extractor, fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  @Test
  public void read_chainedSeekHeadPointingToCluster_doesNotLoopAndEmitsUnseekable()
      throws Exception {
    byte[] fileBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    // Patch SeekHead #1's SeekPosition for the secondary SeekHead (bytes 70..72 = 0x01A7C4) to
    // point to Cluster #1 (offset 0x001586 relative to Segment content).
    assertThat(fileBytes[70]).isEqualTo((byte) 0x01);
    assertThat(fileBytes[71]).isEqualTo((byte) 0xA7);
    assertThat(fileBytes[72]).isEqualTo((byte) 0xC4);
    fileBytes[70] = 0x00;
    fileBytes[71] = 0x15;
    fileBytes[72] = (byte) 0x86;

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED), fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  @Test
  public void read_chainedSeekHeadPointingPastSegmentEnd_ignoresPointerAndEmitsUnseekable()
      throws Exception {
    byte[] fileBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    // Patch SeekHead #1's SeekPosition for the secondary SeekHead (bytes 70..72 = 0x01A7C4) to
    // point past the end of the Segment (0x7FFFFF).
    assertThat(fileBytes[70]).isEqualTo((byte) 0x01);
    assertThat(fileBytes[71]).isEqualTo((byte) 0xA7);
    assertThat(fileBytes[72]).isEqualTo((byte) 0xC4);
    fileBytes[70] = 0x7F;
    fileBytes[71] = (byte) 0xFF;
    fileBytes[72] = (byte) 0xFF;

    FakeExtractorOutput output =
        extractAllSamplesWithoutSeeking(
            new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED), fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  @Test
  public void read_chainedSeekHeadWithoutCues_emitsUnseekableAndEndsTracks() throws Exception {
    byte[] fileBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    // Patch SeekHead #2's Cues entry ID (bytes 108577..108580 = 0x1C53BB6B) to Chapters
    // (0x1043A770) so the secondary SeekHead contains no Cues reference.
    assertThat(fileBytes[108577]).isEqualTo((byte) 0x1C);
    assertThat(fileBytes[108578]).isEqualTo((byte) 0x53);
    assertThat(fileBytes[108579]).isEqualTo((byte) 0xBB);
    assertThat(fileBytes[108580]).isEqualTo((byte) 0x6B);
    fileBytes[108577] = 0x10;
    fileBytes[108578] = 0x43;
    fileBytes[108579] = (byte) 0xA7;
    fileBytes[108580] = 0x70;

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED), fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  @Test
  public void read_chainedSeekHeadPointingToTrackEntry_ignoresElementAndEmitsUnseekable()
      throws Exception {
    byte[] fileBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    // Patch SeekHead #1's SeekPosition for the secondary SeekHead (bytes 70..72 = 0x01A7C4) to
    // point to a TrackEntry element (offset 0x001085 relative to Segment content).
    assertThat(fileBytes[70]).isEqualTo((byte) 0x01);
    assertThat(fileBytes[71]).isEqualTo((byte) 0xA7);
    assertThat(fileBytes[72]).isEqualTo((byte) 0xC4);
    fileBytes[70] = 0x00;
    fileBytes[71] = 0x10;
    fileBytes[72] = (byte) 0x85;

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED), fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  @Test
  public void read_chainedSeekHeadTruncatedAtEof_recoversAndEmitsUnseekable() throws Exception {
    byte[] fullBytes =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(),
            "media/mkv/sample_with_chained_seek_head.mkv");
    // Truncate inside SeekHead #2 right after its first Seek entry (byte 108556) so EOF is hit
    // before endMasterElement(ID_SEEK_HEAD) runs.
    byte[] fileBytes = Arrays.copyOf(fullBytes, 108556);

    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED), fileBytes);

    assertThat(output.seekMap).isNotNull();
    assertThat(output.seekMap.isSeekable()).isFalse();
    assertThat(output.tracksEnded).isTrue();
    output.trackOutputs.get(1).assertSampleCount(30);
    output.trackOutputs.get(2).assertSampleCount(29);
  }

  private static FakeExtractorOutput extractAllSamplesWithoutSeeking(
      MatroskaExtractor extractor, byte[] data) throws Exception {
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(data).build();
    PositionHolder positionHolder = new PositionHolder();

    while (true) {
      int result = extractor.read(input, positionHolder);
      assertThat(result).isNotEqualTo(RESULT_SEEK);
      if (result == RESULT_END_OF_INPUT) {
        break;
      }
    }
    return output;
  }
}
