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
package androidx.media3.effect;

import static androidx.media3.common.C.INDEX_UNSET;
import static androidx.media3.common.util.Util.getBytesFromHexString;
import static androidx.media3.common.video.Frame.KEY_HDR_ST2094_50_INFO;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT2020_LINEAR;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_TARGET_LOG2_HDR_HEADROOM;
import static androidx.media3.test.utils.BitmapPixelTestUtil.createFp16BitmapFromGlTexture;
import static androidx.media3.test.utils.BitmapPixelTestUtil.createFp16BitmapWithSolidColor;
import static androidx.media3.test.utils.BitmapPixelTestUtil.getBitmapAveragePixelAbsoluteDifferenceFp16;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import androidx.media3.common.Format;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlProgram;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.GlUtil.GlException;
import androidx.media3.common.video.HagcMetadata;
import androidx.media3.effect.HagcGlTextureFrameProcessor.GlGainLut;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Pixel and GPU lifecycle tests for {@link HagcGlTextureFrameProcessor}. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public final class HagcGlTextureFrameProcessorPixelTest {

  private static final int WIDTH = 8;
  private static final int HEIGHT = 4;
  // Normalized ST 2094-50 Clause 6.4.3 component-mixing weight triplets; MIX_*_WEIGHTS pack
  // (max, min, component).
  private static final float[] ZERO_WEIGHTS = new float[] {0f, 0f, 0f};
  private static final float[] MIX_MAX_WEIGHTS = new float[] {1f, 0f, 0f};
  private static final float[] MIX_COMPONENT_WEIGHTS = new float[] {0f, 0f, 1f};
  private static final float FP16_TOLERANCE = 2e-3f;
  // Custom HDR reference white 100 nits (203 / 100 = 2.03x scale), RWTM baseline headroom 3.0.
  private static final ImmutableMap<String, Object> CUSTOM_REF_WHITE_METADATA =
      ImmutableMap.of(
          KEY_HDR_ST2094_50_INFO,
          getBytesFromHexString("00C001F4753080"),
          KEY_TARGET_LOG2_HDR_HEADROOM,
          3.0f);

  @Rule public final GlTestRule glTestRule = new GlTestRule();

  private final ArrayDeque<Runnable> glExecutorTasks = new ArrayDeque<>();
  private final ArrayDeque<Runnable> wakeupTasks = new ArrayDeque<>();
  private final CapturingConsumer downstreamConsumer = new CapturingConsumer();

  private @MonotonicNonNull HagcGlTextureFrameProcessor processor;
  private @Nullable VideoFrameProcessingException reportedError;
  private int inputFramesReleased;
  private boolean wokenUp;

  @Before
  public void setUp() throws Exception {
    assumeTrue(
        "Device does not support OpenGL ES 3.0 FP16 rendering",
        glTestRule.isHighPrecisionRenderingSupported());
    processor =
        new HagcGlTextureFrameProcessor(
            getApplicationContext(),
            new DefaultGlObjectsProvider(),
            /* glExecutor= */ glExecutorTasks::add,
            /* errorConsumerExecutor= */ directExecutor(),
            /* errorConsumer= */ error -> reportedError = error);
    processor.setOutput(downstreamConsumer);
  }

  @After
  public void tearDown() throws Exception {
    try {
      if (processor != null) {
        processor.close();
      }
    } finally {
      downstreamConsumer.close();
      drain(glExecutorTasks);
    }
    assertThat(reportedError).isNull();
  }

  @Test
  public void queue_customHdrReferenceWhite_scalesRgbAndStripsHagcMetadata() throws Exception {
    GlTextureFrame inputFrame = createFrame(WIDTH, HEIGHT);
    // [0.5, 0.25, 0.125] * (203 / 100) = [1.015, 0.5075, 0.25375] -> FP16 [1.0146484, 0.5073242,
    // 0.2536621].
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH, HEIGHT, /* r= */ 1.0146484f, /* g= */ 0.5073242f, /* b= */ 0.2536621f);

    boolean queued =
        processor.queue(
            inputFrame, /* listenerExecutor= */ wakeupTasks::add, /* wakeupListener= */ () -> {});

    assertThat(queued).isTrue();
    assertThat(inputFramesReleased).isEqualTo(1);
    GlTextureFrame outputFrame = downstreamConsumer.receivedFrames.get(0);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceFp16(
                expected, createFp16BitmapFromGlTexture(outputFrame.glTextureInfo)))
        .isAtMost(FP16_TOLERANCE);
    assertThat(outputFrame.format.colorInfo).isEqualTo(BT2020_LINEAR);
    assertThat(outputFrame.getMetadata()).containsExactly(KEY_TARGET_LOG2_HDR_HEADROOM, 3.0f);
  }

  @Test
  public void queue_poolFullAndResolutionChange_waitsForReleaseThenResizes() throws Exception {
    boolean unused =
        processor.queue(
            createFrame(WIDTH, HEIGHT),
            /* listenerExecutor= */ wakeupTasks::add,
            /* wakeupListener= */ () -> {});
    GlTextureFrame firstOutput = downstreamConsumer.receivedFrames.remove(0);
    int resizedWidth = WIDTH * 2;
    int resizedHeight = HEIGHT * 2;
    GlTextureFrame resizedInput = createFrame(resizedWidth, resizedHeight);

    // TexturePool capacity is 1, so queuing fails while firstOutput has not been released.
    boolean queuedWhileFull =
        processor.queue(
            resizedInput,
            /* listenerExecutor= */ wakeupTasks::add,
            /* wakeupListener= */ () -> wokenUp = true);
    int releasedWhileFull = inputFramesReleased;
    boolean firstTextureValid = GLES20.glIsTexture(firstOutput.glTextureInfo.texId);
    firstOutput.release(/* releaseFence= */ null);
    drain(glExecutorTasks);
    drain(wakeupTasks);
    boolean queuedAfterRelease =
        processor.queue(
            resizedInput, /* listenerExecutor= */ wakeupTasks::add, /* wakeupListener= */ () -> {});

    assertThat(queuedWhileFull).isFalse();
    assertThat(releasedWhileFull).isEqualTo(1);
    assertThat(firstTextureValid).isTrue();
    assertThat(wokenUp).isTrue();
    assertThat(queuedAfterRelease).isTrue();
    assertThat(inputFramesReleased).isEqualTo(2);
    GlTextureInfo resizedOutput = downstreamConsumer.receivedFrames.get(0).glTextureInfo;
    assertThat(resizedOutput.width).isEqualTo(resizedWidth);
    assertThat(resizedOutput.height).isEqualTo(resizedHeight);
  }

  @Test
  public void queue_whenCreateBuffersFails_throwsWithoutReleasingInputFrame() throws Exception {
    GlObjectsProvider failingGlObjectsProvider =
        new GlObjectsProvider() {
          private final DefaultGlObjectsProvider delegate = new DefaultGlObjectsProvider();

          @Override
          public EGLContext createEglContext(
              EGLDisplay eglDisplay, int openGlVersion, int[] configAttributes) throws GlException {
            return delegate.createEglContext(eglDisplay, openGlVersion, configAttributes);
          }

          @Override
          public EGLSurface createEglSurface(
              EGLDisplay eglDisplay,
              Object surface,
              int colorTransfer,
              boolean isEncoderInputSurface)
              throws GlException {
            return delegate.createEglSurface(
                eglDisplay, surface, colorTransfer, isEncoderInputSurface);
          }

          @Override
          public EGLSurface createFocusedPlaceholderEglSurface(
              EGLContext eglContext, EGLDisplay eglDisplay) throws GlException {
            return delegate.createFocusedPlaceholderEglSurface(eglContext, eglDisplay);
          }

          @Override
          public GlTextureInfo createBuffersForTexture(int texId, int width, int height)
              throws GlException {
            throw new GlException("createBuffersForTexture failed");
          }

          @Override
          public void release(EGLDisplay eglDisplay) throws GlException {
            delegate.release(eglDisplay);
          }
        };
    HagcGlTextureFrameProcessor failingProcessor =
        new HagcGlTextureFrameProcessor(
            getApplicationContext(),
            failingGlObjectsProvider,
            /* glExecutor= */ glExecutorTasks::add,
            /* errorConsumerExecutor= */ directExecutor(),
            /* errorConsumer= */ error -> reportedError = error);
    failingProcessor.setOutput(downstreamConsumer);
    GlTextureFrame inputFrame = createFrame(WIDTH, HEIGHT);

    try {
      assertThrows(
          VideoFrameProcessingException.class,
          () ->
              failingProcessor.queue(
                  inputFrame,
                  /* listenerExecutor= */ wakeupTasks::add,
                  /* wakeupListener= */ () -> {}));

      assertThat(inputFramesReleased).isEqualTo(0);
      assertThat(downstreamConsumer.receivedFrames).isEmpty();
    } finally {
      failingProcessor.close();
      inputFrame.release(/* releaseFence= */ null);
    }
  }

  // Single-curve step shape: gain is 1.0 below 250 nits and 0.75 at/above 250 nits (203-nit
  // reference white, baseline headroom log2(1000 / 203), target 0.0, ComponentMix.MAX).
  @Test
  public void drawFrame_singleCurveMaxMix_interpolatesLut() throws Exception {
    int stepSlotIndex = GlGainLut.LUT_SIZE / 4; // Slot 64 = 1/4 of the 256-entry LUT.
    float gainBelowStep = 1.0f;
    float gainAtOrAboveStep = 0.75f;
    float[] curve0Gains = new float[GlGainLut.LUT_SIZE];
    // Populate the 256-entry LUT covering [0, 1000] nits: slots 0..63 hold 1.0, slots 64..255
    // hold 0.75.
    for (int i = 0; i < GlGainLut.LUT_SIZE; i++) {
      curve0Gains[i] = i < stepSlotIndex ? gainBelowStep : gainAtOrAboveStep;
    }
    // Input max = 1/4 of the 1,000-nit LUT peak (250 nits), landing at fractional slot
    // 255 / 4 = 63.75.
    float inputR = GlGainLut.MAX_LINEAR_INPUT / 4.0f;
    float inputG = 1.0f;
    float inputB = 0.5f;
    // Slot 63.75 is 75% of the way from slot 63 to slot 64, so GL_LINEAR blends 25% of
    // gainBelowStep and 75% of gainAtOrAboveStep.
    float expectedGain = 0.25f * gainBelowStep + 0.75f * gainAtOrAboveStep;
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH,
            HEIGHT,
            /* r= */ inputR * expectedGain,
            /* g= */ inputG * expectedGain,
            /* b= */ inputB * expectedGain);

    Bitmap actual =
        renderWithGainLut(
            inputR,
            inputG,
            inputB,
            /* referenceWhiteRatio= */ 1.0f,
            curve0Gains,
            /* mixRgb0= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent0= */ MIX_MAX_WEIGHTS,
            /* curve1Gains= */ null,
            /* mixRgb1= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent1= */ ZERO_WEIGHTS);

    assertThat(getBitmapAveragePixelAbsoluteDifferenceFp16(expected, actual))
        .isAtMost(FP16_TOLERANCE);
  }

  // Single-curve highlight clip: gain is 1.0 up to 203-nit diffuse white (linear 1.0) and 1 / c
  // above it, capping each channel at 1.0 (203-nit reference white, baseline headroom
  // log2(1000 / 203), target 0.0, ComponentMix.COMPONENT).
  @Test
  public void drawFrame_singleCurveComponentMix_appliesPerChannelGains() throws Exception {
    float[] curve0Gains = new float[GlGainLut.LUT_SIZE];
    // Map each LUT slot i in [0, 255] to its display-linear input in [0, 1000 / 203] and store
    // gain = 1.0 below diffuse white (1.0) or 1 / input above it to clip highlights to 1.0.
    for (int i = 0; i < GlGainLut.LUT_SIZE; i++) {
      float displayLinearInput = linearInputForLutSlot(i);
      curve0Gains[i] = displayLinearInput <= 1.0f ? 1.0f : 1.0f / displayLinearInput;
    }
    // Channels above 1.0 (R = 4.0, G = 2.0) clip to 1.0; B = 0.5 stays unchanged.
    float inputR = 4.0f;
    float inputG = 2.0f;
    float inputB = 0.5f;
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH, HEIGHT, /* r= */ 1.0f, /* g= */ 1.0f, /* b= */ inputB);

    Bitmap actual =
        renderWithGainLut(
            inputR,
            inputG,
            inputB,
            /* referenceWhiteRatio= */ 1.0f,
            curve0Gains,
            /* mixRgb0= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent0= */ MIX_COMPONENT_WEIGHTS,
            /* curve1Gains= */ null,
            /* mixRgb1= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent1= */ ZERO_WEIGHTS);

    assertThat(getBitmapAveragePixelAbsoluteDifferenceFp16(expected, actual))
        .isAtMost(FP16_TOLERANCE);
  }

  // Two-curve blend with custom 100-nit reference white (baseline headroom 3.0, target 1.0 midway
  // between alternates 0.0 and 2.0 -> weights w0 = w1 = 0.5):
  // - Curve 0 (ComponentMix.MAX): compresses highlights above 100 nits via gain = 1 / sqrt(x).
  // - Curve 1 (custom 6-term mix): linear gain ramp from 1.0 at 0 nits down to 0.5 at 1,000 nits.
  @Test
  public void drawFrame_twoCurvesCustomRefWhite_combinesBothChannels() throws Exception {
    float customReferenceWhiteNits = 100.0f;
    float referenceWhiteRatio =
        HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS / customReferenceWhiteNits;
    float[] curve0Gains = new float[GlGainLut.LUT_SIZE];
    float[] curve1Gains = new float[GlGainLut.LUT_SIZE];
    // Populate both 256-entry curves across [0, 1000] nits: curve 0 converts each slot's linear
    // input to 100-nit reference-white units (x = input * 203 / 100) and stores gain = 1 / sqrt(x)
    // above 1.0; curve 1 ramps linearly from 1.0 to 0.5.
    for (int i = 0; i < GlGainLut.LUT_SIZE; i++) {
      float slotFraction = i / (float) (GlGainLut.LUT_SIZE - 1);
      float curve0InputRelativeToWhite = linearInputForLutSlot(i) * referenceWhiteRatio;
      curve0Gains[i] =
          curve0InputRelativeToWhite <= 1.0f
              ? 1.0f
              : (float) (1.0 / Math.sqrt(curve0InputRelativeToWhite));
      curve1Gains[i] = 1.0f - 0.5f * slotFraction;
    }
    // Display-linear BT.2020 input normalized to 203-nit diffuse white = 1.0.
    float inputR = 2.0f;
    float inputG = 1.0f;
    float inputB = 0.5f;
    // Normalized 6-term Clause 6.4.3 Formulas (9)-(10) mix (weights sum to 1.0) exercising R, G, B,
    // max, min, and per-component weights simultaneously.
    float[] mixRgb1 = new float[] {0.1f, 0.15f, 0.05f};
    float[] mixMaxMinComponent1 = new float[] {0.2f, 0.3f, 0.2f};
    float expectedGain0 = (float) (1.0 / Math.sqrt(inputR * referenceWhiteRatio));
    // inputR (2.0) is max(rgb) and inputB (0.5) is min(rgb).
    float commonMix1 =
        mixRgb1[0] * inputR
            + mixRgb1[1] * inputG
            + mixRgb1[2] * inputB
            + mixMaxMinComponent1[0] * inputR
            + mixMaxMinComponent1[1] * inputB;
    float componentWeight1 = mixMaxMinComponent1[2];
    float expectedGain1R =
        1.0f - 0.5f * ((componentWeight1 * inputR + commonMix1) / GlGainLut.MAX_LINEAR_INPUT);
    float expectedGain1G =
        1.0f - 0.5f * ((componentWeight1 * inputG + commonMix1) / GlGainLut.MAX_LINEAR_INPUT);
    float expectedGain1B =
        1.0f - 0.5f * ((componentWeight1 * inputB + commonMix1) / GlGainLut.MAX_LINEAR_INPUT);
    float expectedSharedGain = referenceWhiteRatio * expectedGain0;
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH,
            HEIGHT,
            /* r= */ inputR * expectedSharedGain * expectedGain1R,
            /* g= */ inputG * expectedSharedGain * expectedGain1G,
            /* b= */ inputB * expectedSharedGain * expectedGain1B);

    Bitmap actual =
        renderWithGainLut(
            inputR,
            inputG,
            inputB,
            referenceWhiteRatio,
            curve0Gains,
            /* mixRgb0= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent0= */ MIX_MAX_WEIGHTS,
            curve1Gains,
            mixRgb1,
            mixMaxMinComponent1);

    assertThat(getBitmapAveragePixelAbsoluteDifferenceFp16(expected, actual))
        .isAtMost(FP16_TOLERANCE);
  }

  // Synthetic test-only endpoint-gain curve: slot 0 = 2.0 (+1 stop), interior slots = 1.0, last
  // slot = 0.25 (-2 stops), so out-of-range clamping errors cannot hide behind a smooth curve
  // (203-nit reference white, baseline headroom log2(1000 / 203), target 0.0,
  // ComponentMix.COMPONENT).
  @Test
  public void drawFrame_outOfRangeInputs_clampsToLutEndpoints() throws Exception {
    float lowEndpointGain = 2.0f;
    float interiorGain = 1.0f;
    float highEndpointGain = 0.25f;
    float[] curve0Gains = new float[GlGainLut.LUT_SIZE];
    // Set distinct endpoint gains at slot 0 (0 nits) and slot 255 (1,000 nits) with identity 1.0
    // across interior slots 1..254.
    for (int i = 0; i < GlGainLut.LUT_SIZE; i++) {
      curve0Gains[i] =
          i == 0
              ? lowEndpointGain
              : (i == GlGainLut.LUT_SIZE - 1 ? highEndpointGain : interiorGain);
    }
    // R < 0 clamps to slot 0, G = 2.0 hits an interior slot, B > MAX_LINEAR_INPUT (~4.93) clamps
    // to slot 255.
    float inputR = -0.125f;
    float inputG = 2.0f;
    float inputB = 6.0f;
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH,
            HEIGHT,
            /* r= */ inputR * lowEndpointGain,
            /* g= */ inputG * interiorGain,
            /* b= */ inputB * highEndpointGain);

    Bitmap actual =
        renderWithGainLut(
            inputR,
            inputG,
            inputB,
            /* referenceWhiteRatio= */ 1.0f,
            curve0Gains,
            /* mixRgb0= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent0= */ MIX_COMPONENT_WEIGHTS,
            /* curve1Gains= */ null,
            /* mixRgb1= */ ZERO_WEIGHTS,
            /* mixMaxMinComponent1= */ ZERO_WEIGHTS);

    assertThat(getBitmapAveragePixelAbsoluteDifferenceFp16(expected, actual))
        .isAtMost(FP16_TOLERANCE);
  }

  // Maps LUT slot index in [0, LUT_SIZE - 1] to its GL display-linear input in
  // [0, MAX_LINEAR_INPUT] (where 1.0 = 203 nits).
  private static float linearInputForLutSlot(int slotIndex) {
    return (slotIndex / (float) (GlGainLut.LUT_SIZE - 1)) * GlGainLut.MAX_LINEAR_INPUT;
  }

  private Bitmap renderWithGainLut(
      float inputR,
      float inputG,
      float inputB,
      float referenceWhiteRatio,
      float[] curve0Gains,
      float[] mixRgb0,
      float[] mixMaxMinComponent0,
      float @Nullable [] curve1Gains,
      float[] mixRgb1,
      float[] mixMaxMinComponent1)
      throws GlException, IOException {
    int inputTexId =
        glTestRule.createGlTextureFromBitmap(
            createFp16BitmapWithSolidColor(WIDTH, HEIGHT, inputR, inputG, inputB));
    int outputTexId =
        GlUtil.createTexture(WIDTH, HEIGHT, /* useHighPrecisionColorComponents= */ true);
    int outputFboId = GlUtil.createFboForTexture(outputTexId);
    GlTextureInfo outputTexture =
        new GlTextureInfo(outputTexId, outputFboId, /* rboId= */ INDEX_UNSET, WIDTH, HEIGHT);
    @Nullable GlProgram glProgram = null;
    @Nullable GlGainLut glGainLut = null;
    try {
      glProgram = HagcGlTextureFrameProcessor.createGlProgram(getApplicationContext());
      glGainLut =
          new GlGainLut(
              curve0Gains, mixRgb0, mixMaxMinComponent0, curve1Gains, mixRgb1, mixMaxMinComponent1);
      HagcGlTextureFrameProcessor.drawFrame(
          glProgram, inputTexId, outputTexture, referenceWhiteRatio, glGainLut);
      return createFp16BitmapFromGlTexture(outputTexture);
    } finally {
      if (glProgram != null) {
        glProgram.delete();
      }
      if (glGainLut != null) {
        glGainLut.release();
      }
      GlUtil.deleteFbo(outputFboId);
      GlUtil.deleteTexture(outputTexId);
    }
  }

  private static void drain(ArrayDeque<Runnable> tasks) {
    while (!tasks.isEmpty()) {
      tasks.remove().run();
    }
  }

  private GlTextureFrame createFrame(int width, int height) throws GlException {
    int texId =
        glTestRule.createGlTextureFromBitmap(
            createFp16BitmapWithSolidColor(
                width, height, /* r= */ 0.5f, /* g= */ 0.25f, /* b= */ 0.125f));
    return new GlTextureFrame.Builder(
            new GlTextureInfo(
                texId, /* fboId= */ INDEX_UNSET, /* rboId= */ INDEX_UNSET, width, height),
            /* releaseTextureExecutor= */ directExecutor(),
            /* releaseTextureCallback= */ unused -> inputFramesReleased++)
        .setFormat(
            new Format.Builder()
                .setWidth(width)
                .setHeight(height)
                .setColorInfo(BT2020_LINEAR)
                .build())
        .setMetadata(CUSTOM_REF_WHITE_METADATA)
        .build();
  }

  private static final class CapturingConsumer implements GlTextureFrameConsumer {
    final List<GlTextureFrame> receivedFrames = new ArrayList<>();

    @Override
    public boolean queue(GlTextureFrame frame, Executor listenerExecutor, Runnable wakeupListener) {
      receivedFrames.add(frame);
      return true;
    }

    @Override
    public void signalEndOfStream() {}

    @Override
    public void close() {
      for (GlTextureFrame frame : receivedFrames) {
        frame.release(/* releaseFence= */ null);
      }
      receivedFrames.clear();
    }
  }
}
