/*
 * Copyright 2023 The Android Open Source Project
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

import static androidx.media3.common.util.Util.getBufferFlagsFromMediaCodecFlags;
import static androidx.media3.common.util.Util.getPcmFormat;
import static androidx.media3.common.util.Util.getPcmFrameSize;
import static androidx.media3.common.util.Util.isPcmEncodingBigEndian;
import static androidx.media3.muxer.Mp4Muxer.FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION;
import static androidx.media3.muxer.Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_AUDIO_FORMAT;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_CSD_0;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_CSD_1;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_VIDEO_FORMAT;
import static androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput.CLOSE_FAILURE_MESSAGE;
import static androidx.media3.muxer.MuxerTestUtil.XMP_SAMPLE_DATA;
import static androidx.media3.muxer.MuxerTestUtil.feedInputDataToMuxer;
import static androidx.media3.muxer.MuxerTestUtil.getFakeSampleAndSampleInfo;
import static androidx.media3.test.utils.AssetInfo.H265_DOLBY_VISION_MP4_ASSET;
import static androidx.media3.test.utils.AssetInfo.IT35_MP4_ASSET;
import static androidx.media3.test.utils.AssetInfo.MP4_ASSET_720P_4_SECOND_HDR10;
import static androidx.media3.test.utils.AssetInfo.MP4_ASSET_AV1_VIDEO;
import static androidx.media3.test.utils.AssetInfo.VP9_MP4_ASSET;
import static androidx.media3.test.utils.TestUtil.buildDoubleTestSamples;
import static androidx.media3.test.utils.TestUtil.buildFloatTestSamples;
import static androidx.media3.test.utils.TestUtil.buildTestData;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static androidx.media3.test.utils.TestUtil.createByteBuffer;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.MediaFormatUtil;
import androidx.media3.common.util.Util;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.container.Mp4OrientationData;
import androidx.media3.container.Mp4TimestampData;
import androidx.media3.container.XmpData;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.inspector.MediaExtractorCompat;
import androidx.media3.muxer.MuxerTestUtil.FailingCloseSeekableMuxerOutput;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.DumpableMp4Box;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** End to end tests for {@link Mp4Muxer}. */
@RunWith(RobolectricTestParameterInjector.class)
public class Mp4MuxerEndToEndTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private static final Format FAKE_T35_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
          .setInitializationData(ImmutableList.of(new byte[] {0x00, 0x01, 0x02, 0x03, 0x04}))
          .build();

  private final Context context = ApplicationProvider.getApplicationContext();

  @Test
  public void writeMp4File_withSampleAndMetadata_matchedExpectedBoxStructure() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    byte[] xmpBytes = TestUtil.getByteArray(context, XMP_SAMPLE_DATA);

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(new Mp4OrientationData(/* orientation= */ 90));
      muxer.addMetadataEntry(new Mp4LocationData(/* latitude= */ 33.0f, /* longitude= */ -120f));
      float captureFps = 120.0f;
      muxer.addMetadataEntry(
          new MdtaMetadataEntry(
              MdtaMetadataEntry.KEY_ANDROID_CAPTURE_FPS,
              /* value= */ Util.toByteArray(captureFps),
              MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32));
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      muxer.addMetadataEntry(
          new MdtaMetadataEntry(
              "StringKey1",
              /* value= */ Util.getUtf8Bytes("StringValue"),
              MdtaMetadataEntry.TYPE_INDICATOR_STRING));
      muxer.addMetadataEntry(new XmpData(xmpBytes));
      int trackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_samples_and_metadata.mp4"));
  }

  @Test
  public void createMp4File_withDolbyVisionTrack_ftypContainsDby1CompatibleBrand()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format dolbyVisionFormat =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.09.02")
            .build();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int trackId = muxer.addTrack(dolbyVisionFormat);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }

    byte[] outputFileBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(MuxerTestUtil.ftypBoxContainsCompatibleBrand(outputFileBytes, "dby1")).isTrue();
  }

  @Test
  public void addTrack_withDolbyVisionProfile20_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format dolbyVisionProfile20Format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvh1.20.01")
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      assertThrows(MuxerException.class, () -> muxer.addTrack(dolbyVisionProfile20Format));
    }
  }

  @Test
  public void writeMp4File_withDisplayP3ColorInfo_extractsExpectedColorInfo() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    ColorInfo displayP3ColorInfo =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_DISPLAY_P3)
            .setColorTransfer(C.COLOR_TRANSFER_SRGB)
            .setColorRange(C.COLOR_RANGE_FULL)
            .build();
    Format displayP3Format = FAKE_VIDEO_FORMAT.buildUpon().setColorInfo(displayP3ColorInfo).build();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int trackId = muxer.addTrack(displayP3Format);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    Format extractedFormat = fakeExtractorOutput.trackOutputs.valueAt(0).lastFormat;

    assertThat(extractedFormat).isNotNull();
    assertThat(extractedFormat.colorInfo).isNotNull();
    assertThat(extractedFormat.colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_DISPLAY_P3);
    assertThat(extractedFormat.colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_SRGB);
    assertThat(extractedFormat.colorInfo.colorRange).isEqualTo(C.COLOR_RANGE_FULL);
  }

  @Test
  public void addTrack_withDolbyVisionNullCodecs_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format dolbyVisionNullCodecsFormat =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs(null)
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      assertThrows(MuxerException.class, () -> muxer.addTrack(dolbyVisionNullCodecsFormat));
    }
  }

  @Test
  public void addTrack_withDolbyVisionMalformedCodecs_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format dolbyVisionMalformedCodecsFormat =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.xx.01")
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      assertThrows(MuxerException.class, () -> muxer.addTrack(dolbyVisionMalformedCodecsFormat));
    }
  }

  @Test
  public void addTrack_withoutSampleMimeType_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format formatWithoutMimeType = new Format.Builder().build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(formatWithoutMimeType));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withUnsupportedSampleMimeType_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format vp8Format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP8).build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(vp8Format));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withUnsupportedTrackType_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format textFormat = new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(textFormat));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withInvalidH264NalUnits_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // Trailing zeros followed by data without a start code.
    Format h264FormatWithInvalidNalUnits =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setInitializationData(
                ImmutableList.of(
                    Util.getBytesFromHexString("00000001ABCDEF0000AB0000CDEF00000000AB"),
                    FAKE_CSD_1))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(h264FormatWithInvalidNalUnits));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withTruncatedH264Sps_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format h264FormatWithTruncatedSps =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setInitializationData(
                ImmutableList.of(Util.getBytesFromHexString("0000000167F4"), FAKE_CSD_1))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(h264FormatWithTruncatedSps));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withH264CsdWithoutPpsNalUnit_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format h264FormatWithoutPpsNalUnit =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setInitializationData(
                ImmutableList.of(FAKE_CSD_0, Util.getBytesFromHexString("00000001")))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(h264FormatWithoutPpsNalUnit));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withH265CsdWithoutSps_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // csd-0 only contains a VPS NAL unit.
    Format h265FormatWithoutSps =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setInitializationData(
                ImmutableList.of(
                    Util.getBytesFromHexString(
                        "0000000140010C01FFFF016000000300B0000003000003005D")))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(h265FormatWithoutSps));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withTruncatedVp9CodecPrivate_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // The second feature (profile) is missing its length and data bytes.
    Format vp9FormatWithTruncatedCodecPrivate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setInitializationData(ImmutableList.of(Util.getBytesFromHexString("02010A01")))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(
              MuxerException.class, () -> muxer.addTrack(vp9FormatWithTruncatedCodecPrivate));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withInvalidOpusHeadVersion_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // "OpusHead" followed by version 2 and 10 header bytes.
    Format opusFormatWithInvalidVersion =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(
                ImmutableList.of(
                    Util.getBytesFromHexString("4F70757348656164" + "02" + "02380180BB0000000000")))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> muxer.addTrack(opusFormatWithInvalidVersion));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void addTrack_withoutCodecSpecificData_succeeds() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format h264FormatWithoutCsd = FAKE_VIDEO_FORMAT.buildUpon().setInitializationData(null).build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      assertThat(muxer.addTrack(h264FormatWithoutCsd)).isAtLeast(0);
    }
  }

  @Test
  public void createMp4File_addTrackAndMetadataButNoSamples_createsEmptyFile() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addTrack(/* sortKey= */ 0, FAKE_VIDEO_FORMAT);
      mp4Muxer.addMetadataEntry(new Mp4OrientationData(/* orientation= */ 90));
      mp4Muxer.addMetadataEntry(
          new MdtaMetadataEntry(
              "key",
              /* value= */ Util.getUtf8Bytes("value"),
              MdtaMetadataEntry.TYPE_INDICATOR_STRING));
    }

    byte[] outputFileBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(outputFileBytes).isEmpty();
  }

  @Test
  public void createAv1Mp4File_withoutCsd_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(
          context,
          mp4Muxer,
          MP4_ASSET_AV1_VIDEO.uri,
          /* removeInitializationData= */ true,
          /* removeAudioSampleFlags= */ false);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(MP4_ASSET_AV1_VIDEO.uri));
  }

  @Test
  public void createVp9Mp4File_withoutCsd_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(
          context,
          mp4Muxer,
          VP9_MP4_ASSET.uri,
          /* removeInitializationData= */ true,
          /* removeAudioSampleFlags= */ false);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(VP9_MP4_ASSET.uri + "_without_csd"));
  }

  @Test
  public void createMp4File_withIt35_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(context, mp4Muxer, IT35_MP4_ASSET.uri);
      mp4Muxer.addTrackReference(
          /* trackId= */ 1,
          Mp4Muxer.TRACK_REFERENCE_TYPE_CDSC,
          /* referencedTrackIds= */ ImmutableList.of(0));
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));

    DumpFileAsserts.assertOutput(
        context, fakeExtractorOutput, MuxerTestUtil.getExpectedMp4DumpFilePath(IT35_MP4_ASSET.uri));
  }

  @Test
  public void createMp4File_muxerNotClosed_createsPartiallyWrittenValidFile() throws Exception {
    String outputPath = temporaryFolder.newFile().getPath();
    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputPath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(context, mp4Muxer, MP4_ASSET_720P_4_SECOND_HDR10.uri);

      // Muxer not closed.

      // The output depends on Mp4Muxer.MOOV_BOX_UPDATE_INTERVAL_US and whether or not
      // sample batching is enabled.
      // Audio sample written = 187 out of 195.
      // Video sample written = 93 out of 127.
      // Output is still a valid MP4 file.
      FakeExtractorOutput fakeExtractorOutput =
          TestUtil.extractAllSamplesFromFilePath(
              new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputPath));
      DumpFileAsserts.assertOutput(
          context,
          fakeExtractorOutput,
          MuxerTestUtil.getExpectedMp4DumpFilePath("partial_" + MP4_ASSET_720P_4_SECOND_HDR10.uri));
    }
  }

  @Test
  public void createMp4File_withSameTracksOffset_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 200L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 300L, /* isVideo= */ true);
    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);

      // Add same track again but with different samples.
      int track2 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track2, track2Sample1.first, track2Sample1.second);
      mp4Muxer.writeSampleData(track2, track2Sample2.first, track2Sample2.second);
    }

    // Presentation timestamps in dump file are:
    // Track 1 Sample 1 = 0L
    // Track 1 Sample 2 = 100L
    // Track 2 Sample 1 = 0L
    // Track 2 Sample 2 = 200L
    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_same_tracks_offset.mp4"));
  }

  @Test
  public void createMp4File_withDifferentTracksOffset_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 200L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);

      // Add same track again but with different samples.
      int track2 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track2, track2Sample1.first, track2Sample1.second);
      mp4Muxer.writeSampleData(track2, track2Sample2.first, track2Sample2.second);
    }

    // The presentation time of second track's first sample is retained through edit box.
    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_different_tracks_offset.mp4"));
  }

  @Test
  public void createMp4File_withAudioEAc3Joc_createsDec3Box() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    byte[] expectedDec3Payload = new byte[] {0x00, 0x00, 0x00, 0x03, 0x00};
    Format eac3JocFormat =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setInitializationData(ImmutableList.of(expectedDec3Payload))
            .build();
    Pair<ByteBuffer, BufferInfo> sampleAndInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ false);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int audioTrack = mp4Muxer.addTrack(eac3JocFormat);
      mp4Muxer.writeSampleData(audioTrack, sampleAndInfo.first, sampleAndInfo.second);
    }

    FakeExtractorOutput extractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    Format extractedFormat = checkNotNull(extractorOutput.trackOutputs.valueAt(0).lastFormat);
    assertThat(extractedFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_E_AC3);
    assertThat(extractedFormat.initializationData).hasSize(1);
    assertThat(extractedFormat.initializationData.get(0)).isEqualTo(expectedDec3Payload);
  }

  @Test
  public void createMp4File_withPcmCBox_writesAndExtractsCorrectSamples(
      @TestParameter(valuesProvider = PcmCEncodingValuesProvider.class) @C.PcmEncoding
          int pcmEncoding)
      throws Exception {
    File outputFile = temporaryFolder.newFile();
    Format pcmFormat = getPcmFormat(pcmEncoding, /* channels= */ 1, /* sampleRate= */ 48_000);
    ByteBuffer sampleBuffer = getTestSamplesForEncoding(pcmEncoding);
    byte[] sampleData = createByteArray(sampleBuffer.duplicate());
    BufferInfo bufferInfo =
        new BufferInfo(/* presentationTimeUs= */ 0L, sampleData.length, C.BUFFER_FLAG_KEY_FRAME);

    try (Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFile.getPath())).build()) {
      int audioTrack = mp4Muxer.addTrack(pcmFormat);
      mp4Muxer.writeSampleData(audioTrack, sampleBuffer, bufferInfo);
    }

    FakeExtractorOutput extractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFile.getPath());
    FakeTrackOutput trackOutput = extractorOutput.trackOutputs.valueAt(0);
    Format extractedFormat = checkNotNull(trackOutput.lastFormat);
    assertThat(extractedFormat.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(extractedFormat.pcmEncoding).isEqualTo(pcmEncoding);
    assertThat(trackOutput.getSampleData(/* index= */ 0)).isEqualTo(sampleData);
  }

  @Test
  public void addTrack_with8BitPcm_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format pcmFormat =
        getPcmFormat(C.ENCODING_PCM_8BIT, /* channels= */ 1, /* sampleRate= */ 48_000);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      MuxerException exception =
          assertThrows(MuxerException.class, () -> mp4Muxer.addTrack(pcmFormat));

      assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  public void createMp4File_withNegativeTracksOffset_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 300L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);
      mp4Muxer.writeSampleData(track1, track1Sample3.first, track1Sample3.second);
    }

    // Presentation timestamps in dump file are:
    // Track 1 Sample 1 = -100L
    // Track 1 Sample 2 = 100L
    // Track 1 Sample 3 = 300L
    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_negative_tracks_offset.mp4"));
  }

  @Test
  public void createMp4File_withOutOfOrderBframes_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 3_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 1_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample4 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 2_000L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);
      mp4Muxer.writeSampleData(track1, track1Sample3.first, track1Sample3.second);
      mp4Muxer.writeSampleData(track1, track1Sample4.first, track1Sample4.second);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_b_frame.mp4"));
  }

  @Test
  public void createMp4File_withOutOfOrderBframesLargePresentationTimestamps_matchesExpected()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_000_000_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_000_273_908L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_000_132_928L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample4 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_000_033_192L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_001_000_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_001_273_908L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_001_132_928L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track2Sample4 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 23_001_033_192L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);
      mp4Muxer.writeSampleData(track1, track1Sample3.first, track1Sample3.second);
      mp4Muxer.writeSampleData(track1, track1Sample4.first, track1Sample4.second);
      int track2 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track2, track2Sample1.first, track2Sample1.second);
      mp4Muxer.writeSampleData(track2, track2Sample2.first, track2Sample2.second);
      mp4Muxer.writeSampleData(track2, track2Sample3.first, track2Sample3.second);
      mp4Muxer.writeSampleData(track2, track2Sample4.first, track2Sample4.second);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_b_frame_large_pts.mp4"));
  }

  @Test
  public void createMp4File_withOneTrackEmpty_doesNotWriteEmptyTrack() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> track1Sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> track1Sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track1 = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track1, track1Sample1.first, track1Sample1.second);
      mp4Muxer.writeSampleData(track1, track1Sample2.first, track1Sample2.second);
      // Add same track again but without any samples.
      mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    }

    // The FakeExtractorOutput omits tracks with no samples so the dump file will be the same
    // with/without the empty track. Hence used DumpableMp4Box instead.
    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    // Output contains only one trak box.
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_without_empty_track.mp4"));
  }

  @Test
  public void writeMp4File_withLargeNumberOfSamples_writesMoovBoxAtTheEndAndFreeBoxAtStart()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int trackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      for (int i = 0; i < 50_000; i++) {
        Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
            getFakeSampleAndSampleInfo(/* presentationTimeUs= */ i, /* isVideo= */ true);
        muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
      }
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "mp4_with_moov_at_the_end_and_free_box_at_start.mp4"));
  }

  @Test
  public void writeMp4File_withAttemptStreamableMp4SetToFalse_writesMoovBoxAtTheEndAndNoFreeBox()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setAttemptStreamableOutputEnabled(false)
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int trackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      for (int i = 0; i < 1_000; i++) {
        Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
            getFakeSampleAndSampleInfo(/* presentationTimeUs= */ i, /* isVideo= */ true);
        muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
      }
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_moov_at_the_end_and_no_free_box.mp4"));
  }

  @Test
  public void
      createMp4Muxer_withMp4WithAuxiliaryTracksExtensionFileFormatButWithoutCacheFileProvider_throws()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
                .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
                .build());
  }

  @Test
  public void
      writeMp4File_withMp4WithAuxiliaryTracksExtensionFileFormatAndAuxiliaryTracks_writesAxteBox()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    String cacheFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setCacheFileSupplier(() -> cacheFilePath)
            .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
            .setMp4AtFileParameters(
                new Mp4Muxer.Mp4AtFileParameters(/* shouldInterleaveSamples= */ false))
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    DumpableMp4Box outputFileDumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    // 1 track is written in the outer moov box and 2 tracks are written in the axte.moov box.
    DumpFileAsserts.assertOutput(
        context,
        outputFileDumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_auxiliary_tracks_in_axte.box"));
  }

  @Test
  public void writeMp4File_withDefaultFileFormatAndAuxiliaryTracks_doesNotWriteAxteBox()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    DumpableMp4Box outputFileDumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    // All 3 tracks are written in the outer moov box and no axte box.
    DumpFileAsserts.assertOutput(
        context,
        outputFileDumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_auxiliary_tracks_without_axte.box"));
  }

  @Test
  public void
      writeMp4File_withMp4WithAuxiliaryTracksExtensionFileFormatAndAuxiliaryVideoTracks_primaryVideoTracksMatchesExpected()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    String cacheFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setCacheFileSupplier(() -> cacheFilePath)
            .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
            .setMp4AtFileParameters(
                new Mp4Muxer.Mp4AtFileParameters(/* shouldInterleaveSamples= */ false))
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    FakeExtractorOutput primaryTracksOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // The Mp4Extractor extracts primary tracks by default.
    DumpFileAsserts.assertOutput(
        context,
        primaryTracksOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_primary_tracks.mp4"));
  }

  @Test
  public void
      writeMp4File_withMp4WithAuxiliaryTracksExtensionFileFormatAndAuxiliaryTracks_auxiliaryTracksMatchesExpected()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    String cacheFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setCacheFileSupplier(() -> cacheFilePath)
            .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
            .setMp4AtFileParameters(
                new Mp4Muxer.Mp4AtFileParameters(/* shouldInterleaveSamples= */ false))
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    FakeExtractorOutput auxiliaryTracksOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(
                new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS),
            outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        auxiliaryTracksOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_auxiliary_tracks.mp4"));
  }

  @Test
  public void
      writeMp4File_withMp4WithAuxiliaryTracksExtensionFileFormatAndAuxiliaryTracksAndShouldInterleaveSamples_primaryVideoTracksMatchesExpected()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
            .setMp4AtFileParameters(
                new Mp4Muxer.Mp4AtFileParameters(/* shouldInterleaveSamples= */ true))
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    FakeExtractorOutput primaryTracksOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // The Mp4Extractor extracts primary tracks by default.
    DumpFileAsserts.assertOutput(
        context,
        primaryTracksOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "mp4_with_primary_tracks_when_auxiliary_track_samples_interleaved.mp4"));
  }

  @Test
  public void
      writeMp4File_withMp4WithAuxiliaryTracksExtensionFileFormatAndAuxiliaryTracksAndShouldInterleaveSamples_auxiliaryTracksMatchesExpected()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setOutputFileFormat(FILE_FORMAT_MP4_WITH_AUXILIARY_TRACKS_EXTENSION)
            .setMp4AtFileParameters(
                new Mp4Muxer.Mp4AtFileParameters(/* shouldInterleaveSamples= */ true))
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int primaryVideoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int sharpVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_ORIGINAL)
                  .build());
      int depthLinearVideoTrackId =
          muxer.addTrack(
              FAKE_VIDEO_FORMAT
                  .buildUpon()
                  .setRoleFlags(C.ROLE_FLAG_AUXILIARY)
                  .setAuxiliaryTrackType(C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR)
                  .build());
      writeFakeSamples(muxer, primaryVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, sharpVideoTrackId, /* sampleCount= */ 5);
      writeFakeSamples(muxer, depthLinearVideoTrackId, /* sampleCount= */ 5);
    }

    FakeExtractorOutput auxiliaryTracksOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(
                new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS),
            outputFilePath);
    DumpFileAsserts.assertOutput(
        context,
        auxiliaryTracksOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "mp4_with_auxiliary_tracks_when_auxiliary_track_samples_interleaved.mp4"));
  }

  @Test
  public void
      createMp4File_withLastSampleDurationBehaviorUsingEndOfStreamFlag_writesSamplesWithCorrectDurations()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 200L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample4 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 300L, /* isVideo= */ true);
    long expectedDurationUs = 1_000L;

    try (Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setLastSampleDurationBehavior(
                LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS)
            .build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track, sample1.first, sample1.second);
      mp4Muxer.writeSampleData(track, sample2.first, sample2.second);
      mp4Muxer.writeSampleData(track, sample3.first, sample3.second);
      mp4Muxer.writeSampleData(track, sample4.first, sample4.second);
      // Write end of stream sample.
      BufferInfo endOfStreamBufferInfo =
          new BufferInfo(
              /* presentationTimeUs= */ expectedDurationUs,
              /* size= */ 0,
              C.BUFFER_FLAG_END_OF_STREAM);
      mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_VIDEO))
        .assertSampleCount(4);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(expectedDurationUs);
  }

  @Test
  public void
      createMp4File_withLastSampleDurationBehaviorUsingEndOfStreamFlagButNoEndOfStreamSample_writesExpectedDurationForTheLastSample()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 200L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample4 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 300L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setLastSampleDurationBehavior(
                LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS)
            .build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track, sample1.first, sample1.second);
      mp4Muxer.writeSampleData(track, sample2.first, sample2.second);
      mp4Muxer.writeSampleData(track, sample3.first, sample3.second);
      mp4Muxer.writeSampleData(track, sample4.first, sample4.second);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_VIDEO))
        .assertSampleCount(4);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(400L);
  }

  @Test
  public void createMp4File_withSampleBatchingDisabled_matchesExpected() throws Exception {
    String outputPath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputPath))
            .setSampleBatchingEnabled(false)
            .build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(context, mp4Muxer, MP4_ASSET_720P_4_SECOND_HDR10.uri);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputPath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "sample_batching_disabled_" + MP4_ASSET_720P_4_SECOND_HDR10.uri));
  }

  @Test
  public void createMp4File_withSampleBatchingAndAttemptStreamableOutputDisabled_matchesExpected()
      throws Exception {
    String outputPath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputPath))
            .setSampleBatchingEnabled(false)
            .setAttemptStreamableOutputEnabled(false)
            .build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      feedInputDataToMuxer(context, mp4Muxer, MP4_ASSET_720P_4_SECOND_HDR10.uri);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputPath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "sample_batching_and_attempt_streamable_output_disabled_"
                + MP4_ASSET_720P_4_SECOND_HDR10.uri));
  }

  @Test
  public void
      writeMp4File_withSomeFreeSpaceAfterFileTypeBox_reservesExpectedFreeSpaceAndWritesMoovBoxAfterIt()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .experimentalSetFreeSpaceAfterFileTypeBox(500_000)
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int trackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_some_free_space_after_ftyp.mp4"));
  }

  @Test
  public void
      writeMp4File_withSomeFreeSpaceAfterFileTypeBoxAndAttemptStreamableOutputDisabled_reservesExpectedFreeSpaceAndNoMoovBoxAfterIt()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .experimentalSetFreeSpaceAfterFileTypeBox(500)
            .setAttemptStreamableOutputEnabled(false)
            .build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int trackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "mp4_with_some_free_space_after_ftyp_and_streamable_output_disabled.mp4"));
  }

  @Test
  public void writeSampleData_updatesSampleByteBufferPosition() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> audioSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ false);
    Pair<ByteBuffer, BufferInfo> videoSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int audioTrackId = muxer.addTrack(FAKE_AUDIO_FORMAT);
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      muxer.writeSampleData(audioTrackId, audioSampleInfo.first, audioSampleInfo.second);
      muxer.writeSampleData(videoTrackId, videoSampleInfo.first, videoSampleInfo.second);
    }

    assertThat(audioSampleInfo.first.remaining()).isEqualTo(0);
    assertThat(videoSampleInfo.first.remaining()).isEqualTo(0);
  }

  @Test
  public void writeMp4File_withSomeMetadataTrack_writesAsTextMetadataTrack() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // Fake metadata payload
    byte[] sampleData = new byte[] {0x05, 0x06, 0x07, 0x08};
    Format metadataTrackFormat =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_META).build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      // Add the metadata track.
      int trackId = muxer.addTrack(metadataTrackFormat);
      // Write fake metadata track samples.
      for (int i = 0; i < 5; i++) {
        muxer.writeSampleData(
            trackId,
            ByteBuffer.wrap(sampleData),
            new BufferInfo(
                /* presentationTimeUs= */ i * 100_000L,
                /* size= */ sampleData.length,
                /* flags= */ 0));
      }
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_metadata_track.mp4"));
  }

  @Test
  public void writeMp4File_withSomeUnknownTrack_writesAsTextMetadataTrack() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // Fake metadata payload
    byte[] sampleData = new byte[] {0x05, 0x06, 0x07, 0x08};
    Format metadataTrackFormat = new Format.Builder().setSampleMimeType("xyz").build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      // Add the metadata track.
      int trackId = muxer.addTrack(metadataTrackFormat);
      // Write fake metadata samples.
      for (int i = 0; i < 5; i++) {
        muxer.writeSampleData(
            trackId,
            ByteBuffer.wrap(sampleData),
            new BufferInfo(
                /* presentationTimeUs= */ i * 100_000L,
                /* size= */ sampleData.length,
                /* flags= */ 0));
      }
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("mp4_with_unknown_track.mp4"));
  }

  @Test
  public void writeMp4File_withT35MetadataTrack_matchesExpected() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // ITU-T T.35 prefix: country code, provider code, etc.
    byte[] t35Prefix = new byte[] {0x00, 0x01, 0x02, 0x03, 0x04};
    // Fake metadata payload
    byte[] t35SampleData = new byte[] {0x05, 0x06, 0x07, 0x08};
    Format t35Format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
            .setInitializationData(ImmutableList.of(t35Prefix))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      // Add the T.35 metadata track.
      int t35TrackId = muxer.addTrack(t35Format);
      // Feed primary video/audio tracks from an existing asset.
      feedInputDataToMuxer(context, muxer, MP4_ASSET_AV1_VIDEO.uri);
      // Write fake T.35 metadata samples.
      for (int i = 0; i < 5; i++) {
        muxer.writeSampleData(
            t35TrackId,
            ByteBuffer.wrap(t35SampleData),
            new BufferInfo(
                /* presentationTimeUs= */ i * 100_000L,
                /* size= */ t35SampleData.length,
                /* flags= */ 0));
      }
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), checkNotNull(outputFilePath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedDumpFilePath("mp4_with_t35_metadata.mp4"));
  }

  @Test
  public void writeMp4File_withT35MetadataTrack_matchesExpectedBoxStructure() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // ITU-T T.35 prefix: country code, provider code, etc.
    byte[] t35Prefix = new byte[] {0x00, 0x01, 0x02, 0x03, 0x04};
    // Fake metadata payload
    byte[] t35SampleData = new byte[] {0x05, 0x06, 0x07, 0x08};
    Format t35Format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
            .setInitializationData(ImmutableList.of(t35Prefix))
            .build();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      // Add the T.35 metadata track.
      int t35TrackId = muxer.addTrack(t35Format);
      // Feed primary video/audio tracks from an existing asset.
      feedInputDataToMuxer(context, muxer, MP4_ASSET_AV1_VIDEO.uri);
      // Write fake T.35 metadata samples.
      for (int i = 0; i < 5; i++) {
        muxer.writeSampleData(
            t35TrackId,
            ByteBuffer.wrap(t35SampleData),
            new BufferInfo(
                /* presentationTimeUs= */ i * 100_000L,
                /* size= */ t35SampleData.length,
                /* flags= */ 0));
      }
    }

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedDumpFilePath("mp4_with_t35_metadata.box"));
  }

  @Test
  public void writeMp4File_withT35MetadataTrackReferencingVideoTrack_matchesExpectedBoxStructure()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    writeMp4FileWithT35MetadataTrackReference(outputFilePath, Mp4Muxer.TRACK_REFERENCE_TYPE_CDSC);

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    // Last `trak` box (corresponding to T35 metadata track) contains `tref` box.
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedDumpFilePath(
            "mp4_with_t35_metadata_track_referencing_video_track.box"));
  }

  @Test
  public void
      writeMp4File_withT35MetadataTrackRndrReferencingVideoTrack_matchesExpectedBoxStructure()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    writeMp4FileWithT35MetadataTrackReference(outputFilePath, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR);

    DumpableMp4Box dumpableBox =
        new DumpableMp4Box(ByteBuffer.wrap(TestUtil.getByteArrayFromFilePath(outputFilePath)));
    // Last `trak` box (corresponding to T35 metadata track) contains `tref` box.
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedDumpFilePath(
            "mp4_with_t35_metadata_track_rndr_referencing_video_track.box"));
  }

  @Test
  public void createMp4File_withRndrTrackEndingEarly_endsRndrTrackWithReferencedTrack()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      // The rndr track is added first, so it references a track that is added after it.
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 40_000L, 120_000L);
      writeFakeSamplesAtTimestamps(
          muxer, videoTrackId, 0L, 40_000L, 80_000L, 120_000L, 160_000L, 200_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // The last video sample duplicates the previous sample duration.
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(240_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(240_000L);
  }

  @Test
  public void createMp4File_withRndrTrackAndReferencedTrackEndOfStream_endsRndrTrackAtEndOfStream()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(muxer, videoTrackId, 0L, 40_000L, 80_000L, 120_000L);
      muxer.writeSampleData(
          videoTrackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 300_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 40_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(300_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(300_000L);
  }

  @Test
  public void createMp4File_withRndrTrackGapTooLongForSampleDuration_keepsPreviousSampleDuration()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    long fourHoursUs = 4L * 60 * 60 * C.MICROS_PER_SECOND;

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(muxer, videoTrackId, 0L, fourHoursUs, 2 * fourHoursUs);
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 1_000_000L, 2_000_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // The video ends at 12 hours, which is too far after the last T35 sample for a 32-bit sample
    // duration at 90 kHz.
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO))
        .isEqualTo(3 * fourHoursUs);
    // So the last T35 sample keeps the previous 1 s duration, and the T35 track ends at 3 s.
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(3_000_000L);
  }

  @Test
  public void createMp4File_withRndrTrackEndOfStream_endsRndrTrackAtOwnEndOfStream()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(muxer, videoTrackId, 0L, 40_000L, 80_000L, 120_000L);
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 40_000L);
      muxer.writeSampleData(
          t35TrackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 60_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // The last video sample repeats the previous 40 ms duration, and the T35 track ends at its own
    // end of stream sample.
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(160_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(60_000L);
  }

  @Test
  public void
      createMp4File_withRndrTrackAndLastSampleDurationSetToZero_setsLastSampleDurationToZero()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath))
            .setLastSampleDurationBehavior(Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO)
            .build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(
          muxer, videoTrackId, 0L, 40_000L, 80_000L, 120_000L, 160_000L, 200_000L);
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 40_000L, 120_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(200_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(120_000L);
  }

  @Test
  public void
      createMp4File_withRndrTrackAndReferencedTrackBFrames_endsRndrTrackWithReferencedTrack()
          throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      // Video samples in decode order. The largest presentation timestamp is not the last one.
      writeFakeSamplesAtTimestamps(
          muxer, videoTrackId, 0L, 120_000L, 40_000L, 80_000L, 240_000L, 160_000L, 200_000L);
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, 0L, 40_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(280_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(280_000L);
  }

  // An rndr track with only negative samples and no own EOS stretches to the referenced track end.
  @Test
  public void createMp4File_rndrTrackNegativePts_endsWithReferencedTrack() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      writeFakeSamplesAtTimestamps(muxer, videoTrackId, -200_000L, 0L, 100_000L, 200_000L);
      // Single sample before presentation start and no explicit EOS buffer on the rndr track.
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, -200_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(300_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(300_000L);
    FakeTrackOutput t35TrackOutput =
        Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_METADATA));
    assertThat(t35TrackOutput.getDurationUs()).isEqualTo(300_000L);
    assertThat(t35TrackOutput.getSampleCount()).isEqualTo(1);
    assertThat(t35TrackOutput.getSampleTimeUs(/* index= */ 0)).isEqualTo(-200_000L);
  }

  // An rndr track without its own EOS ends at the referenced video track's edit list end.
  @Test
  public void createMp4File_rndrTrackEndTrimmedVideo_endsWithEditList() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      // Video has a trailing non-keyframe P-frame after the edit list end (250 ms) in decode order.
      long[] videoTimestampsUs = {-200_000L, 0L, 100_000L, 300_000L, 200_000L};
      for (int i = 0; i < videoTimestampsUs.length; i++) {
        Pair<ByteBuffer, BufferInfo> sample =
            getFakeSampleAndSampleInfo(videoTimestampsUs[i], /* isVideo= */ true);
        int flags = i == 0 ? C.BUFFER_FLAG_KEY_FRAME : 0;
        muxer.writeSampleData(
            videoTrackId,
            sample.first,
            new BufferInfo(sample.second.presentationTimeUs, sample.second.size, flags));
      }
      muxer.writeSampleData(
          videoTrackId,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 250_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
      writeFakeSamplesAtTimestamps(muxer, t35TrackId, -200_000L);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(250_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO)).isEqualTo(250_000L);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_METADATA))
        .isEqualTo(250_000L);
  }

  @Test
  @SuppressLint("WrongConstant") // Intentionally assigned wrong constant.
  public void addTrackReference_withUnsupportedTrackReferenceType_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int firstTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      int secondTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      assertThrows(
          IllegalArgumentException.class,
          () ->
              muxer.addTrackReference(
                  firstTrackId, /* referenceType= */ 1234, ImmutableList.of(secondTrackId)));
    }
  }

  private static void writeMp4FileWithT35MetadataTrackReference(
      String outputFilePath, @Mp4Muxer.TrackReferenceType int referenceType)
      throws FileNotFoundException, MuxerException {
    try (Mp4Muxer muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 1_000_000L,
              /* modificationTimestampSeconds= */ 5_000_000L));
      int videoTrackId = muxer.addTrack(FAKE_VIDEO_FORMAT);
      writeFakeSamples(muxer, videoTrackId, /* sampleCount= */ 5);
      int audioTrackId = muxer.addTrack(FAKE_AUDIO_FORMAT);
      writeFakeSamples(muxer, audioTrackId, /* sampleCount= */ 5);
      int t35TrackId = muxer.addTrack(FAKE_T35_FORMAT);
      writeFakeSamples(muxer, t35TrackId, /* sampleCount= */ 5);
      muxer.addTrackReference(t35TrackId, referenceType, ImmutableList.of(videoTrackId));
    }
  }

  private static void writeFakeSamples(Mp4Muxer muxer, int trackId, int sampleCount)
      throws MuxerException {
    for (int i = 0; i < sampleCount; i++) {
      Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
          getFakeSampleAndSampleInfo(/* presentationTimeUs= */ i, /* isVideo= */ true);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }
  }

  private static long getOnlyTrackDurationUs(
      FakeExtractorOutput fakeExtractorOutput, @C.TrackType int trackType) {
    return Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(trackType))
        .getDurationUs();
  }

  private static void writeFakeSamplesAtTimestamps(
      Mp4Muxer muxer, int trackId, long... presentationTimesUs) throws MuxerException {
    for (long presentationTimeUs : presentationTimesUs) {
      Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
          getFakeSampleAndSampleInfo(presentationTimeUs, /* isVideo= */ true);
      muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    }
  }

  @Test
  public void writeMp4File_onlyEndOfStreamSample_doesNotCrash() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      BufferInfo endOfStreamBufferInfo =
          new BufferInfo(
              /* presentationTimeUs= */ 2_000_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM);
      mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);
    }

    byte[] outputFileBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(outputFileBytes).isEmpty();
  }

  @Test
  public void writeMp4File_av1WithoutCsdAndOnlyEndOfStreamSample_doesNotCrash() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Format av1FormatWithoutCsd =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .setWidth(640)
            .setHeight(480)
            .build();
    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int track = mp4Muxer.addTrack(av1FormatWithoutCsd);
      BufferInfo endOfStreamBufferInfo =
          new BufferInfo(
              /* presentationTimeUs= */ 2_000_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM);
      mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);
    }

    byte[] outputFileBytes = TestUtil.getByteArrayFromFilePath(outputFilePath);
    assertThat(outputFileBytes).isEmpty();
  }

  // All samples before 0 with a positive EOS buffer produce a presentation lasting until EOS.
  @Test
  public void writeMp4File_negativePtsPositiveEos_setsExpectedDuration() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -400_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -200_000L, /* isVideo= */ true);
    BufferInfo endOfStreamBufferInfo =
        new BufferInfo(
            /* presentationTimeUs= */ 1_000_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
      mp4Muxer.writeSampleData(track, sample1.first, sample1.second);
      mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    // Both samples are before the presentation start (at -400 ms and -200 ms), so the presentation
    // runs from 0 to the end of stream timestamp (1 s). The extractor only outputs the sample at
    // -200 ms, because it is the last key frame at or before the start of the presentation.
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleCount()).isEqualTo(1);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleTimeUs(/* index= */ 0))
        .isEqualTo(-200_000L);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(1_000_000L);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getDurationUs()).isEqualTo(1_000_000L);
  }

  // All samples before 0 with a negative EOS timestamp leave no presentable duration.
  @Test
  public void writeMp4File_negativePtsAndNegativeEos_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -400_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -200_000L, /* isVideo= */ true);
    BufferInfo endOfStreamBufferInfo =
        new BufferInfo(
            /* presentationTimeUs= */ -100_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM);
    Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build();
    int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
    mp4Muxer.writeSampleData(track, sample1.first, sample1.second);
    mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);

    assertThrows(IllegalStateException.class, mp4Muxer::close);
  }

  @Test
  public void writeMp4File_withNoEndOfStreamAndTrackEndingBeforeZero_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -400_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -300_000L, /* isVideo= */ true);
    Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build();
    int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
    // With fewer than 3 samples, the last sample duration is 0, so the track ends at -300 ms.
    mp4Muxer.writeSampleData(track, sample1.first, sample1.second);

    assertThrows(IllegalStateException.class, mp4Muxer::close);
  }

  // Remuxes video and mebx tracks from sample_edit_list.mp4 with KEY_DURATION as the EOS buffer.
  @Test
  public void writeMp4File_editListInputWithEos_trimsToEditListDuration() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    // In sample_edit_list.mp4, the edit list trims the video track after a reference P-frame that
    // is still output by the extractor (case: trailing samples completely outside the edit list),
    // and the 1-sample mebx tracks start before 0 (case: all samples outside the edit list). For
    // these tracks, KEY_DURATION is the edited presentation duration, so it is passed as the end
    // of stream timestamp. The audio track is skipped because the extractor outputs its samples
    // without applying the edit list (it uses gapless metadata instead), so KEY_DURATION does not
    // match its sample timestamps.
    // KEY_DURATION is the edit list duration of the input (2,548,333 us). The output stores it in
    // the movie timescale (10,000 Hz), so it reads back as 2,548,300 us.
    long expectedDurationUs = 2_548_300L;
    MediaExtractorCompat extractor = new MediaExtractorCompat(context);
    extractor.setDataSource(Uri.parse(H265_DOLBY_VISION_MP4_ASSET.uri), /* offset= */ 0);
    // Remux the video and mebx tracks with their original timestamps (skipping audio), then write
    // an end of stream buffer at KEY_DURATION for each remuxed track.
    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      mp4Muxer.addMetadataEntry(
          new Mp4TimestampData(
              /* creationTimestampSeconds= */ 100_000_000L,
              /* modificationTimestampSeconds= */ 500_000_000L));
      int[] trackMapping = new int[extractor.getTrackCount()];
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        Format format = MediaFormatUtil.createFormatFromMediaFormat(extractor.getTrackFormat(i));
        if (MimeTypes.isAudio(format.sampleMimeType)) {
          trackMapping[i] = C.INDEX_UNSET;
          continue;
        }
        trackMapping[i] = mp4Muxer.addTrack(format);
        extractor.selectTrack(i);
      }
      do {
        int sampleSize = (int) extractor.getSampleSize();
        ByteBuffer sampleBuffer = ByteBuffer.allocateDirect(sampleSize);
        int unused = extractor.readSampleData(sampleBuffer, /* offset= */ 0);
        sampleBuffer.rewind();
        mp4Muxer.writeSampleData(
            trackMapping[extractor.getSampleTrackIndex()],
            sampleBuffer,
            new BufferInfo(
                extractor.getSampleTime(),
                sampleSize,
                getBufferFlagsFromMediaCodecFlags(extractor.getSampleFlags())));
      } while (extractor.advance());
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        if (trackMapping[i] == C.INDEX_UNSET) {
          continue;
        }
        long durationUs = extractor.getTrackFormat(i).getLong(MediaFormat.KEY_DURATION);
        mp4Muxer.writeSampleData(
            trackMapping[i],
            ByteBuffer.allocateDirect(0),
            new BufferInfo(durationUs, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
      }
    } finally {
      extractor.release();
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(
                new DefaultSubtitleParserFactory(), Mp4Extractor.FLAG_EMIT_RAW_MEBX_DATA),
            outputFilePath);
    int mebxTrackCount = 0;
    for (int i = 0; i < fakeExtractorOutput.trackOutputs.size(); i++) {
      FakeTrackOutput trackOutput = fakeExtractorOutput.trackOutputs.valueAt(i);
      if (Objects.equals(
          checkNotNull(trackOutput.lastFormat).sampleMimeType, MimeTypes.APPLICATION_MEBX)) {
        mebxTrackCount++;
      }
      assertThat(trackOutput.getDurationUs()).isEqualTo(expectedDurationUs);
    }
    assertThat(mebxTrackCount).isGreaterThan(0);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(expectedDurationUs);
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedMp4DumpFilePath("sample_edit_list.mp4_with_end_of_stream"));
  }

  @Test
  public void writeMp4File_it35AssetWithEditList_trimsToEditListDuration() throws Exception {
    // Shift IT35_MP4_ASSET samples by -200 ms and trim at 500 ms so both video and it35 tracks
    // have negative pre-roll samples and trailing samples past the edit list end.
    long startShiftUs = -200_000L;
    long expectedDurationUs = 500_000L;
    String outputFilePath = temporaryFolder.newFile().getPath();
    MediaExtractorCompat extractor = new MediaExtractorCompat(context);
    extractor.setDataSource(Uri.parse(IT35_MP4_ASSET.uri), /* offset= */ 0);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int[] trackMapping = new int[extractor.getTrackCount()];
      int videoTrackId = C.INDEX_UNSET;
      int t35TrackId = C.INDEX_UNSET;
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        Format format = MediaFormatUtil.createFormatFromMediaFormat(extractor.getTrackFormat(i));
        int muxerTrackId = mp4Muxer.addTrack(format);
        trackMapping[i] = muxerTrackId;
        if (MimeTypes.isVideo(format.sampleMimeType)) {
          videoTrackId = muxerTrackId;
        } else if (Objects.equals(format.sampleMimeType, MimeTypes.APPLICATION_ITUT_T35)) {
          t35TrackId = muxerTrackId;
        }
        extractor.selectTrack(i);
      }
      assertThat(videoTrackId).isNotEqualTo(C.INDEX_UNSET);
      assertThat(t35TrackId).isNotEqualTo(C.INDEX_UNSET);
      mp4Muxer.addTrackReference(
          t35TrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR, ImmutableList.of(videoTrackId));
      do {
        int sampleSize = (int) extractor.getSampleSize();
        ByteBuffer sampleBuffer = ByteBuffer.allocateDirect(sampleSize);
        int unused = extractor.readSampleData(sampleBuffer, /* offset= */ 0);
        sampleBuffer.rewind();
        mp4Muxer.writeSampleData(
            trackMapping[extractor.getSampleTrackIndex()],
            sampleBuffer,
            new BufferInfo(
                extractor.getSampleTime() + startShiftUs,
                sampleSize,
                getBufferFlagsFromMediaCodecFlags(extractor.getSampleFlags())));
      } while (extractor.advance());
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        mp4Muxer.writeSampleData(
            trackMapping[i],
            ByteBuffer.allocateDirect(0),
            new BufferInfo(expectedDurationUs, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
      }
    } finally {
      extractor.release();
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(expectedDurationUs);
    assertThat(getOnlyTrackDurationUs(fakeExtractorOutput, C.TRACK_TYPE_VIDEO))
        .isEqualTo(expectedDurationUs);
    FakeTrackOutput t35TrackOutput =
        Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_METADATA));
    assertThat(checkNotNull(t35TrackOutput.lastFormat).sampleMimeType)
        .isEqualTo(MimeTypes.APPLICATION_ITUT_T35);
    assertThat(t35TrackOutput.getDurationUs()).isEqualTo(expectedDurationUs);
    assertThat(t35TrackOutput.getSampleCount()).isGreaterThan(0);
    assertThat(t35TrackOutput.getSampleTimeUs(/* index= */ 0)).isLessThan(0L);
    assertThat(t35TrackOutput.getSampleTimeUs(t35TrackOutput.getSampleCount() - 1))
        .isLessThan(expectedDurationUs);
  }

  @Test
  public void close_withInvalidTrackDuration_stillClosesOutput() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                new FailingCloseSeekableMuxerOutput(
                    SeekableMuxerOutput.of(temporaryFolder.newFile().getPath())))
            .build();
    int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -400_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -300_000L, /* isVideo= */ true);
    // Without an end of stream buffer, the track ends before 0, which is invalid.
    mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
    mp4Muxer.writeSampleData(track, sample1.first, sample1.second);

    IllegalStateException exception = assertThrows(IllegalStateException.class, mp4Muxer::close);

    // The output close failure is attached to the exception, so the output was still closed.
    assertThat(exception.getSuppressed()).hasLength(1);
    assertThat(exception.getSuppressed()[0]).hasMessageThat().isEqualTo(CLOSE_FAILURE_MESSAGE);
  }

  @Test
  public void writeMp4File_withNoEndOfStreamAndTrackEndingAtZero_throws() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -300_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -200_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ -100_000L, /* isVideo= */ true);
    Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build();
    int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
    mp4Muxer.writeSampleData(track, sample1.first, sample1.second);
    // The last sample duration duplicates the previous one, so the track ends exactly at 0.
    mp4Muxer.writeSampleData(track, sample2.first, sample2.second);

    assertThrows(IllegalStateException.class, mp4Muxer::close);
  }

  @Test
  public void writeMp4File_withSingleSampleAtZeroAndNoEndOfStream_doesNotThrow() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track, sample.first, sample.second);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleCount()).isEqualTo(1);
  }

  // An EOS timestamp earlier than the last sample PTS trims presentation duration via an edit list.
  @Test
  public void writeMp4File_eosBeforeLastSample_trimsWithEditList() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Pair<ByteBuffer, BufferInfo> sample0 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample1 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 100_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample2 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 300_000L, /* isVideo= */ true);
    Pair<ByteBuffer, BufferInfo> sample3 =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 200_000L, /* isVideo= */ true);
    BufferInfo endOfStreamBufferInfo =
        new BufferInfo(
            /* presentationTimeUs= */ 250_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM);

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int track = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
      mp4Muxer.writeSampleData(track, sample0.first, sample0.second);
      mp4Muxer.writeSampleData(
          track,
          sample1.first,
          new BufferInfo(sample1.second.presentationTimeUs, sample1.second.size, /* flags= */ 0));
      mp4Muxer.writeSampleData(
          track,
          sample2.first,
          new BufferInfo(sample2.second.presentationTimeUs, sample2.second.size, /* flags= */ 0));
      mp4Muxer.writeSampleData(
          track,
          sample3.first,
          new BufferInfo(sample3.second.presentationTimeUs, sample3.second.size, /* flags= */ 0));
      mp4Muxer.writeSampleData(track, ByteBuffer.allocate(0), endOfStreamBufferInfo);
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);
    assertThat(fakeExtractorOutput.seekMap.getDurationUs()).isEqualTo(250_000L);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getDurationUs()).isEqualTo(250_000L);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleCount()).isEqualTo(4);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleTimeUs(/* index= */ 2))
        .isEqualTo(300_000L);
    assertThat(fakeExtractorOutput.trackOutputs.get(0).getSampleTimeUs(/* index= */ 3))
        .isEqualTo(200_000L);
  }

  @Test
  public void writeSampleData_withIdenticallySizedAudioSamples_parsesCleanlyWithMp4Extractor()
      throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();

    try (Mp4Muxer mp4Muxer = new Mp4Muxer.Builder(SeekableMuxerOutput.of(outputFilePath)).build()) {
      int audioTrack = mp4Muxer.addTrack(FAKE_AUDIO_FORMAT);

      // Write 20 audio samples with uniform 100-byte size.
      for (int i = 0; i < 20; i++) {
        ByteBuffer sampleData = ByteBuffer.allocate(100);
        BufferInfo bufferInfo =
            new BufferInfo(
                /* presentationTimeUs= */ i * 20_000L,
                /* size= */ 100,
                /* flags= */ C.BUFFER_FLAG_KEY_FRAME);
        mp4Muxer.writeSampleData(audioTrack, sampleData, bufferInfo);
      }
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(
            new Mp4Extractor(new DefaultSubtitleParserFactory()), outputFilePath);

    assertThat(fakeExtractorOutput.numberOfTracks).isEqualTo(1);
    assertThat(fakeExtractorOutput.seekMap).isNotNull();
  }

  @Test
  public void addTrack_afterClose_throws() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    mp4Muxer.close();

    assertThrows(IllegalStateException.class, () -> mp4Muxer.addTrack(FAKE_AUDIO_FORMAT));
  }

  @Test
  public void writeSampleData_afterClose_throws() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    int trackId = mp4Muxer.addTrack(FAKE_AUDIO_FORMAT);
    mp4Muxer.close();
    BufferInfo bufferInfo =
        new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 0, /* flags= */ 0);
    ByteBuffer sampleData = ByteBuffer.allocate(0);

    assertThrows(
        IllegalStateException.class,
        () -> mp4Muxer.writeSampleData(trackId, sampleData, bufferInfo));
  }

  @Test
  public void addMetadataEntry_afterClose_throws() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    mp4Muxer.close();
    Mp4OrientationData orientationData = new Mp4OrientationData(/* orientation= */ 90);

    assertThrows(IllegalStateException.class, () -> mp4Muxer.addMetadataEntry(orientationData));
  }

  @Test
  public void addTrackReference_afterClose_throws() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                SeekableMuxerOutput.of(new FileOutputStream(temporaryFolder.newFile())))
            .build();
    int videoTrackId = mp4Muxer.addTrack(FAKE_VIDEO_FORMAT);
    int audioTrackId = mp4Muxer.addTrack(FAKE_AUDIO_FORMAT);
    mp4Muxer.close();
    ImmutableList<Integer> referencedTrackIds = ImmutableList.of(videoTrackId);

    assertThrows(
        IllegalStateException.class,
        () ->
            mp4Muxer.addTrackReference(
                audioTrackId, Mp4Muxer.TRACK_REFERENCE_TYPE_CDSC, referencedTrackIds));
  }

  @Test
  public void close_afterClose_doesNotChangeOutput() throws Exception {
    String outputFilePath = temporaryFolder.newFile().getPath();
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(SeekableMuxerOutput.of(new FileOutputStream(outputFilePath))).build();
    Pair<ByteBuffer, BufferInfo> sampleAndSampleInfo =
        getFakeSampleAndSampleInfo(/* presentationTimeUs= */ 0L, /* isVideo= */ false);
    int trackId = mp4Muxer.addTrack(FAKE_AUDIO_FORMAT);
    mp4Muxer.writeSampleData(trackId, sampleAndSampleInfo.first, sampleAndSampleInfo.second);
    mp4Muxer.close();
    byte[] outputAfterFirstClose = TestUtil.getByteArrayFromFilePath(outputFilePath);

    mp4Muxer.close();

    assertThat(TestUtil.getByteArrayFromFilePath(outputFilePath)).isEqualTo(outputAfterFirstClose);
  }

  @Test
  public void close_whenOutputCloseFails_treatsMuxerAsClosed() throws Exception {
    Mp4Muxer mp4Muxer =
        new Mp4Muxer.Builder(
                new FailingCloseSeekableMuxerOutput(
                    SeekableMuxerOutput.of(temporaryFolder.newFile().getPath())))
            .build();

    MuxerException exception = assertThrows(MuxerException.class, mp4Muxer::close);

    assertThat(exception).hasCauseThat().hasMessageThat().isEqualTo(CLOSE_FAILURE_MESSAGE);
    mp4Muxer.close();
    assertThrows(IllegalStateException.class, () -> mp4Muxer.addTrack(FAKE_AUDIO_FORMAT));
  }

  private static ByteBuffer getTestSamplesForEncoding(@C.PcmEncoding int pcmEncoding) {
    Random random = new Random(/* seed= */ 0);
    int sampleCount = 100;
    ByteBuffer sampleBuffer;
    if (pcmEncoding == C.ENCODING_PCM_DOUBLE || pcmEncoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN) {
      sampleBuffer = createByteBuffer(buildDoubleTestSamples(sampleCount, random));
    } else if (pcmEncoding == C.ENCODING_PCM_FLOAT
        || pcmEncoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN) {
      sampleBuffer = createByteBuffer(buildFloatTestSamples(sampleCount, random));
    } else {
      int bytesPerSample = getPcmFrameSize(pcmEncoding, /* channelCount= */ 1);
      byte[] rawBytes = buildTestData(sampleCount * bytesPerSample, random);
      sampleBuffer = createByteBuffer(rawBytes);
    }
    return sampleBuffer.order(
        isPcmEncodingBigEndian(pcmEncoding) ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
  }

  private static final class PcmCEncodingValuesProvider extends TestParameterValuesProvider {
    @Override
    protected ImmutableList<?> provideValues(TestParameterValuesProvider.Context context) {
      return ImmutableList.of(
          value(C.ENCODING_PCM_FLOAT).withName("ENCODING_PCM_FLOAT"),
          value(C.ENCODING_PCM_FLOAT_BIG_ENDIAN).withName("ENCODING_PCM_FLOAT_BIG_ENDIAN"),
          value(C.ENCODING_PCM_DOUBLE).withName("ENCODING_PCM_DOUBLE"),
          value(C.ENCODING_PCM_DOUBLE_BIG_ENDIAN).withName("ENCODING_PCM_DOUBLE_BIG_ENDIAN"),
          value(C.ENCODING_PCM_24BIT).withName("ENCODING_PCM_24BIT"),
          value(C.ENCODING_PCM_24BIT_BIG_ENDIAN).withName("ENCODING_PCM_24BIT_BIG_ENDIAN"),
          value(C.ENCODING_PCM_32BIT).withName("ENCODING_PCM_32BIT"),
          value(C.ENCODING_PCM_32BIT_BIG_ENDIAN).withName("ENCODING_PCM_32BIT_BIG_ENDIAN"));
    }
  }
}
