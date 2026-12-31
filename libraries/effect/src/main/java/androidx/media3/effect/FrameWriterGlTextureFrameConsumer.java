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
import static androidx.media3.common.ColorInfo.isWideColorGamut;
import static androidx.media3.common.video.Frame.USAGE_GPU_COLOR_OUTPUT;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT2020_HLG;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT709_SRGB;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_COMPOSITION_EFFECTS;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_ITEM_EFFECTS;
import static androidx.media3.effect.FrameProcessorUtils.createAndBindEglImage;
import static androidx.media3.effect.FrameProcessorUtils.releaseEglImageTexture;
import static androidx.media3.effect.FrameProcessorUtils.runAllAndAccumulateExceptions;
import static androidx.media3.effect.FrameProcessorUtils.validatePlanarYuv420Planes;
import static androidx.media3.effect.FrameProcessorUtils.validateRgba8888Planes;
import static androidx.media3.effect.FrameProcessorUtils.waitAndCloseFence;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.Iterables.getFirst;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.opengl.EGLDisplay;
import android.opengl.GLES20;
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.GlUtil.GlException;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Size;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.ImagePlanesFrame;
import androidx.media3.common.video.ImagePlanesFrame.Plane;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.FrameProcessorUtils.EglImageTextureWrapper;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

/**
 * Writes input texture frames to a {@link FrameWriter}.
 *
 * <p>Forwards {@link Frame#KEY_DISPLAY_TIME_NS} and, on HDR output, {@link
 * Frame#KEY_HDR_ST2094_50_INFO} (unchanged, even if the output transfer differs from the input's)
 * from the input frame to the output frame. Other metadata is not forwarded to the {@link
 * FrameWriter}.
 *
 * <p>Supports {@link HardwareBufferFrame} and {@link ImagePlanesFrame} (in {@link
 * PixelFormat#RGBA_8888} or {@link ImageFormat#YV12}).
 */
