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
package androidx.media3.common.video;

import static com.google.common.math.DoubleMath.log2;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.annotation.SuppressLint;
import android.hardware.DisplayLuts;
import android.hardware.LutProperties;
import androidx.media3.common.C;
import androidx.media3.common.video.HagcMetadata.AlternateImage;
import androidx.media3.common.video.HagcMetadata.ComponentMix;
import androidx.media3.common.video.HagcMetadata.GainCurve;
import androidx.media3.common.video.HagcMetadata.HeadroomAdaptiveToneMap;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link HagcDisplayLut}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 36)
public final class HagcDisplayLutTest {

  private static final float TOLERANCE = 1e-6f;

  @Test
  public void createLut_sdrDisplay_computesExpectedGains() {
    HagcMetadata metadata = createSampleCurveMetadata();

    // 5 entries sample t = 0, 0.25, 0.5, 0.75 and 1 (x ≈ 0, 0.93, 2.14, 3.49, 4.93), covering the
    // sample curve below its first control point and between each pair of control points.
    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    // At displayHdrSdrRatio = 1 (target headroom 0), full SDR alternate weight (1.0) applies.
    // For t = i / 4: x = 1000 * t^1.2 / 203, gain[i] = min(x * 2^log2Gain, 1) / t.
    // Example at t = 0.25: x = 0.933323 <= 1 -> log2Gain = -0.5 -> gain[1] = 2.639836 = gain[0].
    assertThat(entry.getDimension()).isEqualTo(LutProperties.ONE_DIMENSION);
    assertThat(entry.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_MAX_RGB);
    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(2.639836f, 2.639836f, 1.5809606f, 1.1226282f, 0.8821476f)
        .inOrder();
  }

  @Test
  public void createLut_hdrSdrRatioTwo_computesExpectedGains() {
    HagcMetadata metadata = createSampleCurveMetadata();

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 2f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    // At displayHdrSdrRatio = 2 (target headroom 1.0 between alt0 = 0 and baseline = 2.5),
    // weight0 = (2.5 - 1.0) / 2.5 = 0.6.
    // Example at t = 0.25: x = 0.933323 -> log2Gain = -0.3 -> (x * 2^-0.3 / 2) / 0.25 = 1.5161877.
    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(1.5161877f, 1.5161877f, 1.1782619f, 0.9911013f, 0.8775994f)
        .inOrder();
  }

  @Test
  public void createLut_ratioAbove1000NitPeak_capsRatio() {
    HagcMetadata metadata = createSampleCurveMetadata();

    DisplayLuts.Entry aboveCeilingEntry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 8f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);
    DisplayLuts.Entry atCeilingEntry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1000f / 203f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    // displayHdrSdrRatio = 8f is capped at 1000 / 203 (target headroom = log2(1000 / 203)).
    assertThat(aboveCeilingEntry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(0.7371804f, 0.7371804f, 0.8038992f, 0.8428311f, 0.8717199f)
        .inOrder();
    assertThat(aboveCeilingEntry.getBuffer()).isEqualTo(atCeilingEntry.getBuffer());
  }

  @Test
  public void createLut_nullToneMap_synthesizesReferenceWhiteToneMap() {
    HagcMetadata metadataWithoutToneMap =
        new HagcMetadata(
            HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS, /* headroomAdaptiveToneMap= */ null);
    HagcMetadata explicitRwtmMetadata =
        new HagcMetadata(
            HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS,
            HagcMetadata.createReferenceWhiteToneMap(
                /* baselineHdrHeadroom= */ (float)
                    log2(1000.0 / HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS)));

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadataWithoutToneMap,
            /* displayHdrSdrRatio= */ 1.5f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);
    DisplayLuts.Entry expectedEntry =
        HagcDisplayLut.createLut(
            explicitRwtmMetadata,
            /* displayHdrSdrRatio= */ 1.5f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    assertThat(entry.getBuffer()).isEqualTo(expectedEntry.getBuffer());
    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(1.6573473f, 1.6573473f, 1.4488026f, 1.1848909f, 1f)
        .inOrder();
  }

