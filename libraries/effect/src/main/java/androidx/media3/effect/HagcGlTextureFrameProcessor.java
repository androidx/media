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

import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_TARGET_LOG2_HDR_HEADROOM;
import static androidx.media3.effect.FrameProcessorUtils.runAllAndAccumulateExceptions;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLES30;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.ParserException;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlProgram;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.GlUtil.GlException;
import androidx.media3.common.util.Log;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.HagcMetadata;
import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Processes {@link DefaultGlFrameProcessor#BT2020_LINEAR} {@link GlTextureFrame}s carrying HAGC (ST
 * 2094-50) headroom-adaptive tone-mapping metadata using OpenGL ES 3.0.
 *
 * <p>Frames without {@link DefaultGlFrameProcessor#BT2020_LINEAR} color info, valid HAGC tone-map
 * metadata, or a target HDR headroom are passed through unmodified.
 *
 * <p>Methods in this class must be called on the GL thread unless otherwise stated.
 */
/* package */ final class HagcGlTextureFrameProcessor extends BaseGlTextureFrameProcessor {

  private static final String TAG = "HagcGlFrameProcessor";
  private static final int CAPACITY = 1;

  private final Context context;
  private final GlObjectsProvider glObjectsProvider;
  private final TexturePool outputTexturePool;

  private @Nullable GlProgram glProgram;
  private @Nullable GlGainLut glGainLut;
  private byte @Nullable [] lastPayloadBytes;
  private @Nullable HagcMetadata lastParsedMetadata;

  /**
   * Creates an instance.
   *
   * <p>May be called on any thread.
   *
   * @param context The {@link Context}.
   * @param glObjectsProvider The {@link GlObjectsProvider}.
   * @param glExecutor The {@link Executor} to run OpenGL operations on. Must not be a direct
   *     executor.
   * @param errorConsumerExecutor The {@link Executor} on which {@code errorConsumer} is invoked.
   * @param errorConsumer The {@link Consumer} to report errors to.
   */
  /* package */ HagcGlTextureFrameProcessor(
      Context context,
      GlObjectsProvider glObjectsProvider,
      Executor glExecutor,
      Executor errorConsumerExecutor,
      Consumer<VideoFrameProcessingException> errorConsumer) {
    super(glExecutor, errorConsumerExecutor, errorConsumer);
    this.context = context.getApplicationContext();
    this.glObjectsProvider = glObjectsProvider;
    this.outputTexturePool = new TexturePool(/* useHighPrecisionColorComponents= */ true, CAPACITY);
  }

  @Override
  protected boolean hasInFlightFrames() {
    return outputTexturePool.getMostRecentlyUsedTexture() != null;
  }

  @Override
  protected void onFrameDiscontinuity() {}

  @Override
  protected @QueueResult int onQueueFrame(GlTextureFrame inputFrame)
      throws VideoFrameProcessingException {
    if (!shouldApplyToneMap(inputFrame)) {
      return PASSTHROUGH;
    }
    if (outputTexturePool.freeTextureCount() == 0) {
      return TRY_AGAIN_LATER;
    }
    GlTextureInfo inputTexture = inputFrame.glTextureInfo;
    @Nullable GlTextureInfo outputTexture = null;
    GlTextureFrame outputFrame;
    try {
      GlUtil.awaitSyncObject(inputFrame.fenceSync);
      outputTexturePool.ensureConfigured(
          glObjectsProvider, inputTexture.width, inputTexture.height);
      outputTexture = outputTexturePool.useTexture();
      drawFrame(inputTexture.texId, outputTexture);
      outputFrame =
          new GlTextureFrame.Builder(
                  outputTexture,
                  /* releaseTextureExecutor= */ glExecutor,
                  /* releaseTextureCallback= */ this::releaseOutputTexture)
              .setPresentationTimeUs(inputFrame.presentationTimeUs)
              .setReleaseTimeNs(inputFrame.releaseTimeNs)
              .setFormat(inputFrame.format)
              .setMetadata(getOutputMetadata(inputFrame))
              .build();
    } catch (GlException | IOException | RuntimeException e) {
      if (outputTexture != null) {
        outputTexturePool.freeTexture(outputTexture);
      }
      throw VideoFrameProcessingException.from(e);
    }
    inputFrame.release(/* releaseFence= */ null);
    queueOutputFrame(outputFrame);
    return ACCEPTED;
  }

  @Override
  protected void onClose() throws VideoFrameProcessingException {
    lastPayloadBytes = null;
    lastParsedMetadata = null;
    @Nullable GlProgram glProgramToDelete = glProgram;
    glProgram = null;
    @Nullable GlGainLut glGainLutToRelease = glGainLut;
    glGainLut = null;
    runAllAndAccumulateExceptions(
        () -> {
          if (glProgramToDelete != null) {
            glProgramToDelete.delete();
          }
        },
        () -> {
          if (glGainLutToRelease != null) {
            glGainLutToRelease.release();
          }
        },
        outputTexturePool::deleteAllTextures);
  }

  @VisibleForTesting
  /* package */ static GlProgram createGlProgram(Context context) throws GlException, IOException {
    GlProgram glProgram =
        new GlProgram(
            context, R.raw.vertex_shader_transformation_es3, R.raw.fragment_shader_hagc_es3);
    glProgram.setBufferAttribute(
        "aFramePosition",
        GlUtil.getNormalizedCoordinateBounds(),
        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE);
    glProgram.setFloatsUniform("uTransformationMatrix", GlUtil.create4x4IdentityMatrix());
    glProgram.setFloatsUniform("uTexTransformationMatrix", GlUtil.create4x4IdentityMatrix());
    return glProgram;
  }

  @VisibleForTesting
  /* package */ static void drawFrame(
      GlProgram glProgram,
      int inputTexId,
      GlTextureInfo outputTexture,
      float referenceWhiteRatio,
      GlGainLut glGainLut)
      throws GlException {
    GlUtil.focusFramebufferUsingCurrentContext(
        outputTexture.fboId, outputTexture.width, outputTexture.height);
    glProgram.use();
    glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, /* texUnitIndex= */ 0);
    glProgram.setFloatUniform("uReferenceWhiteRatio", referenceWhiteRatio);
    glGainLut.bind(glProgram);
    glProgram.bindAttributesAndUniforms();
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, /* first= */ 0, /* count= */ 4);
    GlUtil.checkGlError();
  }

  private void drawFrame(int inputTexId, GlTextureInfo outputTexture)
      throws GlException, IOException {
    GlProgram glProgram = this.glProgram;
    if (glProgram == null) {
      glProgram = createGlProgram(context);
      this.glProgram = glProgram;
    }
    if (glGainLut == null) {
      glGainLut = new GlGainLut();
    }
    // Scale linear BT.2020 (1.0 = 203 nits) relative to HAGC reference white.
    float referenceWhiteRatio =
        HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS
            / checkNotNull(lastParsedMetadata).hdrReferenceWhiteNits;
    drawFrame(glProgram, inputTexId, outputTexture, referenceWhiteRatio, glGainLut);
  }

  private boolean shouldApplyToneMap(GlTextureFrame inputFrame) {
    @Nullable ColorInfo colorInfo = inputFrame.format.colorInfo;
    if (colorInfo == null
        || colorInfo.colorSpace != C.COLOR_SPACE_BT2020
        || colorInfo.colorTransfer != C.COLOR_TRANSFER_LINEAR) {
      return false;
    }
    @Nullable Object rawPayload = inputFrame.getMetadata().get(Frame.KEY_HDR_ST2094_50_INFO);
    if (rawPayload != null) {
      checkArgument(rawPayload instanceof byte[], "KEY_HDR_ST2094_50_INFO must be a byte[].");
    }
    @Nullable Object rawHeadroom = inputFrame.getMetadata().get(KEY_TARGET_LOG2_HDR_HEADROOM);
    if (rawHeadroom != null) {
      checkArgument(rawHeadroom instanceof Float, "KEY_TARGET_LOG2_HDR_HEADROOM must be a Float.");
      float targetLog2Headroom = (Float) rawHeadroom;
      checkArgument(
          Float.isFinite(targetLog2Headroom) && targetLog2Headroom >= 0.0f,
          "KEY_TARGET_LOG2_HDR_HEADROOM must be finite and >= 0.0f: %s",
          targetLog2Headroom);
    }
    if (rawPayload == null || rawHeadroom == null) {
      return false;
    }
    byte[] payload = (byte[]) rawPayload;
    if (!Arrays.equals(payload, lastPayloadBytes)) {
      lastPayloadBytes = payload.clone();
      try {
        lastParsedMetadata = HagcMetadata.parse(payload);
      } catch (ParserException e) {
        Log.w(TAG, "Ignoring malformed HAGC metadata", e);
        lastParsedMetadata = null;
      }
    }
    // TODO: b/575451990 - Evaluate alternate-image gain curves in follow-up CL.
    return lastParsedMetadata != null
        && lastParsedMetadata.headroomAdaptiveToneMap != null
        && lastParsedMetadata.hdrReferenceWhiteNits
            != HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS;
  }

  private static ImmutableMap<String, Object> getOutputMetadata(GlTextureFrame inputFrame) {
    ImmutableMap.Builder<String, Object> outputMetadata = ImmutableMap.builder();
    for (Map.Entry<String, Object> entry : inputFrame.getMetadata().entrySet()) {
      if (entry.getKey().equals(Frame.KEY_HDR_ST2094_50_INFO)) {
        continue;
      }
      outputMetadata.put(entry);
    }
    return outputMetadata.buildOrThrow();
  }

  private void releaseOutputTexture(GlTextureInfo glTextureInfo) {
    if (isClosed()) {
      return;
    }
    try {
      if (outputTexturePool.isUsingTexture(glTextureInfo)) {
        outputTexturePool.freeTexture(glTextureInfo);
        maybeInvokePendingWakeupListener();
      }
    } catch (RuntimeException e) {
      // Dispatches on errorConsumerExecutor.
      onError(e);
    }
  }

  @VisibleForTesting
  /* package */ static final class GlGainLut {
    // 256 entries keep interpolation error at the GL_RG16F half-float precision floor (<= 0.25 of
    // a 10-bit step across [0, 1000] nits); larger tables add CPU work with no accuracy gain.
    @VisibleForTesting /* package */ static final int LUT_SIZE = 256;
    // ST 2094-50 Clause 6.2.5 brackets a target headroom with at most two active gain curves.
    private static final int LUT_CHANNELS = 2;
    // Caps LUT input at the nominal 1,000-nit HLG peak, normalized to 203-nit diffuse white = 1.0.
    // TODO: b/575451990 - Lift the 1,000-nit cap for PQ/high-headroom content, add per-curve weight
    // uniforms (uCurveWeight0/uCurveWeight1) for Clause 6.5.3 Formula (12) above-ceiling
    // extrapolation pow(uMaxLinearInput / linearInput, curveWeight) (unweighted ratios
    // over-compress when curveWeight < 1 or two curves are active), and support generic gain
    // application color spaces.
    private static final float MAX_SUPPORTED_NITS = 1000.0f;

    @VisibleForTesting
    /* package */ static final float MAX_LINEAR_INPUT =
        MAX_SUPPORTED_NITS / HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS;

    private static final float IDENTITY_LINEAR_GAIN = 1.0f;
    private static final float[] ZERO_WEIGHTS = new float[] {0f, 0f, 0f};

    private final float[] componentMixRgbWeights0;
    private final float[] componentMixMaxMinComponentWeights0;
    private final float[] componentMixRgbWeights1;
    private final float[] componentMixMaxMinComponentWeights1;
    private final int activeCurveCount;
    private final int texId;

    /* package */ GlGainLut() throws GlException {
      // TODO: b/575451990 - Populate gain LUT curves from HagcToneMapper and re-upload via
      // glTexSubImage2D on metadata/headroom changes once linear LUT support lands.
      this(
          /* curve0Gains= */ null,
          ZERO_WEIGHTS,
          ZERO_WEIGHTS,
          /* curve1Gains= */ null,
          ZERO_WEIGHTS,
          ZERO_WEIGHTS);
    }

    // curve0Gains is null when 0 curves are active (for example, reference-white-only scaling when
    // target headroom equals baseline headroom or alternates are empty); curve1Gains is null when 0
    // or 1 curve is active.
    @VisibleForTesting
    /* package */ GlGainLut(
        float @Nullable [] curve0Gains,
        float[] componentMixRgbWeights0,
        float[] componentMixMaxMinComponentWeights0,
        float @Nullable [] curve1Gains,
        float[] componentMixRgbWeights1,
        float[] componentMixMaxMinComponentWeights1)
        throws GlException {
      checkArgument(curve0Gains == null || curve0Gains.length == LUT_SIZE);
      checkArgument(curve1Gains == null || curve1Gains.length == LUT_SIZE);
      checkArgument(curve0Gains != null || curve1Gains == null);
      checkArgument(componentMixRgbWeights0.length == 3);
      checkArgument(componentMixMaxMinComponentWeights0.length == 3);
      checkArgument(componentMixRgbWeights1.length == 3);
      checkArgument(componentMixMaxMinComponentWeights1.length == 3);
      this.componentMixRgbWeights0 = componentMixRgbWeights0.clone();
      this.componentMixMaxMinComponentWeights0 = componentMixMaxMinComponentWeights0.clone();
      this.componentMixRgbWeights1 = componentMixRgbWeights1.clone();
      this.componentMixMaxMinComponentWeights1 = componentMixMaxMinComponentWeights1.clone();
      activeCurveCount = curve0Gains == null ? 0 : (curve1Gains == null ? 1 : 2);
      float[] packedGainLut = new float[LUT_SIZE * LUT_CHANNELS];
      if (curve0Gains == null) {
        Arrays.fill(packedGainLut, IDENTITY_LINEAR_GAIN);
      } else {
        for (int i = 0; i < LUT_SIZE; i++) {
          packedGainLut[2 * i] = curve0Gains[i];
          packedGainLut[2 * i + 1] = curve1Gains != null ? curve1Gains[i] : IDENTITY_LINEAR_GAIN;
        }
      }
      FloatBuffer buffer = GlUtil.createBuffer(packedGainLut);
      texId = GlUtil.generateTexture();
      try {
        GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, texId, GLES20.GL_LINEAR);
        // Pack curve 0 into .r and curve 1 into .g of a 256x1 two-channel FP16 texture.
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            /* level= */ 0,
            /* internalformat= */ GLES30.GL_RG16F,
            /* width= */ LUT_SIZE,
            /* height= */ 1,
            /* border= */ 0,
            /* format= */ GLES30.GL_RG,
            /* type= */ GLES20.GL_FLOAT,
            /* pixels= */ buffer);
        GlUtil.checkGlError();
      } catch (GlException e) {
        try {
          GlUtil.deleteTexture(texId);
        } catch (GlException deleteException) {
          e.addSuppressed(deleteException);
        }
        throw e;
      }
    }

    /* package */ void bind(GlProgram glProgram) {
      // Texture unit 0 is bound to uTexSampler in drawFrame().
      glProgram.setSamplerTexIdUniform("uGainLut", texId, /* texUnitIndex= */ 1);
      glProgram.setFloatUniform("uMaxLinearInput", MAX_LINEAR_INPUT);
      glProgram.setIntUniform("uCurveCount", activeCurveCount);
      glProgram.setFloatsUniform("uComponentMixRgbWeights0", componentMixRgbWeights0);
      glProgram.setFloatsUniform(
          "uComponentMixMaxMinComponentWeights0", componentMixMaxMinComponentWeights0);
      glProgram.setFloatsUniform("uComponentMixRgbWeights1", componentMixRgbWeights1);
      glProgram.setFloatsUniform(
          "uComponentMixMaxMinComponentWeights1", componentMixMaxMinComponentWeights1);
    }

    /* package */ void release() throws GlException {
      GlUtil.deleteTexture(texId);
    }
  }
}
