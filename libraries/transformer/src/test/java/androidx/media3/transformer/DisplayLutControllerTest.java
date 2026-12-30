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
package androidx.media3.transformer;

import static androidx.media3.common.util.Util.getBytesFromHexString;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.hardware.DisplayLuts;
import android.hardware.LutProperties;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.SurfaceControl;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.video.HagcDisplayLut;
import androidx.media3.common.video.HagcMetadata;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowDisplayManager;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Unit tests for {@link SurfaceViewFrameWriter.DisplayLutController}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 37) // AGTM display LUTs are only enabled from API 37.
public final class DisplayLutControllerTest {

  private static final int DEFAULT_LUT_SIZE = 16;
  private static final float DEFAULT_DISPLAY_HDR_SDR_RATIO = 2f;
  private static final ColorInfo HLG_COLOR_INFO =
      new ColorInfo.Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorTransfer(C.COLOR_TRANSFER_HLG)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .build();

  // Version 0, 203-nit reference white, reference white tone mapping with baseline headroom 2.0
  // (desired ratio 4.0).
  private static final byte[] VALID_HAGC_PAYLOAD = getBytesFromHexString("00404E2080");

  private Display display;
  private ShadowDisplay shadowDisplay;
  private SurfaceViewFrameWriter.DisplayLutController displayLutController;
  private RecordingTransaction transaction;
  private SurfaceControl surfaceControl;

