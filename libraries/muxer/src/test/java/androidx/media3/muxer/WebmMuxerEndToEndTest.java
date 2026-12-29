/*
 * Copyright (C) 2025 The Android Open Source Project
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

import static androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput.CLOSE_FAILURE_MESSAGE;
import static androidx.media3.muxer.MuxerTestUtil.feedInputDataToMuxer;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.container.Mp4OrientationData;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** End to end parameterized tests for {@link WebmMuxer}. */
@RunWith(RobolectricTestParameterInjector.class)
public class WebmMuxerEndToEndTest {

  private enum TestFile {
    VP8_WEBM("asset:///media/mkv/", "bbb_960x540_60fps_vp8.webm"),
    VP9_WEBM("asset:///media/mkv/", "bbb_642x642_768kbps_30fps_vp9.webm"),
    OPUS_WEBM("asset:///media/mkv/", "bbb_1ch_48kHz_q10_opus.webm"),
    VORBIS_WEBM("asset:///media/mkv/", "bbb_1ch_12kHz_q10_vorbis.webm"),
    VP9_MP4("asset:///media/mp4/", "bbb_800x640_768kbps_30fps_vp9.mp4");

    final String directoryName;
    final String fileName;

    TestFile(String directoryName, String fileName) {
      this.directoryName = directoryName;
      this.fileName = fileName;
    }
  }

  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private final Context context = ApplicationProvider.getApplicationContext();

  @TestParameter private TestFile testFile;

