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
package androidx.media3.extractor.mp4;

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;

import androidx.media3.common.Metadata;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.BoxUtils;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.metadata.id3.InternalFrame;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link MetadataUtil}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class MetadataUtilTest {

  @Test
  public void parseIlstElement_withEmptyTagPayload_returnsNullAndAdvancesPosition() {
    ParsableByteArray ilst =
        new ParsableByteArray(
            new byte[] {
              0,
              0,
              0,
              8, // Size = 8 bytes
              (byte) 0xA9,
              'n',
              'a',
              'm' // Type = ©nam
            });

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(8);
  }

  @Test
  public void parseIlstElement_withBoxSizeZero_returnsNullAndAdvancesPosition() {
    ParsableByteArray ilst =
        new ParsableByteArray(
            new byte[] {
              0, 0, 0, 0 // Size = 0 bytes
            });

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(4);
  }

  @Test
  public void parseIlstElement_withBoxSizeSmallerThanHeaderSize_returnsNullAndAdvancesPosition() {
    ParsableByteArray ilst =
        new ParsableByteArray(
            new byte[] {
              0, 0, 0, 4 // Size = 4 bytes
            });

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(4);
  }

  @Test
  public void
      parseIlstElement_withRemainingPayloadSmallerThanAtomHeader_returnsNullAndAdvancesPosition() {
    ParsableByteArray ilst =
        new ParsableByteArray(
            new byte[] {
              0,
              0,
              0,
              15, // Size = 15 bytes
              (byte) 0xA9,
              'n',
              'a',
              'm', // Type = ©nam
              0,
              0,
              0,
              0,
              0,
              0,
              0 // 7 trailing bytes
            });

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(15);
  }

  @Test
  public void parseIlstElement_withCoverArtAndIgnoreArtwork_returnsNullAndAdvancesPosition() {
    ParsableByteArray ilst =
        new ParsableByteArray(
            new byte[] {
              0,
              0,
              0,
              24, // Size = 24 bytes
              'c',
              'o',
              'v',
              'r', // Type = covr
              0,
              0,
              0,
              16, // Data child box size
              'd',
              'a',
              't',
              'a',
              0,
              0,
              0,
              13, // jpeg flags
              0,
              0,
              0,
              0 // empty
            });

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ true);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(24);
  }

  @Test
  public void parseIlstElement_sizeExceedsLimit_returnsNullAndAdvancesToLimit() {
    byte[] data =
        ByteBuffer.allocate(32)
            .putInt(24) // Exceeds limit = 16
            .put(new byte[] {(byte) 0xA9, 'n', 'a', 'm'})
            .put(new byte[24])
            .array();
    ParsableByteArray ilst = new ParsableByteArray(data);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, /* limit= */ 16, /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(16);
  }

  @Test
  public void parseIlstElement_coverArtWithInvalidDataSize_returnsNull(
      @TestParameter({"0", "15", "100", "2147483647"}) int dataAtomSize) {
    byte[] dataPayload =
        ByteBuffer.allocate(16)
            .putInt(dataAtomSize)
            .putInt(Mp4Box.TYPE_data)
            .putInt(13) // jpeg flags
            .putInt(0) // empty
            .array();
    byte[] covrBox = BoxUtils.wrapIntoBox("covr", dataPayload);
    ParsableByteArray ilst = new ParsableByteArray(covrBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(covrBox.length);
  }

  @Test
  public void parseIlstElement_textAttributeWithInvalidDataSize_returnsNull(
      @TestParameter({"12", "100"}) int dataAtomSize) {
    byte[] dataPayload =
        ByteBuffer.allocate(20)
            .putInt(dataAtomSize)
            .putInt(Mp4Box.TYPE_data)
            .put(new byte[8])
            .put("Test".getBytes(UTF_8))
            .array();
    byte[] namBox =
        BoxUtils.wrapIntoBox(new byte[] {(byte) 0xA9, 'n', 'a', 'm'}, ByteBuffer.wrap(dataPayload))
            .array();
    ParsableByteArray ilst = new ParsableByteArray(namBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(namBox.length);
  }

  @Test
  public void parseIlstElement_integerAttributeWithTruncatedData_returnsNull() {
    byte[] dataPayload =
        ByteBuffer.allocate(16)
            .putInt(20) // Claims 4-byte int, but only 16 bytes remain
            .putInt(Mp4Box.TYPE_data)
            .put(new byte[8])
            .array();
    byte[] tmpoBox = BoxUtils.wrapIntoBox("tmpo", dataPayload);
    ParsableByteArray ilst = new ParsableByteArray(tmpoBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(tmpoBox.length);
  }

  @Test
  public void parseIlstElement_indexAndCountWithTruncatedData_returnsNull() {
    byte[] dataPayload =
        ByteBuffer.allocate(18)
            .putInt(22) // Claims 22-byte data box, but only 18 bytes fit
            .putInt(Mp4Box.TYPE_data)
            .put(new byte[10])
            .array();
    byte[] trknBox = BoxUtils.wrapIntoBox("trkn", dataPayload);
    ParsableByteArray ilst = new ParsableByteArray(trknBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(trknBox.length);
  }

  @Test
  public void parseIlstElement_truncatedSizeHeader_returnsNullAndAdvances(
      @TestParameter({"1", "3"}) int remainingBytes) {
    ParsableByteArray ilst = new ParsableByteArray(new byte[8]);
    ilst.setPosition(2);
    int limit = 2 + remainingBytes;

    Metadata.Entry entry = MetadataUtil.parseIlstElement(ilst, limit, /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(limit);
  }

  @Test
  public void parseIlstElement_limitBeforePosition_returnsNull(
      @TestParameter({"2", "-2147483648"}) int limit) {
    ParsableByteArray ilst = new ParsableByteArray(new byte[12]);
    ilst.setPosition(4);

    Metadata.Entry entry = MetadataUtil.parseIlstElement(ilst, limit, /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(4);
  }

  @Test
  public void parseIlstElement_validInternalAttribute_returnsInternalFrame() {
    byte[] meanBox = BoxUtils.wrapIntoBox("mean", new byte[4], "com.apple.iTunes".getBytes(UTF_8));
    byte[] nameBox = BoxUtils.wrapIntoBox("name", new byte[4], "iTunSMPB".getBytes(UTF_8));
    byte[] dataBox =
        BoxUtils.wrapIntoBox("data", new byte[8], " 00000000 00000840".getBytes(UTF_8));
    byte[] internalBox = BoxUtils.wrapIntoBox("----", meanBox, nameBox, dataBox);
    ParsableByteArray ilst = new ParsableByteArray(internalBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry)
        .isEqualTo(new InternalFrame("com.apple.iTunes", "iTunSMPB", " 00000000 00000840"));
    assertThat(ilst.getPosition()).isEqualTo(internalBox.length);
  }

  @Test
  public void parseIlstElement_internalAttributeWithInvalidChildSize_returnsNull(
      @TestParameter({"0", "4", "8", "100", "2147483647"}) int childAtomSize) {
    byte[] malformedChild =
        ByteBuffer.allocate(12)
            .putInt(childAtomSize)
            .putInt(Mp4Box.TYPE_mean)
            .putInt(0) // version + flags
            .array();
    byte[] internalBox = BoxUtils.wrapIntoBox("----", malformedChild);
    ParsableByteArray ilst = new ParsableByteArray(internalBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(internalBox.length);
  }

  @Test
  public void parseIlstElement_internalAttributeWithShortDataAtom_returnsNull() {
    byte[] meanBox = BoxUtils.wrapIntoBox("mean", new byte[4], "domain".getBytes(UTF_8));
    byte[] nameBox = BoxUtils.wrapIntoBox("name", new byte[4], "name".getBytes(UTF_8));
    byte[] shortDataBox = BoxUtils.wrapIntoBox("data", new byte[4]); // 12 bytes (< 16 required)
    byte[] internalBox = BoxUtils.wrapIntoBox("----", meanBox, nameBox, shortDataBox);
    ParsableByteArray ilst = new ParsableByteArray(internalBox);

    Metadata.Entry entry =
        MetadataUtil.parseIlstElement(ilst, ilst.limit(), /* ignoreArtwork= */ false);

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(internalBox.length);
  }

  @Test
  public void parseMdtaMetadataEntryFromIlst_invalidDataSize_returnsNull(
      @TestParameter({"-2147483648", "0", "4", "12", "100", "2147483647"}) int dataAtomSize) {
    byte[] payload =
        ByteBuffer.allocate(20)
            .putInt(dataAtomSize)
            .putInt(Mp4Box.TYPE_data)
            .putInt(1) // typeIndicator
            .putInt(0) // localeIndicator
            .putInt(0)
            .array();
    ParsableByteArray ilst = new ParsableByteArray(payload);

    Metadata.Entry entry =
        MetadataUtil.parseMdtaMetadataEntryFromIlst(ilst, ilst.limit(), /* key= */ "test.key");

    assertThat(entry).isNull();
  }

  @Test
  public void parseMdtaMetadataEntryFromIlst_invalidSiblingSize_returnsNull(
      @TestParameter({"-2147483648", "0", "4", "100", "2147483647"}) int siblingAtomSize) {
    byte[] payload =
        ByteBuffer.allocate(16).putInt(siblingAtomSize).putInt(Mp4Box.TYPE_free).putLong(0).array();
    ParsableByteArray ilst = new ParsableByteArray(payload);

    Metadata.Entry entry =
        MetadataUtil.parseMdtaMetadataEntryFromIlst(ilst, ilst.limit(), /* key= */ "test.key");

    assertThat(entry).isNull();
  }

  @Test
  public void parseMdtaMetadataEntryFromIlst_endBeforePosition_returnsNull(
      @TestParameter({"2", "-2147483648"}) int endPosition) {
    byte[] payload =
        ByteBuffer.allocate(24)
            .putInt(0) // leading padding before position 4
            .putInt(20) // valid data atom size
            .putInt(Mp4Box.TYPE_data)
            .putInt(1) // typeIndicator
            .putInt(0) // localeIndicator
            .putInt(42)
            .array();
    ParsableByteArray ilst = new ParsableByteArray(payload);
    ilst.setPosition(4);

    Metadata.Entry entry =
        MetadataUtil.parseMdtaMetadataEntryFromIlst(ilst, endPosition, /* key= */ "test.key");

    assertThat(entry).isNull();
    assertThat(ilst.getPosition()).isEqualTo(4);
  }
}
