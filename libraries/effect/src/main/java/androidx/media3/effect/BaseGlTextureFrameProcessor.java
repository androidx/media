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

import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.lang.annotation.ElementType.TYPE_USE;

import androidx.annotation.IntDef;
import androidx.media3.common.C;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.effect.GlTextureFrameConsumer.GlTextureFrameProcessor;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

/**
 * Base implementation of {@link GlTextureFrameProcessor}.
 *
 * <p>Methods must be called on the OpenGL thread unless otherwise stated.
 */
/* package */ abstract class BaseGlTextureFrameProcessor implements GlTextureFrameProcessor {

  /**
   * Result of {@link #onQueueFrame(GlTextureFrame)}. One of {@link #ACCEPTED}, {@link
   * #TRY_AGAIN_LATER}, or {@link #PASSTHROUGH}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({ACCEPTED, TRY_AGAIN_LATER, PASSTHROUGH})
  protected @interface QueueResult {}

  /**
   * The processor accepted the frame. Neither the base class nor the subclass retains the caller's
   * wakeup listener.
   */
  protected static final int ACCEPTED = 0;

  /**
   * The processor cannot accept the frame yet and should be retried after wakeup. The base class
   * retains the caller's wakeup listener and invokes it when the subclass calls {@link
   * #maybeInvokePendingWakeupListener()}.
   */
  protected static final int TRY_AGAIN_LATER = 1;

  /**
   * The frame should be forwarded directly to the downstream consumer unmodified. Both the frame
   * and the caller's wakeup listener are passed directly downstream so neither the base class nor
   * the subclass retains a reference to the listener, unless pending output frames must drain first
   * (in which case the base class retains the wakeup listener until they drain).
   */
  protected static final int PASSTHROUGH = 2;

  protected final Executor glExecutor;

  private final Executor errorConsumerExecutor;
  private final Consumer<VideoFrameProcessingException> errorConsumer;
  private final Queue<GlTextureFrame> pendingOutputFrames;

  private @MonotonicNonNull GlTextureFrameConsumer downstreamConsumer;
  private @Nullable Runnable pendingWakeupListener;
  private @Nullable Executor pendingWakeupExecutor;
  private int currentStreamDiscontinuityNumber;
  private boolean isQueueingFrame;
  private boolean pendingEndOfStream;
  private boolean isClosed;

  /**
   * Creates an instance.
   *
   * <p>May be called on any thread.
   *
   * @param glExecutor The {@link Executor} to run OpenGL operations on. Must not be a direct
   *     executor.
   * @param errorConsumerExecutor The {@link Executor} on which {@code errorConsumer} is invoked.
   * @param errorConsumer The {@link Consumer} to report errors to.
   */
  protected BaseGlTextureFrameProcessor(
      Executor glExecutor,
      Executor errorConsumerExecutor,
      Consumer<VideoFrameProcessingException> errorConsumer) {
    checkArgument(!glExecutor.equals(directExecutor()));
    this.glExecutor = glExecutor;
    this.errorConsumerExecutor = errorConsumerExecutor;
    this.errorConsumer = errorConsumer;
    pendingOutputFrames = new ArrayDeque<>();
    currentStreamDiscontinuityNumber = C.INDEX_UNSET;
  }

  @Override
  public final void setOutput(GlTextureFrameConsumer downstreamConsumer) {
    checkState(pendingOutputFrames.isEmpty() && !hasInFlightFrames());
    this.downstreamConsumer = downstreamConsumer;
  }

  @Override
  public final boolean queue(
      GlTextureFrame frame, Executor listenerExecutor, Runnable wakeupListener)
      throws VideoFrameProcessingException {
    checkArgument(!listenerExecutor.equals(directExecutor()));
    if (isClosed) {
      return false;
    }
    @Nullable GlTextureFrameConsumer downstreamConsumer = this.downstreamConsumer;
    checkState(downstreamConsumer != null);
    int frameDiscontinuityNumber =
        (int)
            frame
                .getMetadata()
                .getOrDefault(KEY_FRAME_DISCONTINUITY_NUMBER, /* defaultValue= */ C.INDEX_UNSET);
    if (frameDiscontinuityNumber != C.INDEX_UNSET) {
      // Previewing mode.
      if (currentStreamDiscontinuityNumber > frameDiscontinuityNumber) {
        // Frame from the old stream arrives, ignore it.
        frame.release(/* releaseFence= */ null);
        return true;
      }

      if (currentStreamDiscontinuityNumber < frameDiscontinuityNumber) {
        // Discontinuity number changed, need to flush internal state.
        currentStreamDiscontinuityNumber = frameDiscontinuityNumber;
        clearPendingWakeupListener();
        releasePendingOutputFrames();
        onFrameDiscontinuity();
      }
    }
    clearPendingWakeupListener();
    @QueueResult int result;
    isQueueingFrame = true;
    try {
      result = onQueueFrame(frame);
    } finally {
      isQueueingFrame = false;
    }
    switch (result) {
      case ACCEPTED:
        return true;
      case TRY_AGAIN_LATER:
        setPendingWakeupListener(listenerExecutor, wakeupListener);
        return false;
      case PASSTHROUGH:
        if (!pendingOutputFrames.isEmpty()) {
          setPendingWakeupListener(listenerExecutor, wakeupListener);
          return false;
        }
        return downstreamConsumer.queue(frame, listenerExecutor, wakeupListener);
      default:
        throw new IllegalStateException();
    }
  }

  @Override
  public final void signalEndOfStream() {
    checkState(downstreamConsumer != null);
    onEndOfStream();
  }

  @Override
  public final void close() throws VideoFrameProcessingException {
    if (isClosed) {
      return;
    }
    // TODO: b/575451990 - Guard post-close calls and late callbacks.
    isClosed = true;
    clearPendingWakeupListener();
    try {
      releasePendingOutputFrames();
    } finally {
      onClose();
    }
  }

  /** Returns whether {@link #close()} has been called. */
  protected final boolean isClosed() {
    return isClosed;
  }

  /**
   * Queues a processed output frame to the downstream consumer, buffering it if downstream is at
   * capacity and retrying when downstream signals readiness.
   *
   * <p>If this processor has been closed, {@code outputFrame} is released immediately.
   */
  protected final void queueOutputFrame(GlTextureFrame outputFrame) {
    if (isClosed) {
      outputFrame.release(/* releaseFence= */ null);
      return;
    }
    pendingOutputFrames.add(outputFrame);
    tryQueuePendingOutputFrames();
  }

  /**
   * Reports an error to {@code errorConsumer} on {@code errorConsumerExecutor}.
   *
   * <p>May be called on any thread.
   */
  protected final void onError(Exception exception) {
    errorConsumerExecutor.execute(
        () -> errorConsumer.accept(VideoFrameProcessingException.from(exception)));
  }

  /**
   * Invokes and clears the pending wakeup listener on its executor, if one is registered.
   *
   * <p>Must not be called synchronously during {@link #onQueueFrame(GlTextureFrame)}.
   *
   * <p>Any {@link RuntimeException} thrown by the listener is forwarded to {@link #onError}.
   */
  protected final void maybeInvokePendingWakeupListener() {
    checkState(
        !isQueueingFrame,
        "maybeInvokePendingWakeupListener() must not be called synchronously during"
            + " onQueueFrame().");
    if (pendingWakeupListener == null || pendingWakeupExecutor == null) {
      return;
    }
    Runnable listener = pendingWakeupListener;
    Executor executor = pendingWakeupExecutor;
    pendingWakeupListener = null;
    pendingWakeupExecutor = null;
    executor.execute(() -> {
      try {
        listener.run();
      } catch (RuntimeException e) {
        onError(e);
      }
    });
  }

  /** Returns whether frames are currently in flight. */
  protected abstract boolean hasInFlightFrames();

  /**
   * Called when an input frame arrives with a higher {@link
   * DefaultGlFrameProcessor#KEY_FRAME_DISCONTINUITY_NUMBER} than the current stream.
   */
  protected abstract void onFrameDiscontinuity();

  /**
   * Attempts to queue {@code frame} for processing.
   *
   * <p>When returning {@link #ACCEPTED}, the subclass takes ownership of {@code frame} and is
   * responsible for releasing it. When returning {@link #TRY_AGAIN_LATER}, {@link #PASSTHROUGH}, or
   * throwing an exception, the subclass must not release {@code frame}.
   *
   * <p>Implementations must not call {@link #maybeInvokePendingWakeupListener()} synchronously
   * during this method.
   *
   * @param frame The input frame to process.
   * @return The {@link QueueResult}: {@link #ACCEPTED} if accepted, {@link #TRY_AGAIN_LATER} if at
   *     capacity (registering the caller's wakeup listener on this processor), or {@link
   *     #PASSTHROUGH} to forward {@code frame} directly to the downstream consumer.
   */
  protected abstract @QueueResult int onQueueFrame(GlTextureFrame frame)
      throws VideoFrameProcessingException;

  /**
   * Called from {@link #signalEndOfStream()} when an output consumer is set.
   *
   * <p>The default implementation signals end of stream to the downstream consumer immediately if
   * no output frames are pending, or defers signaling until all pending output frames have been
   * queued downstream.
   */
  protected void onEndOfStream() {
    if (isClosed) {
      return;
    }
    if (pendingOutputFrames.isEmpty()) {
      checkNotNull(downstreamConsumer).signalEndOfStream();
    } else {
      pendingEndOfStream = true;
    }
  }

  /** Called from {@link #close()} to release subclass resources. */
  protected abstract void onClose() throws VideoFrameProcessingException;

  private void tryQueuePendingOutputFrames() {
    GlTextureFrameConsumer downstreamConsumer = checkNotNull(this.downstreamConsumer);
    while (!pendingOutputFrames.isEmpty()) {
      GlTextureFrame frame = checkNotNull(pendingOutputFrames.peek());
      try {
        if (downstreamConsumer.queue(
            frame, glExecutor, /* wakeupListener= */ this::onDownstreamWakeup)) {
          pendingOutputFrames.remove();
        } else {
          return;
        }
      } catch (RuntimeException | VideoFrameProcessingException e) {
        pendingOutputFrames.remove().release(/* releaseFence= */ null);
        onError(e);
        return;
      }
    }
    if (pendingEndOfStream) {
      downstreamConsumer.signalEndOfStream();
      pendingEndOfStream = false;
    }
    if (!isQueueingFrame) {
      maybeInvokePendingWakeupListener();
    }
  }

  private void onDownstreamWakeup() {
    if (isClosed) {
      return;
    }
    tryQueuePendingOutputFrames();
  }

  private void releasePendingOutputFrames() {
    while (!pendingOutputFrames.isEmpty()) {
      pendingOutputFrames.remove().release(/* releaseFence= */ null);
    }
    pendingEndOfStream = false;
  }

  private void setPendingWakeupListener(Executor listenerExecutor, Runnable wakeupListener) {
    pendingWakeupExecutor = listenerExecutor;
    pendingWakeupListener = wakeupListener;
  }

  private void clearPendingWakeupListener() {
    pendingWakeupListener = null;
    pendingWakeupExecutor = null;
  }
}
