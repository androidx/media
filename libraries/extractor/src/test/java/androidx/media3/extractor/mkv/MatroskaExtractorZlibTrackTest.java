/*
 * Copyright 2026 The Android Open Source Project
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
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.text.CueDecoder;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.TestUtil;
import com.google.common.collect.Iterables;
import com.google.common.primitives.Bytes;
import com.google.common.primitives.Ints;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Tests Matroska subtitle samples with declared zlib compression. */
@RunWith(RobolectricTestParameterInjector.class)
public final class MatroskaExtractorZlibTrackTest {

  private static final String CUE_TEXT = "One compressed subtitle cue.";
  private static final int MAX_INFLATED_SIZE = 1024 * 1024;

  @Test
  public void read_defaultZlibWithSmallerWindow_outputsCue() throws Exception {
    byte[] compressed = deflate(utf8(CUE_TEXT));
    // The cue fits a 512-byte zlib window. Replace CINFO and calculate FCHECK for that window.
    int compressionMethodAndInfo = 0x18;
    int flags = compressed[1] & 0xE0;
    compressed[0] = (byte) compressionMethodAndInfo;
    compressed[1] = (byte) (flags + (31 - ((compressionMethodAndInfo << 8) | flags) % 31) % 31);
    byte[] data =
        matroska(
            subtitleTrack("S_TEXT/UTF8", /* explicitAlgorithm= */ false, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, compressed));

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 250_000);
  }

  @Test
  public void read_explicitZlibWithEmptySettings_outputsCue() throws Exception {
    byte[] data =
        matroska(
            subtitleTrack("S_TEXT/UTF8", /* explicitAlgorithm= */ true, new byte[0]),
            subtitleBlock(/* timecode= */ 250, deflate(utf8(CUE_TEXT))));

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 250_000);
  }

  @Test
  public void read_contentEncodingsBeforeTrackType_outputsCue() throws Exception {
    byte[] trackEntry =
        element(
            0xAE,
            element(0xD7, new byte[] {2}),
            element(0x6D80, element(0x6240, element(0x5034, element(0x4254, new byte[] {0})))),
            element(0x83, new byte[] {17}),
            element(0x86, utf8("S_TEXT/UTF8")));
    byte[] data = matroska(trackEntry, subtitleBlock(/* timecode= */ 250, deflate(utf8(CUE_TEXT))));

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 250_000);
  }

  @Test
  public void read_zlibBitmapSubtitles_emitsInflatedRawSamples(
      @TestParameter({"S_HDMV/PGS", "S_VOBSUB", "S_DVBSUB"}) String codecId) throws Exception {
    byte[] payload = new byte[12_000];
    new Random(0).nextBytes(payload);
    byte[] data =
        matroska(
            subtitleTrack(codecId, /* explicitAlgorithm= */ true, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, deflate(payload)));

    FakeExtractorOutput output = extract(data, SubtitleParser.Factory.UNSUPPORTED);

    FakeTrackOutput track = textTrack(output);
    assertThat(track.getSampleCount()).isEqualTo(1);
    assertThat(track.getSampleData(0)).isEqualTo(payload);
  }

  @Test
  public void read_zlibBitmapSubtitleWithIoInterruptions_resumesInflation() throws Exception {
    byte[] payload = new byte[12_000];
    new Random(0).nextBytes(payload);
    byte[] data =
        matroska(
            subtitleTrack("S_HDMV/PGS", /* explicitAlgorithm= */ true, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, deflate(payload)));

    FakeExtractorOutput output =
        extract(data, SubtitleParser.Factory.UNSUPPORTED, /* simulateIoErrors= */ true);

    assertThat(textTrack(output).getSampleCount()).isEqualTo(1);
    assertThat(textTrack(output).getSampleData(0)).isEqualTo(payload);
  }

  @Test
  public void read_invalidZlibSubtitles_skipsOnlyAffectedSamples() throws Exception {
    byte[] cue = deflate(utf8(CUE_TEXT));
    byte[] pcmSample = {0x34, 0x12};
    byte[] audioBlock = element(0xA3, TestUtil.createByteArray(0x81, 0, 0, 0x80), pcmSample);
    byte[] data =
        matroska(
            Bytes.concat(
                subtitleTrack("S_TEXT/UTF8", /* explicitAlgorithm= */ true, /* settings= */ null),
                audioTrack()),
            audioBlock,
            subtitleBlock(/* timecode= */ 250, Bytes.concat(new byte[] {1, 2, 3}, new byte[5_000])),
            subtitleBlock(/* timecode= */ 500, Arrays.copyOf(cue, cue.length - 2)),
            subtitleBlock(
                /* timecode= */ 750, deflate(utf8(CUE_TEXT), utf8("subtitle dictionary"))),
            subtitleBlock(/* timecode= */ 1000, deflate(new byte[MAX_INFLATED_SIZE + 1])),
            subtitleBlock(/* timecode= */ 1250, cue),
            audioBlock);

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 1_250_000);
    FakeTrackOutput audio =
        Iterables.getOnlyElement(output.getTrackOutputsForType(C.TRACK_TYPE_AUDIO));
    assertThat(audio.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(audio.getSampleCount()).isEqualTo(2);
    assertThat(audio.getSampleData(0)).isEqualTo(pcmSample);
    assertThat(audio.getSampleData(1)).isEqualTo(pcmSample);
  }

  @Test
  public void read_zlibSubtitleAtSizeLimit_outputsCompleteSample() throws Exception {
    byte[] payload = new byte[MAX_INFLATED_SIZE];
    payload[payload.length - 1] = 1;
    byte[] data =
        matroska(
            subtitleTrack("S_HDMV/PGS", /* explicitAlgorithm= */ true, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, deflate(payload)));

    FakeExtractorOutput output = extract(data, SubtitleParser.Factory.UNSUPPORTED);

    assertThat(textTrack(output).getSampleCount()).isEqualTo(1);
    assertThat(textTrack(output).getSampleData(0)).isEqualTo(payload);
  }

  @Test
  public void read_lacedZlibBitmapBlockWithInvalidSample_preservesOtherSamples() throws Exception {
    byte[] first = {1, 2, 3};
    byte[] last = {4, 5};
    byte[] compressedFirst = deflate(first);
    byte[] invalidSample = {1, 2, 3};
    byte[] lacedBlock =
        element(
            0xA0,
            element(
                0xA1,
                TestUtil.createByteArray(
                    0x82, 0, 0, 0x02, 2, compressedFirst.length, invalidSample.length),
                compressedFirst,
                invalidSample,
                deflate(last)));
    byte[] data =
        matroska(
            subtitleTrack("S_HDMV/PGS", /* explicitAlgorithm= */ true, /* settings= */ null),
            lacedBlock);

    FakeExtractorOutput output = extract(data, SubtitleParser.Factory.UNSUPPORTED);

    FakeTrackOutput track = textTrack(output);
    assertThat(track.getSampleCount()).isEqualTo(2);
    assertThat(track.getSampleData(0)).isEqualTo(first);
    assertThat(track.getSampleData(1)).isEqualTo(last);
    assertThat(track.getSampleTimeUs(0)).isEqualTo(0);
    assertThat(track.getSampleTimeUs(1)).isEqualTo(2_000);
  }

  @Test
  public void read_zlibAudioTrack_throwsParserException(@TestParameter({"2", "17"}) int trackType) {
    byte[] zlibAudioTrack =
        element(
            0xAE,
            element(0xD7, new byte[] {1}),
            element(0x83, new byte[] {(byte) trackType}),
            element(0x86, utf8("A_PCM/INT/LIT")),
            element(0xE1, element(0x6264, new byte[] {16})),
            element(0x6D80, element(0x6240, element(0x5034))));
    byte[] data = matroska(zlibAudioTrack);

    assertThrows(ParserException.class, () -> extract(data, SubtitleParser.Factory.UNSUPPORTED));
  }

  @Test
  public void read_unsupportedZlibTrack_extractsOtherTracks() throws Exception {
    byte[] unsupportedTrack =
        element(
            0xAE,
            element(0xD7, new byte[] {2}),
            element(0x83, new byte[] {18}),
            element(0x86, utf8("B_VOBBTN")),
            element(0x6D80, element(0x6240, element(0x5034))));
    byte[] pcmSample = {0x34, 0x12};
    byte[] audioBlock = element(0xA3, TestUtil.createByteArray(0x81, 0, 0, 0x80), pcmSample);
    byte[] data = matroska(Bytes.concat(unsupportedTrack, audioTrack()), audioBlock);

    FakeExtractorOutput output = extract(data, SubtitleParser.Factory.UNSUPPORTED);

    FakeTrackOutput audio =
        Iterables.getOnlyElement(output.getTrackOutputsForType(C.TRACK_TYPE_AUDIO));
    assertThat(audio.getSampleCount()).isEqualTo(1);
    assertThat(audio.getSampleData(0)).isEqualTo(pcmSample);
  }

  @Test
  public void read_headerStrippedAudioTrack_prependsStrippedBytes() throws Exception {
    byte[] strippedPrefix = {0x34, 0x12};
    byte[] sampleRemainder = {0x78, 0x56};
    byte[] headerStrippedAudioTrack =
        element(
            0xAE,
            element(0xD7, new byte[] {1}),
            element(0x83, new byte[] {2}),
            element(0x86, utf8("A_PCM/INT/LIT")),
            element(0xE1, element(0x6264, new byte[] {16})),
            element(
                0x6D80,
                element(
                    0x6240,
                    element(
                        0x5034,
                        element(0x4254, new byte[] {3}),
                        element(0x4255, strippedPrefix)))));
    byte[] audioBlock = element(0xA3, TestUtil.createByteArray(0x81, 0, 0, 0x80), sampleRemainder);
    byte[] data = matroska(headerStrippedAudioTrack, audioBlock);

    FakeExtractorOutput output = extract(data, SubtitleParser.Factory.UNSUPPORTED);

    FakeTrackOutput audio =
        Iterables.getOnlyElement(output.getTrackOutputsForType(C.TRACK_TYPE_AUDIO));
    assertThat(audio.getSampleCount()).isEqualTo(1);
    assertThat(audio.getSampleData(0)).isEqualTo(Bytes.concat(strippedPrefix, sampleRemainder));
  }

  @Test
  public void read_encryptedZlibSubtitleTrack_throwsParserException() {
    byte[] encryptedZlibTrack =
        element(
            0xAE,
            element(0xD7, new byte[] {2}),
            element(0x83, new byte[] {17}),
            element(0x86, utf8("S_TEXT/UTF8")),
            element(
                0x6D80,
                element(0x6240, element(0x5034)),
                element(0x6240, element(0x5035, element(0x47E2, new byte[] {1, 2, 3, 4})))));
    byte[] data = matroska(encryptedZlibTrack);

    assertThrows(ParserException.class, () -> extract(data, SubtitleParser.Factory.UNSUPPORTED));
  }

  private static byte[] matroska(byte[] tracks, byte[]... blocks) {
    return Bytes.concat(
        element(0x1A45DFA3, element(0x4282, utf8("matroska"))),
        element(
            0x18538067,
            element(0x1549A966),
            element(0x1654AE6B, tracks),
            element(0x1F43B675, element(0xE7, new byte[] {0}), Bytes.concat(blocks))));
  }

  private static byte[] subtitleTrack(
      String codecId, boolean explicitAlgorithm, byte @Nullable [] settings) {
    byte[] algorithm =
        explicitAlgorithm ? element(0x4254, TestUtil.createByteArray(0)) : new byte[0];
    byte[] compressionSettings = settings == null ? new byte[0] : element(0x4255, settings);
    return element(
        0xAE,
        element(0xD7, new byte[] {2}),
        element(0x83, new byte[] {17}),
        element(0x86, utf8(codecId)),
        element(0x63A2, new byte[4]),
        element(0x23E383, Ints.toByteArray(1_000_000)),
        element(0x6D80, element(0x6240, element(0x5034, algorithm, compressionSettings))));
  }

  private static byte[] audioTrack() {
    return element(
        0xAE,
        element(0xD7, new byte[] {1}),
        element(0x83, new byte[] {2}),
        element(0x86, utf8("A_PCM/INT/LIT")),
        element(0xE1, element(0x6264, new byte[] {16})));
  }

  private static byte[] subtitleBlock(int timecode, byte[] payload) {
    return element(
        0xA0,
        element(0xA1, TestUtil.createByteArray(0x82, timecode >> 8, timecode & 0xFF, 0), payload),
        element(0x9B, TestUtil.createByteArray(0x03, 0x6B)));
  }

  private static byte[] element(int id, byte[]... parts) {
    byte[] payload = Bytes.concat(parts);
    int idStart = Integer.numberOfLeadingZeros(id) / 8;
    // Use a four-byte EBML size so fixture construction does not depend on the payload length.
    return Bytes.concat(
        Arrays.copyOfRange(Ints.toByteArray(id), idStart, Integer.BYTES),
        Ints.toByteArray(0x10000000 | payload.length),
        payload);
  }

  private static byte[] deflate(byte[] data) {
    return deflate(data, /* dictionary= */ null);
  }

  private static byte[] deflate(byte[] data, byte @Nullable [] dictionary) {
    Deflater deflater = new Deflater();
    try {
      if (dictionary != null) {
        deflater.setDictionary(dictionary);
      }
      deflater.setInput(data);
      deflater.finish();
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      while (!deflater.finished()) {
        int bytes = deflater.deflate(buffer);
        output.write(buffer, 0, bytes);
      }
      return output.toByteArray();
    } finally {
      deflater.end();
    }
  }

  private static byte[] utf8(String text) {
    return text.getBytes(UTF_8);
  }

  private static FakeExtractorOutput extract(byte[] data, SubtitleParser.Factory factory)
      throws IOException {
    return extract(data, factory, /* simulateIoErrors= */ false);
  }

  private static FakeExtractorOutput extract(
      byte[] data, SubtitleParser.Factory factory, boolean simulateIoErrors) throws IOException {
    @MatroskaExtractor.Flags
    int flags =
        factory.equals(SubtitleParser.Factory.UNSUPPORTED)
            ? MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
            : 0;
    MatroskaExtractor extractor = new MatroskaExtractor(factory, flags);
    FakeExtractorOutput output = new FakeExtractorOutput();
    FakeExtractorInput input =
        new FakeExtractorInput.Builder()
            .setData(data)
            .setSimulateIOErrors(simulateIoErrors)
            .build();
    PositionHolder position = new PositionHolder();
    extractor.init(output);
    try {
      int result = RESULT_CONTINUE;
      while (result != RESULT_END_OF_INPUT) {
        try {
          result = extractor.read(input, position);
        } catch (FakeExtractorInput.SimulatedIOException e) {
          continue;
        }
        if (result == RESULT_SEEK) {
          input.setPosition((int) position.position);
        }
      }
      return output;
    } finally {
      extractor.release();
    }
  }

  private static void assertCue(FakeExtractorOutput output, long timeUs) {
    FakeTrackOutput track = textTrack(output);
    assertThat(track.getSampleCount()).isEqualTo(1);
    byte[] sample = track.getSampleData(0);
    CuesWithTiming cues =
        new CueDecoder().decode(track.getSampleTimeUs(0), sample, 0, sample.length);
    assertThat(cues.startTimeUs).isEqualTo(timeUs);
    assertThat(cues.durationUs).isEqualTo(875_000);
    assertThat(Iterables.getOnlyElement(cues.cues).text.toString()).isEqualTo(CUE_TEXT);
  }

  private static FakeTrackOutput textTrack(FakeExtractorOutput output) {
    return Iterables.getOnlyElement(output.getTrackOutputsForType(C.TRACK_TYPE_TEXT));
  }
}
