/*
 * Copyright 2022 The Android Open Source Project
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
package androidx.media3.extractor.avi;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.ExtractorAsserts;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.TestUtil;
import com.google.common.primitives.Bytes;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Tests for {@link AviExtractor}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class AviExtractorTest {

  @Test
  public void aviSample(
      @TestParameter(valuesProvider = ExtractorAsserts.ConfigProvider.class)
          ExtractorAsserts.SimulationConfig simulationConfig)
      throws Exception {
    ExtractorAsserts.assertBehavior(
        () -> new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED),
        "media/avi/sample.avi",
        simulationConfig);
  }

  @Test
  public void aviSampleWithLargeLength(
      @TestParameter(valuesProvider = ExtractorAsserts.ConfigProvider.class)
          ExtractorAsserts.SimulationConfig simulationConfig)
      throws Exception {
    ExtractorAsserts.assertBehavior(
        () -> new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED),
        "media/avi/sample-with-large-length.avi",
        simulationConfig);
  }

  @Test
  public void aviSampleWithUnflaggedAudioKeyframes(
      @TestParameter(valuesProvider = ExtractorAsserts.ConfigProvider.class)
          ExtractorAsserts.SimulationConfig simulationConfig)
      throws Exception {
    ExtractorAsserts.assertBehavior(
        () -> new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED),
        "media/avi/sample-unflagged-audio-keyframes.avi",
        simulationConfig);
  }

  private enum VideoFourCcTestCase {
    MP42_UPPER("MP42", MimeTypes.VIDEO_MP42),
    MP42_LOWER("mp42", MimeTypes.VIDEO_MP42),
    MP43_UPPER("MP43", MimeTypes.VIDEO_MP43),
    MP43_LOWER("mp43", MimeTypes.VIDEO_MP43),
    H264_UPPER("H264", MimeTypes.VIDEO_H264),
    H264_LOWER("h264", MimeTypes.VIDEO_H264),
    AVC1_UPPER("AVC1", MimeTypes.VIDEO_H264),
    AVC1_LOWER("avc1", MimeTypes.VIDEO_H264),
    AVC1_MIXED("AvC1", MimeTypes.VIDEO_H264),
    THREE_VID_UPPER("3VID", MimeTypes.VIDEO_MP4V),
    THREE_VID_LOWER("3vid", MimeTypes.VIDEO_MP4V),
    DIVX_UPPER("DIVX", MimeTypes.VIDEO_MP4V),
    DIVX_LOWER("divx", MimeTypes.VIDEO_MP4V),
    DIVX_MIXED("DiVx", MimeTypes.VIDEO_MP4V),
    DX50_UPPER("DX50", MimeTypes.VIDEO_MP4V),
    DX50_LOWER("dx50", MimeTypes.VIDEO_MP4V),
    FMP4_UPPER("FMP4", MimeTypes.VIDEO_MP4V),
    FMP4_LOWER("fmp4", MimeTypes.VIDEO_MP4V),
    XVID_UPPER("XVID", MimeTypes.VIDEO_MP4V),
    XVID_LOWER("xvid", MimeTypes.VIDEO_MP4V),
    MJPG_UPPER("MJPG", MimeTypes.VIDEO_MJPEG),
    MJPG_LOWER("mjpg", MimeTypes.VIDEO_MJPEG),
    MJPG_MIXED("MjPg", MimeTypes.VIDEO_MJPEG);

    private final String fourCc;
    private final String expectedMimeType;

    VideoFourCcTestCase(String fourCc, String expectedMimeType) {
      this.fourCc = fourCc;
      this.expectedMimeType = expectedMimeType;
    }
  }

  @Test
  public void read_videoFourCc_setsExpectedMimeType(@TestParameter VideoFourCcTestCase testCase)
      throws Exception {
    byte[] aviBytes = buildAviWithVideoFourCc(testCase.fourCc);
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes);

    Format format = output.trackOutputs.get(0).lastFormat;
    assertThat(format).isNotNull();
    assertThat(format.sampleMimeType).isEqualTo(testCase.expectedMimeType);
  }

  @Test
  public void read_unknownVideoFourCc_ignoresTrack() throws Exception {
    byte[] aviBytes = buildAviWithVideoFourCc("UNKN");
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes);

    assertThat(output.trackOutputs.size()).isEqualTo(0);
  }

  @Test
  public void read_negativeChunkSize_throwsParserException() {
    ByteBuffer badChunkHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
    badChunkHeader.put("JUNK".getBytes(US_ASCII));
    badChunkHeader.putInt(-8);
    byte[] hdrl = riffList("hdrl", badChunkHeader.array());
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes));
    assertThat(exception).hasMessageThat().contains("Invalid AVI chunk size: -8");
  }

  @Test
  public void read_outOfBoundsChunkSize_throwsParserException() {
    ByteBuffer badChunkHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
    badChunkHeader.put("JUNK".getBytes(US_ASCII));
    badChunkHeader.putInt(100);
    byte[] hdrl = riffList("hdrl", badChunkHeader.array());
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes));
    assertThat(exception).hasMessageThat().contains("Invalid AVI chunk size: 100");
  }

  @Test
  public void read_outOfBoundsChunkSizeInNestedList_throwsParserException() {
    ByteBuffer badChunkHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
    badChunkHeader.put("JUNK".getBytes(US_ASCII));
    // Exceeds the enclosing strl LIST (8 bytes left) while still fitting inside hdrl.
    badChunkHeader.putInt(16);
    byte[] strl = riffList("strl", badChunkHeader.array());
    byte[] trailingSiblingJunk = riffChunk("JUNK", new byte[32]);
    byte[] hdrl = riffList("hdrl", Bytes.concat(strl, trailingSiblingJunk));
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes));
    assertThat(exception).hasMessageThat().contains("Invalid AVI chunk size: 16");
  }

  @Test
  public void read_listChunkTooSmall_throwsParserException() {
    ByteBuffer smallListHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
    smallListHeader.put("LIST".getBytes(US_ASCII));
    smallListHeader.putInt(2);
    byte[] hdrl = riffList("hdrl", smallListHeader.array());
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes));
    assertThat(exception).hasMessageThat().contains("Invalid AVI chunk size: 2");
  }

  @Test
  public void read_deeplyNestedList_skipsNestedListsWithoutStackOverflow() throws Exception {
    byte[] avih = riffChunk("avih", new byte[56]);
    ByteBuffer badInnerChunk = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
    badInnerChunk.put("JUNK".getBytes(US_ASCII));
    badInnerChunk.putInt(-8);
    // An invalid chunk inside depth 2+ (and in a nested hdrl) ensures the test fails if parsed.
    byte[] nested = badInnerChunk.array();
    for (int i = 0; i < 40; i++) {
      nested = riffList("strl", nested);
    }
    byte[] nestedHdrl = riffList("hdrl", badInnerChunk.array());
    byte[] hdrl = riffList("hdrl", Bytes.concat(avih, nested, nestedHdrl));
    byte[] movi = riffList("movi", new byte[0]);
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl, movi));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes);

    assertThat(output.numberOfTracks).isEqualTo(0);
  }

  @Test
  public void read_oddSizedChunkWithPadByte_extractsAllTracks() throws Exception {
    byte[] avih = riffChunk("avih", new byte[56]);
    ByteBuffer strhBody = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
    strhBody.put("vids".getBytes(US_ASCII));
    strhBody.putInt(/* index= */ 20, /* value= */ 1); // dwScale
    strhBody.putInt(/* index= */ 24, /* value= */ 30); // dwRate
    byte[] strh = riffChunk("strh", strhBody.array());
    ByteBuffer strfBody = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
    strfBody.putInt(/* index= */ 0, /* value= */ 40); // biSize
    strfBody.putInt(/* index= */ 4, /* value= */ 320); // biWidth
    strfBody.putInt(/* index= */ 8, /* value= */ 240); // biHeight
    strfBody.position(16);
    strfBody.put("H264".getBytes(US_ASCII)); // biCompression
    byte[] strf = riffChunk("strf", strfBody.array());
    byte[] oddStrnWithPad = Bytes.concat(riffChunk("strn", new byte[7]), new byte[] {0});
    byte[] trailingJunk = riffChunk("JUNK", new byte[8]);
    byte[] strl1 = riffList("strl", Bytes.concat(strh, strf, oddStrnWithPad, trailingJunk));
    byte[] strl2 = riffList("strl", Bytes.concat(strh, strf));
    byte[] hdrl = riffList("hdrl", Bytes.concat(avih, strl1, strl2));
    byte[] movi = riffList("movi", new byte[0]);
    byte[] aviBytes = riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl, movi));
    AviExtractor extractor =
        new AviExtractor(/* extractorFlags= */ 0, SubtitleParser.Factory.UNSUPPORTED);

    FakeExtractorOutput output = TestUtil.extractAllSamplesFromByteArray(extractor, aviBytes);

    assertThat(output.numberOfTracks).isEqualTo(2);
  }

  private static byte[] buildAviWithVideoFourCc(String fourCc) {
    byte[] fourCcBytes = fourCc.getBytes(US_ASCII);
    checkArgument(fourCcBytes.length == 4);
    byte[] avih = riffChunk("avih", new byte[56]);
    ByteBuffer strhBody = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
    strhBody.put("vids".getBytes(US_ASCII));
    strhBody.putInt(/* index= */ 20, /* value= */ 1); // dwScale
    strhBody.putInt(/* index= */ 24, /* value= */ 30); // dwRate
    byte[] strh = riffChunk("strh", strhBody.array());
    ByteBuffer strfBody = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
    strfBody.putInt(/* index= */ 0, /* value= */ 40); // biSize
    strfBody.putInt(/* index= */ 4, /* value= */ 320); // biWidth
    strfBody.putInt(/* index= */ 8, /* value= */ 240); // biHeight
    strfBody.position(16);
    strfBody.put(fourCcBytes); // biCompression
    byte[] strf = riffChunk("strf", strfBody.array());
    byte[] strl = riffList("strl", Bytes.concat(strh, strf));
    byte[] hdrl = riffList("hdrl", Bytes.concat(avih, strl));
    byte[] movi = riffList("movi", new byte[0]);
    return riffChunk("RIFF", Bytes.concat("AVI ".getBytes(US_ASCII), hdrl, movi));
  }

  private static byte[] riffList(String listType, byte[] payload) {
    return riffChunk("LIST", Bytes.concat(listType.getBytes(US_ASCII), payload));
  }

  private static byte[] riffChunk(String fourCc, byte[] payload) {
    byte[] fourCcBytes = fourCc.getBytes(US_ASCII);
    checkArgument(fourCcBytes.length == 4);
    ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
    header.put(fourCcBytes);
    header.putInt(payload.length);
    return Bytes.concat(header.array(), payload);
  }
}