  @Test
  public void createWebmFile_fromInputFileSampleData_matchesExpected() throws Exception {
    String outputPath = temporaryFolder.newFile("muxeroutput.webm").getPath();

    try (WebmMuxer webmMuxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputPath))).build()) {
      feedInputDataToMuxer(context, webmMuxer, testFile.directoryName + testFile.fileName);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new MatroskaExtractor(new DefaultSubtitleParserFactory()), outputPath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedDumpFilePath("webm/" + testFile.fileName));
  }

  @Test
  public void close_noSamplesWritten_createsEmptyFile() throws Exception {
    String outputFilePath = temporaryFolder.newFile("empty.webm").getPath();
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).build();

    try (WebmMuxer muxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath)))
            .build()) {
      int unusedTrackId = muxer.addTrack(format);
    }

    byte[] outputFileBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(outputFileBytes).isEmpty();
  }

  @Test
  public void addTrack_afterClose_throws() throws Exception {
    WebmMuxer muxer =
        new WebmMuxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    muxer.close();
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).build();

    assertThrows(IllegalStateException.class, () -> muxer.addTrack(format));
  }

  @Test
  public void writeSampleData_afterClose_throws() throws Exception {
    WebmMuxer muxer =
        new WebmMuxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).build();
    int trackId = muxer.addTrack(format);
    muxer.close();
    BufferInfo bufferInfo =
        new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 0, /* flags= */ 0);
    ByteBuffer sampleData = ByteBuffer.allocate(0);

    assertThrows(
        IllegalStateException.class, () -> muxer.writeSampleData(trackId, sampleData, bufferInfo));
  }

  @Test
  public void addMetadataEntry_afterClose_throws() throws Exception {
    WebmMuxer muxer =
        new WebmMuxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    muxer.close();
    Mp4OrientationData orientationData = new Mp4OrientationData(/* orientation= */ 90);

    assertThrows(IllegalStateException.class, () -> muxer.addMetadataEntry(orientationData));
  }

  @Test
  public void close_afterClose_doesNotChangeOutput() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    WebmMuxer muxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath))).build();
    int trackId =
        muxer.addTrack(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).build());
    muxer.writeSampleData(
        trackId,
        ByteBuffer.wrap(new byte[10]),
        new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 10, C.BUFFER_FLAG_KEY_FRAME));
    muxer.close();
    byte[] outputAfterFirstClose = TestUtil.getByteArrayFromFilePath(outputFilePath);

    muxer.close();

    assertThat(TestUtil.getByteArrayFromFilePath(outputFilePath)).isEqualTo(outputAfterFirstClose);
  }

  @Test
  public void close_whenOutputCloseFails_treatsMuxerAsClosed() throws Exception {
    WebmMuxer muxer =
        new WebmMuxer.Builder(
                new FailingCloseSeekableMuxerOutput(
                    SeekableMuxerOutput.of(temporaryFolder.newFile().getPath())))
            .build();
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).build();

    MuxerException exception = assertThrows(MuxerException.class, muxer::close);

    assertThat(exception).hasCauseThat().hasMessageThat().isEqualTo(CLOSE_FAILURE_MESSAGE);
    muxer.close();
    assertThrows(IllegalStateException.class, () -> muxer.addTrack(format));
  }

  // Samples before 0 or at/after the EOS buffer get the Invisible flag and EOS sets duration.
  @Test
  public void writeWebmFile_decodeOnlyAndEos_setsInvisibleAndDuration() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setWidth(640)
            .setHeight(480)
            .build();
    byte[] sampleData = new byte[] {0x01, 0x02, 0x03, 0x04};

    try (WebmMuxer muxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath)))
            .build()) {
      int trackId = muxer.addTrack(format);
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(
              /* presentationTimeUs= */ -100_000L,
              sampleData.length,
              /* flags= */ C.BUFFER_FLAG_KEY_FRAME));
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 0L, sampleData.length, /* flags= */ 0));
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 100_000L, sampleData.length, /* flags= */ 0));
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 200_000L, sampleData.length, /* flags= */ 0));
      muxer.writeSampleData(
          trackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 150_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
    }

    FakeExtractorOutput extractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new MatroskaExtractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(extractorOutput.trackOutputs.valueAt(0).getSampleCount()).isEqualTo(4);
    assertThat(extractorOutput.seekMap.getDurationUs()).isEqualTo(250_000L);
    // Verify SimpleBlock headers in the output bytes: each SimpleBlock starts with 0xA3, size 0x88
    // (4 bytes header + 4 bytes sampleData), trackNumber 0x81, 2-byte relative timecode, 1-byte
    // flags.
    byte[] outputBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    List<Byte> simpleBlockFlags = new ArrayList<>();
    for (int i = 0; i <= outputBytes.length - 6; i++) {
      if ((outputBytes[i] & 0xFF) == 0xA3
          && (outputBytes[i + 1] & 0xFF) == 0x88
          && (outputBytes[i + 2] & 0xFF) == 0x81) {
        simpleBlockFlags.add(outputBytes[i + 5]);
      }
    }
    // Sample 0 (-100ms, keyframe + decode-only): 0x80 | 0x08 = 0x88.
    // Sample 1 (0ms, visible): 0x00.
    // Sample 2 (100ms, visible): 0x00.
    // Sample 3 (200ms >= 150ms EOS, decode-only): 0x08.
    assertThat(simpleBlockFlags)
        .containsExactly((byte) 0x88, (byte) 0x00, (byte) 0x00, (byte) 0x08)
        .inOrder();
  }

  // Samples already flushed in an earlier cluster are patched with the Invisible flag on EOS.
  @Test
  public void writeWebmFile_eosAfterFlushedCluster_marksDecodeOnly() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setWidth(640)
            .setHeight(480)
            .build();
    byte[] sampleData = new byte[] {0x01, 0x02, 0x03, 0x04};
    long[] presentationTimesUs = {0L, 100_000L, 200_000L, 300_000L, 400_000L};
    boolean[] isKeyFrame = {true, false, true, false, true};

    try (WebmMuxer muxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath)))
            .build()) {
      int trackId = muxer.addTrack(format);
      // Each key frame starts a new cluster, so the cluster with the samples at 200ms and 300ms is
      // written when the sample at 400ms arrives, before the end of stream timestamp is known.
      for (int i = 0; i < presentationTimesUs.length; i++) {
        muxer.writeSampleData(
            trackId,
            ByteBuffer.wrap(sampleData),
            new BufferInfo(
                presentationTimesUs[i],
                sampleData.length,
                /* flags= */ isKeyFrame[i] ? C.BUFFER_FLAG_KEY_FRAME : 0));
      }
      muxer.writeSampleData(
          trackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 150_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
    }

    FakeExtractorOutput extractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new MatroskaExtractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(extractorOutput.trackOutputs.valueAt(0).getSampleCount()).isEqualTo(5);
    byte[] outputBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    List<Byte> simpleBlockFlags = new ArrayList<>();
    for (int i = 0; i <= outputBytes.length - 6; i++) {
      if ((outputBytes[i] & 0xFF) == 0xA3
          && (outputBytes[i + 1] & 0xFF) == 0x88
          && (outputBytes[i + 2] & 0xFF) == 0x81) {
        simpleBlockFlags.add(outputBytes[i + 5]);
      }
    }
    // Samples at 0ms and 100ms are visible. Samples at 200ms, 300ms and 400ms are at or after the
    // 150ms end of stream timestamp, so they are decode-only (0x08), including the ones written
    // before the end of stream buffer.
    assertThat(simpleBlockFlags)
        .containsExactly((byte) 0x80, (byte) 0x00, (byte) 0x88, (byte) 0x08, (byte) 0x88)
        .inOrder();
  }

  // Out-of-order PTS without an EOS buffer must not overwrite the track's max estimated end time.
  @Test
  public void writeWebmFile_outOfOrderPtsWithoutEos_keepsMaxDuration() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setWidth(640)
            .setHeight(480)
            .build();
    byte[] sampleData = new byte[] {0x01, 0x02, 0x03, 0x04};

    try (WebmMuxer muxer =
        new WebmMuxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath)))
            .build()) {
      int trackId = muxer.addTrack(format);
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 0L, sampleData.length, C.BUFFER_FLAG_KEY_FRAME));
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 120_000L, sampleData.length, /* flags= */ 0));
      // Out-of-order sample whose timestamp is earlier than the previous sample.
      muxer.writeSampleData(
          trackId,
          ByteBuffer.wrap(sampleData),
          new BufferInfo(/* presentationTimeUs= */ 40_000L, sampleData.length, /* flags= */ 0));
    }

    FakeExtractorOutput extractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new MatroskaExtractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(extractorOutput.trackOutputs.valueAt(0).getSampleCount()).isEqualTo(3);
    assertThat(extractorOutput.seekMap.getDurationUs()).isEqualTo(240_000L);
  }
}
