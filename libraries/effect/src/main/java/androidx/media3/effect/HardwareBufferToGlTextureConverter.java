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
package androidx.media3.effect;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.effect.FrameProcessorUtils.createAndBindEglImage;
import static androidx.media3.effect.FrameProcessorUtils.releaseEglImageTexture;
import static androidx.media3.effect.FrameProcessorUtils.runAllAndAccumulateExceptions;
import static androidx.media3.effect.FrameProcessorUtils.useHighPrecisionColorComponents;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.Iterables.getFirst;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Gainmap;
import android.hardware.HardwareBuffer;
import android.opengl.EGLDisplay;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.GlUtil.GlException;
import androidx.media3.common.util.ThrowingRunnable;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.FrameProcessorUtils.EglImageTextureWrapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

@ExperimentalApi // TODO: b/505721737 Remove once FrameProcessor is production ready.
@RequiresApi(26)
/* package */ final class HardwareBufferToGlTextureConverter implements FrameToGlTextureConverter {

  private final Context context;
  private final HardwareBufferJniWrapper hardwareBufferJniWrapper;
  private final ColorInfo outputColorInfo;
  private final Consumer<VideoFrameProcessingException> errorConsumer;
  // Accessed only on the GL thread.
  private final List<GlTextureInfo> activeOutputTextures;
  private final float[] textureTransformMatrix;

  private @Nullable GlTextureCopier glTextureCopier;
  private @MonotonicNonNull EGLDisplay eglDisplay;

  HardwareBufferToGlTextureConverter(
      Context context,
      HardwareBufferJniWrapper hardwareBufferJniWrapper,
      ColorInfo outputColorInfo,
      Consumer<VideoFrameProcessingException> errorConsumer) {
    this.context = context;
    this.hardwareBufferJniWrapper = hardwareBufferJniWrapper;
    this.outputColorInfo = outputColorInfo;
    this.errorConsumer = errorConsumer;
    this.activeOutputTextures = new ArrayList<>();
    this.textureTransformMatrix = new float[16];
  }

  /**
   * Converts a {@link HardwareBufferFrame} to a {@link GlTextureFrame}.
   *
   * <p>Notifies {@link FrameProcessor.Listener#onFrameProcessed} once the copy to an internal
   * OpenGL texture has been submitted, with a sync fence that signals when the GPU read finishes
   * (or {@code null} if synchronized via {@code glFinish()}).
   */
  @Override
  public GlTextureFrame convert(
      Frame frame, Executor glExecutor, Executor listenerExecutor, FrameProcessor.Listener listener)
      throws VideoFrameProcessingException {
    checkArgument(
        frame instanceof HardwareBufferFrame, "Expected HardwareBufferFrame, got: %s", frame);
    HardwareBufferFrame hardwareBufferFrame = (HardwareBufferFrame) frame;

    HardwareBuffer hardwareBuffer = checkNotNull(hardwareBufferFrame.getHardwareBuffer());
    boolean isExternalTexture = !isRgbHardwareBuffer(hardwareBuffer.getFormat());
    @Nullable EglImageTextureWrapper eglImageTextureWrapper = null;
    int gainmapTexId = C.INDEX_UNSET;
    int outputTexId = C.INDEX_UNSET;
    @Nullable SyncFenceWrapper glReadFence = null;
    Format inputFormat = hardwareBufferFrame.getFormat();
    boolean isRotated = inputFormat.rotationDegrees == 90 || inputFormat.rotationDegrees == 270;
    int outputWidth = isRotated ? inputFormat.height : inputFormat.width;
    int outputHeight = isRotated ? inputFormat.width : inputFormat.height;
    try {
      if (eglDisplay == null) {
        eglDisplay = GlUtil.getDefaultEglDisplay();
      }
      eglImageTextureWrapper =
          createAndBindEglImage(
              eglDisplay,
              hardwareBuffer,
              hardwareBufferJniWrapper,
              /* target= */ isExternalTexture
                  ? GLES11Ext.GL_TEXTURE_EXTERNAL_OES
                  : GLES20.GL_TEXTURE_2D,
              /* writesToBoundImage= */ false);
      int texId = eglImageTextureWrapper.texId;

      ColorInfo inputColorInfo =
          inputFormat.colorInfo != null ? inputFormat.colorInfo : ColorInfo.SDR_BT709_LIMITED;
      GlTextureCopier copier = glTextureCopier;
      if (copier == null) {
        copier = new GlTextureCopier(context);
        glTextureCopier = copier;
      }
      outputTexId =
          GlUtil.createTexture(
              outputWidth, outputHeight, useHighPrecisionColorComponents(outputColorInfo));

      MatrixUtils.populateTransformationMatrix(
          textureTransformMatrix,
          /* bufferWidth= */ hardwareBuffer.getWidth(),
          /* bufferHeight= */ hardwareBuffer.getHeight(),
          /* formatWidth= */ outputWidth,
          /* formatHeight= */ outputHeight,
          inputFormat.rotationDegrees);

      // On API 34+, if the input is an Ultra HDR image with a gainmap and the pipeline output is
      // a wide color gamut, apply the gainmap to reconstruct the HDR image. On API <= 33 or when
      // the pipeline output is SDR, falls back to copying the base SDR image without gainmap
      // application.
      boolean isUltraHdr =
          SDK_INT >= 34
              && Objects.equals(inputFormat.sampleMimeType, MimeTypes.IMAGE_JPEG_R)
              && ColorInfo.isWideColorGamut(outputColorInfo);

      if (isUltraHdr) {
        Bitmap bitmap = (Bitmap) checkNotNull(getInternalFrame(hardwareBufferFrame));
        Gainmap gainmap = checkNotNull(bitmap.getGainmap());
        gainmapTexId = GlUtil.createTexture(checkNotNull(gainmap.getGainmapContents()));
        copier.copyTextureUltraHdr(
            texId,
            gainmapTexId,
            gainmap,
            outputTexId,
            outputWidth,
            outputHeight,
            outputColorInfo,
            textureTransformMatrix);
      } else {
        copier.copyTexture(
            texId,
            outputTexId,
            outputWidth,
            outputHeight,
            inputColorInfo,
            outputColorInfo,
            textureTransformMatrix,
            isExternalTexture);
      }

      // Capture a fence right after the copy draw (createSyncFences falls back to glFinish() when
      // fences are unsupported) so the caller can recycle the HardwareBuffer once this copy
      // completes on the GPU, without waiting for downstream consumers.
      glReadFence =
          getFirst(
              GlUtil.createSyncFences(/* count= */ 1, hardwareBufferJniWrapper),
              /* defaultValue= */ null);
      if (gainmapTexId != C.INDEX_UNSET) {
        GlUtil.deleteTexture(gainmapTexId);
        gainmapTexId = C.INDEX_UNSET;
      }
      releaseEglImageTexture(eglImageTextureWrapper, hardwareBufferJniWrapper);
      eglImageTextureWrapper = null;
    } catch (GlException | VideoFrameProcessingException | RuntimeException e) {
      if (glReadFence != null) {
        glReadFence.close();
      }
      if (outputTexId != C.INDEX_UNSET) {
        // Ensure any queued copy finishes reading the input HardwareBuffer before throwing without
        // returning a read-complete fence.
        GLES20.glFinish();
      }
      int remainingGainmapTexId = gainmapTexId;
      @Nullable EglImageTextureWrapper remainingWrapper = eglImageTextureWrapper;
      int remainingOutputTexId = outputTexId;
      runAllAndAccumulateExceptions(
          /* errorConsumer= */ e::addSuppressed,
          () -> {
            if (remainingGainmapTexId != C.INDEX_UNSET) {
              GlUtil.deleteTexture(remainingGainmapTexId);
            }
          },
          () -> {
            if (remainingWrapper != null) {
              releaseEglImageTexture(remainingWrapper, hardwareBufferJniWrapper);
            }
          },
          () -> {
            if (remainingOutputTexId != C.INDEX_UNSET) {
              GlUtil.deleteTexture(remainingOutputTexId);
            }
          });
      throw VideoFrameProcessingException.from(e);
    }

    GlTextureInfo outputTexture =
        new GlTextureInfo(
            outputTexId,
            /* fboId= */ C.INDEX_UNSET,
            /* rboId= */ C.INDEX_UNSET,
            outputWidth,
            outputHeight);
    activeOutputTextures.add(outputTexture);
    GlTextureFrame glTextureFrame =
        new GlTextureFrame.Builder(
                outputTexture,
                /* releaseTextureExecutor= */ glExecutor,
                /* releaseTextureCallback= */ info -> {
                  if (!activeOutputTextures.remove(info)) {
                    // The texture was already reclaimed by close().
                    return;
                  }
                  try {
                    info.release();
                  } catch (GlException e) {
                    errorConsumer.accept(VideoFrameProcessingException.from(e));
                  }
                })
            .setPresentationTimeUs(hardwareBufferFrame.getContentTimeUs())
            .setFormat(
                hardwareBufferFrame
                    .getFormat()
                    .buildUpon()
                    .setWidth(outputWidth)
                    .setHeight(outputHeight)
                    .setColorInfo(outputColorInfo)
                    // Reset rotation to 0 because we rotated the frame physically with OpenGL. The
                    // pipeline should always receive frames in their intended orientation.
                    .setRotationDegrees(0)
                    .build())
            .setMetadata(hardwareBufferFrame.getMetadata())
            .build();
    // Notify after building glTextureFrame so a directExecutor() listener closing the input
    // HardwareBuffer cannot race with reading hardwareBufferFrame's properties above.
    @Nullable SyncFenceWrapper readCompleteFence = glReadFence;
    listenerExecutor.execute(
        () -> listener.onFrameProcessed(hardwareBufferFrame, readCompleteFence));
    return glTextureFrame;
  }

  @Override
  public void close() throws VideoFrameProcessingException {
    List<ThrowingRunnable<?>> actions = new ArrayList<>();
    if (glTextureCopier != null) {
      GlTextureCopier copier = glTextureCopier;
      glTextureCopier = null;
      actions.add(copier::release);
    }
    for (int i = 0; i < activeOutputTextures.size(); i++) {
      GlTextureInfo outputTexture = activeOutputTextures.get(i);
      actions.add(outputTexture::release);
    }
    activeOutputTextures.clear();
    runAllAndAccumulateExceptions(actions.toArray(new ThrowingRunnable<?>[0]));
  }

  private static @Nullable Object getInternalFrame(HardwareBufferFrame hardwareBufferFrame) {
    if (hardwareBufferFrame instanceof DefaultHardwareBufferFrame) {
      return ((DefaultHardwareBufferFrame) hardwareBufferFrame).getInternalImage();
    }
    return null;
  }

  private static boolean isRgbHardwareBuffer(int format) {
    return format == HardwareBuffer.RGBA_8888
        || format == HardwareBuffer.RGBA_FP16
        || format == HardwareBuffer.RGBA_1010102;
  }
}