@ExperimentalApi // TODO: b/505721737 Remove once FrameProcessor is production ready.
/* package */ final class FrameWriterGlTextureFrameConsumer implements GlTextureFrameConsumer {

  private static final String TAG = "FrameWriterGlTexCons";
  private static final long OUTPUT_USAGE = USAGE_GPU_COLOR_OUTPUT;
  private static final ColorInfo HDR_BT2020_HLG_LIMITED =
      BT2020_HLG.buildUpon().setColorRange(C.COLOR_RANGE_LIMITED).build();

  private final Context context;
  private final FrameWriter frameWriter;
  private final HardwareBufferJniWrapper hardwareBufferJniWrapper;

  private @Nullable ColorConversionShaderProgram colorConversionShaderProgram;
  private @Nullable GlRgbaToYuvConverter rgbaToYuvConverter;
  private @Nullable GlTextureInfo intermediateTexture;
  private @MonotonicNonNull ByteBuffer rgbaReadbackBuffer;
  private @MonotonicNonNull EGLDisplay eglDisplay;
  private @MonotonicNonNull Size inputSize;
  private @MonotonicNonNull ColorInfo inputColorInfo;
  private @MonotonicNonNull Format outputFormat;
  private boolean isFrameWriterConfigured;

  FrameWriterGlTextureFrameConsumer(
      Context context, FrameWriter frameWriter, HardwareBufferJniWrapper hardwareBufferJniWrapper) {
    this.context = context;
    this.frameWriter = frameWriter;
    this.hardwareBufferJniWrapper = hardwareBufferJniWrapper;
  }

  /** The method runs on the GL thread. */
  @Override
  public boolean queue(
      GlTextureFrame inputFrame, Executor listenerExecutor, Runnable wakeupListener)
      throws VideoFrameProcessingException {
    if (!isFrameWriterConfigured) {
      @Nullable Format resolvedOutputFormat = resolveOutputFormat(inputFrame);
      if (resolvedOutputFormat == null) {
        throw new VideoFrameProcessingException(inputFrame.format.toString());
      }
      outputFormat = resolvedOutputFormat;
      frameWriter.configure(outputFormat, OUTPUT_USAGE);
      isFrameWriterConfigured = true;
    }

    maybeReconfigureShader(inputFrame);

    AsyncFrame asyncFrame = frameWriter.dequeueInputFrame(listenerExecutor, wakeupListener);
    if (asyncFrame == null) {
      return false;
    }
    if (!waitAndCloseFence(asyncFrame)) {
      GLES20.glFinish();
    }

    if (SDK_INT >= 26 && asyncFrame.frame instanceof HardwareBufferFrame) {
      return queueHardwareBufferFrame((HardwareBufferFrame) asyncFrame.frame, inputFrame);
    }
    if (asyncFrame.frame instanceof ImagePlanesFrame) {
      return queueImagePlanesFrame((ImagePlanesFrame) asyncFrame.frame, inputFrame);
    }
    throw new IllegalArgumentException("Unsupported output frame: " + asyncFrame.frame);
  }

  @Override
  public void signalEndOfStream() {
    frameWriter.signalEndOfStream();
  }

  @Override
  public void close() throws VideoFrameProcessingException {
    @Nullable GlRgbaToYuvConverter rgbaToYuvConverter = this.rgbaToYuvConverter;
    @Nullable GlTextureInfo intermediateTexture = this.intermediateTexture;
    this.rgbaToYuvConverter = null;
    this.intermediateTexture = null;
    runAllAndAccumulateExceptions(
        this::releaseGlResources,
        () -> {
          if (rgbaToYuvConverter != null) {
            rgbaToYuvConverter.release();
          }
        },
        () -> {
          if (intermediateTexture != null) {
            intermediateTexture.release();
          }
        });
  }

  /**
   * Binds the output {@link HardwareBuffer} as an {@code EGLImage} and renders straight into it.
   */
  @RequiresApi(26)
  private boolean queueHardwareBufferFrame(
      HardwareBufferFrame outputHardwareBufferFrame, GlTextureFrame inputFrame)
      throws VideoFrameProcessingException {
    HardwareBuffer outputHardwareBuffer = outputHardwareBufferFrame.getHardwareBuffer();

    @Nullable SyncFenceWrapper glWriteCompleteFence = null;
    @Nullable EglImageTextureWrapper eglImageTextureWrapper = null;
    try {
      if (eglDisplay == null) {
        eglDisplay = GlUtil.getDefaultEglDisplay();
      }
      eglImageTextureWrapper =
          createAndBindEglImage(
              eglDisplay,
              outputHardwareBuffer,
              hardwareBufferJniWrapper,
              /* target= */ GLES20.GL_TEXTURE_2D,
              /* writesToBoundImage= */ true);

      drawFrameToFocusedFramebuffer(inputFrame);
      // createSyncFences falls back to glFinish() when native sync fences are unsupported.
      glWriteCompleteFence =
          getFirst(
              GlUtil.createSyncFences(/* count= */ 1, hardwareBufferJniWrapper),
              /* defaultValue= */ null);
    } catch (GlException | VideoFrameProcessingException e) {
      if (eglImageTextureWrapper != null) {
        try {
          releaseEglImageTexture(eglImageTextureWrapper, hardwareBufferJniWrapper);
        } catch (GlException exception) {
          Log.w(TAG, "Failed to release EGLImage during error recovery", exception);
        }
      }
      throw VideoFrameProcessingException.from(e);
    }
    outputHardwareBufferFrame =
        outputHardwareBufferFrame
            .buildUpon()
            .setContentTimeUs(inputFrame.presentationTimeUs)
            .setMetadata(getOutputMetadata(inputFrame))
            .build();
    frameWriter.queueInputFrame(outputHardwareBufferFrame, glWriteCompleteFence);
    // No release fence is needed because inputFrame's texture release runs after this draw on the
    // same GL command stream.
    inputFrame.release(/* releaseFence= */ null);
    try {
      releaseEglImageTexture(eglImageTextureWrapper, hardwareBufferJniWrapper);
    } catch (GlException e) {
      throw VideoFrameProcessingException.from(e);
    }
    return true;
  }

  /**
   * Renders {@code inputFrame} into the CPU planes of {@code outputImagePlanesFrame}.
   *
   * <p>Draws into an offscreen RGBA framebuffer object, then reads the pixels directly for {@link
   * PixelFormat#RGBA_8888} output or converts them via {@link GlRgbaToYuvConverter} for {@link
   * ImageFormat#YV12} output.
   */
  private boolean queueImagePlanesFrame(
      ImagePlanesFrame outputImagePlanesFrame, GlTextureFrame inputFrame)
      throws VideoFrameProcessingException {
    // TODO(b/570487705): Require outputFrameFormat dimensions to match this.outputFormat once
    // resolveOutputFormat() gets the FrameWriter's adjusted dimensions from FrameWriter.Info.
    Format outputFrameFormat = outputImagePlanesFrame.getFormat();
    int outputFrameWidth = outputFrameFormat.width;
    int outputFrameHeight = outputFrameFormat.height;
    validateImagePlanesFrame(outputImagePlanesFrame);
    try {
      @Nullable GlTextureInfo intermediateTexture = this.intermediateTexture;
      if (intermediateTexture == null) {
        // The output frame size is established once on the first frame and never changes.
        intermediateTexture =
            createTextureWithFbo(
                outputFrameWidth, outputFrameHeight, /* useHighPrecisionColorComponents= */ false);
        this.intermediateTexture = intermediateTexture;
      } else {
        checkArgument(
            outputFrameWidth == intermediateTexture.width,
            "Output frame width (%s) must match initial output frame width (%s)",
            outputFrameWidth,
            intermediateTexture.width);
        checkArgument(
            outputFrameHeight == intermediateTexture.height,
            "Output frame height (%s) must match initial output frame height (%s)",
            outputFrameHeight,
            intermediateTexture.height);
      }
      GlUtil.focusFramebufferUsingCurrentContext(
          intermediateTexture.fboId, outputFrameWidth, outputFrameHeight);
      drawFrameToFocusedFramebuffer(inputFrame);
      if (outputFrameFormat.pixelFormat == PixelFormat.RGBA_8888) {
        readFocusedFramebufferToRgba8888Frame(outputImagePlanesFrame);
      } else {
        if (rgbaToYuvConverter == null) {
          rgbaToYuvConverter =
              new GlRgbaToYuvConverter(
                  context, hardwareBufferJniWrapper, outputFrameWidth, outputFrameHeight);
        }
        rgbaToYuvConverter.convertToYuv420(
            intermediateTexture.texId, outputImagePlanesFrame.getPlanes());
      }
    } catch (GlException e) {
      throw VideoFrameProcessingException.from(e);
    }
    outputImagePlanesFrame =
        outputImagePlanesFrame
            .buildUpon()
            .setContentTimeUs(inputFrame.presentationTimeUs)
            .setMetadata(getOutputMetadata(inputFrame))
            .build();
    frameWriter.queueInputFrame(outputImagePlanesFrame, /* writeCompleteFence= */ null);
    // glReadPixels already synchronized all preceding GL commands, so no fences are needed.
    inputFrame.release(/* releaseFence= */ null);
    return true;
  }

  private static void validateImagePlanesFrame(ImagePlanesFrame frame) {
    Format frameFormat = frame.getFormat();
    if (frameFormat.pixelFormat == PixelFormat.RGBA_8888) {
      validateRgba8888Planes(frame.getPlanes(), frameFormat.width, frameFormat.height);
    } else if (frameFormat.pixelFormat == ImageFormat.YV12) {
      validatePlanarYuv420Planes(frame.getPlanes(), frameFormat.width, frameFormat.height);
    } else {
      throw new IllegalArgumentException("Unsupported pixel format: " + frameFormat.pixelFormat);
    }
  }

  private void readFocusedFramebufferToRgba8888Frame(ImagePlanesFrame frame) throws GlException {
    Format frameFormat = frame.getFormat();
    int width = frameFormat.width;
    int height = frameFormat.height;
    Plane plane = frame.getPlanes().get(0);
    ByteBuffer planeBuffer = plane.getBuffer();
    int rowBytes = width * plane.getPixelStride();
    int rowStride = plane.getRowStride();
    if (rowStride == rowBytes) {
      // TODO(b/531653682): Use OpenGL ES 3.0 PBOs for asynchronous readback.
      GLES20.glReadPixels(
          /* x= */ 0,
          /* y= */ 0,
          width,
          height,
          GLES20.GL_RGBA,
          GLES20.GL_UNSIGNED_BYTE,
          planeBuffer);
      GlUtil.checkGlError();
      return;
    }
    // OpenGL ES 2.0 lacks GL_PACK_ROW_LENGTH, so glReadPixels always outputs tightly packed rows.
    // Read into a tightly packed scratch buffer first, then copy each row into planeBuffer at its
    // rowStride offset. The output frame size is established once on the first frame and never
    // changes.
    // TODO(b/573498289): On OpenGL ES 3.0+, set GL_PACK_ROW_LENGTH to read directly into
    // planeBuffer when rowStride is a multiple of pixelStride.
    if (rgbaReadbackBuffer == null) {
      rgbaReadbackBuffer = ByteBuffer.allocateDirect(rowBytes * height);
    }
    rgbaReadbackBuffer.clear();
    GLES20.glReadPixels(
        /* x= */ 0,
        /* y= */ 0,
        width,
        height,
        GLES20.GL_RGBA,
        GLES20.GL_UNSIGNED_BYTE,
        rgbaReadbackBuffer);
    GlUtil.checkGlError();
    copyRowsToPlane(rgbaReadbackBuffer, plane, rowBytes, height);
  }

  private static void copyRowsToPlane(
      ByteBuffer source, Plane destinationPlane, int rowBytes, int height) {
    ByteBuffer destination = destinationPlane.getBuffer();
    int destinationRowStride = destinationPlane.getRowStride();
    int initialPosition = destination.position();
    for (int row = 0; row < height; row++) {
      source.limit((row + 1) * rowBytes);
      destination.position(initialPosition + row * destinationRowStride);
      destination.put(source);
    }
    destination.position(initialPosition);
  }

  private void drawFrameToFocusedFramebuffer(GlTextureFrame inputFrame)
      throws GlException, VideoFrameProcessingException {
    GlUtil.clearFocusedBuffersOpaque();
    checkNotNull(colorConversionShaderProgram)
        .drawFrame(inputFrame.glTextureInfo.texId, inputFrame.presentationTimeUs);
    GlUtil.checkGlError();
  }

  /**
   * Resolves the output format based on the first frame, or returns {@code null} if no appropriate
   * format is found.
   *
   * <p>If the preferred color space is not supported by the {@link FrameWriter}, SDR is supported
   * at the same size, and no explicit {@link ColorConversion} was applied, falls back to SDR.
   */
  private @Nullable Format resolveOutputFormat(GlTextureFrame inputFrame) {
    Format inputFormat = inputFrame.format;
    ColorInfo preferredColorInfo = getPreferredOutputColorInfo(checkNotNull(inputFormat.colorInfo));

    @Nullable Format preferredFormat = findSupportedOutputFormat(inputFormat, preferredColorInfo);
    if (preferredFormat != null) {
      return preferredFormat;
    }

    if (!preferredColorInfo.equals(ColorInfo.SDR_BT709_LIMITED)) {
      @Nullable Format sdrFormat =
          findSupportedOutputFormat(inputFormat, ColorInfo.SDR_BT709_LIMITED);
      if (sdrFormat != null) {
        if (hasExplicitColorConversion(inputFrame)) {
          return null;
        }
        Log.w(
            TAG,
            "The FrameWriter does not support " + preferredColorInfo + ". Falling back to SDR.");
        return sdrFormat;
      }
    }

    // TODO: b/570487705 - Info can't tell whether the size or the color is unsupported, so keep the
    //  preferred color and let the FrameWriter adjust the format. This violates the configure()
    //  contract (b/567532525).
    return updateFormat(
        inputFormat,
        inputFormat.width,
        inputFormat.height,
        /* rotationDegrees= */ 0,
        preferredColorInfo);
  }

  private @Nullable Format findSupportedOutputFormat(Format inputFormat, ColorInfo colorInfo) {
    Format format =
        updateFormat(
            inputFormat,
            inputFormat.width,
            inputFormat.height,
            /* rotationDegrees= */ 0,
            colorInfo);
    if (frameWriter.getInfo().isSupported(format, OUTPUT_USAGE)) {
      return format;
    }
    if (inputFormat.width < inputFormat.height) {
      // If frameWriter doesn't support portrait, try rotating the input by 90 degrees to swap to
      // landscape dimensions supported by the encoder. Setting rotation degrees to zero because the
      // encoder doesn't rotate the frame and thus the value is irrelevant. Here we use the swapped
      // dimension to check encoder capability.
      Format formatRotate90 =
          updateFormat(
              inputFormat,
              /* width= */ inputFormat.height,
              /* height= */ inputFormat.width,
              /* rotationDegrees= */ 0,
              colorInfo);
      if (frameWriter.getInfo().isSupported(formatRotate90, OUTPUT_USAGE)) {
        // Sets the degrees that the player needs to rotate. If we rotated 90 degrees, the player
        // needs to rotate -90 degrees, which is equivalent to rotating it 270 degrees.
        return formatRotate90.buildUpon().setRotationDegrees(270).build();
      }
    }
    return null;
  }

  /** Reconfigures the shader program if the input size or color space changed. */
  private void maybeReconfigureShader(GlTextureFrame inputFrame)
      throws VideoFrameProcessingException {
    Format inputFormat = inputFrame.format;
    // The frames in the GL pipeline should always be in the intended orientation.
    checkArgument(inputFormat.rotationDegrees == 0);
    ColorInfo inputColorInfo = checkNotNull(inputFormat.colorInfo);
    if (inputSize != null
        && inputFormat.width == inputSize.getWidth()
        && inputFormat.height == inputSize.getHeight()
        && Objects.equals(inputColorInfo, this.inputColorInfo)) {
      return;
    }

    releaseGlResources();

    int inputTextureWidth = inputFrame.glTextureInfo.width;
    int inputTextureHeight = inputFrame.glTextureInfo.height;
    // Derive the shader output color from the configured outputFormat (which may have fallen back
    // to SDR), using BT709_SRGB for SDR because ColorConversionShaderProgram requires the sRGB
    // transfer.
    ColorInfo configuredColorInfo = checkNotNull(checkNotNull(outputFormat).colorInfo);
    ColorInfo outputColorInfo =
        isWideColorGamut(configuredColorInfo) ? configuredColorInfo : BT709_SRGB;

    // Force physical rotation to match the logical rotation of the established output format.
    // The output format stores the rotation that player applies. We convert it back to the degrees
    // the pipeline needs to rotate.
    int rotationDegrees = (360 - checkNotNull(outputFormat).rotationDegrees) % 360;

    // Flip OpenGL coordinate system back and rotate.
    GlMatrixTransformation flipAndRotate =
        new ScaleAndRotateTransformation.Builder()
            .setScale(/* scaleX= */ 1f, /* scaleY= */ -1f)
            .setRotationDegrees(rotationDegrees)
            .build();
    Presentation presentation =
        Presentation.createForWidthAndHeight(
            outputFormat.width, outputFormat.height, Presentation.LAYOUT_SCALE_TO_FIT);

    Size rotatedSize = flipAndRotate.configure(inputTextureWidth, inputTextureHeight);
    Size unusedSize = presentation.configure(rotatedSize.getWidth(), rotatedSize.getHeight());

    colorConversionShaderProgram =
        new ColorConversionShaderProgram(
            context,
            inputColorInfo,
            outputColorInfo,
            /* transformationMatrices= */ ImmutableList.of(
                flipAndRotate.getGlMatrixArray(/* presentationTimeUs= */ 0),
                presentation.getGlMatrixArray(/* presentationTimeUs= */ 0)));

    inputSize = new Size(inputFormat.width, inputFormat.height);
    this.inputColorInfo = inputColorInfo;
  }

  private void releaseGlResources() throws VideoFrameProcessingException {
    @Nullable ColorConversionShaderProgram colorConversionShaderProgram =
        this.colorConversionShaderProgram;
    this.colorConversionShaderProgram = null;
    if (colorConversionShaderProgram != null) {
      colorConversionShaderProgram.release();
    }
  }

  private static ColorInfo getPreferredOutputColorInfo(ColorInfo inputColorInfo) {
    // This only sets the tags of the output format, the pixel values don't change. SDR pixels are
    // sRGB encoded, which is preferred for RGB content throughout Android, even where it's only
    // labeled "RGB". Some encoders don't accept an sRGB tag, so SDR output is tagged with the SDR
    // (BT.709) transfer instead. Encoders output limited range for both SDR and HDR.
    // TODO(b/545572413): Allow converting outputting to other gamut, for example BT.601.
    return isWideColorGamut(inputColorInfo) ? HDR_BT2020_HLG_LIMITED : ColorInfo.SDR_BT709_LIMITED;
  }

  private static boolean hasExplicitColorConversion(GlTextureFrame frame) {
    return containsColorConversion(frame, KEY_ITEM_EFFECTS)
        || containsColorConversion(frame, KEY_COMPOSITION_EFFECTS);
  }

  private static boolean containsColorConversion(GlTextureFrame frame, String effectKey) {
    @Nullable Object effects = frame.getMetadata().get(effectKey);
    if (!(effects instanceof List<?>)) {
      return false;
    }
    List<?> effectList = (List<?>) effects;
    for (int i = 0; i < effectList.size(); i++) {
      if (effectList.get(i) instanceof ColorConversion) {
        return true;
      }
    }
    return false;
  }

  /** Creates a texture and an FBO for it, deleting the texture if the FBO can't be created. */
  private static GlTextureInfo createTextureWithFbo(
      int width, int height, boolean useHighPrecisionColorComponents)
      throws VideoFrameProcessingException {
    int texId = C.INDEX_UNSET;
    try {
      texId = GlUtil.createTexture(width, height, useHighPrecisionColorComponents);
      return new GlTextureInfo(
          texId, GlUtil.createFboForTexture(texId), /* rboId= */ C.INDEX_UNSET, width, height);
    } catch (GlException e) {
      if (texId != C.INDEX_UNSET) {
        try {
          GlUtil.deleteTexture(texId);
        } catch (GlException deleteException) {
          e.addSuppressed(deleteException);
        }
      }
      throw VideoFrameProcessingException.from(e);
    }
  }

  private static Format updateFormat(
      Format format, int width, int height, int rotationDegrees, ColorInfo colorInfo) {
    return format
        .buildUpon()
        .setWidth(width)
        .setHeight(height)
        .setRotationDegrees(rotationDegrees)
        .setColorInfo(colorInfo)
        .build();
  }

  private ImmutableMap<String, Object> getOutputMetadata(GlTextureFrame inputFrame) {
    ImmutableMap.Builder<String, Object> outputMetadata = ImmutableMap.builder();
    @Nullable Object displayTimeNs = inputFrame.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
    if (displayTimeNs != null) {
      outputMetadata.put(Frame.KEY_DISPLAY_TIME_NS, displayTimeNs);
    }
    boolean isHdrOutput = ColorInfo.isTransferHdr(checkNotNull(outputFormat).colorInfo);
    @Nullable Object hagcMetadata =
        isHdrOutput ? inputFrame.getMetadata().get(Frame.KEY_HDR_ST2094_50_INFO) : null;
    if (hagcMetadata != null) {
      outputMetadata.put(Frame.KEY_HDR_ST2094_50_INFO, hagcMetadata);
    }
    return outputMetadata.buildOrThrow();
  }
}
