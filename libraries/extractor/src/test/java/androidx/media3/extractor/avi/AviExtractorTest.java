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

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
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
