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
package androidx.media3.muxer;

import static androidx.media3.common.MimeTypes.AUDIO_AAC;
import static androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput.CLOSE_FAILURE_MESSAGE;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.container.Mp4OrientationData;
import androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

/** End to end tests for {@link WavMuxer}. */
@RunWith(AndroidJUnit4.class)
public class WavMuxerEndToEndTest {
  // RIFF chunk header (12 bytes) + fmt chunk for PCM (24 bytes) + data chunk header (8 bytes).
  private static final int WAV_HEADER_SIZE_BYTES = 44;

  private static final Format RAW_AUDIO_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_RAW)
          .setPcmEncoding(C.ENCODING_PCM_16BIT)
          .setChannelCount(1)
          .setSampleRate(44_100)
          .build();

  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test
  public void addTrack_withUnsupportedAacAudioFormat_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    Format aacAudioFormat =
        new Format.Builder()
            .setSampleMimeType(AUDIO_AAC)
            .setCodecs("mp4a.40.2")
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setInitializationData(ImmutableList.of(createByteArray(0x12, 0x08)))
            .build();

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      assertThrows(IllegalArgumentException.class, () -> wavMuxer.addTrack(aacAudioFormat));
    }
  }

  @Test
  public void addTrack_withZeroChannelCount_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    Format zeroChannelFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(0)
            .setSampleRate(44_100)
            .build();

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      assertThrows(IllegalArgumentException.class, () -> wavMuxer.addTrack(zeroChannelFormat));
    }
  }

  @Test
  public void addTrack_withZeroSampleRate_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    Format zeroSampleRateFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(1)
            .setSampleRate(0)
            .build();

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      assertThrows(IllegalArgumentException.class, () -> wavMuxer.addTrack(zeroSampleRateFormat));
    }
  }

  @Test
  public void addTrack_secondTime_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      int unused = wavMuxer.addTrack(RAW_AUDIO_FORMAT);

      assertThrows(IllegalStateException.class, () -> wavMuxer.addTrack(RAW_AUDIO_FORMAT));
    }
  }

  @Test
  public void createWavFile_withEvenSizedSampleData_doesNotAddExtraPadding() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    byte[] evenSizedSample = new byte[] {1, 2, 3, 4};

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      int trackId = wavMuxer.addTrack(RAW_AUDIO_FORMAT);
      wavMuxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(evenSizedSample),
          new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 4, /* flags= */ 0));
    }

    byte[] bytesFromOutputFile = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(bytesFromOutputFile).hasLength(WAV_HEADER_SIZE_BYTES + evenSizedSample.length);
  }

  @Test
  public void createWavFile_withOddSizedSampleData_addsExtraPadding() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    byte[] oddSizedSample = new byte[] {1, 2, 3};

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      int trackId = wavMuxer.addTrack(RAW_AUDIO_FORMAT);
      wavMuxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(oddSizedSample),
          new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 3, /* flags= */ 0));
    }

    byte[] bytesFromOutputFile = TestUtil.getByteArrayFromFilePath(outputFilePath);
    int padding = 1;
    assertThat(bytesFromOutputFile)
        .hasLength(WAV_HEADER_SIZE_BYTES + oddSizedSample.length + padding);
  }

  @Test
  public void createWavFile_withFloatPcmFormat_writesExpectedChunksAndFloatFormatTag()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    byte[] sample = new byte[] {1, 2, 3, 4};
    Format floatPcmFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setChannelCount(1)
            .setSampleRate(44_100)
            .build();

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      int trackId = wavMuxer.addTrack(floatPcmFormat);
      wavMuxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sample),
          new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 4, /* flags= */ 0));
    }

    byte[] bytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    // Header check
    // fmt chunk
    assertThat(bytes[12]).isEqualTo((byte) 'f');
    assertThat(bytes[13]).isEqualTo((byte) 'm');
    assertThat(bytes[14]).isEqualTo((byte) 't');
    assertThat(bytes[15]).isEqualTo((byte) ' ');
    // fmt chunk size
    assertThat(
            ByteBuffer.wrap(bytes, /* offset= */ 16, /* length= */ 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt())
        .isEqualTo(18);
    // format tag
    assertThat(
            ByteBuffer.wrap(bytes, /* offset= */ 20, /* length= */ 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getShort())
        .isEqualTo((short) 3);
    // fact chunk
    assertThat(bytes[38]).isEqualTo((byte) 'f');
    assertThat(bytes[39]).isEqualTo((byte) 'a');
    assertThat(bytes[40]).isEqualTo((byte) 'c');
    assertThat(bytes[41]).isEqualTo((byte) 't');
    // fact chunk size
    assertThat(
            ByteBuffer.wrap(bytes, /* offset= */ 42, /* length= */ 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt())
        .isEqualTo(4);
  }

  @Test
  public void addTrack_afterClose_throws() throws Exception {
    WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(temporaryFolder.newFile().getPath()));
    wavMuxer.close();

    assertThrows(IllegalStateException.class, () -> wavMuxer.addTrack(RAW_AUDIO_FORMAT));
  }

  @Test
  public void writeSampleData_afterClose_throws() throws Exception {
    WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(temporaryFolder.newFile().getPath()));
    int trackId = wavMuxer.addTrack(RAW_AUDIO_FORMAT);
    wavMuxer.close();
    ByteBuffer sampleData = ByteBuffer.wrap(new byte[2]);
    BufferInfo bufferInfo =
        new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 2, /* flags= */ 0);

    assertThrows(
        IllegalStateException.class,
        () -> wavMuxer.writeSampleData(trackId, sampleData, bufferInfo));
  }

  @Test
  public void addMetadataEntry_afterClose_throws() throws Exception {
    WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(temporaryFolder.newFile().getPath()));
    wavMuxer.close();
    Mp4OrientationData orientationData = new Mp4OrientationData(/* orientation= */ 90);

    assertThrows(IllegalStateException.class, () -> wavMuxer.addMetadataEntry(orientationData));
  }

  @Test
  public void close_afterClose_doesNotChangeOutput() throws Exception {
    String outputFilePath = temporaryFolder.newFile("muxeroutput.wav").getPath();
    WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath));
    int trackId = wavMuxer.addTrack(RAW_AUDIO_FORMAT);
    wavMuxer.writeSampleData(
        trackId,
        ByteBuffer.wrap(createByteArray(1, 2, 3, 4)),
        new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 4, /* flags= */ 0));
    wavMuxer.close();
    byte[] outputAfterFirstClose = TestUtil.getByteArrayFromFilePath(outputFilePath);

    wavMuxer.close();

    assertThat(TestUtil.getByteArrayFromFilePath(outputFilePath)).isEqualTo(outputAfterFirstClose);
  }

  @Test
  public void close_whenOutputCloseFails_treatsMuxerAsClosed() throws Exception {
    WavMuxer wavMuxer =
        new WavMuxer(
            new FailingCloseSeekableMuxerOutput(
                SeekableMuxerOutput.of(temporaryFolder.newFile().getPath())));

    MuxerException exception = assertThrows(MuxerException.class, wavMuxer::close);

    assertThat(exception).hasCauseThat().hasMessageThat().isEqualTo(CLOSE_FAILURE_MESSAGE);
    wavMuxer.close();
    assertThrows(IllegalStateException.class, () -> wavMuxer.addTrack(RAW_AUDIO_FORMAT));
  }

  @Test
  public void createWavFile_withEndOfStreamSample_ignoresEmptySample() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    byte[] sample = new byte[] {1, 2, 3, 4};

    try (WavMuxer wavMuxer = new WavMuxer(SeekableMuxerOutput.of(outputFilePath))) {
      int trackId = wavMuxer.addTrack(RAW_AUDIO_FORMAT);
      wavMuxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sample),
          new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 4, /* flags= */ 0));
      wavMuxer.writeSampleData(
          trackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 10_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
    }

    byte[] bytesFromOutputFile = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(bytesFromOutputFile).hasLength(WAV_HEADER_SIZE_BYTES + sample.length);
  }
}
