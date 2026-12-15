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

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;

import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.effect.GlShaderProgram.InputListener;
import androidx.media3.effect.GlShaderProgram.OutputListener;
import com.google.common.collect.ImmutableMap;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.checkerframework.checker.initialization.qual.Initialized;
import org.jspecify.annotations.Nullable;

/**
 * Bridges a legacy {@link GlShaderProgram} to {@link
 * GlTextureFrameConsumer.GlTextureFrameProcessor}.
 *
 * <p>Methods must be called on the dedicated OpenGL thread.
 *
 * <p>The underlying {@link GlShaderProgram} must not alter frame presentation times.
 */
/* package */ final class GlShaderProgramAdapter extends BaseGlTextureFrameProcessor
    implements InputListener, OutputListener {
  // TODO: b/525353235 - Consider supporting async GlShaderPrograms, or deprecate them.

  private final GlShaderProgram glShaderProgram;
  private final GlObjectsProvider glObjectsProvider;
  private final Map<Integer, GlTextureFrame> inFlightFrames;
  private final ColorInfo outputColorInfo;

  private @Nullable ImmutableMap<String, Object> lastQueuedMetadata;
  private int shaderInputCapacity;
  private @Nullable Format currentFormat;
  private boolean inputStreamEnded;
  private boolean hasSignaledEosToWrappedShader;
  private boolean isQueueingFrame;
  private boolean wakeupRequestedDuringQueue;

  /**
   * Creates an instance.
   *
   * @param glShaderProgram The {@link GlShaderProgram} to wrap.
   * @param glObjectsProvider The {@link GlObjectsProvider}.
   * @param glExecutor The {@link Executor} to run GL operations on. Must not be a direct executor.
   * @param outputColorInfo The {@link ColorInfo} to propagate to output frames.
   * @param errorConsumerExecutor The {@link Executor} on which {@code errorConsumer} is invoked.
   * @param errorConsumer The {@link Consumer} to report errors to.
   */
  public GlShaderProgramAdapter(
      GlShaderProgram glShaderProgram,
      GlObjectsProvider glObjectsProvider,
      Executor glExecutor,
      ColorInfo outputColorInfo,
      Executor errorConsumerExecutor,
      Consumer<VideoFrameProcessingException> errorConsumer) {
    super(glExecutor, errorConsumerExecutor, errorConsumer);
    this.glShaderProgram = glShaderProgram;
    this.glObjectsProvider = glObjectsProvider;
    this.outputColorInfo = outputColorInfo;
    inFlightFrames = new HashMap<>();
    @SuppressWarnings("nullness:assignment")
    @Initialized
    GlShaderProgramAdapter thisRef = this;
    this.glShaderProgram.setInputListener(thisRef);
    this.glShaderProgram.setOutputListener(thisRef);
    this.glShaderProgram.setErrorListener(directExecutor(), thisRef::onError);
  }

  @Override
  public void onReadyToAcceptInputFrame() {
    shaderInputCapacity++;
    notifyWakeupListener();
  }

  @Override
  public void onInputFrameProcessed(GlTextureInfo inputTexture) {
    // TODO: b/505721737 - GlTextureFrame inherit from Frame, simplify the release method.
    checkNotNull(inFlightFrames.remove(inputTexture.texId)).release(/* releaseFence= */ null);
  }

  @Override
  public void onOutputFrameAvailable(GlTextureInfo outputTexture, long presentationTimeUs) {
    // We don't support GlShaderPrograms that modify presentationTimeUs.
    Format inputFormat = checkNotNull(currentFormat);
    GlTextureFrame outputGlTextureFrame =
        new GlTextureFrame.Builder(
                outputTexture,
                // We are always on the GL thread
                directExecutor(),
                /* releaseTextureCallback= */ glShaderProgram::releaseOutputFrame)
            // TODO: b/505721737 - Set sequence presentation time.
            .setPresentationTimeUs(presentationTimeUs)
            .setFormat(
                inputFormat
                    .buildUpon()
                    .setColorInfo(outputColorInfo)
                    .setWidth(outputTexture.width)
                    .setHeight(outputTexture.height)
                    .build())
            .setMetadata(checkNotNull(lastQueuedMetadata))
            .build();

    queueOutputFrame(outputGlTextureFrame);
  }

  @Override
  public void onCurrentOutputStreamEnded() {
    currentFormat = null;
    if (inputStreamEnded) {
      super.onEndOfStream();
    }
    // Wake up the caller if a format-changing frame was rejected while waiting for EOS.
    notifyWakeupListener();
  }

  @Override
  protected boolean hasInFlightFrames() {
    return !inFlightFrames.isEmpty();
  }

  @Override
  protected void onFrameDiscontinuity() {
    shaderInputCapacity = 0;
    releasePendingFrames();
    glShaderProgram.flush();
    hasSignaledEosToWrappedShader = false;
  }

  @Override
  protected @QueueResult int onQueueFrame(GlTextureFrame frame) {
    isQueueingFrame = true;
    wakeupRequestedDuringQueue = false;
    try {
      if (currentFormat == null) {
        // currentFormat is set to null after the wrapped shader has processed the EOS.
        currentFormat = frame.format;
        hasSignaledEosToWrappedShader = false;
      }
      if (!frame.format.equals(currentFormat)) {
        // TODO: b/524240959 - Don't use format change to signal EOS.
        if (!hasSignaledEosToWrappedShader) {
          hasSignaledEosToWrappedShader = true;
          glShaderProgram.signalEndOfCurrentInputStream();
        }
        // signalEndOfCurrentInputStream() may synchronously invoke onCurrentOutputStreamEnded()
        // before BaseGlTextureFrameProcessor caches this rejected frame's wakeup listener on
        // TRY_AGAIN_LATER. Because glExecutor is guaranteed not to be a direct executor (checked
        // in the constructor), posting defers maybeInvokePendingWakeupListener() until after
        // queue() finishes caching this frame's wakeup listener.
        if (wakeupRequestedDuringQueue) {
          glExecutor.execute(this::maybeInvokePendingWakeupListener);
        }
        return TRY_AGAIN_LATER;
      }
      if (shaderInputCapacity > 0) {
        shaderInputCapacity--;
        inFlightFrames.put(frame.glTextureInfo.texId, frame);
        lastQueuedMetadata = frame.getMetadata();
        glShaderProgram.queueInputFrame(
            glObjectsProvider, frame.glTextureInfo, frame.presentationTimeUs);
        return ACCEPTED;
      }
      return TRY_AGAIN_LATER;
    } finally {
      isQueueingFrame = false;
    }
  }

  @Override
  protected void onEndOfStream() {
    if (!inputStreamEnded) {
      inputStreamEnded = true;
      if (!hasSignaledEosToWrappedShader) {
        hasSignaledEosToWrappedShader = true;
        glShaderProgram.signalEndOfCurrentInputStream();
      } else if (currentFormat == null) {
        // A format-change EOS already drained the wrapped shader.
        super.onEndOfStream();
      }
    }
  }

  @Override
  protected void onClose() throws VideoFrameProcessingException {
    try {
      glShaderProgram.release();
    } finally {
      releasePendingFrames();
      hasSignaledEosToWrappedShader = false;
    }
  }

  private void notifyWakeupListener() {
    if (isQueueingFrame) {
      wakeupRequestedDuringQueue = true;
    } else {
      maybeInvokePendingWakeupListener();
    }
  }

  private void releasePendingFrames() {
    if (!inFlightFrames.isEmpty()) {
      for (GlTextureFrame frame : inFlightFrames.values()) {
        frame.release(/* releaseFence= */ null);
      }
      inFlightFrames.clear();
    }
    currentFormat = null;
    inputStreamEnded = false;
    lastQueuedMetadata = null;
  }
}