  @Test
  public void createLut_nullToneMapWith10NitWhite_clampsSynthesizedHeadroomAtMax() {
    // 1000 / 10 = 100 -> log2(100) = 6.64, which clamps to HagcMetadata.MAX_HDR_HEADROOM (6).
    HagcMetadata metadataWithoutToneMap =
        new HagcMetadata(/* hdrReferenceWhiteNits= */ 10f, /* headroomAdaptiveToneMap= */ null);
    HagcMetadata clampedRwtmMetadata =
        new HagcMetadata(
            /* hdrReferenceWhiteNits= */ 10f,
            HagcMetadata.createReferenceWhiteToneMap(
                /* baselineHdrHeadroom= */ HagcMetadata.MAX_HDR_HEADROOM));

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadataWithoutToneMap,
            /* displayHdrSdrRatio= */ 1.5f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);
    DisplayLuts.Entry expectedEntry =
        HagcDisplayLut.createLut(
            clampedRwtmMetadata,
            /* displayHdrSdrRatio= */ 1.5f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    assertThat(entry.getBuffer()).isEqualTo(expectedEntry.getBuffer());
    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(3.117990f, 3.117990f, 1.849204f, 4f / 3f, 1f)
        .inOrder();
  }

  @Test
  public void createLut_nullToneMapWith2000NitWhite_usesZeroBaselineHeadroom() {
    HagcMetadata metadata =
        new HagcMetadata(/* hdrReferenceWhiteNits= */ 2000f, /* headroomAdaptiveToneMap= */ null);

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1.5f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    // With hdrReferenceWhiteNits = 2000 > 1000, baselineHdrHeadroom clamps to 0 (identity tone
    // map), so out = (1000 * t^1.2 / 2000) / 1.5 = t^1.2 / 3 and gains[i] = t^0.2 / 3.
    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(0.25261942f, 0.25261942f, 0.2901835f, 0.31469584f, 1f / 3f)
        .inOrder();
  }

  @Test
  public void createLut_identityToneMap_appliesHlgOotfAndClampsOutput() {
    // Identity tone map with hdrReferenceWhiteNits = 250 and displayHdrSdrRatio = 2:
    // out = min((1000 * t^1.2 / 250) / 2, 1) = min(2 * t^1.2, 1), clamping at t = 0.75 and 1.0
    // (gains[3] = 1 / 0.75 = 4 / 3, gains[4] = 1).
    HagcMetadata metadata =
        new HagcMetadata(
            /* hdrReferenceWhiteNits= */ 250f,
            new HeadroomAdaptiveToneMap(
                /* baselineHdrHeadroom= */ 2f,
                C.COLOR_SPACE_BT2020,
                /* alternateImages= */ ImmutableList.of()));

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 2f,
            /* lutSize= */ 5,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    assertThat(entry.getBuffer())
        .usingTolerance(TOLERANCE)
        .containsExactly(1.5157166f, 1.5157166f, 1.7411011f, 4f / 3f, 1f)
        .inOrder();
  }

  @Test
  public void createLut_zeroLastControlPointX_producesZeroGains() {
    // x = {0} evaluates to -Infinity for positive inputs; pow(2, -Infinity) = 0 must produce
    // finite zero LUT entries.
    GainCurve zeroMaxXCurve =
        new GainCurve(
            /* x= */ new float[] {0f}, /* y= */ new float[] {0f}, /* slopes= */ new float[] {0f});
    HagcMetadata metadata =
        new HagcMetadata(
            HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS,
            new HeadroomAdaptiveToneMap(
                /* baselineHdrHeadroom= */ 2f,
                C.COLOR_SPACE_BT2020,
                ImmutableList.of(
                    new AlternateImage(/* hdrHeadroom= */ 0f, ComponentMix.MAX, zeroMaxXCurve))));

    DisplayLuts.Entry entry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1f,
            /* lutSize= */ 4,
            LutProperties.SAMPLING_KEY_MAX_RGB);

