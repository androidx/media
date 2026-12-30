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

import static androidx.media3.common.util.Util.getPcmFormat;
import static androidx.media3.common.util.Util.getPcmFrameSize;
import static androidx.media3.common.util.Util.isFloatPcmEncoding;
import static androidx.media3.common.util.Util.isPcmEncodingBigEndian;
import static androidx.media3.muxer.Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS;
import static androidx.media3.muxer.Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_AUDIO_FORMAT;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_CSD_0;
import static androidx.media3.muxer.MuxerTestUtil.FAKE_VIDEO_FORMAT;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.asList;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.media.MediaCodec;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.Util;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.container.Mp4CoverArtData;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.container.XmpData;
import androidx.media3.muxer.FragmentedMp4Writer.SampleMetadata;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.DumpableMp4Box;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.io.BaseEncoding;
import com.google.common.truth.Correspondence;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link Boxes}. */
@RunWith(RobolectricTestParameterInjector.class)
public class BoxesTest {
  // A typical timescale is ~90_000. We're using 100_000 here to simplify calculations.
  // This makes one time unit equal to 10 microseconds.
  private static final int VU_TIMEBASE = 100_000;

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
  }

  @Test
  public void createTkhdBox_forVideoTrack_matchesExpected() throws IOException {
    ByteBuffer tkhdBox =
        Boxes.tkhd(
            /* trackId= */ 1,
            /* trackDurationUs= */ 500_000_000,
            /* creationTimestampSeconds= */ 1_000_000_000,
            /* modificationTimestampSeconds= */ 2_000_000_000,
            /* orientation= */ 90,
            FAKE_VIDEO_FORMAT);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(tkhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("video_track_tkhd_box"));
  }

  @Test
  public void createTkhdBox_forAudioTrack_matchesExpected() throws IOException {
    ByteBuffer tkhdBox =
        Boxes.tkhd(
            /* trackId= */ 1,
            /* trackDurationUs= */ 500_000_000,
            /* creationTimestampSeconds= */ 1_000_000_000,
            /* modificationTimestampSeconds= */ 2_000_000_000,
            /* orientation= */ 90,
            FAKE_AUDIO_FORMAT);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(tkhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("audio_track_tkhd_box"));
  }

  @Test
  public void createEdtsBox_forZeroStartTimeTrack_matchesExpected() throws IOException {
    ByteBuffer edtsBox =
        Boxes.edts(
            /* firstInputPtsUs= */ 0L,
            /* minInputPtsUs= */ 0L,
            /* presentationTrackDurationUs= */ 1_000_000L,
            /* trackDurationUs= */ 1_000_000L,
            /* mvhdTimescale= */ 10_000L,
            /* trackTimescale= */ 90_000L);

    assertThat(edtsBox.limit()).isEqualTo(0);
  }

  @Test
  public void createEdtsBox_forEndTrimmedZeroStartTimeTrack_writesElstEntry() {
    ByteBuffer edtsBox =
        Boxes.edts(
            /* firstInputPtsUs= */ 0L,
            /* minInputPtsUs= */ 0L,
            /* presentationTrackDurationUs= */ 500_000L,
            /* trackDurationUs= */ 1_000_000L,
            /* mvhdTimescale= */ 10_000L,
            /* trackTimescale= */ 90_000L);

    // edts header (8) + elst header (8) + version/flags (4) + entry_count (4) + 1 entry (20) = 44.
    assertThat(edtsBox.remaining()).isEqualTo(44);
    assertThat(edtsBox.getInt()).isEqualTo(44);
    assertThat(edtsBox.getInt()).isEqualTo(Util.getIntegerCodeForString("edts"));
    assertThat(edtsBox.getInt()).isEqualTo(36);
    assertThat(edtsBox.getInt()).isEqualTo(Util.getIntegerCodeForString("elst"));
    assertThat(edtsBox.getInt()).isEqualTo(0x01000000);
    assertThat(edtsBox.getInt()).isEqualTo(1);
    assertThat(edtsBox.getLong()).isEqualTo(5_000L);
    assertThat(edtsBox.getLong()).isEqualTo(0L);
    assertThat(edtsBox.getShort()).isEqualTo((short) 1);
    assertThat(edtsBox.getShort()).isEqualTo((short) 0);
  }

  @Test
  public void createEdtsBox_forPositiveStartTimeTrack_matchesExpected() throws IOException {
    ByteBuffer edtsBox =
        Boxes.edts(
            /* firstInputPtsUs= */ 10_000L,
            /* minInputPtsUs= */ 0L,
            /* presentationTrackDurationUs= */ 1_000_000L,
            /* trackDurationUs= */ 1_000_000L,
            /* mvhdTimescale= */ 10_000L,
            /* trackTimescale= */ 90_000L);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(edtsBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("positive_start_time_edts_box"));
  }

  @Test
  public void createEdtsBox_forNegativeStartTimeTrack_matchesExpected() throws IOException {
    ByteBuffer edtsBox =
        Boxes.edts(
            /* firstInputPtsUs= */ -10_000L,
            /* minInputPtsUs= */ -20_000L,
            /* presentationTrackDurationUs= */ 1_000_000L,
            /* trackDurationUs= */ 1_000_000L,
            /* mvhdTimescale= */ 10_000L,
            /* trackTimescale= */ 90_000L);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(edtsBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("negative_start_time_edts_box"));
  }

  @Test
  public void createMvhdBox_matchesExpected() throws IOException {
    ByteBuffer mvhdBox =
        Boxes.mvhd(
            /* nextEmptyTrackId= */ 3,
            /* creationTimestampSeconds= */ 1_000_000_000,
            /* modificationTimestampSeconds= */ 2_000_000_000,
            /* videoDurationUs= */ 5_000_000);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(mvhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("mvhd_box"));
  }

  @Test
  public void createMdhdBox_matchesExpected() throws IOException {
    ByteBuffer mdhdBox =
        Boxes.mdhd(
            /* trackDurationVu= */ 5_000_000,
            VU_TIMEBASE,
            /* creationTimestampSeconds= */ 1_000_000_000,
            /* modificationTimestampSeconds= */ 2_000_000_000,
            /* languageCode= */ "und");

    DumpableMp4Box dumpableBox = new DumpableMp4Box(mdhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("mdhd_box"));
  }

  @Test
  public void createVmhdBox_matchesExpected() throws IOException {
    ByteBuffer vmhdBox = Boxes.vmhd();

    DumpableMp4Box dumpableBox = new DumpableMp4Box(vmhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("vmhd_box"));
  }

  @Test
  public void createSmhdBox_matchesExpected() throws IOException {
    ByteBuffer smhdBox = Boxes.smhd();

    DumpableMp4Box dumpableBox = new DumpableMp4Box(smhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("smhd_box"));
  }

  @Test
  public void createNmhdBox_matchesExpected() throws IOException {
    ByteBuffer nmhdBox = Boxes.nmhd();

    DumpableMp4Box dumpableBox = new DumpableMp4Box(nmhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("nmhd_box"));
  }

  @Test
  public void createEmptyDinfBox_matchesExpected() throws IOException {
    ByteBuffer dinfBox = Boxes.dinf(Boxes.dref(Boxes.localUrl()));

    DumpableMp4Box dumpableBox = new DumpableMp4Box(dinfBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("dinf_box_empty"));
  }

  @Test
  public void createHdlrBox_matchesExpected() throws IOException {
    // Create hdlr box for video track.
    ByteBuffer hdlrBox = Boxes.hdlr(/* handlerType= */ "vide", /* handlerName= */ "VideoHandle");

    DumpableMp4Box dumpableBox = new DumpableMp4Box(hdlrBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("hdlr_box"));
  }

  @Test
  public void createUdtaBox_matchesExpected() throws IOException {
    Mp4LocationData mp4Location = new Mp4LocationData(33.0f, -120f);

    ByteBuffer udtaBox = Boxes.udta(mp4Location);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(udtaBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("udta_box"));
  }

  @Test
  public void createUdtaBox_withAltitude_containsAltitudeString() {
    Mp4LocationData mp4Location = new Mp4LocationData(33.0f, -120f, 150.5f);

    ByteBuffer udtaBox = Boxes.udta(mp4Location);

    String boxContentsString =
        new String(udtaBox.array(), udtaBox.arrayOffset(), udtaBox.remaining(), UTF_8);
    assertThat(boxContentsString).contains("+33.0000-120.0000+150.5000/");
  }

  @Test
  public void createUdtaBox_withCoverArt_writesCovrUnderMetaWithMdirHandler() {
    byte[] image = new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};

    ByteBuffer udtaBox =
        Boxes.udta(/* location= */ null, new Mp4CoverArtData(image, Mp4CoverArtData.TYPE_JPEG));

    byte[] bytes = new byte[udtaBox.remaining()];
    udtaBox.duplicate().get(bytes);
    String boxes = new String(bytes, ISO_8859_1);
    int udta = boxes.indexOf("udta");
    int meta = boxes.indexOf("meta");
    int hdlr = boxes.indexOf("hdlr");
    int mdir = boxes.indexOf("mdir");
    int ilst = boxes.indexOf("ilst");
    int covr = boxes.indexOf("covr");
    int data = boxes.indexOf("data");
    assertThat(udta).isEqualTo(4);
    assertThat(meta).isEqualTo(12);
    assertThat(hdlr).isGreaterThan(meta);
    assertThat(mdir).isGreaterThan(hdlr);
    assertThat(ilst).isGreaterThan(mdir);
    assertThat(covr).isGreaterThan(ilst);
    assertThat(data).isGreaterThan(covr);
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    // The meta box is a full box: four bytes of version and flags follow its type.
    assertThat(buffer.getInt(meta + 4)).isEqualTo(0);
    // The data box starts with the type indicator, then the locale, then the image.
    assertThat(buffer.getInt(data + 4)).isEqualTo(Mp4CoverArtData.TYPE_JPEG);
    assertThat(buffer.getInt(data + 8)).isEqualTo(0);
    assertThat(Arrays.copyOfRange(bytes, data + 12, bytes.length)).isEqualTo(image);
    // Every box size is consistent with the total.
    assertThat(buffer.getInt(0)).isEqualTo(bytes.length);
  }

  @Test
  public void createKeysBox_matchesExpected() throws Exception {
    List<MdtaMetadataEntry> metadataEntries = new ArrayList<>();
    metadataEntries.add(
        new MdtaMetadataEntry(
            "com.android.version",
            Util.getUtf8Bytes("11"),
            MdtaMetadataEntry.TYPE_INDICATOR_STRING));
    metadataEntries.add(
        new MdtaMetadataEntry(
            "com.android.capture.fps",
            Util.toByteArray(120.0f),
            MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32));

    ByteBuffer keysBox = Boxes.keys(metadataEntries);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(keysBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("keys_box"));
  }

  @Test
  public void createIlstBox_matchesExpected() throws Exception {
    List<MdtaMetadataEntry> metadataEntries = new ArrayList<>();
    metadataEntries.add(
        new MdtaMetadataEntry(
            "com.android.version",
            Util.getUtf8Bytes("11"),
            MdtaMetadataEntry.TYPE_INDICATOR_STRING));
    metadataEntries.add(
        new MdtaMetadataEntry(
            "com.android.capture.fps",
            Util.toByteArray(120.0f),
            MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32));

    ByteBuffer ilstBox = Boxes.ilst(metadataEntries);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(ilstBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("ilst_box"));
  }

  @Test
  public void createUuidBox_forXmpData_matchesExpected() throws Exception {
    ByteBuffer xmpData =
        ByteBuffer.wrap(TestUtil.getByteArray(context, "media/xmp/sample_datetime_xmp.xmp"));

    ByteBuffer xmpUuidBox = Boxes.uuid(XmpData.XMP_UUID, xmpData);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(xmpUuidBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("uuid_box_XMP"));
  }

  @Test
  public void createuuidBox_withEmptyXmpData_throws() {
    ByteBuffer xmpData = ByteBuffer.allocate(0);

    assertThrows(IllegalArgumentException.class, () -> Boxes.uuid(XmpData.XMP_UUID, xmpData));
  }

  @Test
  public void createAudioSampleEntryBox_forAac_matchesExpected() throws Exception {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setInitializationData(ImmutableList.of(FAKE_CSD_0))
            .build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_aac"));
  }

  @Test
  public void createAudioSampleEntryBox_forAmrNb_matchesExpected() throws Exception {
    Format format = FAKE_AUDIO_FORMAT.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AMR_NB).build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_amrnb"));
  }

  @Test
  public void createAudioSampleEntryBox_forAmrWb_matchesExpected() throws Exception {
    Format format = FAKE_AUDIO_FORMAT.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AMR_WB).build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_amrwb"));
  }

  @Test
  public void createAudioSampleEntryBox_forOpusWithAopusHdr_matchesExpected() throws Exception {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(
                ImmutableList.of(
                    BaseEncoding.base16()
                        .decode(
                            "414F5055534844521B000000000000004F7075734865616401063801401F00000000010402000401020305")))
            .build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_opus"));
  }

  @Test
  public void createAudioSampleEntryBox_forOpus_matchesExpected() throws Exception {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(
                ImmutableList.of(
                    BaseEncoding.base16()
                        .decode("4F7075734865616401063801401F00000000010402000401020305")))
            .build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_opus"));
  }

  @Test
  public void createAudioSampleEntryBox_forOpus_convertsOpusHeadToBigEndianDops() {
    byte[] opusHead =
        ByteBuffer.allocate(19)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".getBytes(UTF_8))
            .put((byte) 1) // Version
            .put((byte) 2) // OutputChannelCount
            .putShort((short) 312) // PreSkip
            .putInt(48_000) // InputSampleRate
            .putShort((short) 258) // OutputGain (non-palindromic 0x0102)
            .put((byte) 0) // ChannelMappingFamily
            .array();
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(opusHead))
            .build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    // dOps box payload starts at offset 44 (8 Opus box header + 28 AudioSampleEntry + 8 dOps box
    // header). Verify multi-byte fields are big-endian per Opus-in-ISOBMFF Section 4.3.2.
    assertThat(audioSampleEntryBox.get(/* index= */ 44)).isEqualTo((byte) 0); // Version
    assertThat(audioSampleEntryBox.get(/* index= */ 45)).isEqualTo((byte) 2); // OutputChannelCount
    assertThat(audioSampleEntryBox.getShort(/* index= */ 46)).isEqualTo((short) 312); // PreSkip
    assertThat(audioSampleEntryBox.getInt(/* index= */ 48)).isEqualTo(48_000); // InputSampleRate
    assertThat(audioSampleEntryBox.getShort(/* index= */ 52)).isEqualTo((short) 258); // OutputGain
    assertThat(audioSampleEntryBox.get(/* index= */ 54))
        .isEqualTo((byte) 0); // ChannelMappingFamily
  }

  @Test
  public void createAudioSampleEntryBox_forVorbis_matchesExpected() throws Exception {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_VORBIS)
            .setInitializationData(
                ImmutableList.of(
                    BaseEncoding.base16()
                        .decode("01766F726269730000000001803E0000000000009886010000000000A901"),
                    BaseEncoding.base16()
                        .decode("05766F726269732442435601004000001842102A05AD638E3A01")))
            .build();

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(audioSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("audio_sample_entry_box_vorbis"));
  }

  @Test
  public void createAudioSampleEntryBox_withPcmCBox_matchesExpected(
      @TestParameter(valuesProvider = PcmCEncodingValuesProvider.class) @C.PcmEncoding
          int pcmEncoding) {
    Format format = getPcmFormat(pcmEncoding, /* channels= */ 2, /* sampleRate= */ 48_000);

    ByteBuffer audioSampleEntryBox = Boxes.audioSampleEntry(format);
    ParsableByteArray parsableByteArray =
        new ParsableByteArray(createByteArray(audioSampleEntryBox));

    assertThat(parsableByteArray.readInt()).isEqualTo(50); // Box size
    String expectedFourcc = isFloatPcmEncoding(pcmEncoding) ? "fpcm" : "ipcm";
    assertThat(parsableByteArray.readString(4)).isEqualTo(expectedFourcc);
    parsableByteArray.skipBytes(6); // reserved
    assertThat(parsableByteArray.readUnsignedShort())
        .isEqualTo(1); // data reference index (points to first dref table entry)
    parsableByteArray.skipBytes(8); // reserved
    assertThat(parsableByteArray.readUnsignedShort()).isEqualTo(2); // channel count
    // In AudioSampleEntry v0, sample_size is fixed to 16 as a template value (ISO/IEC 14496-12).
    // The actual PCM bit depth for fpcm/ipcm is specified in the pcmC box.
    assertThat(parsableByteArray.readUnsignedShort()).isEqualTo(16); // sample size
    parsableByteArray.skipBytes(4); // predefined + reserved
    assertThat(parsableByteArray.readInt())
        .isEqualTo(48_000 << 16); // sample_rate in 16.16 fixed-point format
    // pcmC box
    assertThat(parsableByteArray.readInt()).isEqualTo(14); // pcmC size
    assertThat(parsableByteArray.readString(4)).isEqualTo("pcmC");
    assertThat(parsableByteArray.readInt()).isEqualTo(0); // version + flags
    byte expectedFlags = isPcmEncodingBigEndian(pcmEncoding) ? (byte) 0 : (byte) 1;
    assertThat(parsableByteArray.readUnsignedByte()).isEqualTo(expectedFlags);
    int expectedBitDepth = getPcmFrameSize(pcmEncoding, /* channelCount= */ 1) * 8;
    assertThat(parsableByteArray.readUnsignedByte()).isEqualTo(expectedBitDepth);
    assertThat(parsableByteArray.bytesLeft()).isEqualTo(0);
  }

  @Test
  public void createAudioSampleEntryBox_with8BitPcm_throws() {
    Format format = getPcmFormat(C.ENCODING_PCM_8BIT, /* channels= */ 2, /* sampleRate= */ 48_000);

    assertThrows(IllegalArgumentException.class, () -> Boxes.audioSampleEntry(format));
  }

  @Test
  public void createAudioSampleEntryBox_withUnknownAudioFormat_throws() {
    // The audio format contains an unknown MIME type.
    Format format = FAKE_AUDIO_FORMAT.buildUpon().setSampleMimeType("audio/mp4a-unknown").build();

    assertThrows(IllegalArgumentException.class, () -> Boxes.audioSampleEntry(format));
  }

  @Test
  public void createVideoSampleEntryBox_forH265_matchesExpected() throws Exception {
    Format format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setInitializationData(
                ImmutableList.of(
                    BaseEncoding.base16()
                        .decode(
                            "0000000140010C01FFFF0408000003009FC800000300001E959809000000014201010408000003009FC800000300001EC1882165959AE4CAE68080000003008000000C84000000014401C173D089")))
            .build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_h265"));
  }

  @Test
  public void createVideoSampleEntryBox_forH265_hdr10_matchesExpected() throws Exception {
    Format format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .build())
            .setInitializationData(
                ImmutableList.of(
                    BaseEncoding.base16()
                        .decode(
                            "0000000140010C01FFFF02200000030090000003000003003C9598090000000142010102200000030090000003000003003CA008080404D96566924CAE69C20000030002000003003210000000014401C172B46240")))
            .build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_h265_hdr10"));
  }

  @Test
  public void createVideoSampleEntryBox_forH263_matchesExpected() throws Exception {
    Format format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H263)
            .setCodecs("s263.1.10")
            .build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_h263"));
  }

  @Test
  public void createVideoSampleEntryBox_forH264_matchesExpected() throws Exception {
    Format format = FAKE_VIDEO_FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_h264"));
  }

  @Test
  public void createVideoSampleEntryBox_forAv1_matchesExpected() throws IOException {
    Format format = FAKE_VIDEO_FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_AV1).build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_av1"));
  }

  @Test
  public void createVideoSampleEntryBox_forMPEG4_matchesExpected() throws IOException {
    Format format = FAKE_VIDEO_FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_MP4V).build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_mpeg4"));
  }

  @Test
  public void createVideoSampleEntryBox_forVp09WithCodecPrivate_matchesExpected()
      throws IOException {
    Format format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_FULL)
                    .build())
            .setInitializationData(
                ImmutableList.of(BaseEncoding.base16().decode("01010102010A030108040100")))
            .build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath(
            "video_sample_entry_box_vp09_codec_private_as_csd"));
  }

  @Test
  public void createVideoSampleEntryBox_forVp09WithVpcBoxAsCsd_matchesExpected()
      throws IOException {
    Format format =
        FAKE_VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setInitializationData(
                ImmutableList.of(BaseEncoding.base16().decode("01000000010A810510060000")))
            .build();

    ByteBuffer videoSampleEntryBox = Boxes.videoSampleEntry(format);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(videoSampleEntryBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("video_sample_entry_box_vp09_vpc_as_csd"));
  }

  @Test
  public void createVideoSampleEntryBox_withUnknownVideoFormat_throws() {
    // The video format contains an unknown MIME type.
    Format format =
        FAKE_VIDEO_FORMAT.buildUpon().setSampleMimeType("video/someweirdvideoformat").build();

    assertThrows(IllegalArgumentException.class, () -> Boxes.videoSampleEntry(format));
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_singleSampleAtZeroTimestamp_returnsSampleLengthEqualsZero() {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSamplePresentationTimestamps(0L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(0);
  }

  @Test
  public void convertPresentationTimestampsToDurationsVu_roundingErrorIsWithingHalfATick() {
    int videoUnitTimescale = 90_000;
    ImmutableList<Long> originalTimestampsUs =
        ImmutableList.of(
            0L, 16_683L, 33_366L, 50_050L, 66_733L, 83_416L, 100_100L, 116_783L, 133_466L, 150_150L,
            166_833L, 183_516L, 200_200L, 216_883L, 233_566L, 250_250L, 266_933L, 283_616L,
            300_300L, 316_983L, 333_666L, 350_350L, 367_033L, 383_716L, 400_400L, 417_083L,
            433_766L, 450_450L, 467_133L, 483_816L, 512_000L, 528_683L, 545_366L, 562_050L,
            578_733L, 595_416L, 612_100L, 628_783L, 645_466L, 662_150L, 678_833L, 695_516L,
            712_200L, 728_883L, 745_566L, 762_250L, 778_933L, 795_616L, 812_300L, 828_983L,
            845_666L, 862_350L, 879_033L, 895_716L, 912_400L, 929_083L, 945_766L, 962_450L,
            979_133L, 995_816L);
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(originalTimestampsUs);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            videoUnitTimescale,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            /* endOfStreamTimestampUs= */ 1_024_000);

    List<Long> derivedTimestampUs =
        durationsVuToPresentationTimestamps(durationsVu, videoUnitTimescale);
    // Allow a tolerance of ~half a tick: 1000000 / 90000 = 11.1us (periodic)
    assertThat(derivedTimestampUs)
        .comparingElementsUsing(Correspondence.tolerance(6))
        .containsExactlyElementsIn(originalTimestampsUs)
        .inOrder();
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_singleSampleAtNonZeroTimestamp_returnsSampleLengthEqualsZero() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(5_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(0);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_differentSampleDurations_lastFrameDurationShort_returnsLastSampleOfZeroDuration() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 30_000L, 80_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(3_000, 5_000, 0);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_differentSampleDurations_lastFrameDurationDuplicate_returnsLastSampleOfDuplicateDuration() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 30_000L, 80_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(3_000, 5_000, 5_000);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_withOutOfOrderSampleTimestamps_returnsExpectedDurations() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 10_000L, 1_000L, 2_000L, 11_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(100, 100, 800, 100, 0);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_withNegativeSampleTimestampsAndZero_returnsExpectedDurations() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(
            -1_000L, 0L, 10_000L, 1_000L, 2_000L, 11_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(100, 100, 100, 800, 100, 0);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_withNegativeSampleTimestamps_returnsExpectedDurations() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(
            -1_000L, 10_000L, 1_000L, 2_000L, 11_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    assertThat(durationsVu).containsExactly(200, 100, 800, 100, 0);
  }

  @Test
  public void
      convertPresentationTimestampsToDurationsVu_withLastSampleDurationBehaviorUsingEndOfStreamFlag_returnsExpectedDurations() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 1_000L, 2_000L, 3_000L, 4_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS,
            /* endOfStreamTimestampUs= */ 10_000);

    assertThat(durationsVu).containsExactly(100, 100, 100, 100, 600);
  }

  // When EOS is before the last sample PTS, the last sample duplicates the previous duration.
  @Test
  public void convertPresentationTimestampsToDurationsVu_eosBeforeLast_usesPrevious() {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 1_000L, 2_000L, 3_000L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS,
            /* endOfStreamTimestampUs= */ 2_500);

    assertThat(durationsVu).containsExactly(100, 100, 100, 100).inOrder();
  }

  @Test
  public void createSttsBox_withSingleSampleDuration_matchesExpected() throws IOException {
    ImmutableList<Integer> sampleDurations = ImmutableList.of(500);

    ByteBuffer sttsBox = Boxes.stts(sampleDurations);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(sttsBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("stts_box_single_sample_duration"));
  }

  @Test
  public void createSttsBox_withAllDifferentSampleDurations_matchesExpected() throws IOException {
    ImmutableList<Integer> sampleDurations = ImmutableList.of(1_000, 2_000, 3_000, 5_000);

    ByteBuffer sttsBox = Boxes.stts(sampleDurations);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(sttsBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("stts_box_all_different_sample_durations"));
  }

  @Test
  public void createSttsBox_withFewConsecutiveSameSampleDurations_matchesExpected()
      throws IOException {
    ImmutableList<Integer> sampleDurations = ImmutableList.of(1_000, 2_000, 2_000, 2_000);

    ByteBuffer sttsBox = Boxes.stts(sampleDurations);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(sttsBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("stts_box_few_same_sample_durations"));
  }

  @Test
  public void createCttsBox_withSingleSampleTimestamp_returnsEmptyBox() {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSamplePresentationTimestamps(400L);
    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    ByteBuffer cttsBox = Boxes.ctts(sampleBufferInfos, durationsVu, VU_TIMEBASE);

    // Create empty box in case of 1 sample.
    assertThat(cttsBox.hasRemaining()).isFalse();
  }

  @Test
  public void createCttsBox_withNoBframesSampleTimestamps_returnsEmptyBox() throws IOException {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(0L, 1000L, 2000L);
    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    ByteBuffer cttsBox = Boxes.ctts(sampleBufferInfos, durationsVu, VU_TIMEBASE);

    // Create empty ctts box in case samples does not contain B-frames.
    assertThat(cttsBox.hasRemaining()).isFalse();
  }

  @Test
  public void createCttsBox_withBFramesSampleTimestamps_matchesExpected() throws IOException {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(
            0L, 400L, 200L, 100L, 300L, 800L, 600L, 500L, 700L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    ByteBuffer cttsBox = Boxes.ctts(sampleBufferInfos, durationsVu, VU_TIMEBASE);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(cttsBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("ctts_box"));
  }

  @Test
  public void createCttsBox_withLargeSampleTimestamps_matchesExpected() throws IOException {
    List<BufferInfo> sampleBufferInfos =
        createBufferInfoListWithSamplePresentationTimestamps(
            23698215060L, 23698248252L, 23698347988L, 23698488968L, 23698547416L);

    List<Integer> durationsVu =
        Boxes.convertPresentationTimestampsToDurationsVu(
            sampleBufferInfos,
            VU_TIMEBASE,
            LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO,
            C.TIME_UNSET);

    ByteBuffer cttsBox = Boxes.ctts(sampleBufferInfos, durationsVu, VU_TIMEBASE);

    assertThat(cttsBox.hasRemaining()).isFalse();
  }

  @Test
  public void createStszBox_matchesExpected() throws IOException {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSampleSizes(100, 200, 150, 200);

    ByteBuffer stszBox = Boxes.stsz(sampleBufferInfos);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stszBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("stsz_box"));
  }

  @Test
  public void stsz_withIdenticallySizedSamples_matchesExpected() throws IOException {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSampleSizes(150, 150, 150, 150);

    ByteBuffer stszBox = Boxes.stsz(sampleBufferInfos);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stszBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("stsz_box_with_identically_sized_samples"));
  }

  @Test
  public void stsz_withIdenticallySizedSamples_omitsSampleTableAndSetsHeaderSampleSize()
      throws Exception {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSampleSizes(150, 150, 150, 150);

    ByteBuffer stszBox = Boxes.stsz(sampleBufferInfos);

    // Verify total box size is 20 bytes (8-byte header + 12-byte payload, omitting 4x4 entry array)
    assertThat(stszBox.remaining()).isEqualTo(20);

    // Parse ISO 14496-12 fields: version/flags (4 bytes), sample_size (4 bytes), sample_count (4
    // bytes)
    stszBox.position(12);
    int sampleSize = stszBox.getInt();
    int sampleCount = stszBox.getInt();

    assertThat(sampleSize).isEqualTo(150);
    assertThat(sampleCount).isEqualTo(4);
  }

  @Test
  public void createStscBox_withDifferentChunks_matchesExpected() throws IOException {
    ImmutableList<Integer> chunkSampleCounts = ImmutableList.of(100, 500, 200, 100);

    ByteBuffer stscBox = Boxes.stsc(chunkSampleCounts);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stscBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("stsc_box"));
  }

  @Test
  public void createStscBox_withSameChunks_matchesExpected() throws IOException {
    ImmutableList<Integer> chunkSampleCounts = ImmutableList.of(100, 100, 100, 100);

    ByteBuffer stscBox = Boxes.stsc(chunkSampleCounts);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stscBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("stsc_box_with_same_chunks"));
  }

  @Test
  public void createStcoBox_matchesExpected() throws IOException {
    ImmutableList<Long> chunkOffsets = ImmutableList.of(1_000L, 5_000L, 7_000L, 10_000L);

    ByteBuffer stcoBox = Boxes.stco(chunkOffsets);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stcoBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("stco_box"));
  }

  @Test
  public void createCo64Box_matchesExpected() throws IOException {
    ImmutableList<Long> chunkOffsets = ImmutableList.of(1_000L, 5_000L, 7_000L, 10_000L);

    ByteBuffer co64Box = Boxes.co64(chunkOffsets);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(co64Box);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("co64_box"));
  }

  @Test
  public void createStssBox_matchesExpected() throws IOException {
    List<BufferInfo> sampleBufferInfos = createBufferInfoListWithSomeKeyFrames();

    ByteBuffer stssBox = Boxes.stss(sampleBufferInfos);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(stssBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("stss_box"));
  }

  @Test
  public void createFtypBox_matchesExpected() throws IOException {
    ByteBuffer ftypBox = Boxes.ftyp(/* additionalCompatibleBrands= */ ImmutableList.of());

    DumpableMp4Box dumpableBox = new DumpableMp4Box(ftypBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("ftyp_box"));
  }

  @Test
  public void createFtypBox_withInvalidCompatibleBrandLength_throws() {
    assertThrows(
        IllegalArgumentException.class,
        () -> Boxes.ftyp(/* additionalCompatibleBrands= */ ImmutableList.of("dby")));
  }

  @Test
  public void createFtypBox_forDolbyVision_containsDby1CompatibleBrand() {
    ByteBuffer ftypBox = Boxes.ftyp(/* additionalCompatibleBrands= */ ImmutableList.of("dby1"));

    assertThat(ftypBox.getInt()).isEqualTo(32);
    byte[] type = new byte[4];
    ftypBox.get(type);
    assertThat(type).isEqualTo(Util.getUtf8Bytes("ftyp"));
    assertThat(ftypBox.getInt()).isEqualTo(Util.getIntegerCodeForString("isom"));
    assertThat(ftypBox.getInt()).isEqualTo(0x020000);

    List<Integer> compatibleBrands = new ArrayList<>();
    while (ftypBox.hasRemaining()) {
      compatibleBrands.add(ftypBox.getInt());
    }
    assertThat(compatibleBrands)
        .containsExactly(
            Util.getIntegerCodeForString("isom"),
            Util.getIntegerCodeForString("iso2"),
            Util.getIntegerCodeForString("mp41"),
            Util.getIntegerCodeForString("dby1"))
        .inOrder();
  }

  @Test
  public void createMfhdBox_matchesExpected() throws IOException {
    ByteBuffer mfhdBox = Boxes.mfhd(/* sequenceNumber= */ 5);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(mfhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("mfhd_box"));
  }

  @Test
  public void createTfhdBox_matchesExpected() throws IOException {
    ByteBuffer tfhdBox = Boxes.tfhd(/* trackId= */ 1, /* baseDataOffset= */ 1_000L);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(tfhdBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("tfhd_box"));
  }

  @Test
  public void createTrunBox_matchesExpected() throws IOException {
    int sampleCount = 5;
    List<SampleMetadata> samplesMetadata = new ArrayList<>(sampleCount);
    for (int i = 0; i < sampleCount; i++) {
      samplesMetadata.add(
          new SampleMetadata(
              /* durationsVu= */ 2_000,
              /* size= */ 5_000,
              /* flags= */ i == 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0,
              /* compositionTimeOffsetVu= */ 0));
    }

    ByteBuffer trunBox =
        Boxes.trun(
            FAKE_VIDEO_FORMAT, samplesMetadata, /* dataOffset= */ 1_000, /* hasBFrame= */ false);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trunBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("trun_box"));
  }

  @Test
  public void createTrunBox_withAllSyncSamples_matchesExpected() throws IOException {
    int sampleCount = 5;
    List<SampleMetadata> samplesMetadata = new ArrayList<>(sampleCount);
    for (int i = 0; i < sampleCount; i++) {
      samplesMetadata.add(
          new SampleMetadata(
              /* durationsVu= */ 2_000,
              /* size= */ 5_000,
              /* flags= */ 0,
              /* compositionTimeOffsetVu= */ 0));
    }

    ByteBuffer trunBox =
        Boxes.trun(
            FAKE_AUDIO_FORMAT, samplesMetadata, /* dataOffset= */ 1_000, /* hasBFrame= */ false);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trunBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("trun_box_with_all_sync_samples"));
  }

  @Test
  public void createTrunBox_withBFrame_matchesExpected() throws IOException {
    int sampleCount = 5;
    List<SampleMetadata> samplesMetadata = new ArrayList<>(sampleCount);
    for (int i = 0; i < sampleCount; i++) {
      samplesMetadata.add(
          new SampleMetadata(
              /* durationsVu= */ 2_000,
              /* size= */ 5_000,
              /* flags= */ i == 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0,
              /* compositionTimeOffsetVu= */ 100));
    }

    ByteBuffer trunBox =
        Boxes.trun(
            FAKE_VIDEO_FORMAT, samplesMetadata, /* dataOffset= */ 1_000, /* hasBFrame= */ true);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trunBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("trun_box_with_b_frame"));
  }

  @Test
  public void createTrexBox_matchesExpected() throws IOException {
    ByteBuffer trexBox = Boxes.trex(/* trackId= */ 2);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trexBox);
    DumpFileAsserts.assertOutput(
        context, dumpableBox, MuxerTestUtil.getExpectedMp4DumpFilePath("trex_box"));
  }

  @Test
  public void createTrefBox_withSingleTrackReference_matchesExpected() throws IOException {
    Map<Integer, List<Integer>> trackReferences = new HashMap<>();
    trackReferences.put(Util.getIntegerCodeForString("cdsc"), ImmutableList.of(1, 2));

    ByteBuffer trefBox = Boxes.tref(trackReferences);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trefBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("tref_box_with_one_track_reference"));
  }

  @Test
  public void createIacbBox_matchesExpected() {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_IAMF)
            .setInitializationData(ImmutableList.of(new byte[] {0x11, 0x22, 0x33}))
            .build();

    ByteBuffer iacbBox = Boxes.codecSpecificBox(format);

    // Box header: size (4) and type (4)
    // then iacb data: configuration version (1) + leb128 size (1) + config OBUs (3).
    int expectedTotalSize = 4 + 4 + 1 + 1 + 3;
    assertThat(iacbBox.getInt()).isEqualTo(expectedTotalSize); // total size
    byte[] type = new byte[4];
    iacbBox.get(type);
    assertThat(type).isEqualTo(Util.getUtf8Bytes("iacb"));

    assertThat(iacbBox.get()).isEqualTo((byte) 1); // configurationVersion
    // This next field is a leb128, but because it's so small, we can read it like a single unsigned
    // byte.
    assertThat(iacbBox.get()).isEqualTo((byte) 3); // leb128 size

    byte[] configObus = new byte[3];
    iacbBox.get(configObus);
    assertThat(configObus).isEqualTo(new byte[] {0x11, 0x22, 0x33});
  }

  @Test
  public void createDec3Box_withAudioEAc3Joc_matchesExpectedDec3Box() {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setInitializationData(ImmutableList.of(new byte[] {0x00, 0x00, 0x00, 0x03, 0x00}))
            .build();

    ByteBuffer dec3Box = Boxes.codecSpecificBox(format);

    int expectedTotalSize = 4 + 4 + 5;
    assertThat(dec3Box.getInt()).isEqualTo(expectedTotalSize);
    byte[] type = new byte[4];
    dec3Box.get(type);
    assertThat(type).isEqualTo(Util.getUtf8Bytes("dec3"));
    byte[] payload = new byte[5];
    dec3Box.get(payload);
    assertThat(payload).isEqualTo(new byte[] {0x00, 0x00, 0x00, 0x03, 0x00});
  }

  @Test
  public void createAudioSampleEntryBox_forIamf_matchesExpected() {
    Format format =
        FAKE_AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_IAMF)
            .setInitializationData(ImmutableList.of(new byte[] {0x11, 0x22, 0x33}))
            .build();

    ByteBuffer box = Boxes.audioSampleEntry(format);

    // Sum of all of the following fields.
    // Box header size and type: 4 + 4 bytes
    // reserved space: 6
    // dataRefIndex: 2
    // reserved space: 8
    // channelcount: 2
    // samplesize: 2
    // predefined and reserved: 4
    // samplerate: 4
    // iacb child box: 13
    int expectedBoxSize = 4 + 4 + 6 + 2 + 8 + 2 + 2 + 4 + 4 + 13;
    assertThat(box.getInt()).isEqualTo(expectedBoxSize);
    byte[] type = new byte[4];
    box.get(type);
    assertThat(type).isEqualTo(Util.getUtf8Bytes("iamf"));

    // 6 bytes of reserved space
    assertThat(box.getInt()).isEqualTo(0);
    assertThat(box.getShort()).isEqualTo((short) 0);

    // dataRefIndex
    assertThat(box.getShort()).isEqualTo((short) 1);

    // 8 bytes of reserved space
    assertThat(box.getInt()).isEqualTo(0);
    assertThat(box.getInt()).isEqualTo(0);

    // channelcount should be 0
    assertThat(box.getShort()).isEqualTo((short) 0);
    // samplesize should be 16
    assertThat(box.getShort()).isEqualTo((short) 16);

    // Skip predefined and reserved (4 bytes)
    box.position(box.position() + 4);

    // samplerate should be 0
    assertThat(box.getInt()).isEqualTo(0);

    // Test iacb child box follows with appropriate size and then 'iacb' code.
    // iacmb Box header: size (4) and type (4)
    // then iacb data: configuration version (1) + leb128 size (1) + config OBUs (3).
    int expectedIacbSize = 4 + 4 + 1 + 1 + 3;
    assertThat(box.getInt()).isEqualTo(expectedIacbSize);
    byte[] iacbType = new byte[4];
    box.get(iacbType);
    assertThat(iacbType).isEqualTo(Util.getUtf8Bytes("iacb"));
  }

  @Test
  public void createTrefBox_withMultipleTrackReferences_matchesExpected() throws IOException {
    Map<Integer, List<Integer>> trackReferences = new LinkedHashMap<>();
    trackReferences.put(Util.getIntegerCodeForString("cdsc"), ImmutableList.of(1, 2));
    trackReferences.put(Util.getIntegerCodeForString("hind"), ImmutableList.of(1, 2));

    ByteBuffer trefBox = Boxes.tref(trackReferences);

    DumpableMp4Box dumpableBox = new DumpableMp4Box(trefBox);
    DumpFileAsserts.assertOutput(
        context,
        dumpableBox,
        MuxerTestUtil.getExpectedMp4DumpFilePath("tref_box_with_multiple_track_reference"));
  }

  @Test
  public void tfdt_withBaseMediaDecodeTime_matchesExpected() {
    long baseMediaDecodeTime = 90_000L;

    ByteBuffer tfdtBox = Boxes.tfdt(baseMediaDecodeTime);

    // Box size (8-byte header + 12-byte payload = 20 bytes total).
    assertThat(tfdtBox.remaining()).isEqualTo(20);
    assertThat(tfdtBox.getInt()).isEqualTo(20);
    // Box header type ("tfdt").
    byte[] boxType = new byte[4];
    tfdtBox.get(boxType);
    assertThat(new String(boxType, UTF_8)).isEqualTo("tfdt");
    // FullBox version 1 (64-bit decode time support) and flags (0).
    assertThat(tfdtBox.getInt()).isEqualTo(0x01000000);
    // 64-bit baseMediaDecodeTime payload.
    assertThat(tfdtBox.getLong()).isEqualTo(baseMediaDecodeTime);
  }

  private static List<Long> durationsVuToPresentationTimestamps(
      List<Integer> durationsVu, int videoUnitTimescale) {
    List<Long> timestampsUs = new ArrayList<>();
    int nextSampleTimestampVu = 0;
    for (int duration : durationsVu) {
      timestampsUs.add(
          Util.scaleLargeTimestamp(nextSampleTimestampVu, C.MICROS_PER_SECOND, videoUnitTimescale));
      nextSampleTimestampVu += duration;
    }
    return timestampsUs;
  }

  private static List<BufferInfo> createBufferInfoListWithSamplePresentationTimestamps(
      Long... timestampsUs) {
    return createBufferInfoListWithSamplePresentationTimestamps(asList(timestampsUs));
  }

  private static List<BufferInfo> createBufferInfoListWithSamplePresentationTimestamps(
      List<Long> timestampsUs) {
    List<BufferInfo> bufferInfoList = new ArrayList<>();
    for (long timestampUs : timestampsUs) {
      BufferInfo bufferInfo = new BufferInfo(timestampUs, /* size= */ 0, /* flags= */ 0);
      bufferInfoList.add(bufferInfo);
    }

    return bufferInfoList;
  }

  private static List<BufferInfo> createBufferInfoListWithSampleSizes(int... sizes) {
    List<BufferInfo> bufferInfoList = new ArrayList<>();
    for (int size : sizes) {
      BufferInfo bufferInfo = new BufferInfo(/* presentationTimeUs= */ 0, size, /* flags= */ 0);
      bufferInfoList.add(bufferInfo);
    }

    return bufferInfoList;
  }

  private static List<BufferInfo> createBufferInfoListWithSomeKeyFrames() {
    List<BufferInfo> bufferInfoList = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
      @C.BufferFlags int flags = 0;
      if (i % 5 == 0) { // Make every 5th frame as key frame.
        flags = C.BUFFER_FLAG_KEY_FRAME;
      }
      bufferInfoList.add(new BufferInfo(/* presentationTimeUs= */ 0, /* size= */ 0, flags));
    }

    return bufferInfoList;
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
