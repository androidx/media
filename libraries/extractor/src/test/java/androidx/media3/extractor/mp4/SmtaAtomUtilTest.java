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

import androidx.media3.common.Metadata;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.BoxUtils;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.metadata.mp4.SmtaMetadataEntry;
import com.google.common.primitives.Bytes;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link SmtaAtomUtil}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class SmtaAtomUtilTest {

  @Test
  public void parseSmta_validSlowMotionV2_returnsExpectedMetadata() {
    byte[] sautBox = createSautBox(/* recordingMode= */ 12, /* svcTemporalLayerCount= */ 4);
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], sautBox);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new SmtaMetadataEntry(
                    /* captureFrameRate= */ 240, /* svcTemporalLayerCount= */ 4)));
  }

  @Test
  public void parseSmta_validSlowMotionV2HevcWithSrfr_returnsExpectedMetadata() {
    byte[] sautBox = createSautBox(/* recordingMode= */ 21, /* svcTemporalLayerCount= */ 4);
    byte[] srfrBox = BoxUtils.wrapIntoBox("srfr", new byte[] {0, (byte) 240, 0, 0}); // 240.0 Q16
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], sautBox, srfrBox);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata)
        .isEqualTo(
            new Metadata(
                new SmtaMetadataEntry(
                    /* captureFrameRate= */ 240, /* svcTemporalLayerCount= */ 4)));
  }

  @Test
  public void parseSmta_shortBox_returnsNull(@TestParameter({"0", "3"}) int payloadSize) {
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[payloadSize]);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseSmta_limitBeforePosition_returnsNull(
      @TestParameter({"2", "-2147483648"}) int limit) {
    byte[] sautBox = createSautBox(/* recordingMode= */ 12, /* svcTemporalLayerCount= */ 4);
    byte[] smtaBox = BoxUtils.wrapIntoBox("smta", new byte[4], sautBox);
    ParsableByteArray smta = new ParsableByteArray(Bytes.concat(new byte[4], smtaBox));
    smta.setPosition(4);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, limit);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseSmta_invalidChildAtomSize_returnsNull(
      @TestParameter({"0", "-12", "4", "100", "2147483647"}) int invalidAtomSize) {
    byte[] malformedChild =
        ByteBuffer.allocate(Mp4Box.HEADER_SIZE)
            .putInt(invalidAtomSize)
            .putInt(0x78787878) // 'xxxx'
            .array();
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], malformedChild);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseSmta_truncatedSaut_returnsNull() {
    // saut claims 16 bytes, but only 12 bytes remain inside smta after its 12-byte full header.
    byte[] truncatedSaut =
        ByteBuffer.allocate(12).putInt(16).putInt(Mp4Box.TYPE_saut).putInt(0).array();
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], truncatedSaut);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseSmta_truncatedSrfr_returnsNull() {
    byte[] sautBox = createSautBox(/* recordingMode= */ 21, /* svcTemporalLayerCount= */ 4);
    // srfr declares 12 bytes, but only 10 bytes fit inside smta (missing 2 bytes of frame rate).
    byte[] truncatedSrfr =
        ByteBuffer.allocate(10).putInt(12).putInt(Mp4Box.TYPE_srfr).putShort((short) 240).array();
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], sautBox, truncatedSrfr);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, smta.limit());

    assertThat(metadata).isNull();
  }

  @Test
  public void parseSmta_srfrExceedsEnclosingLimit_returnsNull() {
    byte[] sautBox = createSautBox(/* recordingMode= */ 21, /* svcTemporalLayerCount= */ 4);
    byte[] srfrBox = BoxUtils.wrapIntoBox("srfr", new byte[] {0, (byte) 240, 0, 0}); // 240.0 Q16
    byte[] data = BoxUtils.wrapIntoBox("smta", new byte[4], sautBox, srfrBox);
    ParsableByteArray smta = new ParsableByteArray(data);

    Metadata metadata = SmtaAtomUtil.parseSmta(smta, /* limit= */ data.length - 1);

    assertThat(metadata).isNull();
  }

  private static byte[] createSautBox(int recordingMode, int svcTemporalLayerCount) {
    return BoxUtils.wrapIntoBox(
        "saut",
        new byte[] {
          0,
          0,
          0,
          0, // author
          0,
          (byte) recordingMode,
          1,
          (byte) svcTemporalLayerCount
        });
  }
}