    assertThat(entry.getBuffer()).isEqualTo(new float[] {0f, 0f, 0f, 0f});
  }

  @Test
  public void createLut_differentSamplingKeys_preservesSamplingKey() {
    HagcMetadata metadata = createSampleCurveMetadata();

    DisplayLuts.Entry cieYEntry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1f,
            /* lutSize= */ 4,
            LutProperties.SAMPLING_KEY_CIE_Y);
    DisplayLuts.Entry rgbEntry =
        HagcDisplayLut.createLut(
            metadata,
            /* displayHdrSdrRatio= */ 1f,
            /* lutSize= */ 4,
            LutProperties.SAMPLING_KEY_RGB);

    assertThat(cieYEntry.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_CIE_Y);
    assertThat(rgbEntry.getSamplingKey()).isEqualTo(LutProperties.SAMPLING_KEY_RGB);
  }

  @Test
  @SuppressLint("Range") // Deliberately testing invalid values
  public void createLut_invalidArguments_throwsIllegalArgumentException() {
    HagcMetadata metadata = createSampleCurveMetadata();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            HagcDisplayLut.createLut(
                metadata,
                /* displayHdrSdrRatio= */ 0.9f,
                /* lutSize= */ 4,
                LutProperties.SAMPLING_KEY_MAX_RGB));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            HagcDisplayLut.createLut(
                metadata,
                /* displayHdrSdrRatio= */ Float.NaN,
                /* lutSize= */ 4,
                LutProperties.SAMPLING_KEY_MAX_RGB));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            HagcDisplayLut.createLut(
                metadata,
                /* displayHdrSdrRatio= */ Float.POSITIVE_INFINITY,
                /* lutSize= */ 4,
                LutProperties.SAMPLING_KEY_MAX_RGB));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            HagcDisplayLut.createLut(
                metadata,
                /* displayHdrSdrRatio= */ Float.NEGATIVE_INFINITY,
                /* lutSize= */ 4,
                LutProperties.SAMPLING_KEY_MAX_RGB));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            HagcDisplayLut.createLut(
                metadata,
                /* displayHdrSdrRatio= */ 1f,
                /* lutSize= */ 1,
                LutProperties.SAMPLING_KEY_MAX_RGB));
  }

  @Test
  public void getDesiredHdrSdrRatio_toneMap_returnsMaxHeadroomRatio() {
    // The baseline is the zero-gain rendition. Alternates can sit below it (HDR to SDR) or above it
    // (SDR to HDR), so the highest headroom the tone map can use is the max over all of them.
    GainCurve gainCurve =
        new GainCurve(
            /* x= */ new float[] {1f}, /* y= */ new float[] {0f}, /* slopes= */ new float[] {0f});
    HagcMetadata baselineHasMaxHeadroom =
        new HagcMetadata(
            HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS,
            new HeadroomAdaptiveToneMap(
                /* baselineHdrHeadroom= */ 1f,
                C.COLOR_SPACE_BT2020,
                ImmutableList.of(
                    new AlternateImage(/* hdrHeadroom= */ 0f, ComponentMix.MAX, gainCurve))));
    HagcMetadata alternateHasMaxHeadroom =
        new HagcMetadata(
            HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS,
            new HeadroomAdaptiveToneMap(
                /* baselineHdrHeadroom= */ 0f,
                C.COLOR_SPACE_BT2020,
                ImmutableList.of(
                    new AlternateImage(/* hdrHeadroom= */ 2f, ComponentMix.MAX, gainCurve))));

    float baselineHasMaxHeadroomRatio =
        HagcDisplayLut.getDesiredHdrSdrRatio(baselineHasMaxHeadroom);
    float alternateHasMaxHeadroomRatio =
        HagcDisplayLut.getDesiredHdrSdrRatio(alternateHasMaxHeadroom);

    assertThat(baselineHasMaxHeadroomRatio).isEqualTo(2f);
    assertThat(alternateHasMaxHeadroomRatio).isEqualTo(4f);
  }

  @Test
  public void getDesiredHdrSdrRatio_above1000NitPeak_capsRatio() {
    HagcMetadata metadata = createSampleCurveMetadata();

    float desiredHdrSdrRatio = HagcDisplayLut.getDesiredHdrSdrRatio(metadata);

    assertThat(desiredHdrSdrRatio).isEqualTo(1000f / 203f);
  }

  @Test
  public void getDesiredHdrSdrRatio_nullToneMap_computesFromReferenceWhiteAndClamps() {
    assertThat(
            HagcDisplayLut.getDesiredHdrSdrRatio(
                new HagcMetadata(
                    /* hdrReferenceWhiteNits= */ 500f, /* headroomAdaptiveToneMap= */ null)))
        .isEqualTo(2f);
    assertThat(
            HagcDisplayLut.getDesiredHdrSdrRatio(
                new HagcMetadata(
                    /* hdrReferenceWhiteNits= */ 100f, /* headroomAdaptiveToneMap= */ null)))
        .isEqualTo(1000f / 203f);
    assertThat(
            HagcDisplayLut.getDesiredHdrSdrRatio(
                new HagcMetadata(
                    /* hdrReferenceWhiteNits= */ 2000f, /* headroomAdaptiveToneMap= */ null)))
        .isEqualTo(1f);
  }

  private static HagcMetadata createSampleCurveMetadata() {
    GainCurve sdrGainCurve =
        new GainCurve(
            /* x= */ new float[] {1f, 3f, 5f},
            /* y= */ new float[] {-0.5f, -1.875f, -2.5f},
            /* slopes= */ new float[] {-1f, -0.375f, -0.25f});
    return new HagcMetadata(
        HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS,
        new HeadroomAdaptiveToneMap(
            /* baselineHdrHeadroom= */ 2.5f,
            C.COLOR_SPACE_BT2020,
            ImmutableList.of(
                new AlternateImage(/* hdrHeadroom= */ 0f, ComponentMix.MAX, sdrGainCurve))));
  }
}
