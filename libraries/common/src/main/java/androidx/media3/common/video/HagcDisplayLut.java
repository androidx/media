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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.math.DoubleMath.log2;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.lang.Math.pow;

import android.hardware.DisplayLuts;
import android.hardware.LutProperties;
import android.hardware.OverlayProperties;
import androidx.annotation.FloatRange;
import androidx.annotation.IntRange;
import androidx.annotation.RequiresApi;
import androidx.annotation.RestrictTo;
import androidx.media3.common.video.HagcMetadata.HeadroomAdaptiveToneMap;

/**
 * Builds 1D {@link DisplayLuts.Entry} instances and desired HDR headroom hints from {@link
 * HagcMetadata} for BT.2020 HLG output buffers.
 */
@RestrictTo(LIBRARY_GROUP)
@RequiresApi(36)
public final class HagcDisplayLut {

  /**
   * Maximum HDR/SDR luminance ratio that the platform allows for an untagged BT.2020 HLG buffer:
   * the HLG peak over the default HDR reference white (Clause C.3.3).
   */
  public static final float MAX_HLG_HDR_SDR_RATIO =
      (float)
          (HagcDisplayLut.HLG_MAX_LUMINANCE_NITS / HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS);

  // Nominal peak luminance and reference OOTF gamma of the HLG reference EOTF (SMPTE ST 2094-50
  // Annex A.2). The peak is also used to synthesize a reference white tone map when the metadata
  // has no tone map.
  private static final double HLG_MAX_LUMINANCE_NITS = 1_000.0;
  private static final double HLG_OOTF_GAMMA = 1.2;

  private HagcDisplayLut() {}

  /**
   * Creates a 1D {@link DisplayLuts.Entry} for a BT.2020 HLG output buffer with {@code metadata}
   * rendered on a display with {@code displayHdrSdrRatio}.
   *
   * @param metadata The frame's HAGC metadata. If it has no tone map, a Clause C.3.8 reference
   *     white tone map is synthesized from the 1,000-nit HLG peak.
   * @param displayHdrSdrRatio The display's HDR/SDR luminance ratio, at least {@code 1f}. Values
   *     above {@link #MAX_HLG_HDR_SDR_RATIO} are capped to it.
   * @param lutSize The number of 1D LUT entries, at least {@code 2}. Usually {@link
   *     LutProperties#getSize()} from the display's {@link OverlayProperties#getLutProperties()}.
   * @param samplingKey The {@link LutProperties} sampling key ({@link
   *     LutProperties#SAMPLING_KEY_MAX_RGB}, {@link LutProperties#SAMPLING_KEY_CIE_Y}, or {@link
   *     LutProperties#SAMPLING_KEY_RGB}).
   * @return The 1D {@link DisplayLuts.Entry}.
   * @throws IllegalArgumentException If {@code displayHdrSdrRatio} is not finite or is less than
   *     {@code 1f}, or {@code lutSize < 2}.
   */
  public static DisplayLuts.Entry createLut(
      HagcMetadata metadata,
      @FloatRange(from = 1) float displayHdrSdrRatio,
      @IntRange(from = 2) int lutSize,
      int samplingKey) {
    checkArgument(displayHdrSdrRatio >= 1f && Float.isFinite(displayHdrSdrRatio));
    checkArgument(lutSize >= 2);

    HeadroomAdaptiveToneMap toneMap = resolveToneMap(metadata);
    double cappedDisplayHdrSdrRatio = min(displayHdrSdrRatio, MAX_HLG_HDR_SDR_RATIO);
    float targetHdrHeadroom = (float) log2(cappedDisplayHdrSdrRatio);
    HagcToneMapper toneMapper = HagcToneMapper.create(toneMap, targetHdrHeadroom);

    float[] gains = new float[lutSize];
    int maxIndex = lutSize - 1;
    for (int i = 1; i < lutSize; i++) {
      // Input value at which the platform samples entry i.
      double normalizedInput = (double) i / maxIndex;
      // Before sampling the LUT, HWC/RenderEngine linearizes the HLG buffer with only the inverse
      // HLG OETF (scene-linear in [0, 1]), so apply the gamma-1.2 HLG OOTF here to convert to
      // display-linear luminance (SMPTE ST 2094-50 Annex A.2).
      double inputLuminanceNits = HLG_MAX_LUMINANCE_NITS * pow(normalizedInput, HLG_OOTF_GAMMA);
      double inputRelativeToWhite = inputLuminanceNits / metadata.hdrReferenceWhiteNits;
      float log2Gain = toneMapper.evaluateGreyLog2Gain((float) inputRelativeToWhite);
      // Formula (5): the tone-mapped value is linear relative to HDR reference white. Dividing by
      // cappedDisplayHdrSdrRatio normalizes it to [0, 1], and values above the target headroom are
      // clamped (Annex A.4 note).
      double outputRelativeToTargetWhite = inputRelativeToWhite * pow(2.0, log2Gain);
      double normalizedOutput = min(outputRelativeToTargetWhite / cappedDisplayHdrSdrRatio, 1.0);
      gains[i] = (float) (normalizedOutput / normalizedInput);
    }
    // Avoid dividing by zero at black; copying gains[1] ramps output linearly across
    // [0, 1 / maxIndex].
    gains[0] = gains[1];
    return new DisplayLuts.Entry(/* buffer= */ gains, LutProperties.ONE_DIMENSION, samplingKey);
  }

  /**
   * Returns the desired HDR/SDR luminance ratio for a BT.2020 HLG output buffer with {@code
   * metadata}.
   *
   * <p>The returned value is between {@code 1f} and {@link #MAX_HLG_HDR_SDR_RATIO} (inclusive).
   */
  public static float getDesiredHdrSdrRatio(HagcMetadata metadata) {
    if (metadata.headroomAdaptiveToneMap == null) {
      // The synthesized reference white tone map peaks at its baseline headroom.
      return (float)
          max(
              1.0,
              min(HLG_MAX_LUMINANCE_NITS / metadata.hdrReferenceWhiteNits, MAX_HLG_HDR_SDR_RATIO));
    }
    HeadroomAdaptiveToneMap toneMap = metadata.headroomAdaptiveToneMap;
    float maxLog2Headroom = toneMap.baselineHdrHeadroom;
    for (int i = 0; i < toneMap.alternateImages.size(); i++) {
      maxLog2Headroom = max(maxLog2Headroom, toneMap.alternateImages.get(i).hdrHeadroom);
    }
    return (float) min(pow(2.0, maxLog2Headroom), MAX_HLG_HDR_SDR_RATIO);
  }

  private static HeadroomAdaptiveToneMap resolveToneMap(HagcMetadata metadata) {
    if (metadata.headroomAdaptiveToneMap != null) {
      return metadata.headroomAdaptiveToneMap;
    }
    // Annex A.3 leaves the tone map to the output system when it's absent. Synthesize a Clause
    // C.3.8 reference white tone map from the 1,000-nit HLG peak.
    float baselineHdrHeadroom =
        metadata.hdrReferenceWhiteNits < HLG_MAX_LUMINANCE_NITS
            ? min(
                (float) log2(HLG_MAX_LUMINANCE_NITS / metadata.hdrReferenceWhiteNits),
                HagcMetadata.MAX_HDR_HEADROOM)
            : 0f;
    return HagcMetadata.createReferenceWhiteToneMap(baselineHdrHeadroom);
  }
}