  @Before
  public void setUp() {
    DisplayManager displayManager =
        checkNotNull(
            ApplicationProvider.getApplicationContext().getSystemService(DisplayManager.class));
    display = checkNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY));
    shadowDisplay = shadowOf(display);
    shadowDisplay.setHdrSdrRatio(DEFAULT_DISPLAY_HDR_SDR_RATIO);
    surfaceControl = new SurfaceControl.Builder().setName("DisplayLutControllerTest").build();
    displayLutController = new SurfaceViewFrameWriter.DisplayLutController();
    // Robolectric's Display has no LUT support, so after the controller reads it from a first
    // frame, set a small LUT config directly.
    displayLutController.applyLutAndHeadroom(
        new RecordingTransaction(),
        surfaceControl,
        display,
        /* colorInfo= */ null,
        /* hagcPayload= */ null);
    displayLutController.selectLutConfig(
        new LutProperties[] {
          createLutProperties(
              LutProperties.ONE_DIMENSION, DEFAULT_LUT_SIZE, LutProperties.SAMPLING_KEY_CIE_Y)
        });
    transaction = new RecordingTransaction();
  }

  @After
  public void tearDown() {
    surfaceControl.release();
  }

  @Test
  public void applyLutAndHeadroom_newDisplayWithoutLutSupport_clearsLutAndHeadroom() {
    DisplayManager displayManager =
        checkNotNull(
            ApplicationProvider.getApplicationContext().getSystemService(DisplayManager.class));
    Display newDisplay =
        checkNotNull(
            displayManager.getDisplay(ShadowDisplayManager.addDisplay(/* qualifiersStr= */ "")));
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    // Robolectric's displays have no LUT support, so moving to a new display drops the LUT config
    // from setUp.
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, newDisplay, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    assertThat(transaction.lutWrites).containsExactly(true, false).inOrder();
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f, 0f).inOrder();
  }

  @Test
  public void selectLutConfig_multipleEntries_prefersCieYThenMaxRgbThenRgb() {
    LutProperties rgb =
        createLutProperties(
            LutProperties.ONE_DIMENSION, /* size= */ 32, LutProperties.SAMPLING_KEY_RGB);
    LutProperties maxRgb =
        createLutProperties(
            LutProperties.ONE_DIMENSION, /* size= */ 64, LutProperties.SAMPLING_KEY_MAX_RGB);
    LutProperties cieY =
        createLutProperties(
            LutProperties.ONE_DIMENSION, /* size= */ 16, LutProperties.SAMPLING_KEY_CIE_Y);

    DisplayLuts.Entry chosenWithAll = applyLutAndHeadroomWithLutProperties(rgb, maxRgb, cieY);
    DisplayLuts.Entry chosenWithoutCieY = applyLutAndHeadroomWithLutProperties(rgb, maxRgb);
    DisplayLuts.Entry chosenRgbOnly = applyLutAndHeadroomWithLutProperties(rgb);

    assertThat(chosenWithAll.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_CIE_Y);
    assertThat(chosenWithAll.getBuffer()).hasLength(16);
    assertThat(chosenWithoutCieY.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_MAX_RGB);
    assertThat(chosenWithoutCieY.getBuffer()).hasLength(64);
    assertThat(chosenRgbOnly.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_RGB);
    assertThat(chosenRgbOnly.getBuffer()).hasLength(32);
  }

  @Test
  public void selectLutConfig_entryWithMultipleSamplingKeys_prefersCieY() {
    LutProperties rgb =
        createLutProperties(
            LutProperties.ONE_DIMENSION, /* size= */ 32, LutProperties.SAMPLING_KEY_RGB);
    LutProperties maxRgbAndCieY =
        createLutProperties(
            LutProperties.ONE_DIMENSION,
            /* size= */ 64,
            LutProperties.SAMPLING_KEY_MAX_RGB,
            LutProperties.SAMPLING_KEY_CIE_Y);

    DisplayLuts.Entry chosenLut = applyLutAndHeadroomWithLutProperties(rgb, maxRgbAndCieY);

    assertThat(chosenLut.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_CIE_Y);
    assertThat(chosenLut.getBuffer()).hasLength(64);
  }

  @Test
  public void selectLutConfig_noUsable1dLut_clearsLutAndHeadroom() {
    LutProperties lut3d =
        createLutProperties(
            LutProperties.THREE_DIMENSION, /* size= */ 33, LutProperties.SAMPLING_KEY_CIE_Y);
    LutProperties tooSmall =
        createLutProperties(
            LutProperties.ONE_DIMENSION, /* size= */ 1, LutProperties.SAMPLING_KEY_CIE_Y);
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    displayLutController.selectLutConfig(new LutProperties[] {lut3d, tooSmall});
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    assertThat(transaction.lutWrites).containsExactly(true, false).inOrder();
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f, 0f).inOrder();
  }

  @Test
  public void applyLutAndHeadroom_validHagc_writesLutAndHeadroom() throws Exception {
    DisplayLuts.Entry expectedLut =
        HagcDisplayLut.createLut(
            checkNotNull(HagcMetadata.parse(VALID_HAGC_PAYLOAD)),
            DEFAULT_DISPLAY_HDR_SDR_RATIO,
            DEFAULT_LUT_SIZE,
            LutProperties.SAMPLING_KEY_CIE_Y);

    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    assertThat(transaction.lutWrites).containsExactly(true);
    assertThat(checkNotNull(displayLutController.getAppliedLutEntry()).getBuffer())
        .isEqualTo(expectedLut.getBuffer());
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f);
  }

  @Test
  public void applyLutAndHeadroom_samePayload_writesLutOnceAndHeadroomEveryFrame() {
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD.clone());

    assertThat(transaction.lutWrites).containsExactly(true);
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f, 4f);
  }

  @Test
  public void applyLutAndHeadroom_differentPayload_writesNewLutAndHeadroom() throws Exception {
    // Version 0, 203-nit reference white, reference white tone mapping with baseline headroom 1.0
    // (desired ratio 2.0).
    byte[] baselineHeadroomOneHagcPayload = getBytesFromHexString("0040271080");
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);
    DisplayLuts.Entry expectedLut =
        HagcDisplayLut.createLut(
            checkNotNull(HagcMetadata.parse(baselineHeadroomOneHagcPayload)),
            DEFAULT_DISPLAY_HDR_SDR_RATIO,
            DEFAULT_LUT_SIZE,
            LutProperties.SAMPLING_KEY_CIE_Y);

    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, baselineHeadroomOneHagcPayload);

    assertThat(transaction.lutWrites).containsExactly(true, true);
    assertThat(checkNotNull(displayLutController.getAppliedLutEntry()).getBuffer())
        .isEqualTo(expectedLut.getBuffer());
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f, 2f).inOrder();
  }

  @Test
  public void applyLutAndHeadroom_displayHdrSdrRatioChanged_writesNewLut() throws Exception {
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);
    DisplayLuts.Entry expectedLut =
        HagcDisplayLut.createLut(
            checkNotNull(HagcMetadata.parse(VALID_HAGC_PAYLOAD)),
            /* displayHdrSdrRatio= */ 3f,
            DEFAULT_LUT_SIZE,
            LutProperties.SAMPLING_KEY_CIE_Y);

    shadowDisplay.setHdrSdrRatio(3f);
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    assertThat(transaction.lutWrites).containsExactly(true, true);
    assertThat(checkNotNull(displayLutController.getAppliedLutEntry()).getBuffer())
        .isEqualTo(expectedLut.getBuffer());
    // The desired HDR/SDR ratio depends only on the content.
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(4f, 4f);
  }

  @Test
  public void applyLutAndHeadroom_displayHdrSdrRatioChangedAboveCap_doesNotOverwriteLut() {
    shadowDisplay.setHdrSdrRatio(6f);
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    shadowDisplay.setHdrSdrRatio(8f);
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    // 6 and 8 are both above HagcDisplayLut.MAX_HLG_HDR_SDR_RATIO, so they give the same LUT.
    assertThat(transaction.lutWrites).containsExactly(true);
  }

  @Test
  public void applyLutAndHeadroom_firstFrameWithoutHagc_writesNoLut() {
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, /* hagcPayload= */ null);

    assertThat(transaction.lutWrites).isEmpty();
    assertThat(transaction.desiredHdrHeadrooms).containsExactly(0f);
  }

  @Test
  public void applyLutAndHeadroom_frameWithoutLutBetweenValidFrames_clearsThenRestoresLut() {
    ColorInfo pqBt2020 =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build();
    ColorInfo hlgBt709 =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build();
    // Truncated adaptive tone map payload.
    byte[] malformedHagcPayload = getBytesFromHexString("0040");
    // minimum_application_version = 1 (> 0), which must be ignored per ST 2094-50 Clause C.2.1.
    byte[] unsupportedVersionHagcPayload = getBytesFromHexString("0400");

    assertClearsLutUntilNextValidFrame(pqBt2020, VALID_HAGC_PAYLOAD);
    assertClearsLutUntilNextValidFrame(hlgBt709, VALID_HAGC_PAYLOAD);
    assertClearsLutUntilNextValidFrame(/* colorInfo= */ null, VALID_HAGC_PAYLOAD);
    assertClearsLutUntilNextValidFrame(HLG_COLOR_INFO, malformedHagcPayload);
    assertClearsLutUntilNextValidFrame(HLG_COLOR_INFO, unsupportedVersionHagcPayload);
    assertClearsLutUntilNextValidFrame(HLG_COLOR_INFO, /* hagcPayload= */ null);
  }

  private static LutProperties createLutProperties(int dimension, int size, int... samplingKeys) {
    // LutProperties has a private constructor and no Robolectric shadow; Android 17.0 uses a
    // 3-arg constructor while Android 17.2+ adds input/output content state arguments. The
    // content state constant is read reflectively because it's not in the 17.0 SDK.
    try {
      return ReflectionHelpers.callConstructor(
          LutProperties.class,
          ClassParameter.from(int.class, dimension),
          ClassParameter.from(int.class, size),
          ClassParameter.from(int[].class, samplingKeys));
    } catch (RuntimeException e) {
      int contentStateSourceLinear =
          ReflectionHelpers.getStaticField(LutProperties.class, "CONTENT_STATE_SOURCE_LINEAR");
      return ReflectionHelpers.callConstructor(
          LutProperties.class,
          ClassParameter.from(int.class, dimension),
          ClassParameter.from(int.class, size),
          ClassParameter.from(int[].class, samplingKeys),
          ClassParameter.from(int.class, contentStateSourceLinear),
          ClassParameter.from(int.class, contentStateSourceLinear));
    }
  }

  private DisplayLuts.Entry applyLutAndHeadroomWithLutProperties(LutProperties... lutProperties) {
    displayLutController.selectLutConfig(lutProperties);
    displayLutController.applyLutAndHeadroom(
        transaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);
    return checkNotNull(displayLutController.getAppliedLutEntry());
  }

  private void assertClearsLutUntilNextValidFrame(
      @Nullable ColorInfo colorInfo, byte @Nullable [] hagcPayload) {
    displayLutController.applyLutAndHeadroom(
        new RecordingTransaction(), surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);
    DisplayLuts.Entry lutBeforeBadFrame = checkNotNull(displayLutController.getAppliedLutEntry());
    RecordingTransaction recordingTransaction = new RecordingTransaction();

    displayLutController.applyLutAndHeadroom(
        recordingTransaction, surfaceControl, display, colorInfo, hagcPayload);
    displayLutController.applyLutAndHeadroom(
        recordingTransaction, surfaceControl, display, HLG_COLOR_INFO, VALID_HAGC_PAYLOAD);

    assertThat(recordingTransaction.lutWrites).containsExactly(false, true).inOrder();
    assertThat(recordingTransaction.desiredHdrHeadrooms).containsExactly(0f, 4f).inOrder();
    assertThat(checkNotNull(displayLutController.getAppliedLutEntry()).getBuffer())
        .isEqualTo(lutBeforeBadFrame.getBuffer());
  }

  /** Records LUT and desired HDR headroom writes instead of sending them to SurfaceFlinger. */
  private static final class RecordingTransaction extends SurfaceControl.Transaction {

    /**
     * Whether each {@link #setLuts} call set a LUT ({@code true}) or cleared it ({@code false}).
     */
    private final List<Boolean> lutWrites;

    private final List<Float> desiredHdrHeadrooms;

    private RecordingTransaction() {
      lutWrites = new ArrayList<>();
      desiredHdrHeadrooms = new ArrayList<>();
    }

    @Override
    public SurfaceControl.Transaction setLuts(
        SurfaceControl surfaceControl, @Nullable DisplayLuts displayLuts) {
      lutWrites.add(displayLuts != null);
      return this;
    }

    @Override
    public SurfaceControl.Transaction setDesiredHdrHeadroom(
        SurfaceControl surfaceControl, float desiredRatio) {
      desiredHdrHeadrooms.add(desiredRatio);
      return this;
    }
  }
}
