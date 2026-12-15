/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.common;

import static com.google.common.truth.Truth.assertThat;

import android.hardware.DataSpace;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link ColorInfo}. */
@RunWith(AndroidJUnit4.class)
public final class ColorInfoTest {

  @Config(minSdk = 33)
  @Test
  public void toDataSpace_sdrBt709Limited_packsExpectedDataSpace() {
    int dataSpace = ColorInfo.SDR_BT709_LIMITED.toDataSpace();

    assertThat(dataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT709, DataSpace.TRANSFER_SMPTE_170M, DataSpace.RANGE_LIMITED));
  }

  @Config(minSdk = 33)
  @Test
  public void toDataSpace_hdrFormats_packsExpectedDataSpace() {
    ColorInfo pqColorInfo =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build();
    ColorInfo hlgColorInfo =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .setColorRange(C.COLOR_RANGE_FULL)
            .build();

    int pqDataSpace = pqColorInfo.toDataSpace();
    int hlgDataSpace = hlgColorInfo.toDataSpace();

    assertThat(pqDataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT2020, DataSpace.TRANSFER_ST2084, DataSpace.RANGE_LIMITED));
    assertThat(hlgDataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT2020, DataSpace.TRANSFER_HLG, DataSpace.RANGE_FULL));
  }

  @Config(minSdk = 33)
  @Test
  public void toDataSpace_bt601AndOtherTransfers_packsExpectedDataSpace() {
    ColorInfo bt601SrgbFull =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT601)
            .setColorTransfer(C.COLOR_TRANSFER_SRGB)
            .setColorRange(C.COLOR_RANGE_FULL)
            .build();
    ColorInfo gamma22Limited =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorTransfer(C.COLOR_TRANSFER_GAMMA_2_2)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build();
    ColorInfo linearFull =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorTransfer(C.COLOR_TRANSFER_LINEAR)
            .setColorRange(C.COLOR_RANGE_FULL)
            .build();

    int bt601SrgbDataSpace = bt601SrgbFull.toDataSpace();
    int gamma22DataSpace = gamma22Limited.toDataSpace();
    int linearDataSpace = linearFull.toDataSpace();

    assertThat(bt601SrgbDataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT601_625, DataSpace.TRANSFER_SRGB, DataSpace.RANGE_FULL));
    assertThat(gamma22DataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT709, DataSpace.TRANSFER_GAMMA2_2, DataSpace.RANGE_LIMITED));
    assertThat(linearDataSpace)
        .isEqualTo(
            DataSpace.pack(
                DataSpace.STANDARD_BT709, DataSpace.TRANSFER_LINEAR, DataSpace.RANGE_FULL));
  }

  @Config(minSdk = 33)
  @Test
  public void toDataSpace_unsetOrUnmappedFields_packsUnspecified() {
    ColorInfo unsetColorInfo = new ColorInfo.Builder().build();
    ColorInfo displayP3ColorInfo =
        new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_DISPLAY_P3).build();

    int unsetDataSpace = unsetColorInfo.toDataSpace();
    int displayP3DataSpace = displayP3ColorInfo.toDataSpace();

    int expectedUnspecified =
        DataSpace.pack(
            DataSpace.STANDARD_UNSPECIFIED,
            DataSpace.TRANSFER_UNSPECIFIED,
            DataSpace.RANGE_UNSPECIFIED);
    assertThat(unsetDataSpace).isEqualTo(expectedUnspecified);
    assertThat(displayP3DataSpace).isEqualTo(expectedUnspecified);
  }
}
