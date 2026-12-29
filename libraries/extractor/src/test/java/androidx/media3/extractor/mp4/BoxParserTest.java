/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.extractor.mp4;

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.Util;
import androidx.media3.container.BoxUtils;
import androidx.media3.container.Mp4Box;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.container.Mp4TrackReferenceData;
import androidx.media3.container.OpusUtil;
import androidx.media3.extractor.GaplessInfoHolder;
import androidx.media3.extractor.metadata.Chapter;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.Bytes;
import com.google.common.primitives.ImmutableLongArray;
import com.google.common.primitives.Ints;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Tests for {@link BoxParser}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class BoxParserTest {

  private static final String ATOM_HEADER = "000000000000000000000000";
  private static final String SAMPLE_COUNT = "00000004";
  private static final byte[] FOUR_BIT_STZ2 =
      Util.getBytesFromHexString(ATOM_HEADER + "00000004" + SAMPLE_COUNT + "1234");
  private static final byte[] EIGHT_BIT_STZ2 =
      Util.getBytesFromHexString(ATOM_HEADER + "00000008" + SAMPLE_COUNT + "01020304");
  private static final byte[] SIXTEEN_BIT_STZ2 =
      Util.getBytesFromHexString(ATOM_HEADER + "00000010" + SAMPLE_COUNT + "0001000200030004");

  // Sample 'vexu' with 'eyes' containing 'stri' along with other optional boxes.
  private static final byte[] VEXU_DATA0 =
      new byte[] {
        // size (101), 'vexu'
        0,
        0,
        0,
        101,
        118,
        101,
        120,
        117,
        // size (69), 'eyes'
        0,
        0,
        0,
        69,
        101,
        121,
        101,
        115,
        // size (13), 'stri'
        0,
        0,
        0,
        13,
        115,
        116,
        114,
        105,
        0,
        0,
        0,
        0,
        3,
        // size (24), 'cams'
        0,
        0,
        0,
        24,
        99,
        97,
        109,
        115,
        0,
        0,
        0,
        16,
        98,
        108,
        105,
        110,
        0,
        0,
        0,
        0,
        0,
        0,
        75,
        40,
        // size (24), 'cmfy'
        0,
        0,
        0,
        24,
        99,
        109,
        102,
        121,
        0,
        0,
        0,
        16,
        100,
        97,
        100,
        106,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        -56,
        // size (24), 'proj'
        0,
        0,
        0,
        24,
        112,
        114,
        111,
        106,
        0,
        0,
        0,
        16,
        112,
        114,
        106,
        105,
        0,
        0,
        0,
        0,
        114,
        101,
        99,
        116,
      };
  // Sample 'vexu' with the use of 'must' to list required boxes.
  private static final byte[] VEXU_DATA1 =
      new byte[] {
        // size (78), 'vexu'
        0,
        0,
        0,
        78,
        118,
        101,
        120,
        117,
        // size (16), 'must' --> requires 'eyes'
        0,
        0,
        0,
        16,
        109,
        117,
        115,
        116,
        0,
        0,
        0,
        0,
        101,
        121,
        101,
        115,
        // size (54), 'eyes'
        0,
        0,
        0,
        54,
        101,
        121,
        101,
        115,
        // size (20), 'must' --> requires 'stri' and 'hero'
        0,
        0,
        0,
        20,
        109,
        117,
        115,
        116,
        0,
        0,
        0,
        0,
        115,
        116,
        114,
        105,
        104,
        101,
        114,
        111,
        // size (13), 'stri'
        0,
        0,
        0,
        13,
        115,
        116,
        114,
        105,
        0,
        0,
        0,
        0,
        3,
        // size (13), 'hero'
        0,
        0,
        0,
        13,
        104,
        101,
        114,
        111,
        0,
        0,
        0,
        0,
        1,
      };

  @Test
  public void parseCommonEncryptionSinfFromParentIgnoresUnknownSchemeType() throws ParserException {
    byte[] cencSinf =
        new byte[] {
          0, 0, 0, 24, 115, 105, 110, 102, // size (4), 'sinf' (4)
          0, 0, 0, 16, 115, 99, 104, 109, // size (4), 'schm' (4)
          0, 0, 0, 0, 88, 88, 88, 88
        }; // version (1), flags (3), 'xxxx' (4)
    assertThat(
            BoxParser.parseCommonEncryptionSinfFromParent(
                new ParsableByteArray(cencSinf), 0, cencSinf.length))
        .isNull();
  }

  @Test
  public void stz2Parsing4BitFieldSize() throws Exception {
    verifyStz2Parsing(new Mp4Box.LeafBox(Mp4Box.TYPE_stsz, new ParsableByteArray(FOUR_BIT_STZ2)));
  }

  @Test
  public void stz2Parsing8BitFieldSize() throws Exception {
    verifyStz2Parsing(new Mp4Box.LeafBox(Mp4Box.TYPE_stsz, new ParsableByteArray(EIGHT_BIT_STZ2)));
  }

  @Test
  public void stz2Parsing16BitFieldSize() throws Exception {
    verifyStz2Parsing(
        new Mp4Box.LeafBox(Mp4Box.TYPE_stsz, new ParsableByteArray(SIXTEEN_BIT_STZ2)));
  }

  @Test
  public void stz2Parsing_odd4BitSampleCount_succeeds() throws Exception {
    byte[] oddFourBitStz2 =
        Util.getBytesFromHexString(ATOM_HEADER + "00000004" + "00000003" + "1230");

    BoxParser.Stz2SampleSizeBox box =
        new BoxParser.Stz2SampleSizeBox(
            new Mp4Box.LeafBox(Mp4Box.TYPE_stz2, new ParsableByteArray(oddFourBitStz2)));

    assertThat(box.getSampleCount()).isEqualTo(3);
    assertThat(box.readNextSampleSize()).isEqualTo(1);
    assertThat(box.readNextSampleSize()).isEqualTo(2);
    assertThat(box.readNextSampleSize()).isEqualTo(3);
  }

  @Test
  public void stz2Parsing_sampleCountExceedsBoxSize_throwsParserException(
      @TestParameter({"4", "8", "16"}) int fieldSize) {
    int entryBytes = 2;
    int oversizedSampleCount = (entryBytes * 8) / fieldSize + 1;
    byte[] truncatedStz2 =
        ByteBuffer.allocate(Mp4Box.FULL_HEADER_SIZE + 8 + entryBytes)
            .put(new byte[Mp4Box.FULL_HEADER_SIZE])
            .putInt(fieldSize)
            .putInt(oversizedSampleCount)
            .put(new byte[entryBytes])
            .array();

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                new BoxParser.Stz2SampleSizeBox(
                    new Mp4Box.LeafBox(Mp4Box.TYPE_stz2, new ParsableByteArray(truncatedStz2))));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void stz2Parsing_invalidFieldSize_throwsParserException(
      @TestParameter({"0", "1", "12", "32"}) int fieldSize) {
    byte[] invalidFieldSizeStz2 =
        ByteBuffer.allocate(Mp4Box.FULL_HEADER_SIZE + 10)
            .put(new byte[Mp4Box.FULL_HEADER_SIZE])
            .putInt(fieldSize)
            .putInt(1)
            .put(new byte[2])
            .array();

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                new BoxParser.Stz2SampleSizeBox(
                    new Mp4Box.LeafBox(
                        Mp4Box.TYPE_stz2, new ParsableByteArray(invalidFieldSizeStz2))));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void vexuParsings() throws ParserException {
    BoxParser.VexuData vexuData = null;
    assertThat(
            vexuData =
                BoxParser.parseVideoExtendedUsageBox(
                    new ParsableByteArray(VEXU_DATA0), 0, VEXU_DATA0.length))
        .isNotNull();
    assertThat(vexuData).isNotNull();
    assertThat(vexuData.hasBothEyeViews()).isTrue();
    assertThat(
            vexuData =
                BoxParser.parseVideoExtendedUsageBox(
                    new ParsableByteArray(VEXU_DATA1), 0, VEXU_DATA1.length))
        .isNotNull();
    assertThat(vexuData).isNotNull();
    assertThat(vexuData.hasBothEyeViews()).isTrue();
  }

  @Test
  public void chplParsing() {
    byte[] data =
        ByteBuffer.allocate(100)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(3) // chapter count
            // first chapter
            .putLong(5_000_000) // start time in 100-nanoseconds resolution
            .put((byte) 9) // Title length
            .put("Chapter 1".getBytes(UTF_8))
            // second chapter
            .putLong(10_000_000) // start time in 100-nanoseconds resolution
            .put((byte) 9) // Title length
            .put("Chapter 2".getBytes(UTF_8))
            // third chapter
            .putLong(30_000_000_000L) // start time in 100-nanoseconds resolution
            .put((byte) 9) // Title length
            .put("Chapter 3".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata.length()).isEqualTo(3);
    Chapter chapter1 = (Chapter) metadata.get(0);
    assertThat(chapter1.getStartTimeMs()).isEqualTo(500);
    assertThat(chapter1.getEndTimeMs()).isEqualTo(C.TIME_UNSET);
    assertThat(chapter1.getTitle().value).isEqualTo("Chapter 1");
    Chapter chapter2 = (Chapter) metadata.get(1);
    assertThat(chapter2.getStartTimeMs()).isEqualTo(1000);
    assertThat(chapter2.getEndTimeMs()).isEqualTo(C.TIME_UNSET);
    assertThat(chapter2.getTitle().value).isEqualTo("Chapter 2");
    Chapter chapter3 = (Chapter) metadata.get(2);
    assertThat(chapter3.getStartTimeMs()).isEqualTo(3_000_000);
    assertThat(chapter3.getEndTimeMs()).isEqualTo(C.TIME_UNSET);
    assertThat(chapter3.getTitle().value).isEqualTo("Chapter 3");
  }

  @Test
  public void parseChpl_negativeStartTime_returnsTimeUnset() {
    byte[] data =
        ByteBuffer.allocate(50)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(1) // chapter count
            // first chapter
            .putLong(-10_000L) // start time in 100-nanoseconds resolution
            .put((byte) 9) // Title length
            .put("Chapter 1".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata.length()).isEqualTo(1);
    Chapter chapter = (Chapter) metadata.get(0);
    assertThat(chapter.getStartTimeMs()).isEqualTo(C.TIME_UNSET);
    assertThat(chapter.getEndTimeMs()).isEqualTo(C.TIME_UNSET);
    assertThat(chapter.getTitle().value).isEqualTo("Chapter 1");
  }

  @Test
  public void parseChpl_truncatedData_returnsNull() {
    byte[] data =
        ByteBuffer.allocate(23)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(2) // Claims 2 chapters, but only has data for 1
            .putLong(1000)
            .put((byte) 5)
            .put("Title".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_emptyData_returnsNull() {
    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(new byte[0]), /* limit= */ 0);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_shortHeader_returnsNull() {
    byte[] data = new byte[8];

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_nonPositiveChapterCount_returnsNull(
      @TestParameter({"0", "-1"}) int chapterCount) {
    byte[] data = ByteBuffer.allocate(9).put(new byte[5]).putInt(chapterCount).array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_truncatedSecondChapterHeader_returnsNull() {
    // 22 bytes after the 9-byte header pass the upfront chapterCount check (22 / 9 >= 2),
    // but chapter 1 consumes 14 bytes, leaving only 8 bytes (< 9) for chapter 2's header.
    byte[] data =
        ByteBuffer.allocate(31)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(2) // chapter count
            .putLong(1000)
            .put((byte) 5)
            .put("Title".getBytes(UTF_8))
            .putLong(2000) // Truncated second chapter (missing title length byte)
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_truncatedTitle_returnsNull() {
    byte[] data =
        ByteBuffer.allocate(23)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(1) // chapter count
            .putLong(1000)
            .put((byte) 10) // Claims 10-byte title, but only 5 bytes remain
            .put("Title".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_titleExceedsLimitWithTrailingBytes_returnsNull() {
    byte[] data =
        ByteBuffer.allocate(28)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(1) // chapter count
            .putLong(1000)
            .put((byte) 10) // Claims 10-byte title, but limit cuts off after 5 bytes
            .put("Title12345".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), /* limit= */ 23);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_limitBeforePosition_returnsNull(
      @TestParameter({"2", "-2147483648"}) int limit) {
    byte[] data =
        ByteBuffer.allocate(27)
            .put(new byte[4]) // prefix before position
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(1) // chapter count
            .putLong(1000)
            .put((byte) 5)
            .put("Title".getBytes(UTF_8))
            .array();
    ParsableByteArray chplData = new ParsableByteArray(data);
    chplData.setPosition(4);

    Metadata metadata = BoxParser.parseChpl(chplData, limit);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseChpl_limitExceedsBufferLimit_returnsNull() {
    byte[] data =
        ByteBuffer.allocate(23)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(2) // Claims 2 chapters, but only has data for 1
            .putLong(1000)
            .put((byte) 5)
            .put("Title".getBytes(UTF_8))
            .array();

    Metadata metadata = BoxParser.parseChpl(new ParsableByteArray(data), data.length + 100);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseUdta_emptyTrailingChpl_returnsEmptyMetadata() {
    byte[] data = BoxUtils.wrapIntoBox("udta", BoxUtils.wrapIntoBox("chpl"));

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata).isEqualTo(new Metadata());
  }

  @Test
  public void parseUdta_nonTrailingEmptyChpl_ignoresChplAndParsesXyz() {
    // Unknown sibling crafted so bytes 5..18 decode as 1 chapter if chpl overruns its boundary.
    byte[] siblingPayload =
        ByteBuffer.allocate(10)
            .put((byte) 1) // Low byte of chapterCount = 1 when paired with 3 zero bytes of type
            .put(new byte[9]) // 8-byte start time (0) + 1-byte title length (0)
            .array();
    byte[] siblingBox =
        BoxUtils.wrapIntoBox(Ints.toByteArray(0x78000000), ByteBuffer.wrap(siblingPayload)).array();
    byte[] xyzBox =
        BoxUtils.wrapIntoBox(
                Ints.toByteArray(Mp4Box.TYPE_xyz),
                ByteBuffer.wrap(createXyzBox("+35.1345-15.1020/").getData()))
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", BoxUtils.wrapIntoBox("chpl"), siblingBox, xyzBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseUdta_nonTrailingTruncatedChpl_ignoresChplAndParsesXyz() {
    byte[] chplPayload =
        ByteBuffer.allocate(23)
            .put(new byte[5]) // version (1), flags (3), reserved byte (1)
            .putInt(2) // Claims 2 chapters, but only has data for 1
            .putLong(1000)
            .put((byte) 5)
            .put("Title".getBytes(UTF_8))
            .array();
    byte[] xyzBox =
        BoxUtils.wrapIntoBox(
                Ints.toByteArray(Mp4Box.TYPE_xyz),
                ByteBuffer.wrap(createXyzBox("+35.1345-15.1020/").getData()))
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", BoxUtils.wrapIntoBox("chpl", chplPayload), xyzBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseUdta_invalidChildAtomSize_returnsPrecedingMetadata(
      @TestParameter({"0", "-29", "4", "100", "2147483647"}) int invalidAtomSize) {
    byte[] xyzBox =
        BoxUtils.wrapIntoBox(
                Ints.toByteArray(Mp4Box.TYPE_xyz),
                ByteBuffer.wrap(createXyzBox("+35.1345-15.1020/").getData()))
            .array();
    byte[] malformedChpl =
        ByteBuffer.allocate(Mp4Box.HEADER_SIZE)
            .putInt(invalidAtomSize)
            .putInt(Mp4Box.TYPE_chpl)
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", xyzBox, malformedChpl);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseXyz_withTwoCoordinates_returnsLocationData() {
    ParsableByteArray xyzBox = createXyzBox("+35.1345-15.1020/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseXyz_withThreeCoordinates_returnsLocationDataWithAltitude() {
    ParsableByteArray xyzBox = createXyzBox("+37.7749-122.4194+15.0000/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(
                    /* latitude= */ 37.7749f, /* longitude= */ -122.4194f, /* altitude= */ 15.0f)));
  }

  @Test
  public void parseXyz_withNegativeAltitudeAndCrs_returnsLocationData() {
    ParsableByteArray xyzBox = createXyzBox("-12.3456+78.9012-100.5CRSWGS_84/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(
                    /* latitude= */ -12.3456f,
                    /* longitude= */ 78.9012f,
                    /* altitude= */ -100.5f)));
  }

  @Test
  public void parseXyz_withTwoCoordinatesAndCrs_returnsLocationData() {
    ParsableByteArray xyzBox = createXyzBox("+37.7749-122.4194CRSWGS_84/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 37.7749f, /* longitude= */ -122.4194f)));
  }

  @Test
  public void parseXyz_withInvalidFormat_returnsNull() {
    ParsableByteArray xyzBox = createXyzBox("invalid-location");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_withCoordinatesOutOfRange_returnsNull() {
    ParsableByteArray xyzBox = createXyzBox("+95.0000-122.4194/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_withoutTerminatingSlash_returnsNull() {
    ParsableByteArray xyzBox = createXyzBox("+37.7749-122.4194+15.0000");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_withExtraCoordinates_returnsNull() {
    ParsableByteArray xyzBox = createXyzBox("+10-20+30-40/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_shortBox_returnsNull(@TestParameter({"0", "3"}) int size) {
    ParsableByteArray xyzBox = new ParsableByteArray(new byte[size]);

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_lengthExceedsLimit_returnsNull() {
    ParsableByteArray xyzBox = createXyzBox("+35.1345-15.1020/");

    Metadata metadata = BoxParser.parseXyz(xyzBox, /* limit= */ xyzBox.limit() - 1);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_highBitLength_returnsNull() {
    byte[] data =
        ByteBuffer.allocate(8)
            .putShort((short) 0x8000) // unsigned 32768 (negative if read as signed short)
            .putShort((short) 0x15C7)
            .put(new byte[4])
            .array();
    ParsableByteArray xyzBox = new ParsableByteArray(data);

    Metadata metadata = BoxParser.parseXyz(xyzBox, xyzBox.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseXyz_limitBeforePosition_returnsNull(
      @TestParameter({"2", "-2147483648"}) int limit) {
    byte[] payload = createXyzBox("+35.1345-15.1020/").getData();
    byte[] data = Bytes.concat(new byte[4], payload);
    ParsableByteArray xyzBox = new ParsableByteArray(data);
    xyzBox.setPosition(4);

    Metadata metadata = BoxParser.parseXyz(xyzBox, limit);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseUdta_shortUdtaBox_returnsEmptyMetadata(@TestParameter({"0", "7"}) int size) {
    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(new byte[size])),
            /* ignoreArtwork= */ false);

    assertThat(metadata).isEqualTo(new Metadata());
  }

  @Test
  public void parseUdta_shortXyzBox_returnsEmptyMetadata(@TestParameter({"0", "2"}) int payload) {
    byte[] xyzBox =
        BoxUtils.wrapIntoBox(Ints.toByteArray(Mp4Box.TYPE_xyz), ByteBuffer.wrap(new byte[payload]))
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", xyzBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata).isEqualTo(new Metadata());
  }

  @Test
  public void parseUdta_nonTrailingTruncatedXyz_ignoresXyzAndParsesFollowingXyz() {
    byte[] validPayload = createXyzBox("+35.1345-15.1020/").getData();
    // Claims an 18-byte string while only 17 bytes fit in this xyz box; an unbounded read spills
    // 1 byte into validXyzBox and would match XYZ_PATTERN as "+10.0000-20.0000/\0".
    byte[] truncatedPayload =
        ByteBuffer.allocate(21)
            .putShort((short) 18)
            .putShort((short) 0x15C7)
            .put("+10.0000-20.0000/".getBytes(UTF_8))
            .array();
    byte[] truncatedXyzBox =
        BoxUtils.wrapIntoBox(Ints.toByteArray(Mp4Box.TYPE_xyz), ByteBuffer.wrap(truncatedPayload))
            .array();
    byte[] validXyzBox =
        BoxUtils.wrapIntoBox(Ints.toByteArray(Mp4Box.TYPE_xyz), ByteBuffer.wrap(validPayload))
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", truncatedXyzBox, validXyzBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseUdta_shortMetaBox_returnsEmptyMetadata(
      @TestParameter({"0", "4", "7"}) int payloadSize) {
    byte[] data = BoxUtils.wrapIntoBox("udta", BoxUtils.wrapIntoBox("meta", new byte[payloadSize]));

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata).isEqualTo(new Metadata());
  }

  @Test
  public void parseUdta_metaWithInvalidChildSize_ignoresMetaAndParsesFollowingXyz(
      @TestParameter({"0", "-12", "4", "100", "2147483647"}) int invalidAtomSize) {
    byte[] malformedChild =
        ByteBuffer.allocate(Mp4Box.HEADER_SIZE)
            .putInt(invalidAtomSize)
            .putInt(0x78787878) // 'xxxx'
            .array();
    byte[] metaBox = BoxUtils.wrapIntoBox("meta", new byte[4], malformedChild);
    byte[] xyzBox =
        BoxUtils.wrapIntoBox(
                Ints.toByteArray(Mp4Box.TYPE_xyz),
                ByteBuffer.wrap(createXyzBox("+35.1345-15.1020/").getData()))
            .array();
    byte[] data = BoxUtils.wrapIntoBox("udta", metaBox, xyzBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new Mp4LocationData(/* latitude= */ 35.1345f, /* longitude= */ -15.1020f)));
  }

  @Test
  public void parseUdta_metaWithTruncatedIlstEntry_returnsPrecedingEntries() {
    byte[] titleData =
        ByteBuffer.allocate(21)
            .putInt(21)
            .putInt(Mp4Box.TYPE_data)
            .put(new byte[8]) // version (1), flags (3), empty (4)
            .put("Title".getBytes(UTF_8))
            .array();
    byte[] validNamBox =
        BoxUtils.wrapIntoBox(new byte[] {(byte) 0xA9, 'n', 'a', 'm'}, ByteBuffer.wrap(titleData))
            .array();
    byte[] truncatedEntry =
        ByteBuffer.allocate(8)
            .putInt(100) // Exceeds remaining ilst bytes
            .put(new byte[] {(byte) 0xA9, 'a', 'l', 'b'})
            .array();
    byte[] ilstBox = BoxUtils.wrapIntoBox("ilst", validNamBox, truncatedEntry);
    byte[] metaBox = BoxUtils.wrapIntoBox("meta", new byte[4], ilstBox);
    byte[] data = BoxUtils.wrapIntoBox("udta", metaBox);

    Metadata metadata =
        BoxParser.parseUdta(
            new Mp4Box.LeafBox(Mp4Box.TYPE_udta, new ParsableByteArray(data)),
            /* ignoreArtwork= */ false);

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new TextInformationFrame(
                    "TIT2", /* description= */ null, ImmutableList.of("Title"))));
  }

  @Test
  public void parseStbl_withEmptyEditAndOmitTrackSampleTable_includesEmptyEditInDuration()
      throws Exception {
    Track track =
        new Track.Builder()
            .setTimescale(1_000)
            .setMovieTimescale(1_000)
            .setFormat(new Format.Builder().build())
            .setEditListDurations(ImmutableLongArray.of(200, 800))
            .setEditListMediaTimes(ImmutableLongArray.of(-1, 0))
            .build();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 1)); // sample_size, sample_count
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 1, 0)); // entry_count, chunk_offset
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1)); // count, chunk, samples, desc_index
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 1, 800)); // entry_count, sample_count, delta

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(
            track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ true);

    assertThat(sampleTable.durationUs).isEqualTo(1_000_000);
  }

  @Test
  public void parseStbl_withAacEditListAndShortenedLastSample_populatesEncoderPadding()
      throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 132_357);
    // (sample_count, delta) x2: 130 full frames and a last frame shortened to 261.
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 131, 130, 1_024, 1, 261);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(131);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(763);
  }

  @Test
  public void parseStbl_withAacShortenedLastSampleAndCoarseMovieTimescale_populatesExactPadding()
      throws Exception {
    // FFmpeg writes a 1000 Hz movie timescale by default, so the edit list duration of 3001 ms only
    // approximates the 132357 samples of the track.
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 1_000,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 3_001);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 131, 130, 1_024, 1, 261);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(131);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(763);
  }

  @Test
  public void parseStbl_withAacShortenedLastSampleAndShorterEditList_includesEditTrimInPadding()
      throws Exception {
    // The edit list ends one full frame before the shortened last sample.
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 131_333);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 131, 130, 1_024, 1, 261);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(131);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(763 + 1_024);
  }

  @Test
  public void parseStbl_withAacEditListAndTimestampGapBeforeLastSample_doesNotAddGapToPadding()
      throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 3_072);
    // (sample_count, delta) x3: 1024, 2048 (dropped frame gap), 1024.
    Mp4Box.ContainerBox stblBox =
        createAudioStblBox(/* sampleCount= */ 3, 1, 1_024, 1, 2_048, 1, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_withAacEditListAndOnlyTwoSamples_doesNotAdjustEncoderPadding()
      throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 2_048);
    // (sample_count, delta) x2: 2048 (dropped frame gap), 1024. With only two samples there is no
    // way to tell a shortened last sample from a gap before it.
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 2, 1, 2_048, 1, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(2);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_withAacEditListAndLongerLastSample_doesNotAdjustEncoderPadding()
      throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 3_524);
    // (sample_count, delta) x2: two full frames and a last sample longer than a frame.
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 3, 2, 1_024, 1, 2_500);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_withAacEditListEndingSlightlyAfterLastSample_clampsEncoderPaddingToZero()
      throws Exception {
    // The edit list ends 1 timescale unit after the track, within the rounding tolerance.
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 44_100,
            /* movieTimescale= */ 44_100,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 2_049);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 3, 3, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_withNonAacEditListAndShortenedLastSample_doesNotAdjustEncoderPadding()
      throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_OPUS,
            /* timescale= */ 48_000,
            /* movieTimescale= */ 48_000,
            /* editListMediaTime= */ 312,
            /* editListDuration= */ 2_088);
    // (sample_count, delta) x2: two full 20 ms frames and a last frame shortened to 480.
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 3, 2, 960, 1, 480);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(312);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_coarseMovieTimescaleWithinOneUnit_appliesGaplessInfo() throws Exception {
    // Edit ends 48 ticks (1 movie unit) past the track.
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 48_000,
            /* movieTimescale= */ 1_000,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 193);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 10, 10, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(10);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_coarseMovieTimescalePastOneUnit_skipsGaplessInfo() throws Exception {
    // Edit ends 49 ticks (> 1 movie unit) past the track.
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 48_000,
            /* movieTimescale= */ 1_000,
            /* editListMediaTime= */ 1_025,
            /* editListDuration= */ 193);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 10, 10, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(gaplessInfoHolder.hasGaplessInfo()).isFalse();
    assertThat(sampleTable.sampleCount).isEqualTo(9);
  }

  @Test
  public void parseStbl_finerMovieTimescaleWithinTwoTicks_appliesGaplessInfo() throws Exception {
    // Edit ends 2 ticks past the track (1 movie unit is 0 ticks).
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 48_000,
            /* movieTimescale= */ 90_000,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 3_844);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 3, 3, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    assertThat(gaplessInfoHolder.encoderDelay).isEqualTo(1_024);
    assertThat(gaplessInfoHolder.encoderPadding).isEqualTo(0);
  }

  @Test
  public void parseStbl_unsetAudioSampleRate_skipsGaplessInfo() throws Exception {
    Track track =
        new Track.Builder()
            .setType(C.TRACK_TYPE_AUDIO)
            .setTimescale(48_000)
            .setMovieTimescale(1_000)
            .setFormat(new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_IAMF).build())
            .setEditListDurations(ImmutableLongArray.of(4_000))
            .setEditListMediaTimes(ImmutableLongArray.of(96_000))
            .build();
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 6, 6, 48_000);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(gaplessInfoHolder.hasGaplessInfo()).isFalse();
    assertThat(sampleTable.sampleCount).isEqualTo(4);
  }

  @Test
  public void parseStbl_zeroMovieTimescaleAndZeroEditDuration_skipsGaplessInfo() throws Exception {
    Track track =
        createAudioTrack(
            MimeTypes.AUDIO_AAC,
            /* timescale= */ 48_000,
            /* movieTimescale= */ 0,
            /* editListMediaTime= */ 1_024,
            /* editListDuration= */ 0);
    Mp4Box.ContainerBox stblBox = createAudioStblBox(/* sampleCount= */ 6, 6, 1_024);
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, gaplessInfoHolder, /* omitTrackSampleTable= */ false);

    assertThat(gaplessInfoHolder.hasGaplessInfo()).isFalse();
    assertThat(sampleTable.sampleCount).isEqualTo(6);
  }

  private static Track createAudioTrack(
      String sampleMimeType,
      int timescale,
      int movieTimescale,
      long editListMediaTime,
      long editListDuration) {
    return new Track.Builder()
        .setType(C.TRACK_TYPE_AUDIO)
        .setTimescale(timescale)
        .setMovieTimescale(movieTimescale)
        .setFormat(
            new Format.Builder().setSampleMimeType(sampleMimeType).setSampleRate(timescale).build())
        .setEditListDurations(ImmutableLongArray.of(editListDuration))
        .setEditListMediaTimes(ImmutableLongArray.of(editListMediaTime))
        .build();
  }

  /**
   * Creates an stbl box with {@code sampleCount} samples in a single chunk, where {@code
   * sttsEntries} are (sample_count, sample_delta) pairs.
   */
  private static Mp4Box.ContainerBox createAudioStblBox(int sampleCount, int... sttsEntries) {
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, sampleCount)); // sample_size, sample_count
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 1, 0)); // entry_count, chunk_offset
    // entry_count, first_chunk, samples_per_chunk, sample_description_index
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 1, 1, sampleCount, 1));
    stblBox.add(
        createFullBox(
            Mp4Box.TYPE_stts, Ints.concat(new int[] {sttsEntries.length / 2}, sttsEntries)));
    return stblBox;
  }

  private static Mp4Box.LeafBox createFullBox(int type, int... fields) {
    ByteBuffer buffer =
        ByteBuffer.allocate(Mp4Box.FULL_HEADER_SIZE + fields.length * Integer.BYTES)
            .put(new byte[Mp4Box.FULL_HEADER_SIZE]);
    for (int field : fields) {
      buffer.putInt(field);
    }
    return new Mp4Box.LeafBox(type, new ParsableByteArray(buffer.array()));
  }

  @Test
  public void parseTrak_withOpusDopsBox_convertsDopsToLittleEndianOpusHead()
      throws ParserException {
    byte[] dOpsBody =
        ByteBuffer.allocate(11)
            .order(ByteOrder.BIG_ENDIAN)
            .put((byte) 0) // Version
            .put((byte) 2) // OutputChannelCount
            .putShort((short) 312) // PreSkip
            .putInt(48_000) // InputSampleRate
            .putShort((short) 258) // OutputGain
            .put((byte) 0) // ChannelMappingFamily
            .array();
    byte[] expectedOpusHead =
        ByteBuffer.allocate(19)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".getBytes(UTF_8))
            .put((byte) 1) // Version
            .put((byte) 2) // OutputChannelCount
            .putShort((short) 312) // PreSkip
            .putInt(48_000) // InputSampleRate
            .putShort((short) 258) // OutputGain
            .put((byte) 0) // ChannelMappingFamily
            .array();
    Mp4Box.ContainerBox trak = createOpusTrakWithDopsBox(dOpsBody);

    Track track =
        BoxParser.parseTrak(
            trak,
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_OPUS);
    assertThat(track.format.initializationData).hasSize(3);
    byte[] opusHead = track.format.initializationData.get(0);
    assertThat(opusHead).isEqualTo(expectedOpusHead);
    assertThat(OpusUtil.getPreSkipSamples(opusHead)).isEqualTo(312);
    long preSkipNanos =
        ByteBuffer.wrap(track.format.initializationData.get(1))
            .order(ByteOrder.nativeOrder())
            .getLong();
    assertThat(preSkipNanos).isEqualTo(6_500_000L);
  }

  @Test
  public void parseTrak_withTruncatedOpusDopsBox_throwsParserException() {
    byte[] truncatedDopsBody = new byte[10]; // Minimum valid dOps payload size is 11 bytes.
    Mp4Box.ContainerBox trak = createOpusTrakWithDopsBox(truncatedDopsBody);

    assertThrows(
        ParserException.class,
        () ->
            BoxParser.parseTrak(
                trak,
                createSimpleMvhd(),
                /* duration= */ C.TIME_UNSET,
                /* drmInitData= */ null,
                /* ignoreEditLists= */ false,
                /* isQuickTime= */ false));
  }

  @Test
  public void parseTrak_mpeghMhaPWithoutMhaC_padsEmptyConfig() throws ParserException {
    byte[] mhaPBox = BoxUtils.wrapIntoBox("mhaP", new byte[] {2, 0x10, 0x12});
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_mhm1, mhaPBox);

    Track track =
        BoxParser.parseTrak(
            trak,
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_MPEGH_MHM1);
    assertThat(track.format.initializationData).hasSize(2);
    assertThat(track.format.initializationData.get(0)).isEmpty();
    assertThat(track.format.initializationData.get(1)).isEqualTo(new byte[] {0x10, 0x12});
  }

  @Test
  public void parseTrak_mpeghZeroCompatibleSets_leavesInitDataEmpty() throws ParserException {
    byte[] mhaPBox = BoxUtils.wrapIntoBox("mhaP", new byte[] {0});
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_mhm1, mhaPBox);

    Track track =
        BoxParser.parseTrak(
            trak,
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.initializationData).isEmpty();
  }

  @Test
  public void parseTrak_mpeghMhaCAndMhaP_placesConfigFirst(
      @TestParameter({"mha1", "mhm1"}) String sampleEntryType,
      @TestParameter boolean mhaPBeforeMhaC)
      throws ParserException {
    int atomType = sampleEntryType.equals("mha1") ? Mp4Box.TYPE_mha1 : Mp4Box.TYPE_mhm1;
    byte[] mpeghConfig = new byte[] {0x0D, 0x19, 0x00, 0x4C};
    byte[] mhaCBox = createMhaCBox(/* profileLevelIndication= */ 0x0D, mpeghConfig);
    byte[] mhaPBox = BoxUtils.wrapIntoBox("mhaP", new byte[] {1, 0x12});
    Mp4Box.ContainerBox trak =
        mhaPBeforeMhaC
            ? createAudioTrak(atomType, mhaPBox, mhaCBox)
            : createAudioTrak(atomType, mhaCBox, mhaPBox);

    Track track =
        BoxParser.parseTrak(
            trak,
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType)
        .isEqualTo(
            sampleEntryType.equals("mha1")
                ? MimeTypes.AUDIO_MPEGH_MHA1
                : MimeTypes.AUDIO_MPEGH_MHM1);
    assertThat(track.format.codecs).isEqualTo(sampleEntryType + ".0D");
    assertThat(track.format.initializationData).hasSize(2);
    assertThat(track.format.initializationData.get(0)).isEqualTo(mpeghConfig);
    assertThat(track.format.initializationData.get(1)).isEqualTo(new byte[] {0x12});
  }

  @Test
  public void parseTrak_nonMpeghWithMhaBoxes_preservesCodecInitData() throws ParserException {
    byte[] dOpsBox =
        BoxUtils.wrapIntoBox(
            "dOps",
            ByteBuffer.allocate(11)
                .order(ByteOrder.BIG_ENDIAN)
                .put((byte) 0) // Version
                .put((byte) 2) // OutputChannelCount
                .putShort((short) 312) // PreSkip
                .putInt(48_000) // InputSampleRate
                .putShort((short) 0) // OutputGain
                .put((byte) 0) // ChannelMappingFamily
                .array());
    byte[] mhaCBox = createMhaCBox(/* profileLevelIndication= */ 0x0D, new byte[] {0x0D, 0x19});
    byte[] mhaPBox = BoxUtils.wrapIntoBox("mhaP", new byte[] {1, 0x12});
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_Opus, dOpsBox, mhaCBox, mhaPBox);

    Track track =
        BoxParser.parseTrak(
            trak,
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_OPUS);
    assertThat(track.format.codecs).isNull();
    assertThat(track.format.initializationData).hasSize(3);
    assertThat(OpusUtil.getPreSkipSamples(track.format.initializationData.get(0))).isEqualTo(312);
  }

  @Test
  public void parseTrak_truncatedMhaC_throwsParserException(
      // Short header (< 5 bytes) and declared mpegh3daConfigLength (10) exceeding box body (2).
      @TestParameter({"010D", "010D13000A0102"}) String mhaCBodyHex) {
    byte[] truncatedMhaC = BoxUtils.wrapIntoBox("mhaC", Util.getBytesFromHexString(mhaCBodyHex));
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_mhm1, truncatedMhaC);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseTrak(
                    trak,
                    createSimpleMvhd(),
                    /* duration= */ C.TIME_UNSET,
                    /* drmInitData= */ null,
                    /* ignoreEditLists= */ false,
                    /* isQuickTime= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_truncatedMhaP_throwsParserException(
      // Short header (< 1 byte) and declared numCompatibleSets (4) exceeding box body (1).
      @TestParameter({"", "0412"}) String mhaPBodyHex) {
    byte[] truncatedMhaP = BoxUtils.wrapIntoBox("mhaP", Util.getBytesFromHexString(mhaPBodyHex));
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_mhm1, truncatedMhaP);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseTrak(
                    trak,
                    createSimpleMvhd(),
                    /* duration= */ C.TIME_UNSET,
                    /* drmInitData= */ null,
                    /* ignoreEditLists= */ false,
                    /* isQuickTime= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_mhaBoxExceedingParent_throwsParserException(
      @TestParameter({"mhaC", "mhaP"}) String boxType) {
    // Box declares size 100 while only 14 bytes remain in the enclosing sample entry.
    byte[] oversizedBox =
        ByteBuffer.allocate(14)
            .putInt(100)
            .put(boxType.getBytes(UTF_8))
            .put(new byte[] {1, 0x0D, 0x13, 0, 1, 0x12})
            .array();
    Mp4Box.ContainerBox trak = createAudioTrak(Mp4Box.TYPE_mhm1, oversizedBox);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseTrak(
                    trak,
                    createSimpleMvhd(),
                    /* duration= */ C.TIME_UNSET,
                    /* drmInitData= */ null,
                    /* ignoreEditLists= */ false,
                    /* isQuickTime= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_h263WithD263Box_populatesCodecs(@TestParameter boolean withBitrBox)
      throws Exception {
    // 3GPP TS 26.244 d263 body: vendor (4B), decoder_version (1B), level (1B), profile (1B).
    byte[] d263Body =
        new byte[] {'F', 'F', 'M', 'P', /* version= */ 0, /* level= */ 45, /* profile= */ 3};
    if (withBitrBox) {
      d263Body = Bytes.concat(d263Body, BoxUtils.wrapIntoBox("bitr", new byte[8]));
    }
    byte[] sampleEntry = createVideoSampleEntry("s263", BoxUtils.wrapIntoBox("d263", d263Body));
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(1), sampleEntry);
    Mp4Box.ContainerBox trak = createTrakWithStsd("vide", stsdBytes);

    Track track = parseTrak(trak);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.VIDEO_H263);
    assertThat(track.format.codecs).isEqualTo("s263.3.45");
  }

  @Test
  public void parseTrak_h263WithTruncatedD263Box_leavesCodecsNull() throws Exception {
    // 4-byte body (< 7 bytes required for level/profile), followed by another box.
    byte[] d263Box = BoxUtils.wrapIntoBox("d263", new byte[] {'F', 'F', 'M', 'P'});
    byte[] trailingPasp = BoxUtils.wrapIntoBox("pasp", Ints.toByteArray(1), Ints.toByteArray(1));
    byte[] sampleEntry = createVideoSampleEntry("s263", d263Box, trailingPasp);
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(1), sampleEntry);
    Mp4Box.ContainerBox trak = createTrakWithStsd("vide", stsdBytes);

    Track track = parseTrak(trak);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.VIDEO_H263);
    assertThat(track.format.codecs).isNull();
  }

  private static Mp4Box.ContainerBox createOpusTrakWithDopsBox(byte[] dOpsBody) {
    return createAudioTrak(Mp4Box.TYPE_Opus, BoxUtils.wrapIntoBox("dOps", dOpsBody));
  }

  private static Mp4Box.ContainerBox createAudioTrak(int sampleEntryType, byte[]... childBoxes) {
    return createAudioTrak(sampleEntryType, /* quickTimeSoundDescriptionVersion= */ 0, childBoxes);
  }

  private static Mp4Box.ContainerBox createAudioTrak(
      int sampleEntryType, int quickTimeSoundDescriptionVersion, byte[]... childBoxes) {
    byte[] childData = Bytes.concat(childBoxes);
    int v1ExtensionSize = quickTimeSoundDescriptionVersion == 1 ? 16 : 0;
    int sampleEntrySize = Mp4Box.HEADER_SIZE + 8 + 20 + v1ExtensionSize + childData.length;
    int stsdBoxSize = Mp4Box.FULL_HEADER_SIZE + 4 + sampleEntrySize;
    ByteBuffer stsdBuffer =
        ByteBuffer.allocate(stsdBoxSize)
            .putInt(stsdBoxSize)
            .putInt(Mp4Box.TYPE_stsd)
            .putInt(0) // version and flags
            .putInt(1) // numberOfEntries
            .putInt(sampleEntrySize)
            .putInt(sampleEntryType)
            .put(new byte[6]) // reserved
            .putShort((short) 1) // data_reference_index
            .putShort((short) quickTimeSoundDescriptionVersion)
            .put(new byte[6]) // revision + vendor (or reserved for v0)
            .putShort((short) 2) // channelCount
            .putShort((short) 16) // sampleSize
            .putShort((short) 0) // compressionId
            .putShort((short) 0) // packetSize
            .putInt(48_000 << 16); // sampleRate (16.16 fixed-point)
    if (quickTimeSoundDescriptionVersion == 1) {
      // QuickTime v1 extension: samplesPerPacket, bytesPerPacket, bytesPerFrame, bytesPerSample.
      stsdBuffer.putInt(1).putInt(3).putInt(6).putInt(2);
    }
    byte[] stsdBytes = stsdBuffer.put(childData).array();
    Mp4Box.ContainerBox stbl = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stbl.add(new Mp4Box.LeafBox(Mp4Box.TYPE_stsd, new ParsableByteArray(stsdBytes)));
    Mp4Box.ContainerBox minf = new Mp4Box.ContainerBox(Mp4Box.TYPE_minf, /* endPosition= */ 0);
    minf.add(stbl);
    Mp4Box.ContainerBox mdia = new Mp4Box.ContainerBox(Mp4Box.TYPE_mdia, /* endPosition= */ 0);
    mdia.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_hdlr,
            new ParsableByteArray(
                ByteBuffer.allocate(20).putInt(/* index= */ 16, 0x736f756e).array())));
    mdia.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_mdhd,
            new ParsableByteArray(
                ByteBuffer.allocate(32).putInt(/* index= */ 20, 48_000).array())));
    mdia.add(minf);
    Mp4Box.ContainerBox trak = new Mp4Box.ContainerBox(Mp4Box.TYPE_trak, /* endPosition= */ 0);
    trak.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_tkhd,
            new ParsableByteArray(ByteBuffer.allocate(92).putInt(/* index= */ 20, 1).array())));
    trak.add(mdia);
    return trak;
  }

  private static Mp4Box.LeafBox createSimpleMvhd() {
    return new Mp4Box.LeafBox(
        Mp4Box.TYPE_mvhd,
        new ParsableByteArray(ByteBuffer.allocate(24).putInt(/* index= */ 20, 1000).array()));
  }

  private static byte[] createMhaCBox(int profileLevelIndication, byte[] mpeghConfig) {
    byte[] body =
        ByteBuffer.allocate(5 + mpeghConfig.length)
            .put((byte) 1) // configurationVersion
            .put((byte) profileLevelIndication)
            .put((byte) 0x13) // referenceChannelLayout
            .putShort((short) mpeghConfig.length)
            .put(mpeghConfig)
            .array();
    return BoxUtils.wrapIntoBox("mhaC", body);
  }

  private static ParsableByteArray createXyzBox(String locationString) {
    byte[] stringBytes = locationString.getBytes(UTF_8);
    byte[] data =
        ByteBuffer.allocate(2 + 2 + stringBytes.length)
            .putShort((short) stringBytes.length)
            .putShort((short) 0x15C7) // language code
            .put(stringBytes)
            .array();
    return new ParsableByteArray(data);
  }

  private static void verifyStz2Parsing(Mp4Box.LeafBox stz2Atom) throws ParserException {
    BoxParser.Stz2SampleSizeBox box = new BoxParser.Stz2SampleSizeBox(stz2Atom);
    assertThat(box.getSampleCount()).isEqualTo(4);
    assertThat(box.getFixedSampleSize()).isEqualTo(C.LENGTH_UNSET);
    for (int i = 0; i < box.getSampleCount(); i++) {
      assertThat(box.readNextSampleSize()).isEqualTo(i + 1);
    }
  }

  @Test
  public void maybeConvertMebxTrackToIt35_withMultipleKeys_selectsHagcIt35Key() {
    byte[] nonIt35Key =
        createMebxKeyEntry(
            /* localKeyId= */ "met1",
            /* keyNamespace= */ 0x6d647461, // 'mdta'
            /* keyValue= */ 0x74657374,
            /* setuPayload= */ null);
    byte[] shortIt35Prefix = new byte[] {(byte) 0xB5};
    byte[] shortIt35Key =
        createMebxKeyEntry(
            /* localKeyId= */ "shrt",
            /* keyNamespace= */ 0x6d653463, // 'me4c'
            /* keyValue= */ Mp4Box.TYPE_it35,
            createSetuPayload(shortIt35Prefix));
    byte[] nonHagcIt35Prefix = new byte[] {(byte) 0xB5, 0x00, 0x31, 0x00, 0x01};
    byte[] nonHagcIt35Key =
        createMebxKeyEntry(
            /* localKeyId= */ "h10p",
            /* keyNamespace= */ 0x6d653463, // 'me4c'
            /* keyValue= */ Mp4Box.TYPE_it35,
            createSetuPayload(nonHagcIt35Prefix));
    byte[] hagcPrefix = new byte[] {(byte) 0xB5, 0x00, (byte) 0x90, 0x00, 0x01};
    byte[] hrsdPayload = "SMPTE-ST2094-50\0".getBytes(UTF_8);
    byte[] hagcSetuPayloadWithHrsd =
        Bytes.concat(createSetuPayload(hagcPrefix), BoxUtils.wrapIntoBox("hrsd", hrsdPayload));
    byte[] hagcIt35Key =
        createMebxKeyEntry(
            /* localKeyId= */ "hagc",
            /* keyNamespace= */ 0x6d653463, // 'me4c'
            /* keyValue= */ Mp4Box.TYPE_it35,
            hagcSetuPayloadWithHrsd);
    byte[] keysPayload =
        ByteBuffer.allocate(
                nonIt35Key.length
                    + shortIt35Key.length
                    + nonHagcIt35Key.length
                    + hagcIt35Key.length)
            .put(nonIt35Key)
            .put(shortIt35Key)
            .put(nonHagcIt35Key)
            .put(hagcIt35Key)
            .array();
    Track mebxTrack =
        new Track.Builder()
            .setId(2)
            .setType(C.TRACK_TYPE_METADATA)
            .setFormat(
                new Format.Builder()
                    .setId(2)
                    .setSampleMimeType(MimeTypes.APPLICATION_MEBX)
                    .setInitializationData(ImmutableList.of(keysPayload))
                    .build())
            .build();

    Track convertedTrack = BoxParser.maybeConvertMebxTrackToIt35(mebxTrack);

    assertThat(convertedTrack).isNotNull();
    assertThat(convertedTrack.format.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_ITUT_T35);
    assertThat(convertedTrack.format.initializationData.get(0)).isEqualTo(hagcPrefix);
    assertThat(convertedTrack.sampleTransformation).isEqualTo(Track.TRANSFORMATION_MEBX_UNBOX);
    assertThat(convertedTrack.mebxKeyId).isEqualTo(0x68616763); // 'hagc'
  }

  @Test
  public void positionAtMebxBoxPayload_withMultiplexedSample_positionsAtMatchingPayload() {
    byte[] otherPayload = new byte[] {0x01, 0x02, 0x03, 0x04};
    byte[] targetPayload = new byte[] {0x10, 0x20, 0x30};
    byte[] trailingPayload = new byte[] {0x7F};
    byte[] sampleBytes =
        Bytes.concat(
            BoxUtils.wrapIntoBox("met1", otherPayload),
            BoxUtils.wrapIntoBox("hagc", targetPayload),
            BoxUtils.wrapIntoBox("met2", trailingPayload));
    ParsableByteArray sampleData = new ParsableByteArray(sampleBytes);

    boolean found = BoxParser.positionAtMebxBoxPayload(sampleData, /* targetKeyId= */ 0x68616763);

    assertThat(found).isTrue();
    byte[] extracted = new byte[sampleData.bytesLeft()];
    sampleData.readBytes(extracted, /* offset= */ 0, extracted.length);
    assertThat(extracted).isEqualTo(targetPayload);
  }

  @Test
  public void parseTrak_withCdscAndRndrTrackReferences_populatesFormatMetadata()
      throws ParserException {
    byte[] dOpsBody =
        ByteBuffer.allocate(11)
            .order(ByteOrder.BIG_ENDIAN)
            .put((byte) 0) // Version
            .put((byte) 2) // OutputChannelCount
            .putShort((short) 312) // PreSkip
            .putInt(48_000) // InputSampleRate
            .putShort((short) 258) // OutputGain
            .put((byte) 0) // ChannelMappingFamily
            .array();
    Mp4Box.ContainerBox trak = createOpusTrakWithDopsBox(dOpsBody);
    Mp4Box.ContainerBox tref = new Mp4Box.ContainerBox(Mp4Box.TYPE_tref, /* endPosition= */ 0);
    byte[] cdscBytes = BoxUtils.wrapIntoBox("cdsc", Ints.toByteArray(2));
    byte[] rndrBytes = BoxUtils.wrapIntoBox("rndr", Ints.toByteArray(1), Ints.toByteArray(3));
    tref.add(new Mp4Box.LeafBox(Mp4Box.TYPE_cdsc, new ParsableByteArray(cdscBytes)));
    tref.add(new Mp4Box.LeafBox(Mp4Box.TYPE_rndr, new ParsableByteArray(rndrBytes)));
    trak.add(tref);
    Mp4Box.LeafBox mvhd =
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_mvhd,
            new ParsableByteArray(ByteBuffer.allocate(24).putInt(/* index= */ 20, 1000).array()));

    Track track =
        BoxParser.parseTrak(
            trak,
            mvhd,
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.metadata).isNotNull();
    assertThat(track.format.metadata.getEntriesOfType(Mp4TrackReferenceData.class))
        .containsExactly(
            new Mp4TrackReferenceData(Mp4Box.TYPE_cdsc, ImmutableList.of(2)),
            new Mp4TrackReferenceData(Mp4Box.TYPE_rndr, ImmutableList.of(1, 3)))
        .inOrder();
  }

  @Test
  public void parseStbl_stszSampleCountExceedsBoxSize_throwsParserException() {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    // Variable sample size (0), sample_count = 0x10000003, but only 1 entry (4 bytes) follows.
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 0, 0x10000003, 100));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 1, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 1, 1024));

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_fixedStszCountExceedsChunks_clampsToChunkCount(
      @TestParameter boolean omitTrackSampleTable) throws Exception {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    // Fixed sample size (100), declares 0x10000003 samples, but chunks only cover 3 samples.
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 0x10000003));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 2, 1000, 2000));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 2, 1, 2, 1, 2, 1, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 3, 1000));

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, new GaplessInfoHolder(), omitTrackSampleTable);

    assertThat(sampleTable.sampleCount).isEqualTo(3);
    if (omitTrackSampleTable) {
      assertThat(sampleTable.offsets).isEmpty();
      assertThat(sampleTable.sizes).isEmpty();
    } else {
      assertThat(sampleTable.offsets).isEqualTo(new long[] {1000, 1100, 2000});
      assertThat(sampleTable.sizes).isEqualTo(new int[] {100, 100, 100});
    }
  }

  @Test
  public void parseStbl_emptyStcoWithEditList_returnsEmptySampleTable(
      @TestParameter({MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_RAW}) String sampleMimeType,
      @TestParameter boolean omitTrackSampleTable)
      throws Exception {
    Format.Builder format = new Format.Builder().setSampleMimeType(sampleMimeType);
    if (sampleMimeType.equals(MimeTypes.AUDIO_RAW)) {
      format.setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2);
    }
    Track track =
        new Track.Builder()
            .setType(C.TRACK_TYPE_AUDIO)
            .setTimescale(1_000)
            .setMovieTimescale(1_000)
            .setFormat(format.build())
            .setEditListDurations(ImmutableLongArray.of(500))
            .setEditListMediaTimes(ImmutableLongArray.of(0))
            .build();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 4, 10));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 10, 100));

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(track, stblBox, new GaplessInfoHolder(), omitTrackSampleTable);

    assertThat(sampleTable.sampleCount).isEqualTo(0);
    assertThat(sampleTable.offsets).isEmpty();
    assertThat(sampleTable.durationUs).isEqualTo(0);
  }

  @Test
  public void parseStbl_stcoEntryCountExceedsBoxSize_throwsParserException() {
    Track track =
        new Track.Builder()
            .setType(C.TRACK_TYPE_AUDIO)
            .setTimescale(48_000)
            .setFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setPcmEncoding(C.ENCODING_PCM_16BIT)
                    .setChannelCount(2)
                    .build())
            .build();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 4, 10));
    // Declares 0x10000003 chunk offsets in a box with only 1 entry.
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 0x10000003, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 1, 1, 10, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 10, 1));

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_co64EntryCountExceedsBoxSize_throwsParserException() {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 1));
    // Declares 2 64-bit offsets (16 bytes required), but box only holds 1 (8 bytes).
    stblBox.add(createFullBox(Mp4Box.TYPE_co64, 2, 0, 1000));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 1, 1, 1, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 1, 1024));

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_stscEntryCountExceedsBoxSize_throwsParserException() {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 1, 0));
    // Declares 0x10000003 stsc entries, but box only holds 1 entry.
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 0x10000003, 1, 1, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 1, 1024));

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_nonEmptyStcoWithEmptyStsc_throwsParserException() {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 1, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 0));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 1, 1024));

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_stscNonMonotonicFirstChunk_clampsUsingActiveRun() throws Exception {
    Track track = createSimpleAudioTrack();
    Mp4Box.ContainerBox stblBox = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stblBox.add(createFullBox(Mp4Box.TYPE_stsz, 100, 10));
    stblBox.add(createFullBox(Mp4Box.TYPE_stco, 2, 1000, 2000));
    // Second entry repeats first_chunk=1, so chunk 2 keeps the active run (2 samples/chunk).
    stblBox.add(createFullBox(Mp4Box.TYPE_stsc, 2, 1, 2, 1, 1, 5, 1));
    stblBox.add(createFullBox(Mp4Box.TYPE_stts, 1, 4, 1000));

    TrackSampleTable sampleTable =
        BoxParser.parseStbl(
            track, stblBox, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false);

    assertThat(sampleTable.sampleCount).isEqualTo(4);
    assertThat(sampleTable.offsets).isEqualTo(new long[] {1000, 1100, 2000, 2100});
  }

  @Test
  public void parseTrackReference_withEmptyPayload_returnsNull() {
    byte[] emptyRndrBytes = BoxUtils.wrapIntoBox("rndr");
    Mp4Box.LeafBox rndrBox =
        new Mp4Box.LeafBox(Mp4Box.TYPE_rndr, new ParsableByteArray(emptyRndrBytes));

    Mp4TrackReferenceData trackReference = BoxParser.parseTrackReference(rndrBox);

    assertThat(trackReference).isNull();
  }

  private enum InvalidMdtaKeysCase {
    TRUNCATED_ENTRY_COUNT(),
    NEGATIVE_ENTRY_COUNT(Ints.toByteArray(-1)),
    OVERSIZED_ENTRY_COUNT(Ints.toByteArray(Integer.MAX_VALUE)),
    ENTRY_SIZE_TOO_SMALL(Ints.toByteArray(1), Ints.toByteArray(4), new byte[4]),
    ENTRY_SIZE_MIN_VALUE(Ints.toByteArray(1), Ints.toByteArray(Integer.MIN_VALUE), new byte[4]),
    ENTRY_SIZE_EXCEEDS_BOX(Ints.toByteArray(1), Ints.toByteArray(Integer.MAX_VALUE), new byte[4]),
    // entryCount == 2 fits 16 bytes at 8 bytes each, but entry 0 consumes all 16 bytes.
    TRUNCATED_SECOND_ENTRY(Ints.toByteArray(2), Ints.toByteArray(16), new byte[12]);

    final ImmutableList<Byte> keysPayload;

    InvalidMdtaKeysCase(byte[]... parts) {
      this.keysPayload = ImmutableList.copyOf(Bytes.asList(Bytes.concat(parts)));
    }
  }

  @Test
  public void parseMdtaFromMeta_invalidKeysBox_returnsNull(
      @TestParameter InvalidMdtaKeysCase testCase) {
    Mp4Box.ContainerBox meta =
        createMdtaMeta(Bytes.toArray(testCase.keysPayload), /* ilstPayload= */ new byte[0]);

    Metadata metadata = BoxParser.parseMdtaFromMeta(meta);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseMdtaFromMeta_invalidIlstAtomSize_returnsNull(
      @TestParameter({"-2147483648", "0", "4", "2147483647"}) int atomSize) {
    // Include a second zero int and trailing bytes so atomSize == 4 would stay in the loop and
    // spin on atomSize == 0 without the minimum-size guard.
    byte[] ilstPayload = Bytes.concat(Ints.toByteArray(atomSize), Ints.toByteArray(0), new byte[8]);
    Mp4Box.ContainerBox meta = createMdtaMeta(Ints.toByteArray(0), ilstPayload);

    Metadata metadata = BoxParser.parseMdtaFromMeta(meta);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseMdtaFromMeta_truncatedHdlrBox_returnsNull() {
    Mp4Box.ContainerBox meta = createMdtaMeta(Ints.toByteArray(0), /* ilstPayload= */ new byte[0]);
    meta.leafChildren.removeIf(box -> box.type == Mp4Box.TYPE_hdlr);
    meta.add(new Mp4Box.LeafBox(Mp4Box.TYPE_hdlr, new ParsableByteArray(new byte[16])));

    Metadata metadata = BoxParser.parseMdtaFromMeta(meta);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseCommonEncryptionSinfFromParent_withInvalidChildAtomSize_throwsParserException(
      @TestParameter({"0", "2147483647"}) int atomSize, @TestParameter boolean insideSchiBox) {
    byte[] badChild = createRawBox(atomSize, "tenc", new byte[4]);
    byte[] sinfBytes =
        insideSchiBox
            ? BoxUtils.wrapIntoBox(
                "sinf",
                BoxUtils.wrapIntoBox("frma", "avc1".getBytes(UTF_8)),
                BoxUtils.wrapIntoBox("schm", Ints.toByteArray(0), "cenc".getBytes(UTF_8)),
                BoxUtils.wrapIntoBox("schi", badChild))
            : BoxUtils.wrapIntoBox("sinf", badChild);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseCommonEncryptionSinfFromParent(
                    new ParsableByteArray(sinfBytes), /* position= */ 0, sinfBytes.length));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_withInvalidStsdEntryCount_throwsParserException(
      @TestParameter({"-1", "2147483647"}) int entryCount) {
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(entryCount));
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_truncatedStsd_throwsParserException(
      @TestParameter({"8", "12", "15"}) int boxSize) {
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", new byte[boxSize]);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  private enum InvalidElstEntryCountCase {
    NEGATIVE(-1),
    MAX_INT(Integer.MAX_VALUE),
    EXCEEDS_REMAINING_BYTES(1);

    final int entryCount;

    InvalidElstEntryCountCase(int entryCount) {
      this.entryCount = entryCount;
    }
  }

  @Test
  public void parseTrak_withInvalidElstEntryCount_throwsParserException(
      @TestParameter({"0", "1"}) int version, @TestParameter InvalidElstEntryCountCase testCase) {
    int entrySize = version == 1 ? 20 : 12;
    byte[] trailingBytes =
        testCase == InvalidElstEntryCountCase.EXCEEDS_REMAINING_BYTES
            ? new byte[entrySize - 1]
            : new byte[0];
    byte[] elstBytes =
        BoxUtils.wrapIntoBox(
            "elst",
            Ints.toByteArray(version << 24),
            Ints.toByteArray(testCase.entryCount),
            trailingBytes);
    Mp4Box.ContainerBox edts = new Mp4Box.ContainerBox(Mp4Box.TYPE_edts, /* endPosition= */ 0);
    edts.add(new Mp4Box.LeafBox(Mp4Box.TYPE_elst, new ParsableByteArray(elstBytes)));
    byte[] stsdBytes = BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(0));
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);
    trak.add(edts);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_truncatedElst_throwsParserException(
      @TestParameter({"8", "12", "15"}) int boxSize) {
    Mp4Box.ContainerBox edts = new Mp4Box.ContainerBox(Mp4Box.TYPE_edts, /* endPosition= */ 0);
    edts.add(new Mp4Box.LeafBox(Mp4Box.TYPE_elst, new ParsableByteArray(new byte[boxSize])));
    byte[] stsdBytes = BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(0));
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);
    trak.add(edts);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  private enum InvalidStsdChildCase {
    TX3G_EXCEEDS_STSD("text", createRawBox(0x40000000, "tx3g", new byte[8])),
    TX3G_TOO_SHORT("text", BoxUtils.wrapIntoBox("tx3g")),
    MP4S_ESDS_EXCEEDS_ENTRY(
        "text",
        BoxUtils.wrapIntoBox("mp4s", new byte[8], createRawBox(0x40000000, "esds", new byte[4]))),
    VIDEO_AV1C_EXCEEDS_ENTRY(
        "vide", createVideoSampleEntry("av01", createRawBox(0x40000000, "av1C", new byte[4]))),
    VIDEO_APVC_TOO_SHORT("vide", createVideoSampleEntry("apv1", BoxUtils.wrapIntoBox("apvC"))),
    VIDEO_PROJ_EXCEEDS_SV3D(
        "vide",
        createVideoSampleEntry(
            "av01", BoxUtils.wrapIntoBox("sv3d", createRawBox(0x40000000, "proj", new byte[4])))),
    VIDEO_TRAILING_BYTES("vide", createVideoSampleEntry("av01", new byte[2])),
    AUDIO_DEC3_EXCEEDS_ENTRY(
        "soun", createAudioSampleEntry("ec-3", createRawBox(0x40000000, "dec3", new byte[4]))),
    AUDIO_DFLA_TOO_SHORT("soun", createAudioSampleEntry("fLaC", BoxUtils.wrapIntoBox("dfLa"))),
    AUDIO_ALAC_TOO_SHORT("soun", createAudioSampleEntry("alac", BoxUtils.wrapIntoBox("alac"))),
    AUDIO_TRAILING_BYTES("soun", createAudioSampleEntry("ec-3", new byte[2])),
    // Integer.MAX_VALUE overflows keysPosition + keysAtomSize to a negative int if summed.
    MEBX_KEYS_EXCEEDS_ENTRY(
        "meta",
        BoxUtils.wrapIntoBox(
            "mebx", new byte[8], createRawBox(Integer.MAX_VALUE, "keys", new byte[4]))),
    MEBX_PRECEDING_SIBLING_EXCEEDS_ENTRY(
        "meta",
        BoxUtils.wrapIntoBox(
            "mebx",
            new byte[8],
            createRawBox(Integer.MAX_VALUE, "free"),
            BoxUtils.wrapIntoBox("keys", new byte[4])));

    final String handlerType;
    final ImmutableList<Byte> sampleEntryBytes;

    InvalidStsdChildCase(String handlerType, byte[] sampleEntryBytes) {
      this.handlerType = handlerType;
      this.sampleEntryBytes = ImmutableList.copyOf(Bytes.asList(sampleEntryBytes));
    }
  }

  @Test
  public void parseTrak_withInvalidStsdChildAtomSize_throwsParserException(
      @TestParameter InvalidStsdChildCase testCase) {
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox(
            "stsd",
            Ints.toByteArray(0),
            Ints.toByteArray(1),
            Bytes.toArray(testCase.sampleEntryBytes));
    Mp4Box.ContainerBox trak = createTrakWithStsd(testCase.handlerType, stsdBytes);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  private enum InvalidIacbCase {
    TOO_SHORT_NO_VERSION(""),
    TOO_SHORT_NO_LEB128("00"),
    TRUNCATED_LEB128("008080"),
    OVERLONG_LEB128("00808080808080808000"),
    SIZE_INT_MAX("00FFFFFFFF07"),
    SIZE_EXCEEDS_INT_MAX("008080808008"),
    SIZE_EXCEEDS_BOX("00050102");

    final String iacbBodyHex;

    InvalidIacbCase(String iacbBodyHex) {
      this.iacbBodyHex = iacbBodyHex;
    }
  }

  @Test
  public void parseTrak_withInvalidIacbBox_throwsParserException(
      @TestParameter InvalidIacbCase testCase) {
    // Trailing sibling box verifies bounds are enforced against iacb rather than the whole stsd.
    byte[] sampleEntry =
        createAudioSampleEntry(
            "iamf",
            BoxUtils.wrapIntoBox("iacb", Util.getBytesFromHexString(testCase.iacbBodyHex)),
            BoxUtils.wrapIntoBox("free", new byte[16]));
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(1), sampleEntry);
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);

    ParserException exception = assertThrows(ParserException.class, () -> parseTrak(trak));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseTrak_withValidIacbBoxAndTrailingSibling_parsesBothBoxes() throws Exception {
    byte[] btrtBox =
        BoxUtils.wrapIntoBox(
            "btrt", Ints.toByteArray(0), Ints.toByteArray(256_000), Ints.toByteArray(128_000));
    byte[] sampleEntry =
        createAudioSampleEntry(
            "iamf", BoxUtils.wrapIntoBox("iacb", new byte[] {0x00, 0x00}), btrtBox);
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(1), sampleEntry);
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);

    Track track = parseTrak(trak);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_IAMF);
    assertThat(track.format.initializationData).hasSize(1);
    assertThat(track.format.initializationData.get(0)).isEmpty();
    assertThat(track.format.averageBitrate).isEqualTo(128_000);
  }

  private enum InvalidEsdsCase {
    EMPTY_SIZE(""),
    SIZE_INT_MAX("87FFFFFF7F"),
    SIZE_OVERFLOWS_INT("8880808000"),
    TRUNCATED_SIZE("80"),
    SIZE_EXCEEDS_BOX("051190");

    final String decoderSpecificInfoTailHex;

    InvalidEsdsCase(String decoderSpecificInfoTailHex) {
      this.decoderSpecificInfoTailHex = decoderSpecificInfoTailHex;
    }
  }

  @Test
  public void parseTrak_withInvalidEsdsBox_throwsParserException(
      @TestParameter InvalidEsdsCase testCase, @TestParameter boolean wrappedInWave) {
    byte[] esdsPrefix =
        Util.getBytesFromHexString(
            "00000000" // version and flags
                + "0319000100" // ES_Descriptor: tag, size, ES_ID, flags
                + "041140" // DecoderConfigDescriptor: tag, size, objectTypeIndication (AAC)
                + "00000000" // streamType and bufferSizeDB
                + "00000000" // maxBitrate
                + "00000000" // avgBitrate
                + "05"); // DecoderSpecificInfo tag
    byte[] esdsBox =
        BoxUtils.wrapIntoBox(
            "esds", esdsPrefix, Util.getBytesFromHexString(testCase.decoderSpecificInfoTailHex));
    byte[] trailingSibling = BoxUtils.wrapIntoBox("free", new byte[16]);
    // Trailing sibling box verifies bounds are enforced against esds rather than the whole stsd.
    byte[] sampleEntry =
        wrappedInWave
            ? createAudioSampleEntry("mp4a", BoxUtils.wrapIntoBox("wave", esdsBox, trailingSibling))
            : createAudioSampleEntry("mp4a", esdsBox, trailingSibling);
    byte[] stsdBytes =
        BoxUtils.wrapIntoBox("stsd", Ints.toByteArray(0), Ints.toByteArray(1), sampleEntry);
    Mp4Box.ContainerBox trak = createTrakWithStsd("soun", stsdBytes);

    ParserException exception =
        assertThrows(
            ParserException.class, () -> parseTrak(trak, /* isQuickTime= */ wrappedInWave));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_withEditedSampleCountOverflowingInt_throwsParserException() {
    int sampleCount = 50_000;
    int editCount = 42_950; // 50_000 * 42_950 = 2_147_500_000 > Integer.MAX_VALUE.
    long[] editDurations = new long[editCount];
    Arrays.fill(editDurations, sampleCount);
    long[] editMediaTimes = new long[editCount];
    Track track =
        new Track.Builder()
            .setType(C.TRACK_TYPE_AUDIO)
            .setTimescale(1_000)
            .setMovieTimescale(1_000)
            .setFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setSampleRate(48_000)
                    .build())
            .setEditListDurations(ImmutableLongArray.copyOf(editDurations))
            .setEditListMediaTimes(ImmutableLongArray.copyOf(editMediaTimes))
            .build();
    Mp4Box.ContainerBox stbl = createAudioStblBox(sampleCount, sampleCount, 1);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stbl, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  @Test
  public void parseStbl_withNegativeEditSpanFollowedByPositiveEdit_throwsParserException() {
    // First edit overflows editMediaTime + editDuration negative (startIndex = 3, endIndex = 0),
    // while the second edit has +4 samples so the combined sum would be positive (+1).
    Track track =
        new Track.Builder()
            .setType(C.TRACK_TYPE_AUDIO)
            .setTimescale(1_000)
            .setMovieTimescale(1_000)
            .setFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setSampleRate(48_000)
                    .build())
            .setEditListDurations(ImmutableLongArray.of(1L, 4L))
            .setEditListMediaTimes(ImmutableLongArray.of(Long.MAX_VALUE, 0L))
            .build();
    Mp4Box.ContainerBox stbl = createAudioStblBox(/* sampleCount= */ 4, 4, 1);

    ParserException exception =
        assertThrows(
            ParserException.class,
            () ->
                BoxParser.parseStbl(
                    track, stbl, new GaplessInfoHolder(), /* omitTrackSampleTable= */ false));

    assertThat(exception.contentIsMalformed).isTrue();
  }

  private static @Nullable Track parseTrak(Mp4Box.ContainerBox trak) throws ParserException {
    return parseTrak(trak, /* isQuickTime= */ false);
  }

  private static @Nullable Track parseTrak(Mp4Box.ContainerBox trak, boolean isQuickTime)
      throws ParserException {
    return BoxParser.parseTrak(
        trak,
        createSimpleMvhd(),
        /* duration= */ C.TIME_UNSET,
        /* drmInitData= */ null,
        /* ignoreEditLists= */ false,
        isQuickTime);
  }

  private static Mp4Box.ContainerBox createMdtaMeta(byte[] keysPayload, byte[] ilstPayload) {
    Mp4Box.ContainerBox meta = new Mp4Box.ContainerBox(Mp4Box.TYPE_meta, /* endPosition= */ 0);
    meta.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_hdlr,
            new ParsableByteArray(
                ByteBuffer.allocate(20)
                    .putInt(/* index= */ 16, Util.getIntegerCodeForString("mdta"))
                    .array())));
    meta.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_keys,
            new ParsableByteArray(BoxUtils.wrapIntoBox("keys", Ints.toByteArray(0), keysPayload))));
    meta.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_ilst, new ParsableByteArray(BoxUtils.wrapIntoBox("ilst", ilstPayload))));
    return meta;
  }

  private static Mp4Box.ContainerBox createTrakWithStsd(String handlerType, byte[] stsdBytes) {
    Mp4Box.ContainerBox stbl = new Mp4Box.ContainerBox(Mp4Box.TYPE_stbl, /* endPosition= */ 0);
    stbl.add(new Mp4Box.LeafBox(Mp4Box.TYPE_stsd, new ParsableByteArray(stsdBytes)));
    Mp4Box.ContainerBox minf = new Mp4Box.ContainerBox(Mp4Box.TYPE_minf, /* endPosition= */ 0);
    minf.add(stbl);
    Mp4Box.ContainerBox mdia = new Mp4Box.ContainerBox(Mp4Box.TYPE_mdia, /* endPosition= */ 0);
    mdia.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_hdlr,
            new ParsableByteArray(
                ByteBuffer.allocate(20)
                    .putInt(/* index= */ 16, Util.getIntegerCodeForString(handlerType))
                    .array())));
    mdia.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_mdhd,
            new ParsableByteArray(
                ByteBuffer.allocate(32).putInt(/* index= */ 20, 48_000).array())));
    mdia.add(minf);
    Mp4Box.ContainerBox trak = new Mp4Box.ContainerBox(Mp4Box.TYPE_trak, /* endPosition= */ 0);
    trak.add(
        new Mp4Box.LeafBox(
            Mp4Box.TYPE_tkhd,
            new ParsableByteArray(ByteBuffer.allocate(92).putInt(/* index= */ 20, 1).array())));
    trak.add(mdia);
    return trak;
  }

  private static byte[] createAudioSampleEntry(String type, byte[]... children) {
    byte[] header =
        ByteBuffer.allocate(28)
            .putShort(/* index= */ 6, (short) 1) // data_reference_index
            .putShort(/* index= */ 16, (short) 2) // channelCount
            .putShort(/* index= */ 18, (short) 16) // sampleSize
            .putInt(/* index= */ 24, 48_000 << 16) // sampleRate (16.16 fixed-point)
            .array();
    return BoxUtils.wrapIntoBox(type, header, Bytes.concat(children));
  }

  private static byte[] createVideoSampleEntry(String type, byte[]... children) {
    return BoxUtils.wrapIntoBox(type, new byte[78], Bytes.concat(children));
  }

  private static byte[] createRawBox(int declaredSize, String type, byte[]... bodyParts) {
    return Bytes.concat(
        Ints.toByteArray(declaredSize), type.getBytes(UTF_8), Bytes.concat(bodyParts));
  }

  @Test
  public void parseTrak_quickTimeV1PcmWaveEnda_parsesPcmEncoding(
      @TestParameter({"in24", "in32", "fl32", "fl64"}) String fourCc,
      @TestParameter boolean isLittleEndian)
      throws ParserException {
    int sampleEntryType = Util.getIntegerCodeForString(fourCc);
    byte[] frmaBox = BoxUtils.wrapIntoBox("frma", Ints.toByteArray(sampleEntryType));
    byte[] terminatorBox = new byte[] {0, 0, 0, 8, 0, 0, 0, 0};
    byte[] waveBox =
        BoxUtils.wrapIntoBox(
            "wave",
            frmaBox,
            createEndaBox(/* littleEndian= */ isLittleEndian ? 1 : 0),
            terminatorBox);

    Track track =
        BoxParser.parseTrak(
            createAudioTrak(sampleEntryType, /* quickTimeSoundDescriptionVersion= */ 1, waveBox),
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ true);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    int expectedPcmEncoding = getExpectedQuickTimePcmEncoding(fourCc, isLittleEndian);
    assertThat(track.format.pcmEncoding).isEqualTo(expectedPcmEncoding);
    assertThat(track.format.channelCount).isEqualTo(2);
    assertThat(track.format.sampleRate).isEqualTo(48_000);
  }

  @Test
  public void parseTrak_v1In24WithIsQuickTimeFalse_parsesLittleEndian() throws ParserException {
    byte[] frmaBox = BoxUtils.wrapIntoBox("frma", Ints.toByteArray(Mp4Box.TYPE_in24));
    byte[] terminatorBox = new byte[] {0, 0, 0, 8, 0, 0, 0, 0};
    byte[] waveBox =
        BoxUtils.wrapIntoBox("wave", frmaBox, createEndaBox(/* littleEndian= */ 1), terminatorBox);

    Track track =
        BoxParser.parseTrak(
            createAudioTrak(Mp4Box.TYPE_in24, /* quickTimeSoundDescriptionVersion= */ 1, waveBox),
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ false);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(track.format.pcmEncoding).isEqualTo(C.ENCODING_PCM_24BIT);
  }

  @Test
  public void parseTrak_quickTimeV1In24WithoutEnda_defaultsToBigEndian() throws ParserException {
    Track track =
        BoxParser.parseTrak(
            createAudioTrak(Mp4Box.TYPE_in24, /* quickTimeSoundDescriptionVersion= */ 1),
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ true);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(track.format.pcmEncoding).isEqualTo(C.ENCODING_PCM_24BIT_BIG_ENDIAN);
  }

  @Test
  public void parseTrak_quickTimeV1In24DirectEnda_parsesLittleEndian() throws ParserException {
    Track track =
        BoxParser.parseTrak(
            createAudioTrak(
                Mp4Box.TYPE_in24,
                /* quickTimeSoundDescriptionVersion= */ 1,
                createEndaBox(/* littleEndian= */ 1)),
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ true);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(track.format.pcmEncoding).isEqualTo(C.ENCODING_PCM_24BIT);
  }

  @Test
  public void parseTrak_quickTimeV1In24ShortEnda_defaultsToBigEndian() throws ParserException {
    byte[] shortEndaWaveBox = BoxUtils.wrapIntoBox("wave", BoxUtils.wrapIntoBox("enda"));

    Track track =
        BoxParser.parseTrak(
            createAudioTrak(
                Mp4Box.TYPE_in24, /* quickTimeSoundDescriptionVersion= */ 1, shortEndaWaveBox),
            createSimpleMvhd(),
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            /* ignoreEditLists= */ false,
            /* isQuickTime= */ true);

    assertThat(track).isNotNull();
    assertThat(track.format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(track.format.pcmEncoding).isEqualTo(C.ENCODING_PCM_24BIT_BIG_ENDIAN);
  }

  @Test
  public void parseTrak_quickTimeV1In24EndaExceedsWave_throwsParserException() {
    // 9-byte enda claiming size 10 inside a 17-byte wave, followed by a free box so an unbounded
    // read would spill into the free box and read 0x0100 (little-endian).
    byte[] truncatedEnda =
        ByteBuffer.allocate(9).putInt(10).putInt(Mp4Box.TYPE_enda).put((byte) 1).array();
    byte[] waveBox = BoxUtils.wrapIntoBox("wave", truncatedEnda);
    byte[] trailingFreeBox = BoxUtils.wrapIntoBox("free");

    assertThrows(
        ParserException.class,
        () ->
            BoxParser.parseTrak(
                createAudioTrak(
                    Mp4Box.TYPE_in24,
                    /* quickTimeSoundDescriptionVersion= */ 1,
                    waveBox,
                    trailingFreeBox),
                createSimpleMvhd(),
                /* duration= */ C.TIME_UNSET,
                /* drmInitData= */ null,
                /* ignoreEditLists= */ false,
                /* isQuickTime= */ true));
  }

  @Test
  public void parseTrak_quickTimeV1In24MalformedWave_throwsParserException(
      @TestParameter({
            "7FFFFFFF656E64610001", // 'enda' declaring Integer.MAX_VALUE size
            "00000001", // 4 trailing bytes (< 8-byte box header) at end of stsd
            "7FFFFFFF66726D6100000001" // Preceding 'frma' child declaring Integer.MAX_VALUE size
          })
          String wavePayloadHex) {
    byte[] waveBox = BoxUtils.wrapIntoBox("wave", Util.getBytesFromHexString(wavePayloadHex));

    assertThrows(
        ParserException.class,
        () ->
            BoxParser.parseTrak(
                createAudioTrak(
                    Mp4Box.TYPE_in24, /* quickTimeSoundDescriptionVersion= */ 1, waveBox),
                createSimpleMvhd(),
                /* duration= */ C.TIME_UNSET,
                /* drmInitData= */ null,
                /* ignoreEditLists= */ false,
                /* isQuickTime= */ true));
  }

  @Test
  public void isQuickTimeFtyp_quickTimeMajorBrand_returnsTrue() {
    byte[] ftyp =
        BoxUtils.wrapIntoBox(
            "ftyp", "qt  ".getBytes(UTF_8), Ints.toByteArray(0x00000200), "isom".getBytes(UTF_8));

    boolean isQuickTime = BoxParser.isQuickTimeFtyp(new ParsableByteArray(ftyp));

    assertThat(isQuickTime).isTrue();
  }

  @Test
  public void isQuickTimeFtyp_quickTimeCompatibleBrand_returnsTrue() {
    byte[] ftyp =
        BoxUtils.wrapIntoBox(
            "ftyp",
            "isom".getBytes(UTF_8),
            Ints.toByteArray(0x00000200),
            "iso2".getBytes(UTF_8),
            "qt  ".getBytes(UTF_8));

    boolean isQuickTime = BoxParser.isQuickTimeFtyp(new ParsableByteArray(ftyp));

    assertThat(isQuickTime).isTrue();
  }

  @Test
  public void isQuickTimeFtyp_withoutQuickTimeBrand_returnsFalse() {
    byte[] ftyp =
        BoxUtils.wrapIntoBox(
            "ftyp",
            "isom".getBytes(UTF_8),
            "qt  ".getBytes(UTF_8), // minor_version
            "iso2".getBytes(UTF_8),
            "mp41".getBytes(UTF_8));

    boolean isQuickTime = BoxParser.isQuickTimeFtyp(new ParsableByteArray(ftyp));

    assertThat(isQuickTime).isFalse();
  }

  @Test
  public void isQuickTimeFtyp_shortOrUnalignedWithoutMatchingBrand_returnsFalse(
      @TestParameter({"0", "8", "10", "12", "14", "18"}) int length) {
    byte[] ftyp = new byte[length];

    boolean isQuickTime = BoxParser.isQuickTimeFtyp(new ParsableByteArray(ftyp));

    assertThat(isQuickTime).isFalse();
  }

  private static @C.PcmEncoding int getExpectedQuickTimePcmEncoding(
      String fourCc, boolean isLittleEndian) {
    switch (fourCc) {
      case "in24":
        return isLittleEndian ? C.ENCODING_PCM_24BIT : C.ENCODING_PCM_24BIT_BIG_ENDIAN;
      case "in32":
        return isLittleEndian ? C.ENCODING_PCM_32BIT : C.ENCODING_PCM_32BIT_BIG_ENDIAN;
      case "fl32":
        return isLittleEndian ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_FLOAT_BIG_ENDIAN;
      case "fl64":
        return isLittleEndian ? C.ENCODING_PCM_DOUBLE : C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
      default:
        throw new IllegalArgumentException(fourCc);
    }
  }

  private static byte[] createEndaBox(int littleEndian) {
    return BoxUtils.wrapIntoBox(
        "enda", ByteBuffer.allocate(2).putShort((short) littleEndian).array());
  }

  private static Track createSimpleAudioTrack() {
    return new Track.Builder()
        .setType(C.TRACK_TYPE_AUDIO)
        .setTimescale(48_000)
        .setFormat(new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        .build();
  }

  private static byte[] createSetuPayload(byte[] identifier) {
    return ByteBuffer.allocate(1 + identifier.length)
        .put((byte) identifier.length)
        .put(identifier)
        .array();
  }

  private static byte[] createMebxKeyEntry(
      String localKeyId, int keyNamespace, int keyValue, byte @Nullable [] setuPayload) {
    byte[] keydBox =
        BoxUtils.wrapIntoBox("keyd", Ints.toByteArray(keyNamespace), Ints.toByteArray(keyValue));
    byte[] setuBox = setuPayload != null ? BoxUtils.wrapIntoBox("setu", setuPayload) : new byte[0];
    return BoxUtils.wrapIntoBox(localKeyId, keydBox, setuBox);
  }
}
