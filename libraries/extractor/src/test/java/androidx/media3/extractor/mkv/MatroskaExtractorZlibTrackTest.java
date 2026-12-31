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
import androidx.media3.common.util.Util;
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

  private static final int ID_EBML = 0x1A45DFA3;
  private static final int ID_DOC_TYPE = 0x4282;
  private static final int ID_SEGMENT = 0x18538067;
  private static final int ID_INFO = 0x1549A966;
  private static final int ID_TRACKS = 0x1654AE6B;
  private static final int ID_TRACK_ENTRY = 0xAE;
  private static final int ID_TRACK_NUMBER = 0xD7;
  private static final int ID_TRACK_TYPE = 0x83;
  private static final int ID_CODEC_ID = 0x86;
  private static final int ID_CODEC_PRIVATE = 0x63A2;
  private static final int ID_DEFAULT_DURATION = 0x23E383;
  private static final int ID_AUDIO = 0xE1;
  private static final int ID_AUDIO_BIT_DEPTH = 0x6264;
  private static final int ID_CONTENT_ENCODINGS = 0x6D80;
  private static final int ID_CONTENT_ENCODING = 0x6240;
  private static final int ID_CONTENT_COMPRESSION = 0x5034;
  private static final int ID_CONTENT_COMPRESSION_ALGORITHM = 0x4254;
  private static final int ID_CONTENT_COMPRESSION_SETTINGS = 0x4255;
  private static final int ID_CONTENT_ENCRYPTION = 0x5035;
  private static final int ID_CONTENT_ENCRYPTION_KEY_ID = 0x47E2;
  private static final int ID_CLUSTER = 0x1F43B675;
  private static final int ID_TIMECODE = 0xE7;
  private static final int ID_BLOCK_GROUP = 0xA0;
  private static final int ID_BLOCK = 0xA1;
  private static final int ID_BLOCK_DURATION = 0x9B;
  private static final int ID_SIMPLE_BLOCK = 0xA3;

  private static final int TRACK_TYPE_AUDIO = 2;
  private static final int TRACK_TYPE_SUBTITLE = 17;
  private static final int TRACK_TYPE_BUTTONS = 18;
  private static final int CONTENT_COMPRESSION_ZLIB = 0;
  private static final int CONTENT_COMPRESSION_HEADER_STRIPPING = 3;
  private static final int BLOCK_FLAG_KEYFRAME = 0x80;
  private static final int BLOCK_FLAG_XIPH_LACING = 0x02;
  private static final int VINT_TRACK_1 = 0x81;
  private static final int VINT_TRACK_2 = 0x82;

  private static final String CUE_TEXT = "One compressed subtitle cue.";
  private static final int MAX_INFLATED_SIZE = 1024 * 1024;
  private static final int MAX_COMPRESSED_SIZE = MAX_INFLATED_SIZE * 2;

  private enum DeclaredTrackType {
    AUDIO(TRACK_TYPE_AUDIO),
    SUBTITLE(TRACK_TYPE_SUBTITLE);

    final byte value;

    DeclaredTrackType(int value) {
      this.value = (byte) value;
    }
  }

  @Test
  public void read_defaultZlibTextSubtitle_outputsCue() throws Exception {
    byte[] data =
        matroska(
            subtitleTrack("S_TEXT/UTF8", /* explicitAlgorithm= */ false, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, deflate(utf8(CUE_TEXT))));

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
            ID_TRACK_ENTRY,
            element(ID_TRACK_NUMBER, new byte[] {2}),
            element(
                ID_CONTENT_ENCODINGS,
                element(
                    ID_CONTENT_ENCODING,
                    element(
                        ID_CONTENT_COMPRESSION,
                        element(
                            ID_CONTENT_COMPRESSION_ALGORITHM,
                            new byte[] {CONTENT_COMPRESSION_ZLIB})))),
            element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_SUBTITLE}),
            element(ID_CODEC_ID, utf8("S_TEXT/UTF8")));
    byte[] data = matroska(trackEntry, subtitleBlock(/* timecode= */ 250, deflate(utf8(CUE_TEXT))));

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 250_000);
  }

  @Test
  public void read_zlibPgs_preservesBlockDurationOnlyForTimedBlock() throws Exception {
    byte[] pgs =
        deflate(
            Util.getBytesFromHexString(
                "16001300100008100000800000010000000000020001"
                    + "140007000001FF8080FF"
                    + "15000E000000C000000700010001010000"
                    + "800000"));
    byte[] data =
        matroska(
            subtitleTrack("S_HDMV/PGS", /* explicitAlgorithm= */ true, /* settings= */ null),
            subtitleBlock(/* timecode= */ 250, pgs),
            element(
                ID_SIMPLE_BLOCK,
                TestUtil.createByteArray(VINT_TRACK_2, 1, 244, BLOCK_FLAG_KEYFRAME),
                pgs));

    FakeTrackOutput track = textTrack(extract(data, new DefaultSubtitleParserFactory()));

    assertThat(track.getSampleCount()).isEqualTo(2);
    CueDecoder decoder = new CueDecoder();
    byte[] first = track.getSampleData(0);
    CuesWithTiming timed = decoder.decode(track.getSampleTimeUs(0), first, 0, first.length);
    assertThat(timed.cues).hasSize(1);
    assertThat(timed.startTimeUs).isEqualTo(250_000);
    assertThat(timed.durationUs).isEqualTo(875_000);
    byte[] second = track.getSampleData(1);
    CuesWithTiming untimed = decoder.decode(track.getSampleTimeUs(1), second, 0, second.length);
    assertThat(untimed.cues).hasSize(1);
    assertThat(untimed.startTimeUs).isEqualTo(500_000);
    assertThat(untimed.durationUs).isEqualTo(C.TIME_UNSET);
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
  public void read_invalidAndOversizedZlibSubtitles_skipsOnlyAffectedSamples() throws Exception {
    byte[] cue = deflate(utf8(CUE_TEXT));
    byte[] pcmSample = {0x34, 0x12};
    byte[] audioBlock =
        element(
            ID_SIMPLE_BLOCK,
            TestUtil.createByteArray(
                VINT_TRACK_1, /* timecodeHi */ 0, /* timecodeLo */ 0, BLOCK_FLAG_KEYFRAME),
            pcmSample);
    byte[] data =
        matroska(
            Bytes.concat(
                subtitleTrack("S_TEXT/UTF8", /* explicitAlgorithm= */ true, /* settings= */ null),
                audioTrack()),
            audioBlock,
            subtitleBlock(/* timecode= */ 250, TestUtil.createByteArray(0x78, 0x9C, 0x06)),
            subtitleBlock(/* timecode= */ 500, new byte[MAX_COMPRESSED_SIZE + 1]),
            subtitleBlock(/* timecode= */ 750, deflate(new byte[MAX_INFLATED_SIZE + 1])),
            subtitleBlock(/* timecode= */ 1000, cue),
            audioBlock);

    FakeExtractorOutput output = extract(data, new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 1_000_000);
    FakeTrackOutput audio =
        Iterables.getOnlyElement(output.getTrackOutputsForType(C.TRACK_TYPE_AUDIO));
    assertThat(audio.lastFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(audio.getSampleCount()).isEqualTo(2);
    assertThat(audio.getSampleData(0)).isEqualTo(pcmSample);
    assertThat(audio.getSampleData(1)).isEqualTo(pcmSample);
  }

  @Test
  public void read_lacedZlibBitmapBlockWithInvalidSample_preservesOtherSamples() throws Exception {
    byte[] first = {1, 2, 3};
    byte[] last = {4, 5};
    byte[] compressedFirst = deflate(first);
    byte[] invalidSample = TestUtil.createByteArray(0x78, 0x9C, 0x06);
    byte[] lacedBlock =
        element(
            ID_BLOCK_GROUP,
            element(
                ID_BLOCK,
                // Track 2, timecode 0, Xiph lacing with 3 frames (count - 1 = 2).
                TestUtil.createByteArray(
                    VINT_TRACK_2,
                    /* timecodeHi */ 0,
                    /* timecodeLo */ 0,
                    BLOCK_FLAG_XIPH_LACING,
                    /* frameCountMinusOne */ 2,
                    compressedFirst.length,
                    invalidSample.length),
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
  public void read_zlibAudioTrack_throwsParserException(
      @TestParameter DeclaredTrackType trackType) {
    byte[] zlibAudioTrack =
        element(
            ID_TRACK_ENTRY,
            element(ID_TRACK_NUMBER, new byte[] {1}),
            element(ID_TRACK_TYPE, new byte[] {trackType.value}),
            element(ID_CODEC_ID, utf8("A_PCM/INT/LIT")),
            element(ID_AUDIO, element(ID_AUDIO_BIT_DEPTH, new byte[] {16})),
            element(
                ID_CONTENT_ENCODINGS,
                element(ID_CONTENT_ENCODING, element(ID_CONTENT_COMPRESSION))));
    byte[] data = matroska(zlibAudioTrack);

    assertThrows(ParserException.class, () -> extract(data, SubtitleParser.Factory.UNSUPPORTED));
  }

  @Test
  public void read_unsupportedZlibTrack_extractsOtherTracks() throws Exception {
    byte[] unsupportedTrack =
        element(
            ID_TRACK_ENTRY,
            element(ID_TRACK_NUMBER, new byte[] {2}),
            element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_BUTTONS}),
            element(ID_CODEC_ID, utf8("B_VOBBTN")),
            element(
                ID_CONTENT_ENCODINGS,
                element(ID_CONTENT_ENCODING, element(ID_CONTENT_COMPRESSION))));
    byte[] pcmSample = {0x34, 0x12};
    byte[] audioBlock =
        element(
            ID_SIMPLE_BLOCK,
            TestUtil.createByteArray(
                VINT_TRACK_1, /* timecodeHi */ 0, /* timecodeLo */ 0, BLOCK_FLAG_KEYFRAME),
            pcmSample);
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
            ID_TRACK_ENTRY,
            element(ID_TRACK_NUMBER, new byte[] {1}),
            element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_AUDIO}),
            element(ID_CODEC_ID, utf8("A_PCM/INT/LIT")),
            element(ID_AUDIO, element(ID_AUDIO_BIT_DEPTH, new byte[] {16})),
            element(
                ID_CONTENT_ENCODINGS,
                element(
                    ID_CONTENT_ENCODING,
                    element(
                        ID_CONTENT_COMPRESSION,
                        element(
                            ID_CONTENT_COMPRESSION_ALGORITHM,
                            new byte[] {CONTENT_COMPRESSION_HEADER_STRIPPING}),
                        element(ID_CONTENT_COMPRESSION_SETTINGS, strippedPrefix)))));
    byte[] audioBlock =
        element(
            ID_SIMPLE_BLOCK,
            TestUtil.createByteArray(
                VINT_TRACK_1, /* timecodeHi */ 0, /* timecodeLo */ 0, BLOCK_FLAG_KEYFRAME),
            sampleRemainder);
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
            ID_TRACK_ENTRY,
            element(ID_TRACK_NUMBER, new byte[] {2}),
            element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_SUBTITLE}),
            element(ID_CODEC_ID, utf8("S_TEXT/UTF8")),
            element(
                ID_CONTENT_ENCODINGS,
                element(ID_CONTENT_ENCODING, element(ID_CONTENT_COMPRESSION)),
                element(
                    ID_CONTENT_ENCODING,
                    element(
                        ID_CONTENT_ENCRYPTION,
                        element(ID_CONTENT_ENCRYPTION_KEY_ID, new byte[] {1, 2, 3, 4})))));
    byte[] data = matroska(encryptedZlibTrack);

    assertThrows(ParserException.class, () -> extract(data, SubtitleParser.Factory.UNSUPPORTED));
  }

  @Test
  public void read_zlibWebmWebVtt_outputsTimedCue() throws Exception {
    FakeExtractorOutput output =
        extract(
            matroska(
                "webm",
                subtitleTrack(
                    "D_WEBVTT/SUBTITLES", /* explicitAlgorithm= */ true, /* settings= */ null),
                subtitleBlock(/* timecode= */ 250, deflate(utf8("\n\n" + CUE_TEXT)))),
            new DefaultSubtitleParserFactory());

    assertCue(output, /* timeUs= */ 250_000);
  }

  private static byte[] matroska(byte[] tracks, byte[]... blocks) {
    return matroska("matroska", tracks, blocks);
  }

  private static byte[] matroska(String docType, byte[] tracks, byte[]... blocks) {
    return Bytes.concat(
        element(ID_EBML, element(ID_DOC_TYPE, utf8(docType))),
        element(
            ID_SEGMENT,
            element(ID_INFO),
            element(ID_TRACKS, tracks),
            element(ID_CLUSTER, element(ID_TIMECODE, new byte[] {0}), Bytes.concat(blocks))));
  }

  private static byte[] subtitleTrack(
      String codecId, boolean explicitAlgorithm, byte @Nullable [] settings) {
    byte[] algorithm =
        explicitAlgorithm
            ? element(
                ID_CONTENT_COMPRESSION_ALGORITHM,
                TestUtil.createByteArray(CONTENT_COMPRESSION_ZLIB))
            : new byte[0];
    byte[] compressionSettings =
        settings == null ? new byte[0] : element(ID_CONTENT_COMPRESSION_SETTINGS, settings);
    return element(
        ID_TRACK_ENTRY,
        element(ID_TRACK_NUMBER, new byte[] {2}),
        element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_SUBTITLE}),
        element(ID_CODEC_ID, utf8(codecId)),
        element(ID_CODEC_PRIVATE, new byte[4]),
        element(ID_DEFAULT_DURATION, Ints.toByteArray(1_000_000)),
        element(
            ID_CONTENT_ENCODINGS,
            element(
                ID_CONTENT_ENCODING,
                element(ID_CONTENT_COMPRESSION, algorithm, compressionSettings))));
  }

  private static byte[] audioTrack() {
    return element(
        ID_TRACK_ENTRY,
        element(ID_TRACK_NUMBER, new byte[] {1}),
        element(ID_TRACK_TYPE, new byte[] {TRACK_TYPE_AUDIO}),
        element(ID_CODEC_ID, utf8("A_PCM/INT/LIT")),
        element(ID_AUDIO, element(ID_AUDIO_BIT_DEPTH, new byte[] {16})));
  }

  private static byte[] subtitleBlock(int timecode, byte[] payload) {
    return element(
        ID_BLOCK_GROUP,
        element(
            ID_BLOCK,
            TestUtil.createByteArray(
                VINT_TRACK_2, timecode >> 8, timecode & 0xFF, /* blockFlags */ 0),
            payload),
        // BlockDuration = 875 ms (0x036B).
        element(ID_BLOCK_DURATION, TestUtil.createByteArray(0x03, 0x6B)));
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
    Deflater deflater = new Deflater();
    try {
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
    @MatroskaExtractor.Flags
    int flags =
        factory.equals(SubtitleParser.Factory.UNSUPPORTED)
            ? MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
            : 0;
    MatroskaExtractor extractor = new MatroskaExtractor(factory, flags);
    FakeExtractorOutput output = new FakeExtractorOutput();
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(data).build();
    PositionHolder position = new PositionHolder();
    extractor.init(output);
    try {
      int result = RESULT_CONTINUE;
      while (result != RESULT_END_OF_INPUT) {
        result = extractor.read(input, position);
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
