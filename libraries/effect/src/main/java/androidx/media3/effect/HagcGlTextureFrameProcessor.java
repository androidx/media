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
    runAllAndAccumulateExceptions(
        () -> {
          if (glProgramToDelete != null) {
            glProgramToDelete.delete();
          }
        },
        outputTexturePool::deleteAllTextures);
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

  private void drawFrame(int inputTexId, GlTextureInfo outputTexture)
      throws GlException, IOException {
    GlProgram glProgram = this.glProgram;
    if (glProgram == null) {
      glProgram =
          new GlProgram(
              context, R.raw.vertex_shader_transformation_es3, R.raw.fragment_shader_hagc_es3);
      glProgram.setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE);
      glProgram.setFloatsUniform("uTransformationMatrix", GlUtil.create4x4IdentityMatrix());
      glProgram.setFloatsUniform("uTexTransformationMatrix", GlUtil.create4x4IdentityMatrix());
      this.glProgram = glProgram;
    }
    GlUtil.focusFramebufferUsingCurrentContext(
        outputTexture.fboId, outputTexture.width, outputTexture.height);
    glProgram.use();
    glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, /* texUnitIndex= */ 0);
    // Scale linear BT.2020 (1.0 = 203 nits) relative to HAGC reference white.
    float referenceWhiteRatio =
        HagcMetadata.DEFAULT_HDR_REFERENCE_WHITE_NITS
            / checkNotNull(lastParsedMetadata).hdrReferenceWhiteNits;
    glProgram.setFloatUniform("uReferenceWhiteRatio", referenceWhiteRatio);
    glProgram.bindAttributesAndUniforms();
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, /* first= */ 0, /* count= */ 4);
    GlUtil.checkGlError();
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
}
